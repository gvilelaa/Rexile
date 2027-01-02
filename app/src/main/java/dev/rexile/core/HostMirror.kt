package dev.rexile.core

import android.os.SystemClock
import dev.rexile.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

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

internal class Observation(val sid: String, val settled: ProgramStatus?) {
    val readyAt = System.nanoTime() + 250_000_000L
}

/** A connection that is in use, with what goes on over it. */
internal class Live(val conn: ControlConnection, val route: Route) {
    val token = HostHub.LinkToken()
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
internal class BlockRead {
    @Volatile var removed = emptySet<String>()
}

/**
 * What a server has, as [HostState]: its layouts and what runs in each block. It reads both when a connection begins and
 * follows the events after that. [HostHub] keeps the connection itself.
 */
internal class HostMirror(
    private val hub: HostHub,
    private val mutable: MutableStateFlow<HostState>,
    private val live: StateFlow<Live?>,
    private val signalFlow: MutableSharedFlow<HubSignal>,
    private val scope: CoroutineScope,
) {
    private val refreshing = HashMap<Pair<ControlConnection, String?>, Boolean>()
    private val viewReads = Semaphore(REFRESH_LAYOUTS)
    private val blockReads = Semaphore(24)
    @Volatile var viewsRead: Job? = null

    /** While the app is away, only what's worth a notification matters. */
    @Volatile var background = false
        private set

    /** Says whether the app is away. On the way back it returns what has waited for someone to look. */
    fun look(away: Boolean): DeferredReads? = synchronized(refreshing) {
        background = away
        if (away) null else deferred.also { deferred = DeferredReads() }
    }

    /** A new connection reads everything again. What was still waiting to be shown comes first. */
    fun begin() = synchronized(later) {
        applyPending()
        synchronized(touched) { touched.clear() }
    }

    /** Looks at the screens of agents that don't say how they are, once each has come to rest. */
    suspend fun observe(l: Live) {
        val conn = l.conn
        for (block in l.observations) {
            // Agents can publish their state before their last draw. Let both arrive.
            val pending = l.queued[block] ?: continue
            delay((pending.readyAt - System.nanoTime()) / 1_000_000)
            val request = l.queued.remove(block) ?: continue
            val settled = request.settled
            val session = request.sid
            val info = mutable.value.blocks[block] ?: continue
            if (settled == null) {
                if (block in hub.visibleBlocks.value || !info.canObserveAgent) continue
            } else if (!info.openCodeAtRest || info.statuses[""] != settled || info.program.logo != "opencode") continue
            val screen = agentScreen(conn, session, block) ?: continue
            if (live.value !== l || settled == null && block in hub.visibleBlocks.value) continue
            val next = if (settled != null) AgentActivity.openCodeResult(screen) else info.fromScreen(screen)
            observeAgent(session, block, info, next)
        }
    }

    /** Reads the layouts that the first request didn't bring. */
    suspend fun loadViews(conn: ControlConnection, ids: List<String>, have: Set<String>) {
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
    suspend fun loadBlocks(conn: ControlConnection) = coroutineScope {
        val quiet = defer { blocks = true }
        val before = mutable.value
        val on = hub.visibleBlocks.value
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

    private suspend fun loadBlock(
        conn: ControlConnection, sessionId: String, id: String, statusOnly: Boolean = false,
        soon: Boolean = false, creator: String = hub.renderer(id), layout: SessionView? = null,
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
        val args = HostHub.blockArgs(sessionId, id)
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
                if (loaded.observed == null && id !in hub.visibleBlocks.value && !touched(id, "status")) {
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
    suspend fun observeScreen(id: String, process: ProcessInfo, screen: String) {
        val info = mutable.value.blocks[id] ?: return
        if (id !in hub.visibleBlocks.value || info.process != process || !info.canObserveAgent) return
        observeAgent(null, id, info, info.fromScreen(screen))
    }

    private suspend fun observeAgent(sid: String?, id: String, before: BlockInfo, next: ProgramStatus?) {
        val updated = before.observe(next)
        if (updated === before) return
        val changed = before.status?.state != updated.status?.state
        val alert = sid != null && id !in hub.visibleBlocks.value && next?.notable == true && changed
        synchronized(later) {
            if (mutable.value.blocks[id] !== before || live.value == null || sid == null && id !in hub.visibleBlocks.value) return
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

    fun flushSoon() {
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
    class DeferredReads(var list: Boolean = false) {
        val views = HashSet<String>()
        val droppedBlocks = mutableMapOf<String, String>()
        var blocks = false
        var keys = false
    }
    private var deferred = DeferredReads()

    fun defer(mark: DeferredReads.() -> Unit): Boolean = synchronized(refreshing) {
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

    val resumeUpdates = MutableSharedFlow<String>(extraBufferCapacity = 8)

    suspend fun handle(conn: ControlConnection, e: RexEvent, scope: CoroutineScope) {
        val p = e.payload
        // An oversized event is replaced in the sequence by event_dropped. Request new state,
        // never replay actions or infer a close from the absence of a payload.
        val dropped = e.type == "event_dropped"
        val type = if (dropped) p.str("event_type") else e.type
        when (type) {
            "hosts_changed" -> mutable.update { it.copy(hostsRevision = it.hostsRevision + 1) }
            "keymap_changed" -> scope.launch { hub.loadKeymap(conn) }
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
                if (type == "block_event" && id != null && p.str("creator_name") == hub.renderer(id)) {
                    val name = p.str("block_event_name")
                    scope.launch { recoverBlock(conn, sid, id, name) }
                } else refreshView(conn, sid, scope)
            }
        }
    }

    suspend fun recoverBlock(conn: ControlConnection, sid: String, id: String, name: String?) {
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
        if (!touched(id, "status") && now.needsAlertAfter(old) && id !in hub.visibleBlocks.value) {
            markUnread(id)
            signalFlow.emit(HubSignal.Status(sid, id, now))
        }
    }

    /** Look up ports on demand. A host may already have listeners before this client connects. */
    suspend fun refreshPorts(sid: String, id: String) {
        val conn = hub.awaitLive().conn
        synchronized(touched) { touched[id]?.remove("ports") }
        val r = conn.call("$TERMINAL.ports", HostHub.blockArgs(sid, id))
        val ports = r.listeningPorts()
        if (live.value?.conn === conn && mutable.value.findBlock(id) != null) {
            editBlock(id) { if (touched(id, "ports")) it else it.copy(ports = ports) }
        }
    }

    private suspend fun blockEvent(sessionId: String, e: JsonObject) {
        val id = e.str("block_id") ?: return
        if (e.str("creator_name") != TERMINAL && e.str("creator_name") != hub.renderer(id)) return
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
                        if (id !in hub.visibleBlocks.value) live.value?.inspect(sessionId, id)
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
                if (changed && (report == null || report.paused) && id !in hub.visibleBlocks.value) live.value?.inspect(sessionId, id)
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
                if (switched && agent && !background && id !in hub.visibleBlocks.value) live.value?.inspect(sessionId, id)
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
                editBlock(id) { it.copy(statuses = it.statuses + (st.id to st), observed = null, unread = if (id in hub.visibleBlocks.value) false else if (own) notable else it.unread) }
                if (st.id.isEmpty() && st.app == "opencode" && st.state == ActivityState.Idle &&
                    previous?.statuses?.get("")?.let { it.app == "opencode" && it.state == ActivityState.Working } == true) {
                    live.value?.inspect(sessionId, id, st)
                }
                if (own && notable) signalFlow.emit(HubSignal.Status(sessionId, id, st))
            }
            "program_status_removed" -> {
                touch(id, "status")
                val gone = p.arr("ids").mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
                live.value?.reading?.get(id)?.let { it.removed += gone }
                editBlock(id) { it.copy(statuses = it.statuses - gone, observed = if ("" in gone) null else it.observed) }
            }
            "clipboard_written" -> signalFlow.emit(HubSignal.Clipboard(id, sessionId, p.str("text"), p.long("id")))
            "desktop_notification" -> {
                if (mutable.value.blocks[id]?.canObserveAgent == true && id !in hub.visibleBlocks.value) live.value?.inspect(sessionId, id)
                signalFlow.emit(HubSignal.Notification(sessionId, id, plainText(p.str("title").orEmpty()), plainText(p.str("body").orEmpty())))
            }
        }
    }

    suspend fun refreshSessions(conn: ControlConnection, pending: DeferredReads = DeferredReads(list = true)) {
        val changed = pending.views
        if (pending.list) {
            val ids = runCatching { conn.call("session.list") }.getOrNull()?.arr("sessions")?.objects()?.mapNotNull { it.str("session_id") } ?: return
            if (live.value?.conn !== conn) return
            val present = ids.toHashSet()
            hub.keepAttached(present)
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

    private suspend fun agentScreen(conn: ControlConnection, sid: String, id: String): String? = blockReads.withPermit {
        runCatching { hub.readEnd(conn, TERMINAL, sid, id, 6_000, "text", active = true) }.getOrNull()
    }
}
