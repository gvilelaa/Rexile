package dev.rexile.core

import android.util.Log
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TermTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private const val TAG = "RexileStream"

enum class StreamState { Loading, Live, Reconnecting, Ended, Failed }

data class GridSize(val cols: Int, val rows: Int, val cellW: Int, val cellH: Int)

/** Shows one block: its output stream, its size, and the input that goes to it. */
class TerminalSession(
    val hub: HostHub,
    val sessionId: String,
    val blockId: String,
    private val theme: () -> TermTheme,
    private val configure: (NativeTerminal) -> Unit,
    parent: CoroutineScope,
) {
    private val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]))
    val terminal = MutableStateFlow<NativeTerminal?>(null)
    private val streamState = MutableStateFlow(StreamState.Loading)
    val state: StateFlow<StreamState> = streamState
    val error = MutableStateFlow<String?>(null)
    val bell = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Called on a background thread after output changes the screen. */
    private val listener = AtomicReference<(() -> Unit)?>(null)
    fun onChange(f: (() -> Unit)?) = listener.set(f)

    private var grid: GridSize? = null
    private var owning = false
    @Volatile private var closed = false

    init {
        scope.launch(Dispatchers.IO) { run() }
    }

    private class Stream(val term: NativeTerminal, val pump: Thread)

    private suspend fun run() {
        var failures = 0
        while (!closed) {
            var stream: Stream? = null
            try {
                hub.online.first { it }
                hub.ensureAttached(sessionId)
                val route = hub.route()
                val ticket = hub.ticket(sessionId, blockId, "terminal", TERMINAL_PROTOCOL)
                val (channel, welcome) = DataChannel.open(route.url, route.http, TERMINAL_PROTOCOL, Handshake.hello(ticket))
                stream = begin(welcome.nonce)
                if (owning) claim()
                if (!follow(stream.term, channel, welcome)) return
                failures = 0
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            } catch (e: Throwable) {
                failures++
                if (e is RexException && (e.code == "not_found" || e.code == "session_not_found")) {
                    streamState.value = StreamState.Ended
                    return
                }
                if (failures >= 4) {
                    error.value = e.message
                    streamState.value = StreamState.Failed
                }
            } finally {
                stream?.term?.closeInput()
            }
            if (streamState.value == StreamState.Live) streamState.value = StreamState.Reconnecting
            delay(minOf(300L shl minOf(failures, 5), 8_000L))
        }
    }

    /** Starts a fresh terminal. The old one stays on screen until the new one can draw. */
    private fun begin(nonce: ULong): Stream {
        val t = NativeTerminal()
        t.setNonce(nonce)
        t.setTheme(theme())
        configure(t)
        val pump = thread(name = "term-pump", isDaemon = true) {
            while (true) {
                val ev = t.pump()
                if (ev < 0) break
                if (ev and NativeTerminal.EV_READY != 0) {
                    val old = terminal.value
                    terminal.value = t
                    streamState.value = StreamState.Live
                    error.value = null
                    old?.free()
                }
                if (ev and NativeTerminal.EV_BELL != 0) bell.tryEmit(Unit)
                listener.get()?.invoke()
            }
            if (terminal.value !== t || closed) t.free()
        }
        return Stream(t, pump)
    }

    /** Reads until the stream ends. Returns false when there's nothing more to show. */
    private suspend fun follow(term: NativeTerminal, first: DataChannel, welcome: Handshake.DataWelcome): Boolean {
        var channel = first
        var token = welcome.token
        var received = 0L
        var retain = welcome.retainMs
        while (true) {
            try {
                for (chunk in channel.incoming) {
                    term.feed(chunk)
                    received += chunk.size
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { channel.finish() }
                throw e
            }
            val code = channel.closed.await()
            Log.i(TAG, "Stream dropped with $code after $received bytes")
            when (code) {
                4000 -> {
                    streamState.value = StreamState.Ended
                    return false
                }
                // The server stopped it, so a new ticket is the only way on.
                1000, 1008, 1011, 1013 -> return true
            }
            streamState.value = StreamState.Reconnecting
            channel = resume(token, received, retain)?.also { (_, w) ->
                token = w.token
                retain = w.retainMs
            }?.first ?: return true
            streamState.value = StreamState.Live
        }
    }

    private suspend fun resume(token: ByteArray, received: Long, retainMs: Long): Pair<DataChannel, Handshake.DataWelcome>? {
        val deadline = System.currentTimeMillis() + retainMs
        var wait = 150L
        while (System.currentTimeMillis() < deadline) {
            try {
                val route = hub.route()
                return DataChannel.open(route.url, route.http, TERMINAL_PROTOCOL, Handshake.resume(token, received))
            } catch (e: Handshake.Rejected) {
                Log.i(TAG, "Resume at $received bytes refused, reason ${e.reason}")
                return null
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            } catch (e: Throwable) {
                Log.i(TAG, "Resume attempt failed: ${e.message}")
            }
            delay(wait)
            wait = minOf(wait * 2, 3_000)
        }
        return null
    }

    fun retry() {
        if (streamState.value != StreamState.Failed) return
        streamState.value = StreamState.Loading
        error.value = null
    }

    // ---- Size and ownership ----

    /** Tells the server what fits on this screen. It applies while this app owns the block. */
    fun setGrid(g: GridSize) {
        if (g == grid) return
        grid = g
        if (owning) sendGrid(g)
    }

    private fun sendGrid(g: GridSize) {
        hub.post("$TERMINAL.resize") {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("args") {
                put("columns", g.cols)
                put("rows", g.rows)
                put("cell_width_px", g.cellW)
                put("cell_height_px", g.cellH)
            }
        }
    }

    private suspend fun claim() {
        val g = grid
        if (g != null) sendGrid(g)
        sendTheme()
        hub.call("session.own_block") {
            put("session_id", sessionId)
            putJsonArray("block_ids") { add(blockId) }
            put("mode", "take")
        }
    }

    fun sendTheme() {
        val t = theme()
        hub.post("$TERMINAL.set_theme") {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("args") {
                put("foreground", "%06x".format(t.foreground and 0xFFFFFF))
                put("background", "%06x".format(t.background and 0xFFFFFF))
                put("cursor", "%06x".format(t.cursor and 0xFFFFFF))
                putJsonArray("palette") { t.ansi.forEachIndexed { i, c -> add("$i=%06x".format(c and 0xFFFFFF)) } }
                put("scheme", if (t.isDark) "dark" else "light")
            }
        }
    }

    /** Takes the terminal's size for this screen, or gives it back to the desktop. */
    fun setOwning(on: Boolean) {
        if (owning == on) return
        owning = on
        scope.launch {
            runCatching {
                hub.ensureAttached(sessionId)
                if (on) claim() else hub.call("session.disown_block") {
                    put("session_id", sessionId)
                    putJsonArray("block_ids") { add(blockId) }
                }
            }
        }
    }

    // ---- Input ----

    fun key(e: KeyInput) {
        hub.post("client.key") {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("key", e.toJson())
        }
    }

    /** Text from an input method, sent as typing, so the order with other keys holds. */
    fun type(text: String) {
        for (part in text.split('\n').let { parts -> parts.flatMapIndexed { i, s -> if (i == 0) listOf(s) else listOf("\n", s) } }) {
            when {
                part == "\n" -> key(KeyInput("enter"))
                part.isNotEmpty() -> key(KeyInput.text(part))
            }
        }
    }

    fun paste(text: String) {
        hub.post("block.event") {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("event") {
                put("type", "paste")
                putJsonObject("payload") { put("text", text) }
            }
        }
    }

    fun write(data: ByteArray) {
        hub.post("$TERMINAL.write") {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("args") { put("data", data.toString(Charsets.ISO_8859_1)) }
        }
    }

    suspend fun call(method: String, args: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonObject =
        hub.terminal(sessionId, blockId, method, args = args)

    fun close() {
        if (closed) return
        val wasOwning = owning
        closed = true
        onChange(null)
        if (wasOwning) hub.post("session.disown_block") {
            put("session_id", sessionId)
            putJsonArray("block_ids") { add(blockId) }
        }
        scope.coroutineContext[Job]?.cancel()
        val t = terminal.value
        terminal.value = null
        if (t != null) thread(name = "term-free") { t.free() }
    }
}
