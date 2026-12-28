package dev.rexile.core

import android.util.Log
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TermTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.CopyOnWriteArraySet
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
    initiallyActive: Boolean = true,
) {
    private val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]))
    val terminal = MutableStateFlow<NativeTerminal?>(null)
    private val streamState = MutableStateFlow(StreamState.Loading)
    val state: StateFlow<StreamState> = streamState
    val error = MutableStateFlow<String?>(null)
    val bell = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** How many views show this. While there are any, it stays connected. */
    @Volatile var holders = 0

    /** A view of this terminal. There can be two for a moment, while the screen changes from one layout to another. */
    interface Watcher {
        /** Output changed the screen. Called on a background thread. */
        fun onOutput()

        /** Another view left. It may have set the size, and it took the changes that it drew. Called on the main thread. */
        fun onTakeOver()
    }

    private val watchers = CopyOnWriteArraySet<Watcher>()
    fun watch(w: Watcher) { watchers += w }

    fun unwatch(w: Watcher) {
        if (!watchers.remove(w) || watchers.isEmpty()) return
        terminal.value?.invalidate()
        watchers.forEach { it.onTakeOver() }
    }

    private val grid = MutableStateFlow<GridSize?>(null)
    private val claiming = Mutex()
    @Volatile private var claimed = false
    private val owning = MutableStateFlow(false)
    private var release: Job? = null
    @Volatile private var closed = false

    private val streaming = MutableStateFlow(initiallyActive)
    private var idle: Job? = null

    // Main thread. Keep the last frame while idle. A new ticket restores history on return.
    fun stream(active: Boolean, graceMs: Long = 0) {
        idle?.cancel()
        idle = null
        if (!active && graceMs > 0 && streaming.value) {
            idle = scope.launch(Dispatchers.Main.immediate) {
                delay(graceMs)
                streaming.value = false
            }
        } else streaming.value = active
    }

    init {
        // The desktop can take the block without interrupting this data stream.
        scope.launch {
            combine(hub.state, hub.visibleBlocks, owning) { state, visible, wanted ->
                if (wanted && blockId in visible && state.link == LinkState.Online)
                    state.findBlock(blockId)?.third?.owner?.takeUnless { it == hub.clientId }
                else null
            }.distinctUntilChanged().collectLatest { other ->
                if (other == null) return@collectLatest
                delay(250)
                try {
                    hub.ensureAttached(sessionId)
                    claiming.withLock {
                        if (owning.value && blockId in hub.visibleBlocks.value &&
                            hub.state.value.findBlock(blockId)?.third?.owner == other) {
                            claim()
                            claimed = true
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not restore the phone's terminal size", e)
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            streaming.collectLatest { active ->
                if (active && state.value != StreamState.Ended) {
                    streamState.value = if (terminal.value == null) StreamState.Loading else StreamState.Reconnecting
                    run()
                }
            }
        }
    }

    private class Stream(val term: NativeTerminal, val pump: Thread)

    private suspend fun run() {
        var failures = 0
        while (!closed) {
            var stream: Stream? = null
            var openedAt = 0L
            var reason: String? = null
            try {
                hub.online.first { it }
                hub.awaitTheme()
                hub.ensureAttached(sessionId)
                val route = hub.route()
                // Take the size first, so that the snapshot arrives laid out for this screen. A view that's
                // about to show sets both within a frame or two.
                withTimeoutOrNull(250) { owning.first { it }; grid.first { it != null } }
                claimed = false
                claimOnce()
                val ticket = hub.ticket(sessionId, blockId, "terminal", TERMINAL_PROTOCOL)
                val (channel, welcome) = DataChannel.open(route.url, route.http, TERMINAL_PROTOCOL, Handshake.hello(ticket))
                openedAt = System.nanoTime()
                stream = begin(welcome.nonce)
                if (!follow(stream.term, channel, welcome)) return
                reason = "The terminal stream closed."
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            } catch (e: Throwable) {
                reason = e.message
                if (e is RexException && (e.code == "not_found" || e.code == "session_not_found")) {
                    streamState.value = StreamState.Ended
                    return
                }
            } finally {
                stream?.let {
                    it.term.closeInput()
                    // Never let a previous snapshot publish over the next one.
                    it.pump.join()
                }
            }
            if (openedAt != 0L && System.nanoTime() - openedAt > 20_000_000_000L) failures = 0
            failures++
            if (failures >= 3) {
                error.value = reason ?: "The terminal took too long to answer."
                streamState.value = StreamState.Failed
                streamState.first { it != StreamState.Failed }
                failures = 0
            } else {
                streamState.value = StreamState.Reconnecting
                delay(if (failures == 1) 800L else 4_000L)
            }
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
                if (ev < 0) {
                    // A failed snapshot can leave the producer waiting for buffer space.
                    t.closeInput()
                    break
                }
                if (ev and NativeTerminal.EV_READY != 0) {
                    val old = terminal.value
                    terminal.value = t
                    streamState.value = StreamState.Live
                    error.value = null
                    old?.free()
                }
                if (ev and NativeTerminal.EV_BELL != 0) bell.tryEmit(Unit)
                watchers.forEach { it.onOutput() }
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
                    currentCoroutineContext().ensureActive()
                    term.feed(chunk)
                    received += chunk.size
                }
            } catch (e: Throwable) {
                channel.finish()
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
        repeat(2) { attempt ->
            if (System.currentTimeMillis() >= deadline || hub.state.value.link != LinkState.Online) return null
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
            if (attempt == 0) delay(500)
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
        if (g == grid.value) return
        grid.value = g
        if (owning.value) sendGrid(g)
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

    /** Both the stream and the screen ask for ownership, in either order. Only the first one needs to call. */
    private suspend fun claimOnce() = claiming.withLock {
        if (owning.value && !claimed) {
            claim()
            claimed = true
        }
    }

    private suspend fun claim() {
        hub.awaitTheme()
        if (!owning.value || closed) return
        val g = grid.value
        if (g != null) sendGrid(g)
        sendTheme()
        hub.call("session.own_block") {
            put("session_id", sessionId)
            putJsonArray("block_ids") { add(blockId) }
            put("mode", "take")
        }
    }

    fun sendTheme() {
        if (!owning.value) return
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

    private val sizers = HashSet<Any>()

    /**
     * Lets one view on this phone decide the size, or stop doing so. When the screen's layout changes, a new view of
     * a terminal arrives before the old one leaves, so the size goes back only once none of them wants it.
     */
    @Synchronized
    fun hold(who: Any, on: Boolean, graceMs: Long = 0) {
        if (on) sizers += who else sizers -= who
        if (on || sizers.isEmpty()) setOwning(on, graceMs)
    }

    /**
     * Takes the terminal's size for this screen, or gives it back to the desktop after [graceMs]. The wait
     * keeps a terminal from reflowing twice when someone looks at another one and returns.
     */
    @Synchronized
    fun setOwning(on: Boolean, graceMs: Long = 0) {
        release?.cancel()
        release = null
        if (owning.value == on) return
        if (!on && graceMs > 0) {
            release = scope.launch {
                delay(graceMs)
                setOwning(false)
            }
            return
        }
        owning.value = on
        scope.launch {
            runCatching {
                hub.ensureAttached(sessionId)
                if (on) claimOnce() else claiming.withLock {
                    if (owning.value || !claimed) return@withLock
                    claimed = false
                    hub.call("session.disown_block") {
                        put("session_id", sessionId)
                        putJsonArray("block_ids") { add(blockId) }
                    }
                }
            }
        }
    }

    // ---- Input ----

    /** [prefix] holds the keys before this one, when it ends a sequence that a Lua function is bound to. */
    fun key(e: KeyInput, prefix: List<String> = emptyList()) {
        hub.post("client.key") {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("key", e.toJson())
            if (prefix.isNotEmpty()) putJsonArray("prefix") { prefix.forEach { add(it) } }
        }
    }

    /** Text from an input method, sent as typing, so the order with other keys holds. */
    fun type(text: String) {
        var start = 0
        while (start < text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            if (end > start) key(KeyInput.text(text.substring(start, end)))
            if (end < text.length) key(KeyInput("enter"))
            start = end + 1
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
        val wasOwning = owning.value
        closed = true
        watchers.clear()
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
