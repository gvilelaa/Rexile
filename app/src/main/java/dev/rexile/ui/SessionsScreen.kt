package dev.rexile.ui

import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.data.HostIcon
import dev.rexile.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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

/**
 * The home of the app: who needs an answer, and every session under it. Without [asks] the questions are somewhere else on
 * the screen. [selected] is the pane that's open beside it, on a tablet.
 */
@Composable
fun SessionsScreen(c: Controller, selected: Screen.Terminal? = null, modifier: Modifier = Modifier, asks: Boolean = true) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val find = rememberSaveable(saver = Finder.Saver) { Finder() }
    val list = rememberLazyListState()
    val drag = remember { NewDrag() }
    val scope = rememberCoroutineScope()
    val desk = remember { AskDesk(scope) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var asked by remember { mutableIntStateOf(c.filterAsked) }
    LaunchedEffect(c.filterAsked) { if (c.filterAsked != asked) { asked = c.filterAsked; find.searching = true } }

    // Carried near either end, the new tab scrolls the list to bring more sessions within reach.
    val density = LocalDensity.current
    var tall by remember { mutableIntStateOf(0) }
    var controls by remember { mutableIntStateOf(0) }
    LaunchedEffect(drag.at != null) {
        while (drag.at != null) {
            val y = (drag.at ?: break).y - origin.y
            with(density) {
                if (y < 90.dp.toPx()) list.scrollBy(-7.dp.toPx()) else if (y > tall - 170.dp.toPx() && y < tall - 90.dp.toPx()) list.scrollBy(7.dp.toPx())
            }
            drag.look()
            delay(16)
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().background(rx.page).onGloballyPositioned { origin = it.positionInRoot(); tall = it.size.height }) {
        if (hubs.isEmpty()) {
            NoHosts(c)
            return@BoxWithConstraints
        }
        val now = rememberNow()
        LaunchedEffect(hubs, find.host) {
            if (find.host != null && hubs.none { it.host.id == find.host }) find.host = null
        }
        val states = rememberRows(hubs, settings.generatedTitles)
        val several = hubs.size > 1
        val tally = remember(states, find.host) { Tally.of(if (find.host == null) states else states.filter { it.hub.host.id == find.host }) }
        val every = remember(states, settings.generatedTitles) { asks(states, settings.generatedTitles, several) }
        // Someone who looks for something gets only that, and what's open beside the list has its question there.
        val waiting = if (asks && !find.searching && find.query.isBlank()) desk.shown(every).filter {
            (it.blockId != selected?.blockId || it.hub.host.id != selected.hostId) && (find.host == null || it.hub.host.id == find.host) &&
                (find.show == Show.All || find.show == Show.Waiting && !it.failed || find.show == Show.Failed && it.failed)
        } else emptyList()
        val lines = remember(states, waiting, find.searching, settings.pinnedTabs, settings.activityView, settings.collapsed, settings.generatedTitles, find.query, find.show, find.host, desk.open, desk.all) {
            buildList {
                val open = (waiting.firstOrNull { it.key == desk.open && !it.failed } ?: waiting.firstOrNull { !it.failed })?.key
                val few = if (desk.all || waiting.size <= 4) waiting else waiting.take(3)
                few.forEach { add(Line.Waiting(it, it.key == open)) }
                if (few.size < waiting.size) add(Line.MoreWaiting(waiting.size - few.size))
                if (!settings.activityView && find.plain && !find.searching && settings.pinnedTabs.isNotEmpty()) {
                    val pins = pinnedRows(states, settings, find.host)
                    if (pins.isNotEmpty()) add(Line.Pins(pins))
                }
                val shown = waiting.mapTo(HashSet()) { it.key }
                if (waiting.isEmpty() || find.show == Show.All) {
                    addAll(if (settings.activityView) byPriority(states, settings, find, several, shown) else bySession(states, settings, find, several))
                }
            }
        }
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val end = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val barHeight = if (controls == 0) end + 82.dp else with(density) { controls.toDp() }
        // With three buttons the navigation bar of a phone on its side is at a side too.
        val sides = WindowInsets.displayCutout.union(WindowInsets.navigationBars).asPaddingValues()
        val dir = LocalLayoutDirection.current
        // Lines stay readable on a phone that's held sideways.
        val side = maxOf(16.dp, (maxWidth - 720.dp) / 2)
        // Another view or filter starts from the top. Asked before the list is laid out, so that it all moves in one go.
        fun view() = listOf(settings.activityView, find.searching, find.show, find.host, find.query)
        val view = view()
        // Keep a keyboard selection attached to the result even if activity changes the order.
        val hits = remember(lines, find.searching) { if (find.searching) lines.filterIsInstance<Line.Row>() else emptyList() }
        // Keys can arrive after an edit and before the frame with its results. They go by what the search says at that
        // moment, and a choice holds for the search that it was made in.
        fun found() = if (view() == view) hits else (if (settings.activityView) byPriority(states, settings, find, several, emptySet()) else bySession(states, settings, find, several)).filterIsInstance<Line.Row>()
        var picked by remember { mutableStateOf<Pair<List<Any?>, String>?>(null) }
        fun choice() = picked?.takeIf { it.first == view() }?.second
        val choice = choice()
        val pointed = if (choice == null) null else hits.firstOrNull { it.key == choice }
        val shown = remember { arrayOf<Any>(view) }
        SideEffect {
            if (shown[0] != view) {
                shown[0] = view
                list.requestScrollToItem(0)
                if (picked?.first != view) picked = null
            }
        }
        val still = !animated()

        LaunchedEffect(choice, pointed?.key) {
            if (pointed != null) list.reveal(lines.indexOf(pointed) + 1, still)
        }
        val feel = rememberUpdatedState(LocalFeel.current)
        val refreshable = rememberUpdatedState(hubs)
        val pull = remember(density, still) { with(density) { Pull(scope, 72.dp.toPx(), 26.dp.toPx(), still, { feel.value(it) }) { checkUp(refreshable.value) } } }
        val condensed by remember { derivedStateOf { pull.down && list.canScrollBackward } }
        val folded by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > with(density) { 52.dp.toPx() } } }

        PullHead(pull, Modifier.padding(top = top))
        LazyColumn(
            Modifier.fillMaxSize().nestedScroll(pull).graphicsLayer { translationY = pull.at }, list,
            contentPadding = PaddingValues(start = maxOf(side, sides.calculateStartPadding(dir) + 8.dp), end = maxOf(side, sides.calculateEndPadding(dir) + 8.dp), top = if (maxHeight < 480.dp) top else top + 8.dp, bottom = barHeight + 20.dp),
        ) {
            item("title", "title") {
                if (find.searching) {
                    SearchHeading(hits.size, settings.activityView, find, Modifier)
                } else Title(c, states, tally, drag, find, Modifier)
            }
            items(lines, { it.key }, { it::class }) { l ->
                // A tab is the same line in every view, so it goes from its session to the group that it's in.
                val motion = when {
                    still -> Modifier
                    find.searching -> Modifier.animateItem(tween(110), null, null)
                    else -> Modifier.animateItem(tween(160, 25), spring(0.9f, 520f, IntOffset.VisibilityThreshold), tween(110))
                }
                // The time only matters to a line that shows it, and then only once it reads differently.
                val time = when (l) {
                    is Line.Row -> l.row.status?.let { ago(it.updatedAt, now) }
                    is Line.Waiting -> ago(l.ask.status.updatedAt, now)
                    else -> null
                }.orEmpty()
                val active = if (choice != null && l is Line.Row && l.key == choice)
                    l.row.pane?.let { Screen.Terminal(l.hub.host.id, l.s.id, it.blockId) }
                else if (choice == null) selected else null
                LineView(c, l, drag, desk, find, time, active, l is Line.Row && settings.isPinned(l.hub.host.id, l.row.tab.id), motion)
            }
        }
        Fade(top + 12.dp, Modifier.align(Alignment.TopCenter), down = false)
        TopLine(folded && !find.searching, titleOf(hubs), tally, top, Modifier.align(Alignment.TopCenter)) {
            scope.launch { if (still) list.scrollToItem(0) else list.animateScrollToItem(0) }
        }
        Veil(barHeight + 16.dp, 0.45f, Modifier.align(Alignment.BottomCenter))
        HomeBar(c, settings.activityView, find, drag, hubs, states, tally, condensed, onMove = { direction ->
            val now = found()
            if (now.isNotEmpty()) {
                val chosen = choice()
                val at = now.indexOfFirst { it.key == chosen }
                val start = if (at < 0 && direction < 0) 0 else at
                picked = view() to now[(start + direction + now.size) % now.size].key
            }
        }, onOpen = open@{
            if (!find.searching) return@open
            val chosen = choice()
            val hit = found().firstOrNull { chosen == null || it.key == chosen }
            val pane = hit?.row?.pane
            if (hit != null && pane != null) {
                find.stop()
                c.open(hit.hub, hit.s.id, pane.blockId)
            } else if (chosen != null) {
                picked = null
                c.toast("The selected tab is no longer available")
            } else c.toast("No matching tabs")
        }, modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { controls = it.height })
        Carried(drag, origin)
    }
}

/** A [Fade] that's solid for its first [share], for what has words or buttons on it. */
@Composable
private fun Veil(height: Dp, share: Float, modifier: Modifier = Modifier, down: Boolean = true) {
    val color = rx.page
    val stops = if (down) arrayOf(0f to color.copy(alpha = 0f), 1f - share to color.copy(alpha = 0.94f), 1f to color) else arrayOf(0f to color, share to color, 1f to color.copy(alpha = 0f))
    Box(modifier.fillMaxWidth().height(height).background(Brush.verticalGradient(*stops)))
}

/** With one computer its own name is the best there is. */
private fun titleOf(hubs: List<HostHub>) = hubs.singleOrNull()?.host?.name ?: "Your computers"

@Composable
private fun Title(c: Controller, states: List<SessionRows>, tally: Tally, drag: NewDrag, find: Finder, modifier: Modifier) {
    val only = states.singleOrNull()
    val hub = only?.hub
    var menu by remember { mutableStateOf(false) }
    val takes = only != null && only.state.link == LinkState.Online
    val short = roomHeight() < 665.dp
    val inline = roomHeight() < 480.dp && roomWidth() in 560.dp..839.dp && (only == null || takes)
    val tallyFilter: (Show) -> Unit = { show -> find.show = if (find.show == show) Show.All else show }
    val space = if (short) Modifier.padding(bottom = if (inline) 2.dp else 6.dp) else Modifier.padding(top = 8.dp, bottom = 14.dp)
    Column(modifier.fillMaxWidth().then(space).then(if (takes && hub != null) Modifier.dropTarget(drag, "title", says = "New session") { c.newSessionOn = hub } else Modifier).lit(drag.over == "title", 18.dp).padding(start = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(titleOf(states.map { it.hub }), Modifier.weight(1f).padding(vertical = 4.dp).semantics { heading() },
                style = if (short) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (inline) TallyLine(tally, Modifier.weight(1f, fill = false), short = true, onFilter = tallyFilter, selected = find.show)
            IconTap(Glyphs.Command, "Command palette", { c.palette = PalettePage.Commands }, size = 20.dp, reach = 44.dp)
            if (hub != null) Box {
                IconTap(Glyphs.More, "Options for ${hub.host.name}", { menu = true }, size = 22.dp, reach = 48.dp)
                HostMenu(c, hub, only.state, menu) { menu = false }
            }
        }
        if (!inline) Row(Modifier.heightIn(min = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            val link = only?.state?.link
            val early = link != null && link != LinkState.Online && only.state.views.isEmpty()
            if (hub != null && link != null && link != LinkState.Online) LinkMark(hub, link, Modifier.padding(end = 9.dp))
            if (!early) TallyLine(tally, short = short && tally.needs + tally.failed + tally.working > 0, onFilter = tallyFilter, selected = find.show)
            else if (link == LinkState.Connecting || link == LinkState.Reconnecting) Text("Connecting…", style = MaterialTheme.typography.labelLarge, color = rx.secondary)
        }
    }
}

/** What's left of the title once the list has gone under it: the name and the numbers. A tap goes back up. */
@Composable
private fun TopLine(folded: Boolean, title: String, tally: Tally, top: Dp, modifier: Modifier, onUp: () -> Unit) {
    val k = animateFloatAsState(if (folded) 1f else 0f, moving(spring(0.9f, 520f)), label = "top line")
    val here by remember { derivedStateOf { k.value > 0.01f } }
    if (!here) return
    Box(modifier.fillMaxWidth().graphicsLayer { alpha = k.value.coerceIn(0f, 1f) }.clearAndSetSemantics {}) {
        Veil(top + 72.dp, 0.75f, down = false)
        Row(
            Modifier.fillMaxWidth().padding(top = top).height(48.dp).graphicsLayer { translationY = (1f - k.value) * 10.dp.toPx() }.clickable(remember { MutableInteractionSource() }, null, enabled = folded, onClick = onUp).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TallyLine(tally, short = true)
        }
    }
}

// ---- Pulling down ----

/**
 * Follows a pull on the top of the list, and which way the list goes. Only what the list itself has no use for moves this,
 * so the two never fight.
 */
@Stable
private class Pull(private val scope: CoroutineScope, val far: Float, private val slack: Float, private val still: Boolean, private val feel: (Feel) -> Unit, private val refresh: suspend () -> Boolean) : NestedScrollConnection {
    var at by mutableFloatStateOf(0f)
        private set
    var busy by mutableStateOf(false)
        private set

    /** How the last look went, for as long as it's told. */
    var went by mutableStateOf<Boolean?>(null)
        private set
    val armed by derivedStateOf { at >= far }

    /** Whether the list was last moved down, away from its top. */
    var down by mutableStateOf(false)
        private set
    private var way = 0f
    private var settling: Job? = null

    private fun to(v: Float) {
        val was = armed
        at = v.coerceAtLeast(0f)
        if (armed != was) feel(Feel.Tick)
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (at <= 0f || available.y >= 0f || source != NestedScrollSource.UserInput || busy) return Offset.Zero
        settling?.cancel()
        val take = available.y.coerceAtLeast(-at)
        to(at + take)
        return Offset(0f, take)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y != 0f) {
            way = if (way * consumed.y < 0) consumed.y else way + consumed.y
            if (way < -slack) down = true else if (way > slack / 3) down = false
        }
        if (available.y <= 0f || source != NestedScrollSource.UserInput || busy) return Offset.Zero
        settling?.cancel()
        // The further it is, the harder it pulls back.
        to(at + available.y * 0.5f / (1f + (at / far) * (at / far)))
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (at <= 0f || busy) return Velocity.Zero
        if (armed) look() else settle(0f)
        return available
    }

    private fun settle(to: Float) {
        settling?.cancel()
        if (still) { at = to; return }
        settling = scope.launch { animate(at, to, animationSpec = spring(0.82f, 420f)) { v, _ -> at = v.coerceAtLeast(0f) } }
    }

    private fun look() {
        feel(Feel.Drop)
        busy = true
        settle(far * 0.9f)
        scope.launch {
            try {
                went = refresh()
                delay(750)
            } finally {
                busy = false
                settle(0f)
                went = null
            }
        }
    }
}

/** Asks every host whether it's still there, and goes after those that aren't. True if all of them are. */
private suspend fun checkUp(hubs: List<HostHub>): Boolean = coroutineScope {
    val on = hubs.filter { it.host.enabled }
    on.forEach { h ->
        launch {
            if (h.state.value.link == LinkState.Failed || h.state.value.link == LinkState.Off) h.restart()
            withTimeoutOrNull(6_000) { if (h.state.value.link == LinkState.Online) h.checkUpAndWait() else h.nudge(); h.state.first { it.link == LinkState.Online } }
        }
    }
    // Someone who asked should see that something was done.
    delay(500)
    coroutineContext[Job]!!.children.forEach { it.join() }
    on.isNotEmpty() && on.all { it.state.value.link == LinkState.Online }
}

/** The dinosaur looks out from under the title while the list is pulled, and says what it's up to. */
@Composable
private fun PullHead(pull: Pull, modifier: Modifier) {
    val here by remember { derivedStateOf { pull.at > 1f } }
    if (!here) return
    val words = when {
        pull.went == true -> "All connected"
        pull.went == false -> "Not everything is within reach"
        pull.busy -> "Checking…"
        pull.armed -> "Let go to check the connection"
        else -> "Pull to check the connection"
    }
    Row(
        modifier.fillMaxWidth().height(48.dp).graphicsLayer {
            val k = (pull.at / pull.far).coerceIn(0f, 1f)
            alpha = ((k - 0.25f) / 0.6f).coerceIn(0f, 1f)
            translationY = pull.at / 2 - 16.dp.toPx()
        }.semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Box(Modifier.graphicsLayer { val k = (pull.at / pull.far).coerceIn(0f, 1.15f); scaleX = 0.5f + 0.5f * k; scaleY = scaleX; rotationZ = (1f - k) * -24f }) {
            Mascot(40.dp, lively = pull.busy, mood = if (pull.went == true) Mood.Happy else if (pull.went == false) Mood.Asleep else Mood.Calm, look = if (pull.armed || pull.busy) Offset.Zero else Offset(0f, 1f))
        }
        Swap(words, Modifier.padding(start = 12.dp), 0.95f) { Text(it, style = MaterialTheme.typography.labelLarge, color = rx.secondary, maxLines = 1) }
    }
}

// ---- Lines ----

/** Compose passes over a line that says the same as before, so a change to one tab redraws that tab. */
@Composable
private fun LineView(c: Controller, l: Line, drag: NewDrag, desk: AskDesk, find: Finder, time: String, selected: Screen.Terminal?, pinned: Boolean, motion: Modifier) {
    when (l) {
        is Line.Pins -> PinnedTabs(c, l.tabs, selected, motion)
        is Line.Waiting -> AskCard(c, l.ask, l.open, time, desk, motion.padding(bottom = 10.dp))
        is Line.MoreWaiting -> BigButton("${l.n} more", { desk.all = true }, motion.fillMaxWidth().padding(bottom = 10.dp), Glyphs.ChevronDown, main = false, height = 46.dp, quiet = rx.card)
        is Line.Host -> HostHeader(c, l.hub, l.st, motion.then(if (l.st.link == LinkState.Online) Modifier.dropTarget(drag, l.key, says = "New session on ${l.hub.host.name}") { c.newSessionOn = l.hub } else Modifier), drag.over == l.key)
        is Line.Loading -> LoadingHost(l.hub.host.name, motion)
        is Line.Stale -> StaleHost(c, l.hub, l.st, motion)
        is Line.Empty -> {
            val settings by c.graph.settings.collectAsStateWithLifecycle()
            if (l.small) SmallEmptyHost(c, l.hub, l.st, settings, motion) else EmptyHost(c, l.hub, l.st, settings, motion)
        }
        is Line.Group -> GroupHeader(l.show.label, l.number, l.collapsed, { toggle(c, "group:${l.show.label}") }, motion)
        is Line.Session -> SessionHeader(c, l.hub, l.s, l.order, l.collapsed, l.calls, l.folder, l.tabs, drag.over == l.key, motion.dropTarget(drag, l.key, says = into(l.s)) { c.newTab(l.hub, l.s.id, l.folder) })
        is Line.NoTabs -> NoTabs({ c.newTab(l.hub, l.s.id) }, motion.dropTarget(drag, l.key, l.home, into(l.s)) { c.newTab(l.hub, l.s.id) }.lit(drag.over == l.home, 22.dp))
        is Line.Row -> {
            val home = l.home
            val close = {
                if (l.wholeTab || l.row.tab.panes.size == 1) c.closeTab(l.hub, l.s, l.row.tab)
                else l.row.pane?.let { c.closePane(l.hub, l.s.id, it.blockId) }
            }
            val paneOnly = !l.wholeTab && l.row.tab.panes.size > 1
            val read = l.row.pane?.let { p -> {
                when {
                    !l.row.unread -> l.hub.markUnread(p.blockId)
                    paneOnly -> l.hub.markRead(p.blockId)
                    else -> l.row.tab.panes.forEach { l.hub.markRead(it.blockId) }
                }
            } }
            Place(l.first, l.last, home != null && drag.over == home, (if (home == null) motion else motion.dropTarget(drag, l.key, home, into(l.s)) { c.newTab(l.hub, l.s.id, l.folder) }).faded(l.stale)) {
                SwipeRow(l.row.unread, read, { close() }) {
                    TabRowView(c, l.hub, l.s, l.row, l.under, time, selected?.hostId == l.hub.host.id && if (l.wholeTab) l.row.tab.panes.any { it.blockId == selected.blockId } else l.row.pane?.blockId == selected.blockId, find.query, pinned, paneOnly, read) { close() }
                }
            }
        }
        is Line.Nothing -> EmptyState(l.title, l.text, motion.padding(top = if (find.searching) 0.dp else 12.dp), size = if (find.searching) 56.dp else 96.dp) {
            if (!find.plain || find.host != null) BigButton("Show everything", { find.clear() }, main = false, height = 46.dp)
            else BigButton("See sessions", { find.clear(); c.graph.store.updateSettings { it.copy(activityView = false) } }, main = false, height = 46.dp, icon = Glyphs.Panels)
        }
    }
}

private fun into(s: SessionView) = "New tab in ${s.label.ifEmpty { "this session" }}"

/** One line of the list. Each is an item of its own, so that it can move by itself and only the ones in sight are made. */
@androidx.compose.runtime.Immutable
private sealed interface Line {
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
private val HostState.stale get() = views.isNotEmpty() && (link == LinkState.Failed || link == LinkState.Off)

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

private fun bySession(states: List<SessionRows>, settings: Settings, find: Finder, several: Boolean): List<Line> = buildList {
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

private fun byPriority(states: List<SessionRows>, settings: Settings, find: Finder, several: Boolean, asked: Set<String>): List<Line> {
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

/** What's left when the setup was put off, or the last host removed. */
@Composable
private fun NoHosts(c: Controller) = Box(Modifier.fillMaxSize().safeDrawingPadding()) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 72.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Pet(148.dp, Modifier.arrive(0))
        Text("No computers yet", Modifier.arrive(2).padding(top = 24.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text("Connect one that runs Rex, and its sessions show up here.", Modifier.arrive(3).padding(top = 8.dp).widthIn(max = 320.dp), color = rx.secondary, textAlign = TextAlign.Center)
        BigButton("Connect a computer", { c.openSetup(SetupStep.Connect) }, Modifier.arrive(4).padding(top = 28.dp), Glyphs.Plus)
    }
    val source = remember { MutableInteractionSource() }
    RoundButton(Glyphs.Settings, "Settings", { c.push(Screen.Settings()) }, Modifier.align(Alignment.BottomStart).padding(16.dp), size = 52.dp, elevation = 6.dp, source = source, iconModifier = Modifier.pressed(source, "gear") { k -> rotationZ = 60f * k })
}
