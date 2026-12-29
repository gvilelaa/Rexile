package dev.rexile.ui

import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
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

internal enum class Show(val label: String) { All("All"), Waiting("Waiting on you"), Working("Working"), Done("Done") }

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
    val unread = infos.any { it.second?.unread == true }
    val state get() = status?.state ?: ActivityState.Idle

    /** Rex labels an unnamed tab "Window 1a2b3c4d", which says nothing to a person. */
    private val named = tab.label.takeIf { it.isNotBlank() && !generatedLabel.matches(it) }
    /** An agent names its terminal after the task, which is no shell title, so it shows either way. */
    private val said = info?.title?.takeIf { !generated || program.agent }?.let(::withoutMark)?.ifBlank { null }
    private val split = onlyPane != null && tab.panes.size > 1

    /** The name someone or something gave this, if any did. */
    val heading: String? = (if (split) status?.title else named) ?: pane?.displayName ?: said
    val title: String = heading ?: folder(info) ?: program.name.ifEmpty { "Terminal" }
    val detail: String = info?.cwd.orEmpty()

    /** What tells most about it: what an agent asks, does or answered, then what's in a split, and otherwise where it is. */
    val says: String = when {
        state == ActivityState.Blocked || state == ActivityState.Error -> status?.message ?: status?.title?.takeIf { it != title } ?: activityLabel(state, status?.kind)
        status?.message != null -> status.message
        state == ActivityState.Working -> listOf("Working", detail).filter { it.isNotEmpty() }.joinToString(" · ")
        others.isNotEmpty() -> (listOf(program) + others).map { it.name.ifEmpty { "Terminal" } }.distinct().joinToString(" · ")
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

    fun matches(q: String, session: String) = q.isBlank() || listOf(title, detail, session, status?.message.orEmpty(), status?.title.orEmpty(), status?.app.orEmpty(), info?.title.orEmpty(), pane?.label.orEmpty()).any { it.contains(q.trim(), ignoreCase = true) }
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
fun SessionsScreen(c: Controller, selected: String? = null, modifier: Modifier = Modifier, asks: Boolean = true) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val find = rememberSaveable(saver = Finder.Saver) { Finder() }
    val list = rememberLazyListState()
    val drag = remember { NewDrag() }
    val scope = rememberCoroutineScope()
    val desk = remember { AskDesk(scope) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var asked by remember { mutableStateOf(c.filterAsked) }
    LaunchedEffect(c.filterAsked) { if (c.filterAsked != asked) { asked = c.filterAsked; find.searching = true } }

    // Carried near either end, the new tab scrolls the list to bring more sessions within reach.
    val density = LocalDensity.current
    var tall by remember { mutableIntStateOf(0) }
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
        val states = rememberRows(hubs, settings.generatedTitles)
        val several = hubs.size > 1
        val tally = remember(states) { Tally.of(states) }
        val every = remember(states, settings.generatedTitles) { asks(states, settings.generatedTitles, several) }
        // Someone who looks for something gets only that, and what's open beside the list has its question there.
        val waiting = if (asks && find.plain) desk.shown(every).filter { it.blockId != selected && (find.host == null || it.hub.host.id == find.host) } else emptyList()
        val lines = remember(states, waiting, settings.activityView, settings.collapsed, settings.generatedTitles, find.query, find.show, find.host, desk.open, desk.all) {
            buildList {
                val open = (waiting.firstOrNull { it.key == desk.open && !it.failed } ?: waiting.firstOrNull { !it.failed })?.key
                val few = if (desk.all || waiting.size <= 4) waiting else waiting.take(3)
                few.forEach { add(Line.Waiting(it, it.key == open)) }
                if (few.size < waiting.size) add(Line.MoreWaiting(waiting.size - few.size))
                val shown = waiting.mapTo(HashSet()) { it.key }
                addAll(if (settings.activityView) byPriority(states, settings, find, several, shown) else bySession(states, settings, find, several))
            }
        }
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val end = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val cutout = WindowInsets.displayCutout.asPaddingValues()
        val dir = LocalLayoutDirection.current
        // Lines stay readable on a phone that's held sideways.
        val side = maxOf(16.dp, (maxWidth - 720.dp) / 2)
        // Another view or filter starts from the top. Asked before the list is laid out, so that it all moves in one go.
        val view = listOf(settings.activityView, find.show, find.host, find.query)
        val shown = remember { arrayOf<Any>(view) }
        SideEffect { if (shown[0] != view) { shown[0] = view; list.requestScrollToItem(0) } }
        val still = !animated()

        val feel = rememberUpdatedState(LocalFeel.current)
        val refreshable = rememberUpdatedState(hubs)
        val pull = remember { with(density) { Pull(scope, 72.dp.toPx(), 26.dp.toPx(), { feel.value(it) }) { checkUp(refreshable.value) } } }
        val condensed by remember { derivedStateOf { pull.down && list.canScrollBackward } }
        val folded by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > with(density) { 52.dp.toPx() } } }

        PullHead(pull, Modifier.padding(top = top))
        LazyColumn(
            Modifier.fillMaxSize().nestedScroll(pull).graphicsLayer { translationY = pull.at }, list,
            contentPadding = PaddingValues(start = maxOf(side, cutout.calculateStartPadding(dir) + 8.dp), end = maxOf(side, cutout.calculateEndPadding(dir) + 8.dp), top = top + 8.dp, bottom = end + 110.dp),
        ) {
            item("title", "title") { Title(c, states, tally, drag, Modifier) }
            items(lines, { it.key }, { it::class }) { l ->
                // A tab is the same line in every view, so it goes from its session to the group that it's in.
                val motion = if (still) Modifier else Modifier.animateItem(tween(200, 50), spring(0.88f, 420f, IntOffset.VisibilityThreshold), tween(130))
                // The time only matters to a line that shows it, and then only once it reads differently.
                val time = when (l) {
                    is Line.Row -> l.row.status?.let { ago(it.updatedAt, now) }
                    is Line.Waiting -> ago(l.ask.status.updatedAt, now)
                    else -> null
                }.orEmpty()
                LineView(c, l, drag, desk, find, time, selected, motion)
            }
        }
        Fade(top + 12.dp, Modifier.align(Alignment.TopCenter), down = false)
        TopLine(folded, titleOf(hubs), tally, top, Modifier.align(Alignment.TopCenter)) { scope.launch { list.animateScrollToItem(0) } }
        Veil(end + 104.dp, 0.5f, Modifier.align(Alignment.BottomCenter))
        HomeBar(c, settings.activityView, find, drag, hubs, states, tally, condensed, onFirst = {
            val first = lines.firstNotNullOfOrNull { l -> (l as? Line.Row)?.let { r -> r.row.pane?.let { Triple(r.hub, r.s.id, it.blockId) } } }
            if (first != null) { find.stop(); c.open(first.first, first.second, first.third) }
        }, modifier = Modifier.align(Alignment.BottomCenter))
        Carried(drag, origin)
    }
}

/** A [Fade] that's solid for its first [share], for what has words or buttons on it. */
@Composable
private fun Veil(height: Dp, share: Float, modifier: Modifier = Modifier, down: Boolean = true) {
    val color = rx.page
    val stops = if (down) arrayOf(0f to color.copy(alpha = 0f), 1f - share to color.copy(alpha = 0.94f), 1f to color) else arrayOf(0f to color, share to color.copy(alpha = 0.96f), 1f to color.copy(alpha = 0f))
    Box(modifier.fillMaxWidth().height(height).background(Brush.verticalGradient(*stops)))
}

/** With one computer its own name is the best there is. */
private fun titleOf(hubs: List<HostHub>) = hubs.singleOrNull()?.host?.name ?: "Your computers"

@Composable
private fun Title(c: Controller, states: List<SessionRows>, tally: Tally, drag: NewDrag, modifier: Modifier) {
    val only = states.singleOrNull()
    val hub = only?.hub
    var menu by remember { mutableStateOf(false) }
    val takes = only != null && only.state.link == LinkState.Online
    Column(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp).then(if (takes && hub != null) Modifier.dropTarget(drag, "title", says = "New session") { c.newSessionOn = hub } else Modifier).lit(drag.over == "title", 18.dp).padding(start = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(titleOf(states.map { it.hub }), Modifier.weight(1f).padding(vertical = 4.dp).semantics { heading() }, style = MaterialTheme.typography.headlineLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hub != null) Box {
                IconTap(Glyphs.More, "Options for ${hub.host.name}", { menu = true }, size = 22.dp, reach = 48.dp)
                HostMenu(c, hub, only.state, menu) { menu = false }
            }
        }
        Row(Modifier.heightIn(min = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            val link = only?.state?.link
            // It has said how it's reached before there's anything to count.
            val early = link != null && link != LinkState.Online && only.state.views.isEmpty()
            if (hub != null && link != null) LinkMark(hub, link, Modifier.padding(end = if (link == LinkState.Online && !arrived(link)) 0.dp else 9.dp))
            if (!early) TallyLine(tally)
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
        Veil(top + 78.dp, 0.66f, down = false)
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
private class Pull(private val scope: CoroutineScope, val far: Float, private val slack: Float, private val feel: (Feel) -> Unit, private val refresh: suspend () -> Boolean) : NestedScrollConnection {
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
private fun LineView(c: Controller, l: Line, drag: NewDrag, desk: AskDesk, find: Finder, time: String, selected: String?, motion: Modifier) {
    when (l) {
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
                if (l.under == null || l.row.tab.panes.size == 1) c.closeTab(l.hub, l.s, l.row.tab)
                else l.row.pane?.let { c.closePane(l.hub, l.s.id, it.blockId) }
            }
            val read = l.row.pane?.let { p -> { if (l.row.unread) markRead(l.hub, l.row) else l.hub.markUnread(p.blockId) } }
            Place(l.first, l.last, home != null && drag.over == home, (if (home == null) motion else motion.dropTarget(drag, l.key, home, into(l.s)) { c.newTab(l.hub, l.s.id, l.folder) }).faded(l.stale)) {
                SwipeRow(l.row.unread, read, { close() }) {
                    TabRowView(c, l.hub, l.s, l.row, l.under, time, selected != null && if (l.under == null) l.row.tab.panes.any { it.blockId == selected } else l.row.pane?.blockId == selected, find.query, read) { close() }
                }
            }
        }
        is Line.Nothing -> EmptyState(l.title, l.text, motion.padding(top = 12.dp), size = 96.dp) {
            if (!find.plain || find.host != null) BigButton("Show everything", { find.clear() }, main = false, height = 46.dp)
        }
    }
}

private fun into(s: SessionView) = "New tab in ${s.label.ifEmpty { "this session" }}"

/** One line of the list. Each is an item of its own, so that it can move by itself and only the ones in sight are made. */
@androidx.compose.runtime.Immutable
private sealed interface Line {
    val key: String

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
    data class Row(override val key: String, val hub: HostHub, val s: SessionView, val row: TabRow, val under: String?, val first: Boolean, val last: Boolean, val folder: String?, val stale: Boolean) : Line {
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

private fun nothing(find: Finder, otherwise: String, more: String?) = when {
    find.query.isNotBlank() -> Line.Nothing("Nothing matches “${find.query}”.", "It looks at names, folders and what agents say.")
    find.show != Show.All -> Line.Nothing("Nothing here right now.", null)
    else -> Line.Nothing(otherwise, more)
}

private fun bySession(states: List<SessionRows>, settings: Settings, find: Finder, several: Boolean): List<Line> = buildList {
    val filtered = !find.plain
    var any = false
    for ((hub, st, sessions) in states) {
        if (find.host != null && hub.host.id != find.host) continue
        val here = size
        if (st.stale && !filtered) add(Line.Stale(hub, st))
        if (!filtered) without(hub, st, several)?.let { add(it) }
        for ((s, tabs) in sessions) {
            val rows = if (!filtered) tabs else tabs.filter { it.matches(find.query, s.label) && (find.show == Show.All || it.status != null && groupOf(it.state) == find.show) }
            if (rows.isEmpty() && filtered) continue
            any = true
            val folder = rows.firstOrNull()?.info?.process?.cwd
            val collapsed = s.id in settings.collapsed && find.query.isBlank()
            add(Line.Session(hub, s, st.order, collapsed, collapsed && rows.any { it.unread || it.state == ActivityState.Blocked }, folder, rows.size))
            if (collapsed) continue
            if (s.tabs.isEmpty()) add(Line.NoTabs(hub, s))
            rows.forEachIndexed { i, r -> add(Line.Row(Line.tab(hub, r.tab.id), hub, s, r, null, i == 0, i == rows.lastIndex, folder, st.stale)) }
        }
        // One computer has its name in the title. A host that a search finds nothing on isn't worth a line.
        if (several && (!filtered || size > here)) add(here, Line.Host(hub, st))
    }
    if (!any && filtered) add(nothing(find, "", null))
}

private fun byPriority(states: List<SessionRows>, settings: Settings, find: Finder, several: Boolean, asked: Set<String>): List<Line> {
    // Two agents in a split may be asking two different questions.
    val agents = states.filter { (hub, _) -> find.host == null || hub.host.id == find.host }.flatMap { (hub, state, sessions) ->
        sessions.flatMap { (s, tabs) ->
            val under = listOfNotNull(s.label.ifEmpty { "Session" }, hub.host.name.takeIf { several }).joinToString(" · ")
            tabs.filter { it.status != null }.flatMap { row ->
                row.tab.panes.mapNotNull { pane ->
                    if (state.blocks[pane.blockId]?.status == null || "a:${hub.host.id}:${pane.blockId}" in asked) return@mapNotNull null
                    val agent = if (row.tab.panes.size == 1) row else TabRow(row.tab, state, settings.generatedTitles, pane.blockId)
                    // The pane that speaks for the tab goes by the tab's key, and any other has its own.
                    val key = if (pane.blockId == row.pane?.blockId) Line.tab(hub, row.tab.id) else "p:${hub.host.id}:${pane.blockId}"
                    if (agent.matches(find.query, s.label)) Line.Row(key, hub, s, agent, under, first = false, last = false, folder = null, stale = state.stale) else null
                }
            }
        }
    }.sortedByDescending { it.row.status?.updatedAt }
    return buildList {
        if (find.plain) states.forEach { (hub, st) -> if (find.host == null || hub.host.id == find.host) (if (st.stale) Line.Stale(hub, st) else without(hub, st, several)?.takeIf { it is Line.Loading || !several })?.let { add(it) } }
        for (group in listOf(Show.Waiting, Show.Working, Show.Done)) {
            if (find.show != Show.All && find.show != group) continue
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
    ActivityState.Blocked, ActivityState.Error -> Show.Waiting
    ActivityState.Working -> Show.Working
    else -> Show.Done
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
