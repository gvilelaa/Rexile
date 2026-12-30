package dev.rexile.core

import android.util.Log
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TermTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

private const val TAG = "RexileStream"
private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))

/** [Live] means that a stream is connected and that the screen is its own, not one from an earlier stream. */
enum class StreamState { Loading, Live, Reconnecting, Ended, Failed }

data class GridSize(val cols: Int, val rows: Int, val cellW: Int, val cellH: Int)

/** Watch the time of the latest write. During a flood nobody needs to resume the main thread
 * and restart a timeout on every chunk. A change during the RPC is still seen on the next pass. */
internal class OutputActivity(private val now: () -> Long = System::nanoTime) {
    private val last = MutableStateFlow(0L)

    fun changed() { last.value = now() }

    suspend fun next() {
        val seen = last.value
        last.first { it != seen }
    }

    suspend fun whenQuiet(quietMs: Long, maxMs: Long, initially: Boolean = false, read: suspend () -> Unit) {
        var seen = last.value
        var immediate = initially
        while (true) {
            if (!immediate) last.first { it != seen }
            immediate = false
            val start = now()
            do {
                val at = now()
                seen = last.value
                val left = minOf(maxMs - (at - start) / 1_000_000, quietMs - (at - maxOf(start, seen)) / 1_000_000)
                if (left <= 0) break
                delay(left)
            } while (true)
            read()
        }
    }
}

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

    internal val output = OutputActivity()

    /** How many views show this. While there are any, it stays connected. */
    @Volatile var holders = 0

    /** A view of this terminal. There can be two for a moment, while the screen changes from one layout to another. */
    interface Watcher {
        /** Output changed the screen. Called on a background thread. */
        fun onOutput()

        /** Another view left. It may have set the size, and it took the changes that it drew. Called on the main thread. */
        fun onTakeOver()

        /** The last live screen, never scrollback or a password prompt. Called on the main thread. */
        fun currentScreen(): String? = null

        /** What someone sees who types right now, or null when that isn't the end of the output. Called on the main thread. */
        fun shown(): Shown? = null
    }

    private val watchers = CopyOnWriteArraySet<Watcher>()
    internal val sharedView get() = watchers.size > 1
    fun watch(w: Watcher) { watchers += w }

    /** Only a single visible view can confirm what the user sees when tapping an answer. */
    internal suspend fun currentScreen(): String? = withContext(Dispatchers.Main.immediate) {
        if (state.value != StreamState.Live || blockId !in hub.visibleBlocks.value) null
        else watchers.singleOrNull()?.currentScreen()
    }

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
        // A parent cancellation can also stop the collector while a resumable stream is parked.
        // The decoder waits on a native condition variable and can't observe coroutine cancellation.
        scope.coroutineContext.job.invokeOnCompletion { close() }
        // A parked terminal has no size to defend and needn't follow every change on the host.
        scope.launch { owning.collectLatest { if (it) watchOwnership() } }
        // The screen can change its size while the connection is away or dying, and nobody hears of that. Say it again.
        scope.launch {
            hub.online.distinctUntilChanged().dropWhile { it }.collect { on -> if (on && owning.value && claimed) grid.value?.let(::sendGrid) }
        }
        scope.launch(Dispatchers.Default) {
            combine(hub.state, hub.visibleBlocks, state) { host, visible, stream ->
                if (stream == StreamState.Live && blockId in visible && host.link == LinkState.Online)
                    host.blocks[blockId]?.takeIf { it.canObserveAgent }?.process
                else null
            }.distinctUntilChanged().collectLatest { process ->
                if (process == null) return@collectLatest
                output.whenQuiet(quietMs = 250, maxMs = 2_000, initially = true) {
                    // Reuse a displayed frame. Never ask Ghostty to consume dirty rows behind the
                    // painter's back, or ask the host for another copy of the terminal on each draw.
                    val screen = withContext(Dispatchers.Main.immediate) { watchers.firstNotNullOfOrNull { it.currentScreen() } }
                    if (screen != null) hub.observeScreen(blockId, process, screen)
                    delay(650)
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            streaming.collectLatest { active ->
                val on = active && state.value != StreamState.Ended
                synchronized(this@TerminalSession) {
                    if (closed) return@collectLatest
                    hub.want(sessionId, blockId, on)
                }
                if (on) {
                    hub.history.wanted(blockId)
                    streamState.value = if (terminal.value == null) StreamState.Loading else StreamState.Reconnecting
                    run()
                } else {
                    // Whoever looks at it next sees a screen from before, until the stream goes on.
                    if (streamState.compareAndSet(StreamState.Live, StreamState.Reconnecting)) hub.history.parked(blockId)
                    // After the server's retention window a new snapshot is inevitable. Keep the
                    // last screen for instant display, but stop the decoder waiting for more input.
                    val s = parked ?: return@collectLatest
                    delay((s.until - System.nanoTime()).coerceAtLeast(0) / 1_000_000 + 1)
                    parked = null
                    s.stop()
                }
            }
        }
    }

    /** The desktop can take the block without interrupting this data stream. */
    private suspend fun watchOwnership() {
        val layout = hub.state.map { if (it.link == LinkState.Online) it.views[sessionId] else null }.distinctUntilChanged()
        combine(layout, hub.visibleBlocks) { view, visible ->
            if (blockId in visible) view?.tabs?.firstNotNullOfOrNull { tab ->
                tab.panes.firstOrNull { it.blockId == blockId }?.owner
            }?.takeUnless { it == hub.clientId } else null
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
                Log.w(TAG, "Could not restore the phone’s terminal size", e)
            }
        }
    }

    /** A stream of output, and how far it has been read. The server lets it go on over another connection for a while. */
    private class Stream(val term: NativeTerminal, val pump: Thread, val failed: CompletableDeferred<Unit>, var token: ByteArray, var retainMs: Long) {
        var received = 0L

        /** Until when the server keeps it after a drop, by [System.nanoTime]. */
        var until = 0L
        fun dropped() { until = System.nanoTime() + retainMs * 1_000_000 }

        fun stop() {
            term.closeInput()
            // Never let a previous snapshot publish over the next one.
            pump.join()
        }
    }

    /** The stream of a terminal that went out of sight a moment ago. */
    private var parked: Stream? = null

    private suspend fun run() {
        var failures = 0
        while (!closed) {
            var stream: Stream? = null
            var early: DataChannel? = null
            var openedAt = 0L
            var reason: String? = null
            var cause: Throwable? = null
            try {
                val kept = parked
                parked = null
                if (kept != null) {
                    stream = kept
                    val channel = resume(kept)
                    // It's been too long, or more has happened than the server could keep.
                    if (channel == null) continue
                    openedAt = System.nanoTime()
                    connected(kept.term)
                    if (!follow(kept, channel)) return
                } else {
                    // Opening a socket takes a few trips, so that begins while the control connection gets ready.
                    val way = hub.way()
                    early = DataChannel.dial(way, TERMINAL_PROTOCOL)
                    val given = hub.ready(blockId)
                    hub.awaitTheme()
                    hub.ensureAttached(sessionId)
                    // Take the size first, so that the snapshot arrives laid out for this screen. A view that's
                    // about to show sets both within a frame or two.
                    withTimeoutOrNull(250) { owning.first { it }; grid.first { it != null } }
                    claimed = false
                    val ticket = coroutineScope {
                        val ask = given ?: async { hub.ticket(sessionId, blockId, "terminal", TERMINAL_PROTOCOL) }
                        claimOnce()
                        if (ask is Deferred<*>) ask.await() as String else ask as String
                    }
                    // One that's still trying an address from before the server was reached another way won't get there.
                    val route = hub.route()
                    val channel = early.takeUnless { it.gone || !it.isOpen && way !== route } ?: early.drop().let { DataChannel.dial(route, TERMINAL_PROTOCOL) }
                    early = channel
                    val welcome = channel.greet(Handshake.hello(ticket))
                    early = null
                    openedAt = System.nanoTime()
                    stream = begin(welcome)
                    if (!follow(stream, channel)) return
                }
                reason = "The terminal stream closed."
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) {
                    // Out of sight, but perhaps not for long. Everything is kept, ready to go on from here.
                    if (!closed && stream != null && !stream.failed.isCompleted && stream.term === terminal.value) parked = stream
                    throw e
                }
                cause = e
            } catch (e: Throwable) {
                reason = e.message
                cause = e
                if (e is RexException && (e.code == "not_found" || e.code == "session_not_found")) {
                    hub.history.ended(blockId)
                    streamState.value = StreamState.Ended
                    return
                }
                // The session may have closed and come back since this app attached to it, so the next try does that again.
                if (e is RexException && stream == null) hub.forgetAttachment(sessionId)
            } finally {
                early?.drop()
                stream?.takeIf { it !== parked }?.stop()
            }
            if (openedAt != 0L && System.nanoTime() - openedAt > 20_000_000_000L) failures = 0
            failures++
            if (cause == null) hub.history.dropped(blockId) else hub.history.missed(blockId)
            if (failures >= 3) {
                hub.history.stuck(blockId, cause)
                error.value = reason ?: "The terminal took too long to answer."
                streamState.value = StreamState.Failed
                // Until someone asks for another try, the host comes back, or some time has gone by.
                withTimeoutOrNull(30_000) { merge(streamState.filter { it != StreamState.Failed }, hub.hints).first() }
                streamState.value = if (terminal.value == null) StreamState.Loading else StreamState.Reconnecting
            } else {
                streamState.value = StreamState.Reconnecting
                withTimeoutOrNull(if (failures == 1) 800L else 4_000L) { hub.hints.first() }
            }
        }
    }

    /** Starts a fresh terminal. The old one stays on screen until the new one can draw. */
    private fun begin(welcome: Handshake.DataWelcome): Stream {
        val t = NativeTerminal()
        t.setNonce(welcome.nonce)
        t.setTheme(theme())
        configure(t)
        val failed = CompletableDeferred<Unit>()
        connected(t)
        val pump = thread(name = "term-pump", isDaemon = true) {
            while (true) {
                val ev = t.pump()
                if (ev < 0) {
                    // A failed snapshot can leave the producer waiting for buffer space.
                    if (ev == NativeTerminal.EV_FAILED) failed.complete(Unit)
                    t.closeInput()
                    break
                }
                if (ev and NativeTerminal.EV_READY != 0 && !publish(t)) break
                if (ev and NativeTerminal.EV_BELL != 0) bell.tryEmit(Unit)
                output.changed()
                watchers.forEach { it.onOutput() }
            }
            if (terminal.value !== t || closed) t.free()
        }
        return Stream(t, pump, failed, welcome.token, welcome.retainMs)
    }

    /** The terminal that was live last. The same one again means that its stream went on. */
    private var lived: NativeTerminal? = null

    /** Call it with the lock on this. */
    private fun live(t: NativeTerminal) {
        hub.history.returned(blockId, resumed = t === lived)
        lived = t
        streamState.value = StreamState.Live
    }

    /** Whether the current stream has a connection. Guarded by this, because the decoder's thread reads it. */
    private var connected = false

    /**
     * A resume can come before the snapshot has got as far as the screen. [publish] makes it live then. A screen that's
     * there already is live at once: nothing tells whether the server has more to send, and an idle program won't.
     */
    @Synchronized
    private fun connected(t: NativeTerminal) {
        connected = true
        if (!closed && terminal.value === t) live(t)
    }

    @Synchronized
    private fun dropped(s: Stream) {
        connected = false
        s.dropped()
    }

    // A snapshot can become ready as its last view closes. Never put a freed terminal
    // back into the StateFlow. Free the previous screen outside the lifecycle lock.
    private fun publish(t: NativeTerminal): Boolean {
        val old = synchronized(this) {
            if (closed) return false
            val previous = terminal.value
            terminal.value = t
            // The decoder can get here after the connection has dropped, or even after the program has ended.
            if (connected) live(t)
            error.value = null
            previous
        }
        old?.free()
        return true
    }

    /** Reads until the stream ends. Returns false when there's nothing more to show. */
    private suspend fun follow(s: Stream, first: DataChannel): Boolean {
        var channel = first
        while (true) {
            try {
                coroutineScope {
                    val guard = launch {
                        // An active data stream can outlive several control connections. Keep
                        // watching until a loss coincides with a silent data socket.
                        hub.online.dropWhile { !it }.first { !it && System.nanoTime() - channel.heardAt > 2_000_000_000L }
                        channel.abort()
                    }
                    // A failed decoder cannot consume another byte. Don't advance its resume offset
                    // forever on a healthy socket. Reopen with a fresh ticket instead.
                    val decoder = launch {
                        s.failed.await()
                        throw RexException("snapshot", "Couldn’t restore the terminal.")
                    }
                    for (chunk in channel.incoming) {
                        currentCoroutineContext().ensureActive()
                        chunk.write(s.term.input)
                        s.received += chunk.size
                    }
                    decoder.cancel()
                    guard.cancel()
                }
            } catch (e: Throwable) {
                dropped(s)
                // A broken snapshot can't be resumed. Release the old stream before a new HELLO.
                if (closed || s.failed.isCompleted) channel.finish() else channel.drop()
                throw e
            }
            if (s.failed.isCompleted) return true
            dropped(s)
            val code = channel.closed.await()
            Log.i(TAG, "Stream dropped with $code after ${s.received} bytes")
            if (code != 4000) hub.history.dropped(blockId, code)
            when (code) {
                4000 -> {
                    streamState.value = StreamState.Ended
                    return false
                }
                // The server stopped it, so a new ticket is the only way on.
                1000, 1008, 1011, 1013 -> return true
            }
            streamState.value = StreamState.Reconnecting
            channel = resume(s) ?: return true
            connected(s.term)
        }
    }

    /** Goes on where a stream stopped. It needs no ticket and doesn't wait for the control connection. */
    private suspend fun resume(s: Stream): DataChannel? {
        var wait = 300L
        while (true) {
            val left = (s.until - System.nanoTime()) / 1_000_000
            val route = (if (left <= 0) null else withTimeoutOrNull(left) { hub.way() }) ?: run {
                hub.history.unresumed(blockId)
                return null
            }
            val channel = DataChannel.dial(route, TERMINAL_PROTOCOL)
            try {
                val w = coroutineScope {
                    val moved = launch {
                        hub.awaitOtherWay(route)
                        // Past this point the server may have taken the resume, which works only once.
                        if (!channel.isOpen) channel.abort()
                    }
                    channel.greet(Handshake.resume(s.token, s.received)).also { moved.cancel() }
                }
                s.token = w.token
                s.retainMs = w.retainMs
                return channel
            } catch (e: Handshake.Rejected) {
                Log.i(TAG, "Resume at ${s.received} bytes refused, reason ${e.reason}")
                hub.history.unresumed(blockId, e.reason)
                return null
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            } catch (e: Throwable) {
                Log.i(TAG, "Resume attempt failed: ${e.message}")
            }
            hub.history.missed(blockId)
            withTimeoutOrNull(wait) { hub.hints.first() }
            wait = (wait * 2).coerceAtMost(5_000)
        }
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
        hub.post("${hub.renderer(blockId)}.resize") {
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
        hub.post("${hub.renderer(blockId)}.set_theme") {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("args") {
                put("foreground", "%06x".format(t.foreground and 0xFFFFFF))
                put("background", "%06x".format(t.background and 0xFFFFFF))
                put("cursor", "%06x".format(t.cursor and 0xFFFFFF))
                putJsonArray("palette") { t.palette().forEachIndexed { i, c -> if (c != 0) add("$i=%06x".format(c and 0xFFFFFF)) } }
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

    /** When someone last typed here, by [android.os.SystemClock.uptimeMillis]. A floating keyboard shows in no other way. */
    @Volatile var typedAt = 0L
        private set

    /**
     * [prefix] holds the keys before this one, when it ends a sequence that a Lua function is bound to. False if the key
     * waits for the connection or isn't sent at all.
     */
    fun key(e: KeyInput, prefix: List<String> = emptyList()): Boolean {
        typedAt = android.os.SystemClock.uptimeMillis()
        return hub.type(Typed.key(sessionId, blockId, e, prefix), ::shown)
    }

    /** The same for a key that never waits. False if it wasn't sent. */
    internal fun keyNow(e: KeyInput): Boolean {
        typedAt = android.os.SystemClock.uptimeMillis()
        return hub.typeNow(Typed.key(sessionId, blockId, e, emptyList()))
    }

    private fun shown(): Shown? {
        for (w in watchers) w.shown()?.let { return it }
        if (watchers.isNotEmpty()) return null
        return screen()
    }

    /** Reads the screen when no view has a frame to go by. The next one has to draw all of it again. */
    internal fun screen(): Shown? {
        val term = terminal.value ?: return null
        val frame = NativeTerminal.Frame()
        term.invalidate()
        val read = term.update(frame)
        term.invalidate()
        return if (read) Shown.of(frame, term) else null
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

    suspend fun submit(text: String, enter: Boolean) {
        hub.terminal(sessionId, blockId, "input") {
            putJsonArray("parts") {
                add(buildJsonObject { put("paste", text) })
                if (enter) add(buildJsonObject { put("key", "enter") })
            }
        }
    }

    fun paste(text: String) {
        typedAt = android.os.SystemClock.uptimeMillis()
        hub.type(Typed.paste(sessionId, blockId, text), ::shown)
    }

    /** Clicks and scrolling, which belong to a place on the screen as it is. Without a connection they're gone. */
    fun write(data: ByteArray) {
        hub.post("${hub.renderer(blockId)}.write") {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("args") { put("data", data.toString(Charsets.ISO_8859_1)) }
        }
    }

    suspend fun call(method: String, args: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonObject =
        hub.terminal(sessionId, blockId, method, args = args)

    @Synchronized
    fun close() {
        if (closed) return
        val wasOwning = owning.value
        closed = true
        hub.want(sessionId, blockId, false)
        hub.history.forget(blockId)
        lived = null
        watchers.clear()
        if (wasOwning) hub.post("session.disown_block") {
            put("session_id", sessionId)
            putJsonArray("block_ids") { add(blockId) }
        }
        scope.coroutineContext[Job]?.cancel()
        val t = terminal.value
        terminal.value = null
        if (t != null) cleanup.launch { t.free() }
    }
}
