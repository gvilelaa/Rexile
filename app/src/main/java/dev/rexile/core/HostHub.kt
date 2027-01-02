package dev.rexile.core

import android.os.SystemClock
import dev.rexile.data.Host
import dev.rexile.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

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

    internal suspend fun loadKeymap(conn: ControlConnection, from: Any? = null) {
        val o = offer() ?: return
        if (from != null && keys.value != null && keymapFrom == from to o) return
        if (mirror.defer { keys = true }) return
        runCatching { Keymap.parse(conn.call("client.keymap") { o.forEach { (k, v) -> put(k, v) } }) }.onSuccess {
            keys.value = it
            keymapFrom = from?.let { f -> f to o }
        }
    }

    /** A gesture can span several calls. An old gesture must never resume on a new connection. */
    internal class LinkToken
    internal fun currentLink(): LinkToken? = live.value?.token

    private val live = MutableStateFlow<Live?>(null)
    private val mirror = HostMirror(this, mutable, live, signalFlow, scope)

    /** Only subscribed detail sheets need to read fresh resume metadata. */
    val resumeChanges: SharedFlow<String> = mirror.resumeUpdates
    fun markAllRead() = mirror.markAllRead()
    fun markRead(blockId: String) = mirror.markRead(blockId)
    fun markUnread(blockId: String) = mirror.markUnread(blockId)
    suspend fun refreshPorts(sid: String, id: String) = mirror.refreshPorts(sid, id)
    internal suspend fun observeScreen(id: String, process: ProcessInfo, screen: String) = mirror.observeScreen(id, process, screen)
    @Volatile private var themeRead: Job? = null
    suspend fun awaitTheme() { themeRead?.join() }

    /** Waits until the layout of every session is known. */
    suspend fun awaitViews() { mirror.viewsRead?.join() }


    private var runner: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var reconnectToken: String? = null
    private var lastGood: Address? = null
    private val attached = HashSet<String>()
    private val attachLock = Mutex()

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
    var background: Boolean
        get() = mirror.background
        set(v) {
            if (host.enabled) { if (v) history.leave() else history.back() }
            val pending = mirror.look(away = v) ?: return
            if (unanswered) wake.trySend(Unit)
            mirror.flushSoon()
            val conn = live.value?.conn ?: return nudge()
            // A short app switch often already has fresh replies to the release of the terminal.
            if (!conn.recent()) checkUp() else conn.asked.trySend(Unit)
            for ((id, sid) in pending.droppedBlocks) scope.launch { mirror.recoverBlock(conn, sid, id, null) }
            if (pending.keys) scope.launch { loadKeymap(conn) }
            if (pending.list || pending.views.isNotEmpty() || pending.blocks) scope.launch { mirror.refreshSessions(conn, pending) }
        }

    /** Makes sure now that the connection still works, as after a change of network or a long sleep. */
    fun checkUp() {
        val conn = live.value?.conn ?: return nudge()
        hurry = true
        beat(conn)
    }

    private fun ControlConnection.recent() =
        askedAt == 0L && SystemClock.elapsedRealtime() - lastMessageMs < 20_000L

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
            val control = (if (background) 240_000L else 60_000L) - (SystemClock.elapsedRealtime() - conn.lastMessageMs)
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
            if (error.stops) throw error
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
                if (!background) awaitCancellation()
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
            if (e.stops) throw e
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
            if (e.stops) throw e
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
    @OptIn(ExperimentalCoroutinesApi::class)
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
                        if (e.stops) throw e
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
        mirror.begin()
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
        val layouts = launch(start = CoroutineStart.LAZY) { mirror.loadViews(conn, sessions, mine.keys) }
        mirror.viewsRead = layouts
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
        val pump = launch { for (e in conn.events) mirror.handle(conn, e, this@coroutineScope) }
        launch(Dispatchers.Default) { mirror.observe(l) }
        launch {
            layouts.join()
            if (!known) online()
            mirror.loadBlocks(conn)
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

    /** Blocks that present a terminal share the renderer methods under their own creator name. */
    internal fun renderer(id: String): String =
        mutable.value.findBlock(id)?.third?.takeIf { it.isTerminal }?.creator?.takeIf { it.isNotBlank() } ?: TERMINAL

    // ---- Calls ----

    internal suspend fun awaitLive(timeoutMs: Long = 20_000): Live =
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

    internal val apiRevision get() = live.value?.conn?.info?.apiRevision ?: 0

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
                (queue ?: TypeAhead(info).also { outbox[t.blockId] = it }).add(t, seen, SystemClock.elapsedRealtimeNanos())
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
            if (e.stops) throw e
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
            else queue.release(found.first, found.second, SystemClock.elapsedRealtimeNanos()).also { r -> r.send.forEach(conn::type) }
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

    internal suspend fun keepAttached(present: Set<String>) { attachLock.withLock { attached.retainAll(present) } }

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
                put("result", result ?: JsonNull)
            }
        }
    }

    /** Gives this device another name on the server, without a new connection. */
    fun setClientLabel(label: String) = post("client.set_label") { put("label", shortLabel(label)) }

    /** Where this app last moved the focus. The server doesn't say whose move it was. */
    @Volatile private var focusAsked: String? = null

    /** Whether the focus came to [blockId] because this app asked for it. Good for one answer. */
    internal fun ownFocus(blockId: String): Boolean = (focusAsked == blockId).also { if (it) focusAsked = null }

    suspend fun focusBlock(sessionId: String, blockId: String): JsonObject {
        focusAsked = blockId
        return call("session.focus_block") { put("session_id", sessionId); put("block_id", blockId) }
    }

    /**
     * The end of a terminal's screen and history, as escape sequences. The whole of it can be a megabyte, so what
     * lies further back than [bytes] stays on the server.
     */
    suspend fun previewEnd(sessionId: String, blockId: String, bytes: Int = 24_000, format: String = "vt"): String? =
        runCatching { readEnd(awaitLive().conn, renderer(blockId), sessionId, blockId, bytes, format) }.getOrNull()

    internal suspend fun readEnd(conn: ControlConnection, creator: String, sid: String, block: String, bytes: Int, format: String, active: Boolean = false, cursor: Boolean = false): String? {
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

    companion object {
        private fun shortLabel(label: String) = plainText(label).take(40).let { if (it.encodeToByteArray().size > 64) it.take(16) else it }

        fun blockArgs(sessionId: String, blockId: String, args: JsonObject? = null): JsonObject = buildJsonObject {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("args", args ?: JsonObject(emptyMap()))
        }
    }
}
