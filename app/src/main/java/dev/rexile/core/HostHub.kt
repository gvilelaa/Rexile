package dev.rexile.core

import dev.rexile.data.Host
import dev.rexile.net.Address
import dev.rexile.net.Route
import dev.rexile.net.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/** A short outage gets two more attempts. After that wait for an explicit retry. */
internal fun reconnectDelay(attempt: Int, fatal: Boolean, background: Boolean): Long? = when {
    fatal || attempt >= 3 -> null
    attempt == 1 -> if (background) 5_000L else 2_000L
    else -> if (background) 30_000L else 10_000L
}

enum class LinkState { Off, Connecting, Online, Reconnecting, Failed }

data class HostState(
    val link: LinkState = LinkState.Off,
    val error: String? = null,
    val route: String? = null,
    val serverVersion: String? = null,
    val serverHostId: String? = null,
    val order: List<String> = emptyList(),
    val views: Map<String, SessionView> = emptyMap(),
    val blocks: Map<String, BlockInfo> = emptyMap(),
    val connectedAt: Long = 0,
    val drops: Int = 0,
) {
    val sessions: List<SessionView> get() = order.mapNotNull(views::get)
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
) {
    @Volatile var host: Host = host
        private set

    private val mutable = MutableStateFlow(HostState())
    val state: StateFlow<HostState> = mutable
    private val signalFlow = MutableSharedFlow<HubSignal>(extraBufferCapacity = 64)
    val signals: SharedFlow<HubSignal> = signalFlow

    /** What each key does here, once the server has worked it out from its config file. */
    private val keys = MutableStateFlow<Keymap?>(null)
    val keymap: StateFlow<Keymap?> = keys

    private suspend fun loadKeymap(conn: ControlConnection) {
        val o = offer() ?: return
        runCatching { Keymap.parse(conn.call("client.keymap") { o.forEach { (k, v) -> put(k, v) } }) }.onSuccess { keys.value = it }
    }

    private class Live(val conn: ControlConnection, val route: Route)

    private val live = MutableStateFlow<Live?>(null)
    @Volatile private var themeRead: Job? = null
    suspend fun awaitTheme() { themeRead?.join() }

    private var runner: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var reconnectToken: String? = null
    private var lastGood: Address? = null
    private val attached = HashSet<String>()
    private val attachLock = Mutex()
    private val refreshing = HashSet<String>()
    private val blockReads = Semaphore(12)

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
            if (runner != null) restart()
        }
    }

    @Volatile var background = false

    fun start() {
        if (runner?.isActive == true) return
        runner = scope.launch { run() }
    }

    /** Leaves the server. A clean stop ends the client there; otherwise it's held for a minute. */
    fun stop(clean: Boolean) {
        val job = runner ?: return
        runner = null
        val l = live.value
        live.value = null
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
        mutable.update { it.copy(error = null) }
        start()
    }

    /** Skips the current backoff, such as when the network came back. */
    fun nudge() {
        if (state.value.link == LinkState.Reconnecting) wake.trySend(Unit)
    }

    private suspend fun run() {
        var attempt = 0
        while (true) {
            wake.tryReceive()
            mutable.update { it.copy(link = if (it.views.isEmpty() && it.connectedAt == 0L) LinkState.Connecting else LinkState.Reconnecting) }
            val started = System.currentTimeMillis()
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
            val connectedAt = mutable.value.connectedAt
            if (connectedAt >= started && System.currentTimeMillis() - connectedAt > 20_000) attempt = 0
            attempt++
            val fatal = error is RexException && error.code == "forbidden"
            val wait = reconnectDelay(attempt, fatal, background)
            mutable.update {
                it.copy(
                    link = if (wait == null) LinkState.Failed else LinkState.Reconnecting,
                    error = readable(error), route = null, drops = it.drops + 1,
                )
            }
            if (wait == null) kotlinx.coroutines.awaitCancellation()
            withTimeoutOrNull(wait) { wake.receive() }
        }
    }

    private fun readable(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "Can't find ${host.name}. If it's on a tailnet, turn on Tailscale."
        is java.net.ConnectException, is java.net.NoRouteToHostException -> "Nothing answered at that address."
        is java.net.SocketTimeoutException, is kotlinx.coroutines.TimeoutCancellationException -> "The server took too long to answer."
        is javax.net.ssl.SSLException -> "The server's certificate isn't valid for that address."
        else -> e.message ?: e.javaClass.simpleName
    }

    /** Connects, stays until the connection ends, and returns why it did. */
    private suspend fun session(): Throwable {
        val all = router.candidates(host)
        if (all.isEmpty()) return IllegalArgumentException("This host has no address.")
        val ordered = listOfNotNull(lastGood) + all.filter { it != lastGood }
        var firstError: Throwable? = null
        for (address in ordered) {
            var route: Route? = null
            try {
                route = router.open(host, address)
                val conn = ControlConnection.open(route.url, route.http, clientInfo(), reconnectToken)
                lastGood = address
                val mine = Live(conn, route)
                try {
                    return serve(mine)
                } finally {
                    // Only this connection's. A quick restart may already have set up the next one.
                    live.compareAndSet(mine, null)
                    conn.close(clean = false)
                }
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                firstError = firstError ?: e
            } catch (e: Throwable) {
                // The first address says the most: later ones are usually guesses.
                firstError = firstError ?: e
                if (e is RexException && e.code == "forbidden") return e
            } finally {
                route?.close()
            }
        }
        return firstError ?: IllegalStateException("Couldn't connect.")
    }

    private suspend fun serve(l: Live): Throwable = coroutineScope {
        val conn = l.conn
        if (!conn.info.resumed) attachLock.withLock { attached.clear() }
        reconnectToken = conn.info.reconnectToken ?: reconnectToken
        val boot = conn.call("session.bootstrap") {
            put("event_scope", "all")
            putJsonArray("attach_session_ids") { attached.forEach { add(it) } }
        }
        val status = boot.obj("server_status")
        val sessions = boot.obj("attach_all")?.arr("sessions")?.objects().orEmpty().mapNotNull { it.str("session_id") }
        mutable.update { it.copy(serverHostId = status?.str("host_id"), route = l.route.description) }
        loadAll(conn, sessions)
        themeRead = launch {
            try {
                initialTheme(this@HostHub)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An unavailable terminal should never prevent the host from connecting.
            }
        }
        live.value = l
        mutable.update { it.copy(link = LinkState.Online, error = null, connectedAt = System.currentTimeMillis()) }
        launch { runCatching { conn.call("server.version") }.getOrNull()?.let { v -> mutable.update { it.copy(serverVersion = v.str("rex_version") ?: v.str("version")) } } }
        launch { loadKeymap(conn) }
        val pump = launch { for (e in conn.events) handle(conn, e, this@coroutineScope) }
        val reason = conn.closed.await()
        pump.cancel()
        coroutineContextCancelChildren()
        reason
    }

    private fun CoroutineScope.coroutineContextCancelChildren() = coroutineContext[Job]?.children?.forEach { it.cancel() }

    private suspend fun loadAll(conn: ControlConnection, ids: List<String>) = coroutineScope {
        val views = ids.map { id -> async { runCatching { parseSessionView(conn.call("session.view") { put("session_id", id) }) }.getOrNull() } }.awaitAll().filterNotNull()
        mutable.update { s ->
            val present = views.flatMap { it.tabs }.flatMap { it.panes }.map { it.blockId }.toSet()
            s.copy(order = ids, views = views.associateBy { it.id }, blocks = s.blocks.filterKeys { it in present })
        }
        // During bootstrap the event pump hasn't started. Publish once, avoiding
        // a copy of the full map and a screen update for every individual pane.
        val before = mutable.value.blocks
        val requests = views.flatMap { v ->
            v.tabs.flatMap { it.panes }.filter { it.isTerminal }.map { pane ->
                async { readBlock(conn, v.id, pane.blockId, before[pane.blockId] ?: BlockInfo()) }
            }
        }
        val loaded = requests.awaitAll().associate { (id, info) -> id to info }
        mutable.update { state ->
            state.copy(blocks = loaded.mapValues { (id, info) ->
                if (info.unread && state.blocks[id]?.unread == false) info.copy(unread = false) else info
            })
        }
        // A live connection may have missed the transition while the network was down.
        if (background) for (v in views) for (tab in v.tabs) for (pane in tab.panes) {
            val id = pane.blockId
            val old = before[id] ?: continue
            val current = loaded[id]?.status ?: continue
            if (current.needsAlertAfter(old.statuses[current.id])) {
                editBlock(id) { it.copy(unread = true) }
                signalFlow.emit(HubSignal.Status(v.id, id, current))
            }
        }
    }

    private suspend fun readBlock(conn: ControlConnection, sessionId: String, id: String, old: BlockInfo): Pair<String, BlockInfo> = coroutineScope {
        val args = blockArgs(sessionId, id)
        fun get(method: String) = async {
            blockReads.withPermit { runCatching { conn.call("$TERMINAL.$method", args) }.getOrNull() }
        }
        val process = get("process")
        val title = get("title")
        val status = get("program_status")
        val pr = process.await()
        id to old.copy(
            process = (pr?.obj("foreground") ?: pr?.obj("child"))?.let(::parseProcess) ?: old.process,
            home = pr?.str("home") ?: old.home,
            title = title.await()?.str("title")?.let(::plainText) ?: old.title,
            exited = pr?.obj("last_exit") != null && pr.obj("child") == null,
            statuses = status.await()?.arr("records")?.objects()?.map(::parseProgramStatus)?.associateBy { it.id } ?: old.statuses,
        )
    }

    private fun editBlock(id: String, f: (BlockInfo) -> BlockInfo) =
        mutable.update { state ->
            val old = state.blocks[id]
            val next = f(old ?: BlockInfo())
            if (next == old) state else state.copy(blocks = state.blocks + (id to next))
        }

    fun markRead(blockId: String) {
        if (mutable.value.blocks[blockId]?.unread == true) editBlock(blockId) { it.copy(unread = false) }
    }

    fun markUnread(blockId: String) {
        if (mutable.value.blocks[blockId]?.unread == false) editBlock(blockId) { it.copy(unread = true) }
    }

    private suspend fun handle(conn: ControlConnection, e: RexEvent, scope: CoroutineScope) {
        val p = e.payload
        when (e.type) {
            "keymap_changed" -> scope.launch { loadKeymap(conn) }
            "session_created", "session_destroyed", "session_moved" -> scope.launch { refreshSessions(conn) }
            "session_event" -> {
                val sid = p.str("session_id") ?: return
                val ev = p.obj("event") ?: return
                val body = ev.obj("payload") ?: JsonObject(emptyMap())
                when (ev.str("type")) {
                    "session_view_changed" -> if ((body.long("revision") ?: Long.MAX_VALUE) > (mutable.value.views[sid]?.revision ?: -1)) refreshView(conn, sid, scope)
                    "session_label_changed", "window_label_changed", "block_owner_changed" -> refreshView(conn, sid, scope)
                    "block_closed" -> body.str("block_id")?.let { id -> mutable.update { it.copy(blocks = it.blocks - id) } }
                    "block_event" -> blockEvent(sid, body)
                }
            }
            "client_perform_requested" -> signalFlow.emit(
                HubSignal.Perform(
                    p.str("call_id") ?: return, p.str("action").orEmpty(), p.obj("args"), p.str("session_id"), p.str("block_id"),
                    p.obj("requester")?.let { r -> r.obj("info")?.str("label") ?: r.obj("principal")?.str("display") } ?: "Another client",
                ),
            )
            "client_prompt_requested" -> signalFlow.emit(HubSignal.Prompt(p.str("call_id") ?: return, p.obj("prompt") ?: return, p.long("timeout_ms") ?: 60_000, p.str("action")))
            "client_prompt_ended" -> signalFlow.emit(HubSignal.PromptEnded(p.str("call_id") ?: return))
        }
    }

    private suspend fun blockEvent(sessionId: String, e: JsonObject) {
        if (e.str("creator_name") != TERMINAL) return
        val id = e.str("block_id") ?: return
        val p = e.obj("payload") ?: JsonObject(emptyMap())
        when (e.str("name")) {
            "title_changed" -> editBlock(id) { it.copy(title = p.str("title")?.let(::plainText)) }
            "progress_report" -> editBlock(id) { it.copy(report = parseProgress(p)) }
            "pwd_changed" -> editBlock(id) { it.copy(pwd = p.str("pwd")) }
            "process_changed" -> p.obj("foreground")?.let { f -> editBlock(id) { it.copy(process = parseProcess(f)) } }
            "child_exited" -> editBlock(id) { it.copy(exited = true, report = null) }
            "ports_changed" -> editBlock(id) { b -> b.copy(ports = p.arr("ports").objects().mapNotNull { it.int("port") }.distinct()) }
            "program_status_changed" -> {
                val st = parseProgramStatus(p.obj("record") ?: return).copy(id = p.str("id").orEmpty())
                val notable = st.notable
                val previous = mutable.value.blocks[id]
                editBlock(id) { it.copy(statuses = it.statuses + (st.id to st), unread = if (id in visibleBlocks.value) false else notable) }
                if (notable && (previous?.unread != true || previous.statuses[st.id] != st)) signalFlow.emit(HubSignal.Status(sessionId, id, st))
            }
            "program_status_removed" -> {
                val gone = p.arr("ids").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.toSet()
                editBlock(id) { it.copy(statuses = it.statuses - gone) }
            }
            "clipboard_written" -> signalFlow.emit(HubSignal.Clipboard(id, sessionId, p.str("text"), p.long("id")))
            "desktop_notification" -> signalFlow.emit(HubSignal.Notification(sessionId, id, plainText(p.str("title").orEmpty()), plainText(p.str("body").orEmpty())))
        }
    }

    private suspend fun refreshSessions(conn: ControlConnection) {
        val ids = runCatching { conn.call("session.list") }.getOrNull()?.arr("sessions")?.objects()?.mapNotNull { it.str("session_id") } ?: return
        mutable.update { s -> s.copy(order = ids, views = s.views.filterKeys { it in ids }) }
        for (id in ids) if (id !in mutable.value.views) fetchView(conn, id)
    }

    /** Coalesces a burst of layout changes into one or two reads. */
    private fun refreshView(conn: ControlConnection, id: String, scope: CoroutineScope) {
        synchronized(refreshing) { if (!refreshing.add(id)) return }
        scope.launch {
            try {
                delay(40)
            } finally {
                synchronized(refreshing) { refreshing.remove(id) }
            }
            fetchView(conn, id)
        }
    }

    private suspend fun fetchView(conn: ControlConnection, id: String) {
        val v = runCatching { parseSessionView(conn.call("session.view") { put("session_id", id) }) }.getOrNull() ?: return
        mutable.update { s ->
            if ((s.views[id]?.revision ?: -1) > v.revision) s else s.copy(views = s.views + (id to v), order = if (id in s.order) s.order else s.order + id)
        }
        coroutineScope {
            for (tab in v.tabs) for (pane in tab.panes) {
                if (!pane.isTerminal || pane.blockId in mutable.value.blocks) continue
                launch {
                    val (id, info) = readBlock(conn, v.id, pane.blockId, BlockInfo())
                    editBlock(id) { current ->
                        info.copy(
                            title = current.title ?: info.title,
                            process = current.process ?: info.process,
                            statuses = info.statuses + current.statuses,
                            unread = current.unread, pwd = current.pwd, ports = current.ports,
                            exited = current.exited || info.exited,
                        )
                    }
                }
            }
        }
    }

    // ---- Calls ----

    private suspend fun awaitLive(timeoutMs: Long = 20_000): Live =
        withTimeoutOrNull(timeoutMs) { live.first { it != null } } ?: throw RexException("offline", "${host.name} isn't connected.")

    suspend fun route(): Route = awaitLive().route

    suspend fun call(method: String, timeoutMs: Long = 15_000, build: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        awaitLive().conn.call(method, timeoutMs, build)

    suspend fun terminal(sessionId: String, blockId: String, method: String, timeoutMs: Long = 15_000, args: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        call("$TERMINAL.$method", timeoutMs) {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("args", args)
        }

    /** Sends without waiting, and keeps the order of calls. Typing goes this way. False when offline. */
    fun post(method: String, build: JsonObjectBuilder.() -> Unit): Boolean {
        val conn = live.value?.conn ?: return false
        conn.send(method, buildJsonObject(build))
        return true
    }

    /** Data streams and ownership need a real attachment, which attach_all isn't. */
    suspend fun ensureAttached(sessionId: String) {
        // Bootstrap itself needs attachLock before it can publish the live connection.
        val connection = awaitLive()
        attachLock.withLock {
            if (live.value !== connection) throw RexException("offline", "The connection changed.")
            if (sessionId !in attached) {
                connection.conn.call("session.attach") { put("session_id", sessionId) }
                attached += sessionId
            }
        }
    }

    suspend fun ticket(sessionId: String, blockId: String, ref: String, protocol: String): String = call("data.connect") {
        put("session_id", sessionId)
        put("block_id", blockId)
        put("data_ref_id", ref)
        put("subprotocol", protocol)
    }.str("ticket") ?: throw RexException("internal", "The server gave no ticket.")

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

    suspend fun closePane(sessionId: String, blockId: String) = call("block.close") {
        put("session_id", sessionId)
        put("block_id", blockId)
        put("undoable", true)
    }

    suspend fun closeTab(sessionId: String, tabId: String) = call("session.close_window") {
        put("session_id", sessionId)
        put("window_id", tabId)
        put("undoable", true)
    }

    suspend fun closeSession(sessionId: String) = call("session.destroy") {
        put("session_id", sessionId)
        put("undoable", true)
    }

    /** Where something came back to. Either ID may be missing, as in a session without tabs. */
    data class Reopened(val sessionId: String?, val blockId: String?)

    suspend fun undoClose(): Reopened = call("client.undo_close").let { Reopened(it.str("session_id"), it.str("block_id")) }

    /** Another server that this one's list names, for a person to add here. */
    data class ListedHost(val label: String, val endpoints: List<String>, val hostId: String?)

    suspend fun listedHosts(): List<ListedHost> = call("hosts.list").arr("hosts").objects().map { h ->
        ListedHost(h.str("label").orEmpty(), h.arr("endpoints").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }, h.str("host_id"))
    }

    /** Gives this device another name on the server, without a new connection. */
    fun setClientLabel(label: String) = post("client.set_label") { put("label", plainText(label).take(40).let { if (it.encodeToByteArray().size > 64) it.take(16) else it }) }

    suspend fun setLabel(kind: LabelKind, sessionId: String, id: String, label: String) = when (kind) {
        LabelKind.Session -> call("session.set_label") { put("session_id", sessionId); put("label", label) }
        LabelKind.Tab -> call("session.set_window_label") { put("session_id", sessionId); put("window_id", id); put("label", label) }
        LabelKind.Pane -> call("session.set_block_label") { put("session_id", sessionId); put("block_id", id); put("label", label) }
    }

    suspend fun focusBlock(sessionId: String, blockId: String) = call("session.focus_block") { put("session_id", sessionId); put("block_id", blockId) }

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
        putJsonArray("bounds") { listOf(b.x, b.y, b.w, b.h).forEach { add(it) } }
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
        }.arr("block_ids").firstString() ?: throw RexException("internal", "The server made no tab.")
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

    data class DirEntry(val name: String, val file: Boolean)
    class Listing(val path: String, val home: String, val status: String, val entries: List<DirEntry>)

    /** Folders, and optionally files, as a program in the terminal sees them. */
    suspend fun listDir(sessionId: String, blockId: String, path: String, files: Boolean): Listing {
        val r = terminal(sessionId, blockId, "list_dir") {
            put("path", path)
            put("files", files)
            put("limit", 600)
        }
        return Listing(r.str("path").orEmpty(), r.str("home").orEmpty(), r.str("status").orEmpty(), r.arr("entries").objects().map { DirEntry(it.str("name").orEmpty(), it.bool("file")) })
    }

    suspend fun moveSession(sessionId: String, before: String?) =
        call("session.move") { put("session_id", sessionId); if (before != null) put("before_session_id", before) }

    suspend fun moveTab(sessionId: String, tabId: String, before: String?) =
        call("session.move_window") { put("session_id", sessionId); put("window_id", tabId); if (before != null) put("before_window_id", before) }

    suspend fun transferTab(sessionId: String, tabId: String, to: String) =
        call("session.transfer_window") { put("session_id", sessionId); put("window_id", tabId); put("to_session_id", to) }

    /** The screen as escape sequences, for previews of terminals that aren't open. */
    suspend fun preview(sessionId: String, blockId: String): String? =
        runCatching { terminal(sessionId, blockId, "format") { put("format", "vt") }.str("content") }.getOrNull()

    data class PeerClient(val id: String, val name: String, val kind: String?, val platform: String?)

    suspend fun clients(): List<PeerClient> = call("client.list").arr("clients").objects().mapNotNull { c ->
        val info = c.obj("info") ?: c
        val id = c.str("client_id") ?: return@mapNotNull null
        PeerClient(id, info.str("label") ?: info.str("name") ?: "Client", info.str("kind"), info.str("platform"))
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
        fun blockArgs(sessionId: String, blockId: String, args: JsonObject? = null): JsonObject = buildJsonObject {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("args", args ?: JsonObject(emptyMap()))
        }
    }
}

enum class LabelKind { Session, Tab, Pane }

private fun JsonArray.firstString(): String? = (firstOrNull() as? kotlinx.serialization.json.JsonPrimitive)?.content
