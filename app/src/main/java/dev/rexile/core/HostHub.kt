package dev.rexile.core

import dev.rexile.data.Host
import dev.rexile.net.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** A permit around the RPC alone still leaves thousands of waiting jobs on large hosts. */
private suspend fun forEachIndex(size: Int, limit: Int, work: suspend (Int) -> Unit) = coroutineScope {
    val next = AtomicInteger()
    repeat(minOf(limit, size)) {
        launch {
            while (isActive) {
                val i = next.getAndIncrement()
                if (i >= size) break
                work(i)
            }
        }
    }
}

// The first list should fit in one round trip on a busy host. Later changes can share reads.
private const val INITIAL_LAYOUTS = 64
private const val REFRESH_LAYOUTS = 16

internal suspend fun <T> List<T>.forEachBounded(limit: Int, work: suspend (T) -> Unit) =
    forEachIndex(size, limit) { work(get(it)) }

/** How many failures in a row it takes to call a server unreachable. Attempts go on after that, further and further apart. */
internal const val GIVE_UP = 3

/**
 * How long to wait before the next attempt, or null when another can't help. Most drops last a moment, so the first
 * attempts come quickly. A server that's off costs less and less. A change of network ends any wait at once.
 */
internal fun reconnectDelay(attempt: Int, fatal: Boolean, background: Boolean): Long? = when {
    fatal -> null
    background -> longArrayOf(1_000, 5_000, 15_000, 60_000, 180_000, 600_000, 900_000)[(attempt - 1).coerceIn(0, 6)]
    else -> longArrayOf(300, 1_500, 4_000, 8_000, 15_000, 30_000, 60_000)[(attempt - 1).coerceIn(0, 6)]
}

/** What went wrong with a connection to the host called [name], in words. */
internal fun readable(e: Throwable, name: String): String = when (e) {
    is java.net.UnknownHostException -> "Can’t find $name. If it’s on a tailnet, turn on Tailscale."
    is java.net.ConnectException, is java.net.NoRouteToHostException -> "Nothing answered at that address."
    is java.net.SocketTimeoutException, is kotlinx.coroutines.TimeoutCancellationException -> "The server took too long to answer."
    is javax.net.ssl.SSLException -> "The server’s certificate isn’t valid for that address."
    else -> e.message ?: e.javaClass.simpleName
}

/** How long an answer may take. A network that has shown itself to be slow gets longer. */
internal fun patience(rttMs: Long, unansweredBytes: Long, hurry: Boolean): Long =
    (if (hurry) (rttMs * 5).coerceIn(4_000, 12_000) else (rttMs * 10).coerceIn(10_000, 25_000)) + unansweredBytes / 10

enum class LinkState { Off, Connecting, Online, Reconnecting, Failed }

internal typealias BlockEdit = (BlockInfo) -> BlockInfo

data class HostState(
    val link: LinkState = LinkState.Off,
    val error: String? = null,
    /** Whether [error] is the tailnet's access rules keeping this phone out. */
    val blockedByRules: Boolean = false,
    val route: String? = null,
    val serverVersion: String? = null,
    /** Null until the server says. */
    val os: ServerOs? = null,
    val serverHostId: String? = null,
    val apiRevision: Int? = null,
    val hostsRevision: Long = 0,
    val order: List<String> = emptyList(),
    val views: Map<String, SessionView> = emptyMap(),
    val blocks: Map<String, BlockInfo> = emptyMap(),
    val connectedAt: Long = 0,
    val drops: Int = 0,
) {
    fun canOpenItems(pane: Pane) = (apiRevision ?: 0) >= 69 && (pane.hostId == null || pane.hostId == serverHostId)
    val sessions: List<SessionView> by lazy { order.mapNotNull(views::get) }

    /** Apply the whole burst to one private copy. Unchanged titles reuse the old map. */
    internal fun edited(changes: Map<String, Collection<BlockEdit>>, existingOnly: Boolean = false): HostState {
        var updated: MutableMap<String, BlockInfo>? = null
        for ((id, edits) in changes) {
            val old = blocks[id]
            if (existingOnly && old == null) continue
            val next = edits.fold(old ?: BlockInfo()) { b, edit -> edit(b) }
            if (next == old) continue
            if (updated == null) updated = blocks.toMutableMap()
            updated[id] = next
        }
        return if (updated == null) this else copy(blocks = updated)
    }

    fun findBlock(blockId: String): Triple<SessionView, Tab, Pane>? {
        for (s in views.values) for (t in s.tabs) for (p in t.panes) if (p.blockId == blockId) return Triple(s, t, p)
        return null
    }
}

/** Something the server asked this app to do or show. */
sealed interface HubSignal {
    data class Perform(val callId: String, val action: String, val args: JsonObject?, val sessionId: String?, val blockId: String?, val requester: String) : HubSignal
    data class Prompt(val callId: String, val prompt: JsonObject, val timeoutMs: Long, val action: String? = null) : HubSignal
    data class PromptEnded(val callId: String) : HubSignal
    data class Status(val sessionId: String, val blockId: String, val status: ProgramStatus) : HubSignal
    data class Clipboard(val blockId: String, val sessionId: String, val text: String?, val id: Long?) : HubSignal
    data class Notification(val sessionId: String, val blockId: String, val title: String, val body: String) : HubSignal

    /** What someone typed during an outage stayed here. [text] is what can be kept of it, and never a password. */
    data class Unsent(val sessionId: String, val blockId: String, val text: String?, val why: dev.rexile.core.Unsent) : HubSignal
}

/**
 * Everything the app knows about one server, kept live over one control
 * connection. Reconnects on its own, and resumes its client when it can.
 */
class HostHub(
    host: Host,
    private val router: Router,
    private val clientInfo: () -> ClientInfo,
    private val scope: CoroutineScope,
    /** What this app offers to key bindings, as client.keymap takes it. */
    private val offer: () -> JsonObject? = { null },
    private val initialTheme: suspend (HostHub) -> Unit = {},
    /** Whether the phone has a network. Without one there's no use in trying. */
    private val networkUp: () -> Boolean = { true },
) {
    @Volatile var host: Host = host
        private set

    private val mutable = MutableStateFlow(HostState())
    val state: StateFlow<HostState> = mutable
    private val signalFlow = MutableSharedFlow<HubSignal>(extraBufferCapacity = 64)
    val signals: SharedFlow<HubSignal> = signalFlow

    /** What happened to the connections, for Diagnostics. */
    val history = History()

    /** What each key does here, once the server has worked it out from its config file. */
    private val keys = MutableStateFlow<Keymap?>(null)
    val keymap: StateFlow<Keymap?> = keys

    /** What the keymap was made from. The server gives the same answer until its config, or this app's part, changes. */
    private var keymapFrom: Any? = null

    private suspend fun loadKeymap(conn: ControlConnection, from: Any? = null) {
        val o = offer() ?: return
        if (from != null && keys.value != null && keymapFrom == from to o) return
        if (defer { keys = true }) return
        runCatching { Keymap.parse(conn.call("client.keymap") { o.forEach { (k, v) -> put(k, v) } }) }.onSuccess {
            keys.value = it
            keymapFrom = from?.let { f -> f to o }
        }
    }

    private class Observation(val sid: String, val settled: ProgramStatus?) {
        val readyAt = System.nanoTime() + 250_000_000L
    }

    /** A gesture can span several calls. An old gesture must never resume on a new connection. */
    internal class LinkToken
    internal fun currentLink(): LinkToken? = live.value?.token

    private class Live(val conn: ControlConnection, val route: Route) {
        val token = LinkToken()
        @Volatile var loading = true
        val reading = ConcurrentHashMap<String, BlockRead>()
        val observations = Channel<String>(64)
        val queued = ConcurrentHashMap<String, Observation>()

        /** Several hints can describe one redraw. Never let them delay the control event pump. */
        fun inspect(sid: String, id: String, settled: ProgramStatus? = null) {
            if (queued.put(id, Observation(sid, settled)) == null && !observations.trySend(id).isSuccess) queued.remove(id)
        }
    }

    // Only a pending snapshot can bring a removed agent back. Discard its IDs with that read.
    private class BlockRead {
        @Volatile var removed = emptySet<String>()
    }

    private val live = MutableStateFlow<Live?>(null)
    @Volatile private var themeRead: Job? = null
    suspend fun awaitTheme() { themeRead?.join() }

    /** Waits until the layout of every session is known. */
    @Volatile private var viewsRead: Job? = null
    suspend fun awaitViews() { viewsRead?.join() }

    private var runner: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var reconnectToken: String? = null
    private var lastGood: Address? = null
    private val attached = HashSet<String>()
    private val attachLock = Mutex()
    private val refreshing = HashMap<Pair<ControlConnection, String?>, Boolean>()
    private val viewReads = Semaphore(REFRESH_LAYOUTS)
    private val blockReads = Semaphore(24)

    /** The way to the server, from the moment it's open. Streams can start before the control connection is ready. */
    private val way = MutableStateFlow<Route?>(null)

    /** Whether something has answered at one of the addresses, which is before the server lets this phone in. */
    val reached: Flow<Boolean> get() = way.map { it != null }.distinctUntilChanged()

    /** Terminals that want their output, with their sessions, so that one request can bring what they need. */
    private val wanted = ConcurrentHashMap<String, String>()
    private val tickets = ConcurrentHashMap<String, Pair<String, Long>>()

    // Before the first layout there is no mounted TerminalView to register its interest. Include
    // the saved pane in this bootstrap only. A stale hint must never keep a stream alive.
    private val restoring = AtomicReference<Pair<String, String>?>(null)

    internal fun prepareRestore(sessionId: String, blockId: String) {
        if (runner == null) restoring.set(sessionId to blockId)
    }

    /** Fires when it's worth trying again at once: the network came back, or the server did. */
    private val hintFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val hints: SharedFlow<Unit> = hintFlow

    /** The last measured time for a message to get there and back. */
    @Volatile var rttMs = 0L
        private set
    @Volatile private var hurry = false

    /** Blocks on screen now, which never count as unread. */
    val visibleBlocks = MutableStateFlow<Set<String>>(emptySet())
    private val viewers = HashMap<String, Int>()

    /** Counts the views of a block, because a new one can arrive before the old one leaves. Call it on the main thread. */
    fun show(blockId: String, on: Boolean) {
        val n = (viewers[blockId] ?: 0) + if (on) 1 else -1
        if (n > 0) viewers[blockId] = n else viewers -= blockId
        visibleBlocks.value = viewers.keys.toSet()
    }

    fun hideAll() {
        viewers.clear()
        visibleBlocks.value = emptySet()
    }

    val clientId: String? get() = live.value?.conn?.info?.clientId
    val online: Flow<Boolean> = live.map { it != null }

    fun configure(h: Host) {
        val changed = h.addresses != host.addresses || h.ssh != host.ssh
        host = h
        if (changed) {
            lastGood = null
            way.value = null
            if (runner != null) restart()
        }
    }

    /** While the app is away, only what's worth a notification matters. The rest waits until someone looks. */
    @Volatile var background = false
        set(v) {
            if (host.enabled) { if (v) history.leave() else history.back() }
            val pending = synchronized(refreshing) {
                field = v
                if (v) return
                deferred.also { deferred = DeferredReads() }
            }
            if (unanswered) wake.trySend(Unit)
            flushSoon()
            val conn = live.value?.conn ?: return nudge()
            // A short app switch often already has fresh replies to the release of the terminal.
            if (!conn.recent()) checkUp() else conn.asked.trySend(Unit)
            for ((id, sid) in pending.droppedBlocks) scope.launch { recoverBlock(conn, sid, id, null) }
            if (pending.keys) scope.launch { loadKeymap(conn) }
            if (pending.list || pending.views.isNotEmpty() || pending.blocks) scope.launch { refreshSessions(conn, pending) }
        }

    /** Makes sure now that the connection still works, as after a change of network or a long sleep. */
    fun checkUp() {
        val conn = live.value?.conn ?: return nudge()
        hurry = true
        beat(conn)
    }

    private fun ControlConnection.recent() =
        askedAt == 0L && android.os.SystemClock.elapsedRealtime() - lastMessageMs < 20_000L

    /** [checkUp], for when Android wakes the app for only a few seconds. Returns once it's known how things are. */
    suspend fun checkUpAndWait() {
        if (!networkUp() || unanswered) return
        val l = live.value
        if (l != null && l.conn.recent()) return
        withTimeoutOrNull(9_000) {
            if (l == null) nudge() else {
                hurry = true
                val reply = beat(l.conn)
                reply.join()
                if (!reply.isCancelled && live.value === l) return@withTimeoutOrNull
            }
            state.first { it.link == LinkState.Off || it.link == LinkState.Online && live.value !== l }
        }
    }

    /** The smallest thing that the server answers. Naming this client what it's called already changes nothing. */
    private fun beat(conn: ControlConnection): Job {
        val at = System.nanoTime()
        val reply = conn.send("client.set_label", buildJsonObject { put("label", shortLabel(clientInfo().label)) })
        reply.invokeOnCompletion { e ->
            if (e == null) {
                val took = (System.nanoTime() - at) / 1_000_000
                rttMs = if (rttMs == 0L) took else (rttMs * 3 + took) / 4
            }
        }
        return reply
    }

    /**
     * The control and data sockets can fail independently. A busy stream earns the control socket
     * extra time, but can't keep a lost connection alive forever.
     */
    private suspend fun keepWatch(l: Live) {
        val conn = l.conn
        while (!conn.closed.isCompleted) {
            currentCoroutineContext().ensureActive()
            val now = System.nanoTime()
            val asked = conn.askedAt
            if (asked != 0L) {
                val allowance = patience(rttMs, 0, hurry)
                val extra = ((l.route.heardAt - asked) / 1_000_000).coerceIn(0, allowance)
                val left = patience(rttMs, conn.askedBytes, hurry) + extra - (now - asked) / 1_000_000
                if (left <= 0) {
                    if (conn.askedAt != asked) continue
                    // It may have been the network that's slower than it seemed, so allow the next one more.
                    rttMs = (rttMs * 2).coerceIn(1_000, 5_000)
                    return conn.giveUp()
                }
                delay(left.coerceIn(100, 2_000))
                continue
            }
            hurry = false
            if (background && !networkUp()) {
                // A network change or a return to the app will probe this socket and wake the watch.
                conn.asked.receive()
                continue
            }
            val quiet = (if (background) 240_000L else 20_000L) - (now - l.route.heardAt) / 1_000_000
            val control = (if (background) 240_000L else 60_000L) - (android.os.SystemClock.elapsedRealtime() - conn.lastMessageMs)
            val left = minOf(quiet, control)
            if (left <= 0) beat(conn) else withTimeoutOrNull(left) { conn.asked.receive() }
        }
    }

    fun start() {
        if (runner?.isActive == true) return
        history.start()
        runner = scope.launch { run() }
    }

    /** Leaves the server. A clean stop ends the client there; otherwise it's held for a minute. */
    fun stop(clean: Boolean) {
        val job = runner ?: return
        runner = null
        history.stop(away = !clean)
        val l = live.value
        live.value = null
        way.value = null
        val left = synchronized(outbox) { outbox.toMap().also { outbox.clear() } }
        left.forEach { (id, q) -> tell(id, q.hold(Unsent.Late)) }
        l?.conn?.close(clean)
        job.cancel()
        scope.launch(Dispatchers.IO) {
            job.join()
            l?.route?.close()
        }
        if (clean) reconnectToken = null
        mutable.update { it.copy(link = LinkState.Off) }
    }

    fun restart() {
        stop(clean = true)
        router.tryAgain(host)
        mutable.update { it.copy(error = null) }
        start()
    }

    /** Skips the current backoff, such as when the network came back. */
    fun nudge() {
        if (!unanswered && state.value.link != LinkState.Online) wake.trySend(Unit)
        hintFlow.tryEmit(Unit)
    }

    /** Whether a sign-in failed while the app was away. */
    @Volatile private var unanswered = false

    private suspend fun run() {
        var attempt = 0
        while (true) {
            wake.tryReceive()
            // Android reports when a network returns. Don't dial or run a retry timer during an outage.
            if (background && !networkUp()) {
                wake.receive()
                continue
            }
            // A server that's been out of reach for a while stays marked so, instead of flickering with every attempt.
            if (attempt < GIVE_UP) mutable.update { it.copy(link = if (it.views.isEmpty() && it.connectedAt == 0L) LinkState.Connecting else LinkState.Reconnecting) }
            val started = System.currentTimeMillis()
            history.attempt()
            val error = try {
                session()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e
            }
            // close() completes the deferred with a CancellationException as
            // its value. A deliberate restart must not count as a network drop.
            if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
            currentCoroutineContext().ensureActive()
            history.failed(error)
            val connectedAt = mutable.value.connectedAt
            if (connectedAt >= started && System.currentTimeMillis() - connectedAt > 20_000) attempt = 0
            attempt++
            val fatal = error is RexException && error.code == "forbidden" || error is SignInRefused
            val wait = reconnectDelay(attempt, fatal, background)
            mutable.update {
                it.copy(
                    link = if (wait == null || attempt >= GIVE_UP) LinkState.Failed else LinkState.Reconnecting,
                    error = readable(error), blockedByRules = error is TailnetBlocked && error.byRules, route = null, drops = it.drops + 1,
                )
            }
            if (wait == null) {
                if (!background) kotlinx.coroutines.awaitCancellation()
                // A sign-in may have asked for something with nobody there to answer. Ask again once there is.
                unanswered = true
                try {
                    if (background) wake.receive()
                } finally {
                    unanswered = false
                }
                attempt = 0
                continue
            }
            if (background && !networkUp()) continue
            val patient = if (networkUp()) wait + (wait * Math.random() / 5).toLong() else 300_000L
            // Something changed for the better, so start over with quick attempts, if someone is there to see it.
            if (withTimeoutOrNull(patient) { wake.receive() } != null && !background) attempt = 0
        }
    }

    private fun readable(e: Throwable) = readable(e, host.name)

    /** Connects, stays until the connection ends, and returns why it did. */
    private suspend fun session(): Throwable {
        var held: Pair<Route, ControlConnection>? = null
        val (route, conn) = try {
            reach { held = it }
        } catch (e: CancellationException) {
            // Stopped between getting through and getting here.
            held?.let { (route, conn) -> conn.close(clean = false); route.close() }
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            return e
        } catch (e: Throwable) {
            return e
        }
        val mine = Live(conn, route)
        try {
            way.value = route
            val at = System.nanoTime()
            conn.greet(clientInfo(), reconnectToken)
            rttMs = maxOf(rttMs / 2, (System.nanoTime() - at) / 1_000_000)
            lastGood = route.address
            return serve(mine)
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            return e
        } catch (e: Throwable) {
            return e
        } finally {
            // Only this connection's. A quick restart may already have set up the next one.
            synchronized(outbox) {
                if (live.compareAndSet(mine, null)) for (t in conn.unconfirmed()) outbox.getOrPut(t.blockId) { TypeAhead(mutable.value.blocks[t.blockId]) }.lost(t)
            }
            conn.close(clean = false)
            // A stream can resume by itself over the web, but not through an SSH login that's gone.
            if (route.address is Address.Ssh) way.compareAndSet(route, null)
            route.close()
        }
    }

    /**
     * Opens the way that answers first. Each address gets a head start on the next one, which begins at once when it
     * fails. One that needs a login never runs beside another, because it may have to ask the person something.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun reach(hold: (Pair<Route, ControlConnection>) -> Unit): Pair<Route, ControlConnection> = coroutineScope {
        val good = lastGood
        // The one that worked last goes first, still ahead of the other ways to that same address and never beside them.
        val choices = router.choices(host).map { ways -> if (good in ways) listOfNotNull(good) + (ways - good!!) else ways }.sortedByDescending { good in it }
        if (choices.isEmpty()) throw IllegalArgumentException("This host has no address. Edit the host to add one.")
        val won = CompletableDeferred<Pair<Route, ControlConnection>?>()
        val failures = arrayOfNulls<Throwable>(choices.size)
        val jobs = ArrayList<Job>()
        choices.forEachIndexed { i, ways ->
            val before = jobs.toList()
            jobs += launch {
                val login = choices.take(i + 1).any { it.any { way -> way is Address.Ssh } }
                if (login) before.joinAll() else before.lastOrNull()?.let { withTimeoutOrNull(1_500) { it.join() } }
                // The ways to one address go in order, so that a slow HTTPS never loses to plain HTTP.
                for (address in ways) {
                    var route: Route? = null
                    try {
                        route = router.open(host, address)
                        val got = route to ControlConnection.dial(route)
                        if (won.complete(got)) route = null else got.second.close(clean = false)
                        return@launch
                    } catch (e: CancellationException) {
                        if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                        failures[i] = failures[i] ?: router.explain(e, host, address)
                    } catch (e: Throwable) {
                        failures[i] = failures[i] ?: router.explain(e, host, address)
                        if (e is RexException && e.code == "forbidden") break
                    } finally {
                        route?.close()
                    }
                }
            }
        }
        launch {
            jobs.joinAll()
            // The first address says the most: later ones are usually guesses.
            won.completeExceptionally(failures.firstOrNull { it is RexException && it.code == "forbidden" || it is SignInRefused || it is TailnetBlocked } ?: failures.firstNotNullOfOrNull { it } ?: IllegalStateException("Couldn’t connect. Check the address and that Rex is running."))
        }
        var taken = false
        try {
            won.await()!!.also { hold(it); taken = true }
        } finally {
            coroutineContextCancelChildren()
            // Stopped just as one of them got through.
            if (!taken && !won.complete(null) && won.getCompletionExceptionOrNull() == null) won.getCompleted()?.let { (route, conn) ->
                conn.close(clean = false)
                route.close()
            }
        }
    }

    private suspend fun serve(l: Live): Throwable = coroutineScope {
        val conn = l.conn
        val watch = launch { keepWatch(l) }
        val had = attachLock.withLock { attached.toSet().also { if (!conn.info.resumed) attached.clear() } }
        reconnectToken = conn.info.reconnectToken ?: reconnectToken
        val views = mutable.value.views
        synchronized(later) {
            applyPending()
            synchronized(touched) { touched.clear() }
        }
        tickets.clear()
        // One request brings the sessions in use, laid out, with a ticket for each terminal.
        val saved = restoring.getAndSet(null)
        val boot = conn.call("session.bootstrap", timeoutMs = 30_000) {
            put("event_scope", "all")
            putJsonArray("attach_session_ids") {
                saved?.let { add(it.first) }
                (had + wanted.values).forEach { if (it != saved?.first) add(it) }
            }
            if (saved != null || wanted.isNotEmpty()) putJsonArray("data_tickets") {
                addJsonObject { put("creator_name", TERMINAL); put("data_ref_id", "terminal"); put("subprotocol", TERMINAL_PROTOCOL) }
            }
        }
        val status = boot.obj("server_status")
        val sessions = boot.obj("attach_all")?.arr("sessions")?.objects().orEmpty().mapNotNull { it.str("session_id") }
        val mine = boot.arr("attached_sessions").objects().mapNotNull { it.obj("view")?.let(::parseSessionView) }.associateBy { it.id }
        val sessionIds = sessions.toHashSet()
        attachLock.withLock { attached += mine.keys }
        boot.arr("data_tickets").objects().forEach { t ->
            val block = t.str("block_id") ?: return@forEach
            if (block == saved?.second || wanted.containsKey(block)) {
                t.str("ticket")?.let { tickets[block] = it to System.nanoTime() + (t.long("expires_in_ms") ?: 0) * 1_000_000 * 3 / 4 }
            }
        }
        mutable.update { s ->
            s.copy(
                apiRevision = conn.info.apiRevision,
                serverHostId = status?.str("host_id"), route = l.route.description, order = sessions,
                views = s.views.filterKeys(sessionIds::contains) + mine,
            )
        }
        // Set before the connection is published, because terminals wait for it. It starts below.
        val layouts = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { loadViews(conn, sessions, mine.keys) }
        viewsRead = layouts
        themeRead = launch {
            try {
                initialTheme(this@HostHub)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An unavailable terminal should never prevent the host from connecting.
            }
        }
        // What was typed during the outage goes out once it's clear that it still fits.
        synchronized(outbox) {
            refused.clear()
            live.value = l
            outbox.keys.toList()
        }.forEach { launch { settle(l, it) } }
        fun online() {
            history.connected(Way.of(l.route))
            mutable.update { it.copy(link = LinkState.Online, error = null, connectedAt = System.currentTimeMillis()) }
        }
        // With every session known from before there's something to show already, and the rest catches up.
        val known = sessions.all { it in views || it in mine }
        if (known) online()
        hintFlow.tryEmit(Unit)
        val pump = launch { for (e in conn.events) handle(conn, e, this@coroutineScope) }
        launch(Dispatchers.Default) {
            for (block in l.observations) {
                // Agents can publish their state before their last draw. Let both arrive.
                val pending = l.queued[block] ?: continue
                delay((pending.readyAt - System.nanoTime()) / 1_000_000)
                val request = l.queued.remove(block) ?: continue
                val settled = request.settled
                val session = request.sid
                val info = mutable.value.blocks[block] ?: continue
                if (settled == null) {
                    if (block in visibleBlocks.value || !info.canObserveAgent) continue
                } else if (!info.openCodeAtRest || info.statuses[""] != settled || info.program.logo != "opencode") continue
                val screen = agentScreen(conn, session, block) ?: continue
                if (live.value !== l || settled == null && block in visibleBlocks.value) continue
                val next = if (settled != null) AgentActivity.openCodeResult(screen) else info.fromScreen(screen)
                observeAgent(session, block, info, next)
            }
        }
        launch {
            layouts.join()
            if (!known) online()
            loadBlocks(conn)
            l.loading = false
        }
        val run = status?.str("instance_id")
        if (run == null || run != versionFrom || mutable.value.serverVersion == null) launch {
            runCatching { conn.call("server.version") }.getOrNull()?.let { v ->
                versionFrom = run
                mutable.update { it.copy(serverVersion = v.str("rex_version") ?: v.str("version"), os = ServerOs.of(v.str("platform")) ?: it.os) }
            }
        }
        launch { loadKeymap(conn, status?.obj("config")?.let { Triple(run, it.long("generation"), it.str("hash")) }) }
        val reason = conn.closed.await()
        watch.cancel()
        pump.cancel()
        coroutineContextCancelChildren()
        reason
    }

    private var versionFrom: String? = null

    private fun CoroutineScope.coroutineContextCancelChildren() = coroutineContext[Job]?.children?.forEach { it.cancel() }

    /** Reads the layouts that the first request didn't bring. */
    private suspend fun loadViews(conn: ControlConnection, ids: List<String>, have: Set<String>) {
        val rest = ids.filterNot(have::contains)
        // On a very large host show a first page, then publish the rest in one edit. Keep
        // previous block metadata until all layouts have had a chance to claim their panes.
        val first = if (!background && rest.size > INITIAL_LAYOUTS) INITIAL_LAYOUTS else 0
        if (first > 0) loadPage(conn, rest.subList(0, first), complete = false)
        loadPage(conn, rest.subList(first, rest.size), complete = true)
    }

    private suspend fun loadPage(conn: ControlConnection, ids: List<String>, complete: Boolean) {
        val read = arrayOfNulls<SessionView>(ids.size)
        forEachIndex(ids.size, INITIAL_LAYOUTS) { i -> read[i] = readView(conn, ids[i]) }
        if (live.value?.conn !== conn) return
        mutable.update { s ->
            // A layout that an event brought in the meantime may be newer.
            val listed = s.order.toHashSet()
            val next = s.views.toMutableMap()
            for (v in read) if (v != null && v.id in listed && (next[v.id]?.revision ?: -1) <= v.revision) next[v.id] = v
            if (!complete) return@update s.copy(views = next)
            // A pane that opened during the load may be known only from its events, and those aren't sent again.
            val present = synchronized(touched) { touched.keys.toHashSet() }
            for (v in next.values) for (t in v.tabs) for (pane in t.panes) present.add(pane.blockId)
            s.copy(views = next, blocks = s.blocks.filterKeys { it in present })
        }
    }

    private suspend fun readView(conn: ControlConnection, id: String): SessionView? =
        runCatching { parseSessionView(conn.call("session.view", timeoutMs = 30_000) { put("session_id", id) }) }.getOrNull()

    // Decode each reply once, outside the edit lock. A deferred read needn't keep three JSON trees.
    private class Loaded(pr: JsonObject?, title: JsonObject?, status: JsonObject?, val read: BlockRead) {
        val process = (pr?.obj("foreground") ?: pr?.obj("child"))?.let(::parseProcess)
        val parents = pr?.parents().orEmpty()
        val home = pr?.str("home")
        val exited = pr?.let { it.obj("last_exit") != null && it.obj("child") == null }
        val title = title?.str("title")?.let(::plainText)
        val records = status?.arr("records")?.objects()?.map(::parseProgramStatus)?.associateBy { it.id }
        var observed: ProgramStatus? = null
    }

    /** Asks about every terminal, those on screen first. In the background only the agents matter. */
    private suspend fun loadBlocks(conn: ControlConnection) = coroutineScope {
        val quiet = defer { blocks = true }
        val before = mutable.value
        val on = visibleBlocks.value
        val panes = ArrayList<Pair<String, Pane>>()
        for (view in before.sessions) for (tab in view.tabs) for (pane in tab.panes) {
            if (pane.isTerminal) panes.add(view.id to pane)
        }
        if (on.isNotEmpty()) panes.sortByDescending { it.second.blockId in on }
        panes.forEachBounded(12) { (sid, pane) ->
            val id = pane.blockId
            if (!loadBlock(conn, sid, id, statusOnly = quiet, soon = !quiet, creator = pane.creator, layout = before.views[sid])) return@forEachBounded
            // The connection may have missed the change while the network was down.
            val old = before.blocks[id] ?: return@forEachBounded
            val current = mutable.value.blocks[id]?.main ?: return@forEachBounded
            if (quiet && current.needsAlertAfter(old.statuses[current.id])) {
                editBlock(id) { it.copy(unread = true) }
                signalFlow.emit(HubSignal.Status(sid, id, current))
            }
        }
    }

    /** Blocks that present a terminal share the renderer methods under their own creator name. */
    internal fun renderer(id: String): String =
        mutable.value.findBlock(id)?.third?.takeIf { it.isTerminal }?.creator?.takeIf { it.isNotBlank() } ?: TERMINAL

    private suspend fun loadBlock(
        conn: ControlConnection, sessionId: String, id: String, statusOnly: Boolean = false,
        soon: Boolean = false, creator: String = renderer(id), layout: SessionView? = null,
    ): Boolean {
        val l = live.value?.takeIf { it.conn === conn } ?: return false
        fun present(): Boolean {
            val v = mutable.value.views[sessionId] ?: return false
            return v === layout || v.tabs.any { tab -> tab.panes.any { it.blockId == id } }
        }
        if (!present()) return false
        val read = BlockRead()
        l.reading[id] = read
        try {
            val got = readBlock(conn, sessionId, id, statusOnly, creator, read)
            synchronized(later) {
                if (live.value !== l || l.reading[id] !== read || !present()) return false
                editBlock(id, soon, "read") { it.with(id, got) }
            }
            return true
        } finally {
            l.reading.remove(id, read)
        }
    }

    private suspend fun readBlock(conn: ControlConnection, sessionId: String, id: String, statusOnly: Boolean, creator: String, read: BlockRead): Loaded = coroutineScope {
        val args = blockArgs(sessionId, id)
        fun get(method: String) = async {
            blockReads.withPermit { runCatching { conn.call("$creator.$method", args, 30_000) }.getOrNull() }
        }
        val status = get("program_status")
        val process = if (statusOnly) null else get("process")
        val title = if (statusOnly) null else get("title")
        val loaded = Loaded(process?.await(), title?.await(), status.await(), read)
        if (!background && creator == TERMINAL && loaded.records?.isEmpty() == true && loaded.process != null && loaded.exited != true) {
            val program = Programs.find(BlockInfo(process = loaded.process))
            if (program.agent) {
                loaded.observed = AgentActivity.title(program.logo, loaded.title)
                if (loaded.observed == null && id !in visibleBlocks.value && !touched(id, "status")) {
                    val screen = agentScreen(conn, sessionId, id)
                    if (screen != null) loaded.observed = AgentActivity.screen(program.logo, screen)
                }
            }
        }
        loaded
    }

    /**
     * What events have said since the connection began, as block and kind. It's newer than an answer that was on its way.
     * A block stays listed, even without kinds, until it closes.
     */
    private val touched = HashMap<String, MutableSet<String>>()
    private fun touch(id: String, kind: String) = synchronized(touched) { touched.getOrPut(id) { HashSet() }.add(kind) }
    private fun touched(id: String, kind: String) = synchronized(touched) { touched[id]?.contains(kind) == true }

    private fun forgetBlock(id: String) = synchronized(later) {
        live.value?.reading?.remove(id)
        live.value?.queued?.remove(id)
        synchronized(touched) { touched.remove(id) }
        later.remove(id)
        Unit
    }

    private fun BlockInfo.with(id: String, l: Loaded): BlockInfo {
        // One that was removed while the answer was on its way stays gone.
        val records = l.records?.let { if (l.read.removed.isEmpty()) it else it - l.read.removed }
        val read = l.process?.takeIf { !touched(id, "process") }
        val fresh = copy(
            process = read ?: process,
            parents = if (read != null) l.parents else parents,
            // The program may have ended during an outage, and nothing would say so.
            report = if (read != null && process != null && process.pid != read.pid && process.pid !in l.parents && !touched(id, "progress")) null else report,
            home = l.home ?: home,
            title = if (touched(id, "title")) title else l.title ?: title,
            exited = if (l.exited == null) exited else touched(id, "exited") || l.exited,
            statuses = when {
                records == null -> statuses
                !touched(id, "status") -> records
                else -> records + statuses.filter { (k, v) -> v.updatedAt >= (records[k]?.updatedAt ?: Long.MIN_VALUE) }
            },
            observed = if (touched(id, "process") || touched(id, "title") || touched(id, "status") || l.process == null) observed else l.observed,
        )
        return if (fresh.observed != null && !fresh.canObserveAgent) fresh.copy(observed = null) else fresh
    }

    /** The mounted terminal already has a copy. Only inspect it as long as the same agent still owns the screen. */
    internal suspend fun observeScreen(id: String, process: ProcessInfo, screen: String) {
        val info = mutable.value.blocks[id] ?: return
        if (id !in visibleBlocks.value || info.process != process || !info.canObserveAgent) return
        observeAgent(null, id, info, info.fromScreen(screen))
    }

    private suspend fun observeAgent(sid: String?, id: String, before: BlockInfo, next: ProgramStatus?) {
        val updated = before.observe(next)
        if (updated === before) return
        val changed = before.status?.state != updated.status?.state
        val alert = sid != null && id !in visibleBlocks.value && next?.notable == true && changed
        synchronized(later) {
            if (mutable.value.blocks[id] !== before || live.value == null || sid == null && id !in visibleBlocks.value) return
            editBlock(id) {
                if (it.process != before.process || it.observed != before.observed || it.statuses != before.statuses || it.exited) it
                else it.copy(observed = updated.observed, unread = if (changed) alert else it.unread)
            }
        }
        if (alert && mutable.value.blocks[id]?.main == next) signalFlow.emit(HubSignal.Status(sid, id, next))
    }

    /** Changes that nobody needs to see at once, such as a title that a program animates. The latest of a kind counts. */
    private val later = LinkedHashMap<String, LinkedHashMap<String, BlockEdit>>()
    private var flushing = false

    /**
     * Changes what's known about a block. Every change redraws the screens that show it, so those that can wait go
     * together a few times a second, and in the background only once someone looks.
     */
    private fun editBlock(id: String, soon: Boolean = false, kind: String = "", f: BlockEdit) {
        if (soon) {
            synchronized(later) { later.getOrPut(id) { LinkedHashMap() }[kind] = f }
            if (!background) flushSoon()
            return
        }
        synchronized(later) {
            val changes = mapOf(id to (later.remove(id)?.values.orEmpty() + f))
            mutable.update { it.edited(changes) }
        }
    }

    // Hold the edit lock through publication. Otherwise an immediate removal can race a detached
    // batch and be overwritten by the older snapshot just as it reaches the screen.
    private fun applyPending() {
        if (later.isEmpty()) return
        val changes = later.mapValues { it.value.values }
        later.clear()
        mutable.update { it.edited(changes) }
    }

    private fun flushSoon() {
        synchronized(later) { if (flushing || later.isEmpty()) return else flushing = true }
        scope.launch {
            delay(200)
            synchronized(later) {
                flushing = false
                applyPending()
            }
        }
    }

    /** A change of owner is common on leaving. Re-read just that layout, even on a host with hundreds of panes. */
    private class DeferredReads(var list: Boolean = false) {
        val views = HashSet<String>()
        val droppedBlocks = mutableMapOf<String, String>()
        var blocks = false
        var keys = false
    }
    private var deferred = DeferredReads()

    private inline fun defer(mark: DeferredReads.() -> Unit): Boolean = synchronized(refreshing) {
        if (!background) return false
        deferred.mark()
        true
    }

    fun markAllRead() {
        val read: BlockEdit = { it.copy(unread = false) }
        synchronized(later) {
            val changes = mutable.value.blocks.filterValues { it.unread }.keys.associateWith { later.remove(it)?.values.orEmpty() + read }
            mutable.update { it.edited(changes, existingOnly = true) }
        }
    }

    fun markRead(blockId: String) {
        if (mutable.value.blocks[blockId]?.unread == true) editBlock(blockId) { it.copy(unread = false) }
    }

    fun markUnread(blockId: String) {
        if (mutable.value.blocks[blockId]?.unread == false) editBlock(blockId) { it.copy(unread = true) }
    }

    /** Only subscribed detail sheets need to read fresh resume metadata. */
    private val resumeUpdates = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val resumeChanges: SharedFlow<String> = resumeUpdates

    private suspend fun handle(conn: ControlConnection, e: RexEvent, scope: CoroutineScope) {
        val p = e.payload
        // An oversized event is replaced in the sequence by event_dropped. Request new state,
        // never replay actions or infer a close from the absence of a payload.
        val dropped = e.type == "event_dropped"
        val type = if (dropped) p.str("event_type") else e.type
        when (type) {
            "hosts_changed" -> mutable.update { it.copy(hostsRevision = it.hostsRevision + 1) }
            "keymap_changed" -> scope.launch { loadKeymap(conn) }
            "session_created", "session_destroyed", "session_moved" -> if (!defer { list = true }) refreshView(conn, null, scope)
            "session_event" -> {
                if (dropped) {
                    p.str("session_id")?.let { refreshView(conn, it, scope) }
                    return
                }
                val sid = p.str("session_id") ?: return
                val ev = p.obj("event") ?: return
                val body = ev.obj("payload") ?: JsonObject(emptyMap())
                when (ev.str("type")) {
                    "session_view_changed" -> if ((body.long("revision") ?: Long.MAX_VALUE) > (mutable.value.views[sid]?.revision ?: -1)) refreshView(conn, sid, scope)
                    "session_label_changed", "window_label_changed", "block_owner_changed", "block_availability_changed" -> refreshView(conn, sid, scope)
                    "block_closed" -> body.str("block_id")?.let { id ->
                        forgetBlock(id)
                        mutable.update { it.copy(blocks = it.blocks - id) }
                    }
                    "block_event" -> blockEvent(sid, body)
                }
            }
            "client_perform_requested" -> if (!dropped) signalFlow.emit(
                HubSignal.Perform(
                    p.str("call_id") ?: return, p.str("action").orEmpty(), p.obj("args"), p.str("session_id"), p.str("block_id"),
                    p.obj("requester")?.let { r -> r.obj("info")?.str("label") ?: r.obj("principal")?.str("display") } ?: "Another client",
                ),
            )
            "client_prompt_requested" -> signalFlow.emit(HubSignal.Prompt(p.str("call_id") ?: return, p.obj("prompt") ?: return, p.long("timeout_ms") ?: 60_000, p.str("action")))
            "client_prompt_ended" -> signalFlow.emit(HubSignal.PromptEnded(p.str("call_id") ?: return))
            else -> if (dropped) {
                val sid = p.str("session_id") ?: return
                val id = p.str("block_id")
                if (type == "block_event" && id != null && p.str("creator_name") == renderer(id)) {
                    val name = p.str("block_event_name")
                    scope.launch { recoverBlock(conn, sid, id, name) }
                } else refreshView(conn, sid, scope)
            }
        }
    }

    private suspend fun recoverBlock(conn: ControlConnection, sid: String, id: String, name: String?) {
        if (name == "ports_changed") {
            if (!background) runCatching { refreshPorts(sid, id) }
            return
        }
        if (name?.startsWith("program_status") != true && defer { droppedBlocks[id] = sid }) return
        // Drop the old event markers just before the request. Newer events still win the race.
        synchronized(touched) { touched[id]?.clear() }
        val old = mutable.value.blocks[id]?.main
        if (!loadBlock(conn, sid, id, statusOnly = background)) return
        val now = mutable.value.blocks[id]?.main ?: return
        if (!touched(id, "status") && now.needsAlertAfter(old) && id !in visibleBlocks.value) {
            markUnread(id)
            signalFlow.emit(HubSignal.Status(sid, id, now))
        }
    }

    /** Look up ports on demand. A host may already have listeners before this client connects. */
    suspend fun refreshPorts(sid: String, id: String) {
        val conn = awaitLive().conn
        synchronized(touched) { touched[id]?.remove("ports") }
        val r = conn.call("$TERMINAL.ports", blockArgs(sid, id))
        val ports = r.listeningPorts()
        if (live.value?.conn === conn && mutable.value.findBlock(id) != null) {
            editBlock(id) { if (touched(id, "ports")) it else it.copy(ports = ports) }
        }
    }

    private suspend fun blockEvent(sessionId: String, e: JsonObject) {
        val id = e.str("block_id") ?: return
        if (e.str("creator_name") != TERMINAL && e.str("creator_name") != renderer(id)) return
        val p = e.obj("payload") ?: JsonObject(emptyMap())
        when (e.str("name")) {
            "program_resume_changed" -> resumeUpdates.tryEmit(id)
            "title_changed" -> {
                touch(id, "title")
                val title = p.str("title")?.let(::plainText)
                val info = mutable.value.blocks[id]?.takeIf { it.canObserveAgent }
                val hint = info?.let { AgentActivity.title(it.program.logo, title, it.observed?.state) }
                val changed = info != null && hint?.state != AgentActivity.title(info.program.logo, info.title, info.observed?.state)?.state
                editBlock(id, soon = !changed, kind = "title") {
                    if (!changed && sameTitle(it.title, title)) it else it.copy(title = title)
                }
                if (info != null && changed) {
                    val updated = mutable.value.blocks[id] ?: return
                    if (hint != null) observeAgent(sessionId, id, updated, hint)
                    else {
                        // Codex drops the spinner after completion, cancellation and failure alike.
                        // One look at the screen tells these apart without polling idle agents.
                        observeAgent(sessionId, id, updated, null)
                        if (id !in visibleBlocks.value) live.value?.inspect(sessionId, id)
                    }
                }
            }
            "progress_report" -> {
                touch(id, "progress")
                val report = parseProgress(p)
                val was = mutable.value.blocks[id]
                val changed = was?.canObserveAgent == true && (was.report?.state != report?.state || was.report?.paused != report?.paused)
                editBlock(id, soon = !changed, kind = "progress") {
                    val keep = report == null || report.paused && it.observed?.state == ActivityState.Blocked
                    it.copy(report = report, observed = if (keep) it.observed else null)
                }
                // Paused progress alone doesn't mean someone must answer. Look for a real prompt.
                if (changed && (report == null || report.paused) && id !in visibleBlocks.value) live.value?.inspect(sessionId, id)
            }
            "pwd_changed" -> {
                touch(id, "pwd")
                editBlock(id, soon = true, kind = "pwd") { it.copy(pwd = p.str("pwd")) }
            }
            "process_changed" -> {
                val f = (p.obj("foreground") ?: p.obj("child"))?.let(::parseProcess)
                touch(id, "process")
                val old = mutable.value.blocks[id]
                val agent = f != null && Programs.find(BlockInfo(process = f)).agent
                val switched = old?.sameProgram(f) != true
                // Only the latest change waits, but whether a report still stands depends on each one.
                val reporting = old?.report != null || synchronized(later) { later[id]?.containsKey("progress") == true }
                val parents = p.parents()
                editBlock(id, soon = !reporting && (!switched || !agent && old?.observed == null), kind = "process") {
                    it.withProcess(f, parents)
                }
                if (switched && agent && !background && id !in visibleBlocks.value) live.value?.inspect(sessionId, id)
            }
            "child_exited" -> {
                touch(id, "exited")
                editBlock(id) { it.copy(exited = true, report = null, observed = null) }
            }
            "ports_changed" -> {
                touch(id, "ports")
                val ports = p.listeningPorts()
                editBlock(id, soon = true, kind = "ports") { it.copy(ports = ports) }
            }
            "program_status_changed" -> {
                val st = parseProgramStatus(p.obj("record") ?: return, p.str("id"))
                val notable = st.notable
                touch(id, "status")
                val previous = mutable.value.blocks[id]
                if (previous?.statuses?.get(st.id) == st) return
                // A subagent that finishes is no news while the agent itself goes on.
                val own = st.id.isEmpty() || previous?.statuses?.containsKey("") != true
                editBlock(id) { it.copy(statuses = it.statuses + (st.id to st), observed = null, unread = if (id in visibleBlocks.value) false else if (own) notable else it.unread) }
                if (st.id.isEmpty() && st.app == "opencode" && st.state == ActivityState.Idle &&
                    previous?.statuses?.get("")?.let { it.app == "opencode" && it.state == ActivityState.Working } == true) {
                    live.value?.inspect(sessionId, id, st)
                }
                if (own && notable) signalFlow.emit(HubSignal.Status(sessionId, id, st))
            }
            "program_status_removed" -> {
                touch(id, "status")
                val gone = p.arr("ids").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.toSet()
                live.value?.reading?.get(id)?.let { it.removed += gone }
                editBlock(id) { it.copy(statuses = it.statuses - gone, observed = if ("" in gone) null else it.observed) }
            }
            "clipboard_written" -> signalFlow.emit(HubSignal.Clipboard(id, sessionId, p.str("text"), p.long("id")))
            "desktop_notification" -> {
                if (mutable.value.blocks[id]?.canObserveAgent == true && id !in visibleBlocks.value) live.value?.inspect(sessionId, id)
                signalFlow.emit(HubSignal.Notification(sessionId, id, plainText(p.str("title").orEmpty()), plainText(p.str("body").orEmpty())))
            }
        }
    }

    private suspend fun refreshSessions(conn: ControlConnection, pending: DeferredReads = DeferredReads(list = true)) {
        val changed = pending.views
        if (pending.list) {
            val ids = runCatching { conn.call("session.list") }.getOrNull()?.arr("sessions")?.objects()?.mapNotNull { it.str("session_id") } ?: return
            if (live.value?.conn !== conn) return
            val present = ids.toHashSet()
            attachLock.withLock { attached.retainAll(present) }
            if (live.value?.conn !== conn) return
            val removed = HashSet<String>()
            for ((id, v) in mutable.value.views) if (id !in present) {
                for (tab in v.tabs) for (pane in tab.panes) removed.add(pane.blockId)
            }
            removed.forEach(::forgetBlock)
            mutable.update { s ->
                s.copy(order = ids, views = s.views.filterKeys(present::contains), blocks = if (removed.isEmpty()) s.blocks else s.blocks - removed)
            }
            changed.retainAll(present)
            ids.filterNotTo(changed, mutable.value.views::containsKey)
        }
        changed.toList().forEachBounded(REFRESH_LAYOUTS) { fetchView(conn, it, blocks = !pending.blocks) }
        // Only a reconnect in the background skipped reading process and title for every pane.
        if (pending.blocks) loadBlocks(conn)
    }

    /** One read per layout (null for the session list). Changes during a round trip need one
     * follow-up. Keep reading during continuous changes so a busy desktop cannot starve the UI. */
    private fun refreshView(conn: ControlConnection, id: String?, scope: CoroutineScope) {
        if (id != null && defer { views += id }) return
        val key = conn to id
        synchronized(refreshing) {
            if (refreshing.put(key, true) != null) return
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var released = false
            try {
                delay(40)
                while (isActive && live.value?.conn === conn) {
                    synchronized(refreshing) { refreshing[key] = false }
                    if (id != null) fetchView(conn, id)
                    else if (!defer { list = true }) refreshSessions(conn)
                    synchronized(refreshing) {
                        if (refreshing[key] != true) {
                            refreshing.remove(key)
                            released = true
                            return@launch
                        }
                    }
                }
            } finally {
                if (!released) synchronized(refreshing) { refreshing.remove(key) }
            }
        }
    }

    private suspend fun fetchView(conn: ControlConnection, id: String, blocks: Boolean = true) {
        if (defer { views += id }) return
        val v = viewReads.withPermit { readView(conn, id) } ?: return
        val l = live.value?.takeIf { it.conn === conn } ?: return
        val previous = mutable.value.views[id]
        mutable.update { s ->
            if (id !in s.order || (s.views[id]?.revision ?: -1) > v.revision) s else s.copy(views = s.views + (id to v))
        }
        if (!blocks || live.value !== l || mutable.value.views[id] != v || viewsRead?.isCompleted == false) return
        val known = previous?.tabs?.flatMap { it.panes }?.mapTo(HashSet()) { it.blockId }.orEmpty()
        val missing = v.tabs.flatMap { it.panes }.filter { pane ->
            pane.isTerminal && !l.reading.containsKey(pane.blockId) &&
                (pane.blockId !in known || !l.loading && pane.blockId !in mutable.value.blocks &&
                synchronized(later) { later[pane.blockId]?.containsKey("read") != true })
        }
        missing.forEachBounded(12) { pane ->
            loadBlock(conn, v.id, pane.blockId, soon = true, creator = pane.creator, layout = v)
        }
    }

    // ---- Calls ----

    private suspend fun awaitLive(timeoutMs: Long = 20_000): Live =
        withTimeoutOrNull(timeoutMs) { live.first { it != null } } ?: throw RexException("offline", "${host.name} isn’t connected.")

    suspend fun route(): Route = awaitLive().route

    /** The way to the server, which may be open before the connection is ready, or stay open after it drops. */
    suspend fun way(): Route = way.first { it != null }!!

    /** Waits until the server is reached another way than [old], as after a change of network. */
    suspend fun awaitOtherWay(old: Route) { way.first { it != null && it !== old } }

    /** Says that a terminal wants its output, or no longer does. */
    fun want(sessionId: String, blockId: String, on: Boolean) {
        if (on) wanted[blockId] = sessionId else {
            wanted -= blockId
            tickets -= blockId
        }
    }

    /** Waits until the connection is ready, and returns the ticket that came with it, if there is one. */
    suspend fun ready(blockId: String): String? {
        live.first { it != null }
        return tickets.remove(blockId)?.takeIf { (_, until) -> System.nanoTime() < until }?.first
    }

    suspend fun call(method: String, timeoutMs: Long = 15_000, build: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        awaitLive().conn.call(method, timeoutMs, build)

    suspend fun terminal(sessionId: String, blockId: String, method: String, timeoutMs: Long = 15_000, args: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        call("${renderer(blockId)}.$method", timeoutMs) {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("args", args)
        }

    /** Sends without waiting, and keeps the order of calls. False when offline. */
    fun post(method: String, build: JsonObjectBuilder.() -> Unit): Boolean {
        val conn = live.value?.conn ?: return false
        return conn.post(method, buildJsonObject(build))
    }

    /** What waits for the connection, by block. A block that's in here gets nothing past it, so the order holds. */
    private val outbox = HashMap<String, TypeAhead>()

    /** Blocks whose question got an answer during this outage. Saying once that it wasn't sent is enough. */
    private val refused = HashSet<String>()

    /**
     * Sends what someone typed. During a short outage it waits for the connection, as it would in an SSH session, and
     * [settle] checks that the terminal is still what [screen] showed. An answer never waits: the next question could get it.
     * True if it went out right away.
     */
    internal fun type(t: Typed, screen: () -> Shown?): Boolean {
        val tell = synchronized(outbox) {
            val queue = outbox[t.blockId]
            if (queue == null) {
                if (live.value?.conn?.type(t) == true) return true
                if (state.value.link != LinkState.Reconnecting && state.value.link != LinkState.Online) return false
            }
            val info = state.value.blocks[t.blockId]
            val seen = screen()
            if (!TypeAhead.asks(info, seen)) {
                (queue ?: TypeAhead(info).also { outbox[t.blockId] = it }).add(t, seen, android.os.SystemClock.elapsedRealtimeNanos())
                return false
            }
            queue?.spoil()
            refused.add(t.blockId)
        }
        if (tell) signalFlow.tryEmit(HubSignal.Unsent(t.sessionId, t.blockId, null, Unsent.Asked))
        return false
    }

    /**
     * Sends [t] over the connection there is, or not at all. For an interrupt: later it could stop something else, and
     * ahead of text that still waits it would clear the wrong line. False if it stayed behind.
     */
    internal fun typeNow(t: Typed): Boolean = synchronized(outbox) { t.blockId !in outbox && live.value?.conn?.type(t) == true }

    /** Whether something that was typed in a block still waits for the connection. */
    internal fun hasTypedAhead(blockId: String): Boolean = synchronized(outbox) { blockId in outbox }

    /** Asks the server what runs in a block and what it shows, and then sends what waits for it or says why not. */
    private suspend fun settle(l: Live, id: String) {
        val conn = l.conn
        val (sid, size) = synchronized(outbox) {
            val queue = outbox[id] ?: return
            if (queue.isEmpty) {
                outbox -= id
                return
            }
            queue.sessionId to queue.size
        }
        var why = Unsent.Late
        val found = try {
            coroutineScope {
                val creator = renderer(id)
                val process = async { conn.call("$creator.process", blockArgs(sid, id), 5_000) }
                val status = async { conn.call("$creator.program_status", blockArgs(sid, id), 5_000) }
                val vt = size?.let { readEnd(conn, creator, sid, id, 64_000, "vt", cursor = true) }
                val p = process.await()
                BlockInfo(
                    process = (p.obj("foreground") ?: p.obj("child"))?.let(::parseProcess), exited = p.obj("last_exit") != null && p.obj("child") == null,
                    statuses = status.await().arr("records").objects().map(::parseProgramStatus).associateBy { it.id },
                ) to vt?.let { Shown.parse(it, size.first, size.second) }
            }
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            null
        } catch (e: Exception) {
            if (e is RexException && e.code != "method_not_found" && e.code.endsWith("not_found")) why = Unsent.Closed
            null
        }
        val done = synchronized(outbox) {
            // Dropped again, so the next connection decides.
            if (live.value !== l || conn.closed.isCompleted) return
            val queue = outbox.remove(id) ?: return
            // An event can be ahead of the answers.
            if (found != null && mutable.value.blocks[id]?.status?.state == ActivityState.Blocked) queue.hold(Unsent.Changed)
            else if (found == null) queue.hold(why)
            else queue.release(found.first, found.second, android.os.SystemClock.elapsedRealtimeNanos()).also { r -> r.send.forEach(conn::type) }
        }
        tell(id, done)
    }

    private fun tell(id: String, r: TypeAhead.Release) {
        val first = r.held.firstOrNull() ?: return
        signalFlow.tryEmit(HubSignal.Unsent(first.sessionId, id, if (r.why == Unsent.Closed) null else Typed.text(r.held), r.why ?: return))
    }

    /** Returns a reply only from the connection that was selected before an operation began. */
    internal suspend fun callOnLink(link: LinkToken, method: String, payload: JsonObject): JsonObject {
        val conn = live.value?.takeIf { it.token === link }?.conn ?: throw RexException("offline", "The connection changed.")
        return conn.call(method, payload)
    }

    /**
     * Sends [calls] over the connection there is right now, or not at all, and returns once the server has taken them. For
     * what must never arrive late, such as an answer that someone gave in an alert.
     */
    suspend fun callNow(calls: List<Pair<String, JsonObject>>, timeoutMs: Long = 4_000): Boolean =
        callNow(calls, timeoutMs, currentLink())

    internal suspend fun callNow(calls: List<Pair<String, JsonObject>>, timeoutMs: Long = 4_000, link: LinkToken?): Boolean {
        val conn = live.value?.takeIf { it.token === link }?.conn ?: return false
        val sent = calls.map { (method, payload) -> conn.send(method, payload) }
        try {
            withTimeout(timeoutMs) { sent.awaitAll() }
            return true
        } finally {
            sent.forEach { if (!it.isCompleted) it.cancel() }
        }
    }

    /** Data streams and ownership need a real attachment, which attach_all isn't. */
    suspend fun ensureAttached(sessionId: String) {
        // Bootstrap itself needs attachLock before it can publish the live connection.
        val connection = awaitLive()
        attachLock.withLock {
            if (live.value !== connection) throw RexException("offline", "The connection changed. Try again.")
            if (sessionId !in attached) {
                connection.conn.call("session.attach") { put("session_id", sessionId) }
                attached += sessionId
            }
        }
    }

    /** The server lets go of every client when a session closes. If it comes back it has the same ID, and needs a new attachment. */
    suspend fun forgetAttachment(sessionId: String) { attachLock.withLock { attached -= sessionId } }

    suspend fun ticket(sessionId: String, blockId: String, ref: String, protocol: String): String = call("data.connect") {
        put("session_id", sessionId)
        put("block_id", blockId)
        put("data_ref_id", ref)
        put("subprotocol", protocol)
    }.str("ticket") ?: throw RexException("internal", "The server didn’t open the stream.")

    fun reply(callId: String, result: JsonElement? = null, errorCode: String? = null, message: String? = null) {
        post("client.reply") {
            put("call_id", callId)
            if (errorCode != null) putJsonObject("error") {
                put("code", errorCode)
                put("message", message.orEmpty())
            } else {
                put("result", result ?: kotlinx.serialization.json.JsonNull)
            }
        }
    }

    private fun JsonObjectBuilder.shellBlock(cwd: String?, command: String?) {
        putJsonObject("block") {
            put("flavor", SHELL_FLAVOR)
            putJsonObject("options") {
                if (!cwd.isNullOrEmpty()) put("cwd", cwd)
                if (host.shell.isNotBlank()) put("shell", host.shell.trim())
                val run = command ?: host.startupCommand.ifBlank { null }
                if (run != null) put("initial_input", run + "\n")
            }
        }
    }

    /** Returns the new session and its first block. */
    suspend fun newSession(label: String, cwd: String? = null, command: String? = null): Pair<String, String> {
        val r = call("session.create") {
            if (label.isNotBlank()) put("label", label)
            putJsonArray("initial_windows") { addJsonObject { putJsonObject("layout") { shellBlock(cwd, command) } } }
            put("idempotency_key", UUID.randomUUID().toString())
        }
        val block = r.arr("initial_windows").objects().firstOrNull()?.arr("block_ids")?.firstString().orEmpty()
        return r.str("session_id").orEmpty() to block
    }

    suspend fun newTab(sessionId: String, cwd: String? = null, command: String? = null): String = call("session.new_window") {
        put("session_id", sessionId)
        putJsonObject("layout") { shellBlock(cwd, command) }
        put("idempotency_key", UUID.randomUUID().toString())
    }.arr("block_ids").firstString().orEmpty()

    suspend fun split(sessionId: String, blockId: String, horizontal: Boolean, before: Boolean = false, cwd: String? = null): String = call("session.new_split") {
        put("session_id", sessionId)
        put("anchor_id", blockId)
        put("direction", if (horizontal) "horizontal" else "vertical")
        put("side", if (before) "before" else "after")
        putJsonObject("layout") { shellBlock(cwd, null) }
        put("focus", true)
    }.arr("block_ids").firstString().orEmpty()

    suspend fun newFloating(sessionId: String, tabId: String): String = call("session.new_layer") {
        put("session_id", sessionId)
        put("window_id", tabId)
        putJsonArray("bounds") { listOf(0.15, 0.15, 0.7, 0.7).forEach { add(it) } }
        putJsonObject("layout") { shellBlock(null, null) }
        put("focus", true)
    }.arr("block_ids").firstString().orEmpty()

    /** Opens a client-selected item beside the originating pane. */
    suspend fun openItem(sid: String, pane: Pane, path: String, file: Boolean): String {
        check(mutable.value.canOpenItems(pane)) { "This server can’t open a viewer for that pane." }
        // The browser accepts a working directory at creation. Only the viewer accepts open_items.
        if (!file) return call("session.new_split") {
            put("session_id", sid)
            put("anchor_id", pane.blockId)
            put("direction", "horizontal")
            put("side", "after")
            put("focus", true)
            putJsonObject("layout") {
                putJsonObject("block") {
                    put("flavor", BROWSER_FLAVOR)
                    putJsonObject("options") { put("working_dir", path) }
                }
            }
        }.arr("block_ids").firstString() ?: error("The server didn’t open this folder.")
        return call("session.open_items", 30_000) {
            put("session_id", sid)
            put("opener", pane.blockId)
            put("idempotency_key", UUID.randomUUID().toString())
            put("with", VIEWER_FLAVOR)
            putJsonArray("items") {
                addJsonObject {
                    put("kind", "file")
                    put("path", path)
                }
            }
        }.str("block_id") ?: error("The server didn’t open this item.")
    }

    /** Revision 33 replaced the boolean with a lifetime in seconds. */
    private fun JsonObjectBuilder.undoable() {
        if ((live.value?.conn?.info?.apiRevision ?: 0) >= 33) put("undoable_for_secs", 60)
        else put("undoable", true)
    }

    suspend fun closePane(sessionId: String, blockId: String) = call("block.close") {
        put("session_id", sessionId)
        put("block_id", blockId)
        undoable()
    }

    suspend fun closeTab(sessionId: String, tabId: String) = call("session.close_window") {
        put("session_id", sessionId)
        put("window_id", tabId)
        undoable()
    }

    suspend fun closeSession(sessionId: String) = call("session.destroy") {
        put("session_id", sessionId)
        undoable()
    }

    /** Where something came back to. Either ID may be missing, as in a session without tabs. */
    data class Reopened(val sessionId: String?, val blockId: String?)

    suspend fun undoClose(): Reopened =
        call("client.undo_close").let { Reopened(it.str("session_id"), it.str("block_id")) }.also { r -> r.sessionId?.let { forgetAttachment(it) } }

    /** Another server that this one's list names, for a person to add here. */
    data class ListedHost(val label: String, val endpoints: List<String>, val hostId: String?)

    suspend fun listedHosts(): List<ListedHost> = call("hosts.list").arr("hosts").objects().map { h ->
        ListedHost(h.str("label").orEmpty(), h.arr("endpoints").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }, h.str("host_id"))
    }

    /** Gives this device another name on the server, without a new connection. */
    fun setClientLabel(label: String) = post("client.set_label") { put("label", shortLabel(label)) }

    suspend fun setLabel(kind: LabelKind, sessionId: String, id: String, label: String) = when (kind) {
        LabelKind.Session -> call("session.set_label") { put("session_id", sessionId); put("label", label) }
        LabelKind.Tab -> call("session.set_window_label") { put("session_id", sessionId); put("window_id", id); put("label", label) }
        LabelKind.Pane -> call("session.set_block_label") { put("session_id", sessionId); put("block_id", id); put("label", label) }
    }

    /** Where this app last moved the focus. The server doesn't say whose move it was. */
    @Volatile private var focusAsked: String? = null

    /** Whether the focus came to [blockId] because this app asked for it. Good for one answer. */
    internal fun ownFocus(blockId: String): Boolean = (focusAsked == blockId).also { if (it) focusAsked = null }

    suspend fun focusBlock(sessionId: String, blockId: String): JsonObject {
        focusAsked = blockId
        return call("session.focus_block") { put("session_id", sessionId); put("block_id", blockId) }
    }

    suspend fun zoom(sessionId: String, blockId: String, on: Boolean) =
        call("session.zoom_block") { put("session_id", sessionId); put("block_id", blockId); put("zoom", on) }

    suspend fun swap(sessionId: String, a: String, b: String) =
        call("session.swap_blocks") { put("session_id", sessionId); put("block_id", a); put("other_block_id", b) }

    suspend fun floatPane(sessionId: String, blockId: String) = call("session.float_block") {
        put("session_id", sessionId)
        put("block_id", blockId)
        putJsonArray("bounds") { listOf(0.15, 0.15, 0.7, 0.7).forEach { add(it) } }
    }

    suspend fun moveBlock(sessionId: String, blockId: String, anchor: String, side: Side) = call("session.move_block") {
        put("session_id", sessionId)
        put("block_id", blockId)
        put("anchor_block_id", anchor)
        put("direction", if (side.horizontal) "horizontal" else "vertical")
        put("side", if (side.before) "before" else "after")
    }

    /** Moves a divider. Dragging sends many of these, so it doesn't wait for an answer. */
    fun resizePane(sessionId: String, r: Resize) = post("session.resize_pane") {
        put("session_id", sessionId)
        put("direction", if (r.horizontal) "horizontal" else "vertical")
        put("before_block_id", r.before)
        put("after_block_id", r.after)
        put("ratio", r.ratio)
    }

    fun resizeLayer(sessionId: String, layerId: String, b: Rect4) = post("session.resize_layer") {
        put("session_id", sessionId)
        put("layer_id", layerId)
        // The server refuses what sticks out by a hair, as the sum of two rounded numbers can.
        fun even(v: Float) = kotlin.math.round(v.coerceIn(0f, 1f) * 1e5) / 1e5
        val x = even(b.x)
        val y = even(b.y)
        putJsonArray("bounds") { listOf(x, y, minOf(even(b.w), 1 - x), minOf(even(b.h), 1 - y)).forEach { add(it) } }
    }

    suspend fun minimize(sessionId: String, layerId: String, on: Boolean) = call("session.set_layer_state") {
        put("session_id", sessionId)
        put("layer_id", layerId)
        put("state", if (on) "minimized" else "normal")
        if (!on) put("focus", true)
    }

    /**
     * Gives a pane a tab of its own. A tab can only start with a new block, so one stands in until the pane
     * is there.
     */
    suspend fun breakOut(sessionId: String, blockId: String) {
        val stand = call("session.new_window") {
            put("session_id", sessionId)
            putJsonObject("layout") { putJsonObject("block") { put("flavor", SHELL_FLAVOR) } }
        }.arr("block_ids").firstString() ?: throw RexException("internal", "The server didn’t create a tab.")
        try {
            moveBlock(sessionId, blockId, stand, Side.Left)
        } finally {
            call("block.close") {
                put("session_id", sessionId)
                put("block_id", stand)
            }
        }
        focusBlock(sessionId, blockId)
    }

    data class DirEntry(val name: String, val file: Boolean, val symlink: Boolean = false)
    class Listing(val path: String, val home: String, val status: String, val entries: List<DirEntry>, val truncated: Boolean)

    /** Folders, and optionally files, as a program in the terminal sees them. */
    suspend fun listDir(sessionId: String, blockId: String, path: String, files: Boolean, prefix: String = ""): Listing {
        val r = terminal(sessionId, blockId, "list_dir") {
            put("path", path)
            put("files", files)
            if (prefix.isNotEmpty()) put("prefix", prefix)
            put("limit", 600)
        }
        return Listing(r.str("path").orEmpty(), r.str("home").orEmpty(), r.str("status").orEmpty(), r.arr("entries").objects().mapNotNull {
            val name = it.str("name") ?: return@mapNotNull null
            if (name.isEmpty() || name == "." || name == ".." || '/' in name) null else DirEntry(name, it.bool("file"), it.bool("symlink"))
        }, r.bool("truncated"))
    }

    suspend fun moveSession(sessionId: String, before: String?) =
        call("session.move") { put("session_id", sessionId); if (before != null) put("before_session_id", before) }

    suspend fun moveTab(sessionId: String, tabId: String, before: String?) =
        call("session.move_window") { put("session_id", sessionId); put("window_id", tabId); if (before != null) put("before_window_id", before) }

    suspend fun transferTab(sessionId: String, tabId: String, to: String) =
        call("session.transfer_window") { put("session_id", sessionId); put("window_id", tabId); put("to_session_id", to) }

    /**
     * The end of a terminal's screen and history, as escape sequences. The whole of it can be a megabyte, so what
     * lies further back than [bytes] stays on the server.
     */
    suspend fun previewEnd(sessionId: String, blockId: String, bytes: Int = 24_000, format: String = "vt"): String? =
        runCatching { readEnd(awaitLive().conn, renderer(blockId), sessionId, blockId, bytes, format) }.getOrNull()

    private suspend fun agentScreen(conn: ControlConnection, sid: String, id: String): String? = blockReads.withPermit {
        runCatching { readEnd(conn, TERMINAL, sid, id, 6_000, "text", active = true) }.getOrNull()
    }

    private suspend fun readEnd(conn: ControlConnection, creator: String, sid: String, block: String, bytes: Int, format: String, active: Boolean = false, cursor: Boolean = false): String? {
        suspend fun read(method: String, args: JsonObjectBuilder.() -> Unit): JsonObject =
            conn.call("$creator.$method", blockArgs(sid, block, buildJsonObject(args)), if (active || cursor) 4_000 else 30_000)
        val r = read("format") {
            put("format", format)
            // This starts at the oldest line: all there is of a short history, and no use for a long one. A screen that
            // something waits for should fit, because the rest takes another trip.
            put("max_bytes", minOf(bytes, if (active || cursor) 8_000 else 4_000))
            if (format == "text") put("trim", true)
            if (cursor) put("extra_cursor", true)
            if (active && conn.info.apiRevision >= 69) putJsonObject("area") {
                putJsonObject("from") { put("tag", "active"); put("x", 0); put("y", 0) }
            }
        }
        val id = r.long("id") ?: return r.str("content")
        val total = r.long("total") ?: return null
        val from = (total - bytes).coerceAtLeast(0).toInt()
        val start = r.str("content").orEmpty().encodeToByteArray()
        val tail = read("blob_read") { put("id", id); put("offset", maxOf(from, start.size)); put("max_bytes", bytes * 2) }
        if (format == "text" && !tail.bool("eof")) return null
        val end = (if (from < start.size) start.decodeToString(from) else "") + (tail.str("data") ?: return null)
        // The first line is cut anywhere, even inside a character or a sequence.
        return if (from > 0) end.substringAfter('\n') else end
    }

    data class PeerClient(val id: String, val name: String, val kind: String?, val platform: String?, val app: String?)

    suspend fun clients(): List<PeerClient> = call("client.list").arr("clients").objects().mapNotNull { c ->
        val info = c.obj("info") ?: c
        val id = c.str("client_id") ?: return@mapNotNull null
        PeerClient(id, info.str("label") ?: info.str("name") ?: "Client", info.str("kind"), info.str("platform"), info.str("name"))
    }

    /** Asks another app, such as Rex on the Mac, to show a pane. */
    suspend fun handoff(clientId: String, sessionId: String, blockId: String, action: String, args: JsonObject?) = call("client.perform") {
        put("client_id", clientId)
        put("action", action)
        if (args != null) put("args", args)
        put("session_id", sessionId)
        put("block_id", blockId)
    }

    companion object {
        private fun shortLabel(label: String) = plainText(label).take(40).let { if (it.encodeToByteArray().size > 64) it.take(16) else it }

        fun blockArgs(sessionId: String, blockId: String, args: JsonObject? = null): JsonObject = buildJsonObject {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("args", args ?: JsonObject(emptyMap()))
        }
    }
}

enum class LabelKind { Session, Tab, Pane }

private fun JsonArray.firstString(): String? = (firstOrNull() as? kotlinx.serialization.json.JsonPrimitive)?.content
