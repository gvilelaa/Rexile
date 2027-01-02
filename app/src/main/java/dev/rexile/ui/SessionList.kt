package dev.rexile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.data.HostIcon
import dev.rexile.data.Settings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

fun HostIcon.vector(): ImageVector = when (this) {
    HostIcon.Desktop -> Glyphs.Desktop
    HostIcon.Laptop -> Glyphs.Laptop
    HostIcon.Server -> Glyphs.Server
    HostIcon.Cloud -> Glyphs.Cloud
    HostIcon.Terminal -> Glyphs.Terminal
}

internal val generatedLabel = Regex("Window [0-9a-f]{8}")

internal enum class Show(val label: String) {
    All("All"), Unread("Unread"), Waiting("Waiting on you"), Working("Working"), Failed("Failed"), Done("Done"), Idle("Idle"), Pinned("Pinned");

    fun accepts(row: TabRow, pinned: Boolean): Boolean = when (this) {
        All -> true
        Unread -> row.unread
        Pinned -> pinned
        Idle -> row.state == ActivityState.Idle && row.isAgent
        else -> row.status != null && groupOf(row.state) == this
    }
}

/** What one row of the list shows: a tab, summed up by the pane that matters most. */
@androidx.compose.runtime.Immutable
class TabRow(val tab: Tab, st: HostState, private val generated: Boolean, private val onlyPane: String? = null) {
    private val infos = (if (onlyPane == null) tab.panes else tab.panes.filter { onlyPane == it.blockId }).map { it to st.blocks[it.blockId] }
    private val lead = infos.maxByOrNull { it.second?.status?.state?.priority?.coerceAtLeast(1) ?: 0 }
        ?.takeIf { it.second?.status != null } ?: infos.firstOrNull { it.first.blockId == tab.focusedBlock } ?: infos.firstOrNull()
    val pane = lead?.first
    val info = lead?.second
    val program = Programs.find(info)
    val others = infos.mapNotNull { if (it.first !== pane) Programs.find(it.second) else null }
    val status = info?.status
    val isAgent get() = status != null || program.agent && info?.exited == false
    val unread = infos.any { it.second?.unread == true }
    val state get() = status?.state ?: ActivityState.Idle

    /** Rex labels an unnamed tab "Window 1a2b3c4d", which says nothing to a person. */
    private val named = tab.label.takeIf { it.isNotBlank() && !generatedLabel.matches(it) }
    /** An agent names its terminal after the task, which is no shell title, so it shows either way. */
    private val said = info?.title?.takeIf { !generated || program.agent }?.let(::withoutMark)?.ifBlank { null }
    private val split = onlyPane != null && tab.panes.size > 1

    /** The name someone or something gave this, if any did. */
    private val blockName = pane?.label?.takeUnless { it.isBlank() || it == "shell" || it == "terminal" || it == pane.creator }
    val heading: String? = (if (split) status?.title else named) ?: pane?.displayName ?: blockName ?: said
    val title: String = heading ?: folder(info) ?: program.name.ifEmpty { "Terminal" }
    val detail: String = info?.cwd.orEmpty()

    /** What tells most about it: what an agent asks, does or answered, then what's in a split, and otherwise where it is. */
    val says: String = when {
        state == ActivityState.Blocked || state == ActivityState.Error -> status?.message ?: status?.title?.takeIf { it != title } ?: activityLabel(state, status?.kind)
        status?.message != null -> status.message
        state == ActivityState.Working -> listOf("Working", detail).filter { it.isNotEmpty() }.joinToString(" · ")
        others.isNotEmpty() -> (listOf(program) + others).map { it.name.ifEmpty { "Terminal" } }.distinct().joinToString(" · ")
        detail.isNotEmpty() && detail == title -> info?.process?.name?.ifBlank { null } ?: program.name
        else -> detail
    }

    /** Host snapshots share unmodified tabs and blocks. Check every pane, including those behind the lead. */
    internal fun unchanged(current: Tab, state: HostState): Boolean {
        if (tab !== current || onlyPane != null) return false
        for (i in infos.indices) {
            val (pane, info) = infos[i]
            if (state.blocks[pane.blockId] !== info) return false
        }
        return true
    }

    override fun equals(other: Any?) = this === other || other is TabRow && other.tab == tab && other.infos == infos && other.generated == generated
    override fun hashCode() = tab.hashCode() * 31 + infos.hashCode()

    /** All the words have to describe the same pane. A session, a program and a folder can each match a word. */
    internal fun matches(words: List<String>, session: String, host: String): Boolean = words.all { word ->
        fun String?.has() = this?.contains(word, ignoreCase = true) == true
        title.has() || detail.has() || session.has() || host.has() || program.name.has() || tab.label.has() ||
            status?.message.has() || status?.title.has() || status?.app.has() || info?.title.has() ||
            pane?.label.has() || info?.process?.name.has() || info?.process?.cwd.has()
    }

    /** When the visible lead doesn't match, open the split that actually did. Keep the whole tab for tab actions. */
    internal fun matchingPane(st: HostState, words: List<String>, session: String, host: String, show: Show, pinned: Boolean): TabRow? {
        if (show == Show.Pinned && !pinned || show == Show.Unread && !unread) return null
        if (show.accepts(this, pinned) && (show != Show.Unread || info?.unread == true) && matches(words, session, host)) return this
        if (tab.panes.size <= 1) return null
        for (other in tab.panes) {
            if (other == pane) continue
            val row = TabRow(tab, st, generated, other.blockId)
            if (show.accepts(row, pinned) && row.matches(words, session, host)) return row
        }
        return null
    }
}

/** What tells one idle shell from another. */
private fun folder(info: BlockInfo?): String? =
    info?.cwd?.takeIf { Programs.find(info) == Programs.shell }?.let { it.trimEnd('/').substringAfterLast('/').ifEmpty { "/" } }

@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    VisibleEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000)
        }
    }
    return now
}

internal data class SessionRows(val hub: HostHub, val state: HostState, val sessions: List<Pair<SessionView, List<TabRow>>>)

/** Keep only the last set of rows for this host. A title or progress update normally changes one tab. */
internal class RowCache(private val generated: Boolean) {
    private val last = HashMap<String, List<TabRow>>()

    fun rows(state: HostState): List<Pair<SessionView, List<TabRow>>> {
        last.keys.retainAll(state.views.keys)
        return state.sessions.map { session ->
            val tabs = session.tabs
            val before = last[session.id].orEmpty()
            val rows = if (before.size == tabs.size && tabs.indices.all { before[it].unchanged(tabs[it], state) }) {
                before
            } else tabs.mapIndexed { i, tab ->
                before.getOrNull(i)?.takeIf { it.unchanged(tab, state) } ?: TabRow(tab, state, generated)
            }
            last[session.id] = rows
            session to rows
        }
    }
}

@Composable
internal fun rememberRows(hubs: List<HostHub>, generated: Boolean): List<SessionRows> = hubs.map { hub ->
    key(hub) {
        val state by hub.state.collectAsStateWithLifecycle()
        val cache = remember(generated) { RowCache(generated) }
        remember(state, cache) { SessionRows(hub, state, cache.rows(state)) }
    }
}

internal fun into(s: SessionView) = "New tab in ${s.label.ifEmpty { "this session" }}"

/** One line of the list. Each is an item of its own, so that it can move by itself and only the ones in sight are made. */
@androidx.compose.runtime.Immutable
internal sealed interface Line {
    val key: String

    data class Pins(val tabs: List<QuickTab>) : Line { override val key get() = "pins" }
    data class Waiting(val ask: Ask, val open: Boolean) : Line { override val key get() = ask.key }
    data class MoreWaiting(val n: Int) : Line { override val key get() = "more" }
    data class Host(val hub: HostHub, val st: HostState) : Line { override val key get() = "h:${hub.host.id}" }
    data class Loading(val hub: HostHub) : Line { override val key get() = "l:${hub.host.id}" }
    data class Stale(val hub: HostHub, val st: HostState) : Line { override val key get() = "o:${hub.host.id}" }
    data class Empty(val hub: HostHub, val st: HostState, val small: Boolean) : Line { override val key get() = "e:${hub.host.id}" }
    data class Group(val show: Show, val number: Int, val collapsed: Boolean) : Line { override val key get() = "g:${show.name}" }

    /** Two hosts can lead to the same server, so a session's ID alone may repeat. */
    data class Session(val hub: HostHub, val s: SessionView, val order: List<String>, val collapsed: Boolean, val calls: Boolean, val folder: String?, val tabs: Int) : Line { override val key get() = home(hub, s) }
    data class NoTabs(val hub: HostHub, val s: SessionView) : Line { override val key get() = "n:${hub.host.id}:${s.id}"; val home get() = home(hub, s) }

    /** With [under] it's in a group of agents and says which session it's from. Without, it has a [home] that takes new tabs. */
    data class Row(override val key: String, val hub: HostHub, val s: SessionView, val row: TabRow, val under: String?, val first: Boolean, val last: Boolean, val folder: String?, val stale: Boolean, val wholeTab: Boolean = under == null) : Line {
        val home get() = if (under == null) home(hub, s) else null
    }
    data class Nothing(val title: String, val text: String?) : Line { override val key get() = "none" }

    companion object {
        fun home(hub: HostHub, s: SessionView) = "s:${hub.host.id}:${s.id}"
        fun tab(hub: HostHub, id: String) = "t:${hub.host.id}:$id"
    }
}

internal fun toggle(c: Controller, key: String) = c.graph.store.updateSettings { it.copy(collapsed = if (key in it.collapsed) it.collapsed - key else it.collapsed + key) }

/** Out of reach for so long that what's known of it may no longer be true. */
internal val HostState.stale get() = views.isNotEmpty() && (link == LinkState.Failed || link == LinkState.Off)

/** What to say of a host that has nothing to list. */
private fun without(hub: HostHub, st: HostState, several: Boolean): Line? = when {
    st.views.isNotEmpty() -> null
    st.link == LinkState.Connecting || st.link == LinkState.Reconnecting && st.error == null -> Line.Loading(hub)
    else -> Line.Empty(hub, st, several)
}

private val wordBreak = Regex("""[\s\p{Z}]+""")
internal fun searchWords(query: String): List<String> = if (query.isBlank()) emptyList() else query.trim().split(wordBreak).distinct()

private fun nothing(find: Finder, otherwise: String, more: String?) = when {
    find.query.isNotBlank() -> Line.Nothing("No matches", "Try another tab, host, folder or program name.")
    find.show == Show.Unread -> Line.Nothing("All caught up", "New activity in tabs you’re away from will appear here.")
    find.show == Show.Pinned -> Line.Nothing("No pinned tabs here", "Hold a tab and choose “Pin tab” to keep it within reach.")
    find.show == Show.Waiting -> Line.Nothing("No one needs you right now", "Questions from agents will appear here.")
    find.show == Show.Failed -> Line.Nothing("No failures", null)
    find.show == Show.Working -> Line.Nothing("Nothing working right now", null)
    find.show == Show.Idle -> Line.Nothing("No idle agents", null)
    find.show == Show.Done -> Line.Nothing("Nothing finished yet", null)
    else -> Line.Nothing(otherwise, more)
}

internal fun bySession(states: List<SessionRows>, settings: Settings, find: Finder, several: Boolean): List<Line> = buildList {
    val filtered = !find.plain || find.searching
    val words = searchWords(find.query)
    var any = false
    for ((hub, st, sessions) in states) {
        if (find.host != null && hub.host.id != find.host) continue
        val here = size
        if (st.stale && !filtered) add(Line.Stale(hub, st))
        if (!filtered) without(hub, st, several)?.let { add(it) }
        for ((s, tabs) in sessions) {
            val rows = if (find.plain) tabs else tabs.mapNotNull {
                it.matchingPane(st, words, s.label, hub.host.name, find.show, settings.isPinned(hub.host.id, it.tab.id))
            }
            if (rows.isEmpty() && filtered) continue
            any = true
            if (filtered) {
                // Search results are flat so even a phone above the IME has room for the first hit.
                val where = listOfNotNull(s.label.ifBlank { "Session" }, hub.host.name.takeIf { several }).joinToString(" · ")
                rows.forEach { row ->
                    add(Line.Row(Line.tab(hub, row.tab.id), hub, s, row, where, isEmpty(), false, null, st.stale, wholeTab = true))
                }
                continue
            }
            val folder = rows.firstOrNull()?.info?.process?.cwd
            val collapsed = s.id in settings.collapsed
            add(Line.Session(hub, s, st.order, collapsed, collapsed && rows.any { it.unread || it.state == ActivityState.Blocked }, folder, rows.size))
            if (collapsed) continue
            if (s.tabs.isEmpty()) add(Line.NoTabs(hub, s))
            rows.forEachIndexed { i, r -> add(Line.Row(Line.tab(hub, r.tab.id), hub, s, r, null, i == 0, i == rows.lastIndex, folder, st.stale)) }
        }
        // One computer has its name in the title. A host that a search finds nothing on isn't worth a line.
        if (several && !filtered) add(here, Line.Host(hub, st))
    }
    if (filtered) {
        if (!any) add(nothing(find, "No tabs to search", "Start a session to open your first tab."))
        else this[lastIndex] = (last() as Line.Row).copy(last = true)
    }
}

internal fun byPriority(states: List<SessionRows>, settings: Settings, find: Finder, several: Boolean, asked: Set<String>): List<Line> {
    val words = searchWords(find.query)
    // Two agents in a split may be asking two different questions.
    val agents = states.filter { (hub, _) -> find.host == null || hub.host.id == find.host }.flatMap { (hub, state, sessions) ->
        sessions.flatMap { (s, tabs) ->
            val under = listOfNotNull(s.label.ifEmpty { "Session" }, hub.host.name.takeIf { several }).joinToString(" · ")
            tabs.flatMap { row ->
                row.tab.panes.mapNotNull { pane ->
                    if ("a:${hub.host.id}:${pane.blockId}" in asked) return@mapNotNull null
                    val agent = if (row.tab.panes.size == 1) row else TabRow(row.tab, state, settings.generatedTitles, pane.blockId)
                    if (!agent.isAgent) return@mapNotNull null
                    // The pane that speaks for the tab goes by the tab's key, and any other has its own.
                    val key = if (pane.blockId == row.pane?.blockId) Line.tab(hub, row.tab.id) else "p:${hub.host.id}:${pane.blockId}"
                    if (find.show.accepts(agent, settings.isPinned(hub.host.id, row.tab.id)) && agent.matches(words, s.label, hub.host.name)) Line.Row(key, hub, s, agent, under, first = false, last = false, folder = null, stale = state.stale) else null
                }
            }
        }
    }.sortedByDescending { it.row.status?.updatedAt }
    return buildList {
        if (find.searching || !find.plain) {
            agents.forEachIndexed { i, row -> add(row.copy(first = i == 0, last = i == agents.lastIndex)) }
            if (agents.isEmpty()) add(nothing(find, "No agents here", "Start an agent in a terminal to follow its progress."))
            return@buildList
        }
        states.forEach { (hub, st) -> if (find.host == null || hub.host.id == find.host) (if (st.stale) Line.Stale(hub, st) else without(hub, st, several)?.takeIf { it is Line.Loading || !several })?.let { add(it) } }
        for (group in listOf(Show.Waiting, Show.Failed, Show.Working, Show.Done, Show.Idle)) {
            val rows = agents.filter { groupOf(it.row.state) == group }
            if (rows.isEmpty()) continue
            val collapsed = "group:${group.label}" in settings.collapsed
            add(Line.Group(group, rows.size, collapsed))
            if (!collapsed) rows.forEachIndexed { i, r -> add(r.copy(first = i == 0, last = i == rows.lastIndex)) }
        }
        if (isEmpty() && asked.isEmpty()) add(nothing(find, "No agent has anything to report.", "Start one in a tab, and what it does shows up here."))
    }
}

private fun groupOf(state: ActivityState) = when (state) {
    ActivityState.Blocked -> Show.Waiting
    ActivityState.Error -> Show.Failed
    ActivityState.Working -> Show.Working
    ActivityState.Idle -> Show.Idle
    ActivityState.Done -> Show.Done
}
