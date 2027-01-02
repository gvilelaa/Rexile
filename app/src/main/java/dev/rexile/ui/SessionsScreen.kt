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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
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
import dev.rexile.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
                } else Title(c, states, tally, drag, find)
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
private fun Title(c: Controller, states: List<SessionRows>, tally: Tally, drag: NewDrag, find: Finder) {
    val only = states.singleOrNull()
    val hub = only?.hub
    var menu by remember { mutableStateOf(false) }
    val takes = only != null && only.state.link == LinkState.Online
    val short = roomHeight() < 665.dp
    val inline = roomHeight() < 480.dp && roomWidth() in 560.dp..839.dp && (only == null || takes)
    val tallyFilter: (Show) -> Unit = { show -> find.show = if (find.show == show) Show.All else show }
    val space = if (short) Modifier.padding(bottom = if (inline) 2.dp else 6.dp) else Modifier.padding(top = 8.dp, bottom = 14.dp)
    Column(Modifier.fillMaxWidth().then(space).then(if (takes && hub != null) Modifier.dropTarget(drag, "title", says = "New session") { c.newSessionOn = hub } else Modifier).lit(drag.over == "title", 18.dp).padding(start = 6.dp)) {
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
