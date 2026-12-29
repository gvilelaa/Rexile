package dev.rexile.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import dev.rexile.term.TermTheme
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.term.Fonts
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Every tab of a session as a live miniature, on black whatever the theme. Swipe sideways for other sessions, hold a tab
 * to move it, and throw it up to close it.
 */
@Composable
fun OverviewScreen(c: Controller, at: Screen.Overview) {
    // Said from outside the dark theme below, so that leaving puts the app's own style back.
    StatusBarStyle(c, dark = true)
    // The miniatures keep the terminal's own colors. Only what's around them goes dark.
    val term = LocalTermTheme.current
    RexileTheme(term, dark = true, tint = false) { Overview(c, at, term) }
}

@Composable
private fun Overview(c: Controller, at: Screen.Overview, term: TermTheme) {
    val hub = c.graph.hub(at.hostId) ?: return
    val st by hub.state.collectAsStateWithLifecycle()
    val sessions = st.sessions
    // Remembered, because the way back takes this screen off the stack while it's still in sight.
    val currentBlock = remember(at) { (c.stack.getOrNull(c.stack.lastIndexOf(at) - 1) as? Screen.Terminal)?.blockId }
    val pager = rememberPagerState(sessions.indexOfFirst { it.id == at.sessionId }.coerceAtLeast(0)) { sessions.size }
    val scope = rememberCoroutineScope()
    val still = !animated()
    var more by remember { mutableStateOf(false) }
    val page = sessions.getOrNull(pager.currentPage)
    // Cards come in one after another only when the screen does. Those that a scroll brings are simply there.
    val born = remember { SystemClock.uptimeMillis() }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        // Sideways there's no height to spare for a second bar.
        val low = maxHeight < 480.dp
        val roomy = maxWidth >= 600.dp
        @Composable
        fun strip(modifier: Modifier) = SessionStrip(sessions, st, { pager.targetPage }, modifier) { i -> scope.launch { if (still) pager.scrollToPage(i) else pager.animateScrollToPage(i) } }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Glyphs.Close, "Close overview", { c.back() }, size = 44.dp)
                HostSwitch(c, hub, Modifier.padding(horizontal = 10.dp).then(if (low) Modifier else Modifier.weight(1f)))
                if (low) Box(Modifier.weight(1f).padding(end = 10.dp)) { strip(Modifier) }
                if (low || roomy) RoundButton(Glyphs.NewTab, "New tab", { page?.let { c.newTab(hub, it.id) } }, Modifier.padding(end = 10.dp), size = 44.dp)
                Box {
                    RoundButton(Glyphs.More, "More actions", { more = true }, size = 44.dp)
                    Menu(more, { more = false }) {
                        item("New tab", Glyphs.NewTab) { page?.let { c.newTab(hub, it.id) } }
                        item("New session…", Glyphs.Terminal, enabled = st.link == LinkState.Online) { c.newSessionOn = hub }
                        item("Rename session…", Glyphs.Pencil) { page?.let { c.rename = RenameRequest(hub, LabelKind.Session, it.id, it.id, it.label) } }
                        line()
                        item("Close session", Glyphs.Close, danger = true) { page?.let { c.confirmClose(hub, it) } }
                    }
                }
            }
            Box(Modifier.weight(1f)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { sessions.getOrNull(it)?.id ?: it }) { i ->
                sessions.getOrNull(i)?.let { s -> CompositionLocalProvider(LocalTermTheme provides term) { TabGrid(c, hub, st, s, currentBlock, low, roomy, born) } }
            }
            // A card that's thrown away goes into the dark, not under an edge.
            Fade(22.dp, down = false, color = Color.Black)
            }
            if (!low) Row(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp, bottom = 12.dp).widthIn(max = 620.dp).fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                strip(Modifier.weight(1f, fill = false))
                if (!roomy) RoundButton(Glyphs.Plus, "New tab in ${page?.label.orEmpty()}", { page?.let { c.newTab(hub, it.id) } }, Modifier.padding(start = 10.dp), size = 54.dp, container = rx.content, tint = rx.page)
            }
        }
    }
}

/** Which computer this is, and the way to the others. */
@Composable
private fun HostSwitch(c: Controller, hub: HostHub, modifier: Modifier) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val link by hub.watch { it.link }
    var pick by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.clip(CircleShape).clickable(onClickLabel = "Switch host") { pick = true }.heightIn(min = 44.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(hub.host.icon.vector(), null, Modifier.size(18.dp), tint = rx.secondary)
            Text(hub.host.name, Modifier.padding(start = 10.dp).weight(1f, fill = false), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            LinkMark(hub, link, Modifier.padding(start = 8.dp))
            Icon(Glyphs.UpDown, "Switch host", Modifier.padding(start = 6.dp).size(14.dp), tint = rx.tertiary)
        }
        Menu(pick, { pick = false }) {
            hubs.forEach { h ->
                val other by h.state.collectAsStateWithLifecycle()
                item(h.host.name, if (h === hub) Glyphs.Check else h.host.icon.vector(), enabled = h === hub || other.order.isNotEmpty(), note = if (other.order.isEmpty()) "No sessions" else count(other.order.size, "session")) {
                    if (h !== hub) other.order.firstOrNull()?.let { c.stack[c.stack.lastIndex] = Screen.Overview(h.host.id, it) }
                }
            }
            line()
            item("Add host", Glyphs.Globe) { c.pairing = true }
        }
    }
}

/** The sessions by name, in reach of a thumb. The one in view is marked, and goes along when the pages are swiped. */
@Composable
private fun SessionStrip(sessions: List<SessionView>, st: HostState, at: () -> Int, modifier: Modifier, onPick: (Int) -> Unit) {
    val list = rememberLazyListState()
    val here by remember(at) { derivedStateOf(at) }
    val moving = animated()
    LaunchedEffect(here, sessions.size) {
        if (here !in sessions.indices) return@LaunchedEffect
        val seen = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == here }
        val room = list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
        val wide = seen?.size ?: 0
        // The chosen one goes to the middle, where its neighbors show too.
        if (moving && seen != null) list.animateScrollBy(seen.offset + wide / 2f - room / 2f) else list.scrollToItem(here, -(room - wide) / 3)
    }
    Floating(modifier, elevation = 0.dp) {
        LazyRow(state = list, contentPadding = PaddingValues(5.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            items(sessions.size, { sessions[it].id }) { i ->
                val s = sessions[i]
                val on = i == here
                val source = remember { MutableInteractionSource() }
                val back by animateColorAsState(if (on) rx.stroke else rx.stroke.copy(alpha = 0f), moving(Motion.tint()), label = "session")
                val ink by animateColorAsState(if (on) rx.content else rx.secondary, moving(Motion.tint()), label = "session ink")
                val asks = s.tabs.any { t -> t.panes.any { st.blocks[it.blockId]?.status?.state == ActivityState.Blocked } }
                val tap = LocalTap.current
                Row(
                    Modifier.springy(source, 0.95f).clip(CircleShape).background(back).selectable(on, source, null, role = Role.Tab) { if (!on) tap(false); onPick(i) }.heightIn(min = 44.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (asks) Box(Modifier.padding(end = 8.dp).popIn().size(8.dp).clip(CircleShape).background(rx.warning).semantics { contentDescription = "Needs you" })
                    Text(s.label.ifEmpty { "Session" }, Modifier.widthIn(max = 170.dp), style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${s.tabs.size}", Modifier.padding(start = 7.dp).semantics { contentDescription = count(s.tabs.size, "tab") }, style = MaterialTheme.typography.labelMedium, color = rx.tertiary)
                }
            }
        }
    }
}

@Composable
private fun TabGrid(c: Controller, hub: HostHub, st: HostState, s: SessionView, currentBlock: String?, low: Boolean, roomy: Boolean, born: Long) {
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = s.tabs.indexOfFirst { t -> t.panes.any { it.blockId == currentBlock } }.let { if (it < 4) 0 else it })
    val scope = rememberCoroutineScope()
    val feel by rememberUpdatedState(LocalFeel.current)
    // The order under the finger, until the server's catches up with it.
    val ids = remember(s.tabs) { s.tabs.map { it.id } }
    var order by remember(ids) { mutableStateOf(ids) }
    var held by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grip by remember { mutableStateOf(Offset.Zero) }
    // The one that's being opened comes forward, and the others make way.
    var chosen by remember { mutableStateOf<String?>(null) }
    val latest by rememberUpdatedState(s)
    val tabs = remember(s.tabs, order) {
        if (order == ids) s.tabs else order.mapNotNull(s.tabs.associateBy { it.id }::get)
    }
    // Wide windows get wide cards, which is also how a terminal looks there.
    val cell = if (roomy) (if (low) 210.dp else 264.dp) else 152.dp
    val aspect = if (roomy) 1.32f else 0.68f
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    // A few tabs sit in the middle, not in the first columns.
    val columns = ((maxWidth - 32.dp + 14.dp) / (cell + 14.dp)).toInt().coerceIn(1, maxOf(1, if (roomy) tabs.size else 2))
    if (tabs.isEmpty()) EmptyState("This session has no tabs", size = 96.dp) { BigButton("New tab", { c.newTab(hub, s.id) }, icon = Glyphs.NewTab) }
    LazyVerticalGrid(
        GridCells.Fixed(if (tabs.size == 1) 1 else columns),
        (if (tabs.size == 1) Modifier.fillMaxHeight().width(if (!roomy) 256.dp else if (low) 300.dp else 440.dp) else Modifier.widthIn(max = if (roomy) (if (low) 280.dp else 380.dp) * columns + 32.dp else maxWidth).fillMaxSize()).pointerInput(s.id) {
            detectDragGesturesAfterLongPress(
                onDragStart = { at ->
                    grid.layoutInfo.visibleItemsInfo.firstOrNull { i -> androidx.compose.ui.geometry.Rect(i.offset.toOffset(), i.size.toSize()).contains(at) }?.let {
                        held = it.key as? String
                        finger = at
                        grip = at - it.offset.toOffset()
                        feel(Feel.Lift)
                    }
                },
                onDragEnd = {
                    val id = held
                    held = null
                    if (id != null) feel(Feel.Drop)
                    if (id != null && order != latest.tabs.map { it.id }) c.attempt { hub.moveTab(latest.id, id, order.getOrNull(order.indexOf(id) + 1)) }
                },
                onDragCancel = { held = null; order = latest.tabs.map { it.id } },
            ) { change, d ->
                change.consume()
                finger += d
                val id = held ?: return@detectDragGesturesAfterLongPress
                val over = grid.layoutInfo.visibleItemsInfo.firstOrNull { i -> i.key != id && androidx.compose.ui.geometry.Rect(i.offset.toOffset(), i.size.toSize()).deflate(18.dp.toPx()).contains(finger) }?.key as? String
                if (over != null) {
                    order = order.toMutableList().apply { val to = indexOf(over); remove(id); add(to, id) }
                    feel(Feel.Tick)
                }
                val edge = 80.dp.toPx()
                if (finger.y < edge) scope.launch { grid.scrollBy(-12f) } else if (finger.y > size.height - edge) scope.launch { grid.scrollBy(12f) }
            }
        },
        grid, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        itemsIndexed(tabs, key = { _, t -> t.id }) { i, t ->
            val lifted = held == t.id
            val current = t.panes.any { p -> p.blockId == currentBlock }
            val rise = animateFloatAsState(if (lifted) 1.05f else 1f, moving(spring(0.6f, Spring.StiffnessMedium)), label = "lift")
            val going = animateFloatAsState(if (chosen == null) 0f else 1f, moving(tween(240, easing = swift)), label = "going")
            val first = remember { SystemClock.uptimeMillis() - born < 500 }
            Box(
                (if (lifted || chosen == t.id) Modifier.zIndex(2f) else Modifier.animateItem()).graphicsLayer {
                    val k = going.value
                    val to = if (chosen == t.id) 1f + 0.14f * k else 1f - 0.08f * k
                    scaleX = rise.value * to
                    scaleY = scaleX
                    alpha = if (chosen == t.id) 1f else 1f - 0.75f * k
                    if (held == t.id) grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == t.id }?.let { i ->
                        translationX = finger.x - grip.x - i.offset.x
                        translationY = finger.y - grip.y - i.offset.y
                    }
                }.play(Unit, spring(0.8f, 340f), first, first = true, after = if (current) 0L else minOf(i, 6) * 24L) { k ->
                    // The tab that was on screen shrinks into its place, and the rest come up around it.
                    if (current) { scaleX = 1.24f - 0.24f * k; scaleY = scaleX } else { scaleX = 0.88f + 0.12f * k; scaleY = scaleX; alpha = k.coerceIn(0f, 1f); translationY = (1f - k) * 26.dp.toPx() }
                },
            ) {
                val row = TabRow(t, st, true)
                PullAway({ !grid.canScrollForward }, { c.closeTab(hub, s, t) }) { TabCard(c, hub, s, row, current, aspect) { chosen = t.id; row.pane?.let { c.open(hub, s.id, it.blockId) } } }
            }
        }
    }
    }
}

/**
 * Closes a card that's thrown upward. It follows the finger, and goes on with the speed it was let go at. While [free] is
 * false, the list under it still has somewhere to go, and gets the finger.
 */
@Composable
private fun PullAway(free: () -> Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val at = remember { Animatable(0f) }
    val feel by rememberUpdatedState(LocalFeel.current)
    val close by rememberUpdatedState(onClose)
    val now by rememberUpdatedState(free)
    var tall by remember { mutableIntStateOf(1) }
    val armed by remember { derivedStateOf { -at.value > tall * 0.34f } }
    val up by remember { derivedStateOf { at.value < -1f } }
    Box(Modifier.onSizeChanged { tall = it.height.coerceAtLeast(1) }.zIndex(if (up) 1f else 0f)) {
        if (up) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp).graphicsLayer { val k = (-at.value / (tall * 0.34f)).coerceIn(0f, 1f); alpha = k; scaleX = 0.5f + 0.5f * k; scaleY = scaleX }) {
            val back by animateColorAsState(if (armed) rx.danger else rx.dangerSoft, moving(tween(120)), label = "away")
            Box(Modifier.size(44.dp).clip(CircleShape).background(back), contentAlignment = Alignment.Center) { Icon(Glyphs.Close, null, Modifier.size(20.dp), tint = if (armed) rx.onDanger else rx.danger) }
        }
        Box(
            Modifier.graphicsLayer {
                translationY = at.value
                val k = (-at.value / tall).coerceIn(0f, 1f)
                scaleX = 1f - 0.08f * k
                scaleY = scaleX
                alpha = 1f - 0.7f * k * k
            }.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!now()) return@awaitEachGesture
                    val speed = VelocityTracker()
                    var past = 0f
                    // After a long press it's the grid's, to move the card to another place.
                    val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, over ->
                        if (over < 0 && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) { change.consume(); past = over }
                    } ?: return@awaitEachGesture
                    var was = false
                    fun to(d: Float) {
                        // Pulled the wrong way it only gives a little.
                        val next = at.value + d
                        scope.launch { at.snapTo(next.coerceAtMost(0f)) }
                        if (armed != was) { was = armed; feel(Feel.Tick) }
                    }
                    to(past)
                    val whole = verticalDrag(drag.id) { change ->
                        // The card itself moves, so the finger is told apart from it by where it is on the screen.
                        speed.addPosition(change.uptimeMillis, Offset(0f, at.value + change.position.y))
                        to(change.position.y - change.previousPosition.y)
                        change.consume()
                    }
                    val v = speed.calculateVelocity().y
                    scope.launch {
                        if (whole && (at.value + v * 0.12f < -tall * 0.42f)) {
                            at.animateTo(-tall * 1.25f, spring(1f, 300f), v.coerceAtMost(0f))
                            feel(Feel.Drop)
                            close()
                            // It leaves when the server says that the tab closed. If it refuses, it comes back.
                            delay(1_400)
                        }
                        at.animateTo(0f, spring(0.72f, 420f))
                    }
                }
            },
        ) { content() }
    }
}

/** A tab as a window: its name and a way to close it on top, and its screen under them. */
@Composable
private fun TabCard(c: Controller, hub: HostHub, s: SessionView, r: TabRow, current: Boolean, aspect: Float, onOpen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(22.dp)
    val asks = r.state == ActivityState.Blocked || r.state == ActivityState.Error
    val edge = if (current) rx.accent else if (r.state == ActivityState.Blocked) rx.warning.copy(alpha = 0.6f) else rx.strokeSubtle
    Column(Modifier.springy(source, 0.97f).clip(shape).background(rx.card).border(if (current) 2.5.dp else 1.dp, edge, shape)) {
        Box {
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Tab options") { menu = true }.heightIn(min = 46.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                ProgramTile(r.program, 24.dp, r.others, r.unread)
                Column(Modifier.padding(start = 9.dp).weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (r.detail.isNotEmpty()) Text(r.detail, style = MaterialTheme.typography.labelSmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconTap(Glyphs.Close, "Close ${r.title}", { c.closeTab(hub, s, r.tab) }, size = 15.dp, reach = 44.dp)
            }
            Menu(menu, { menu = false }) {
                item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(hub, LabelKind.Tab, s.id, r.tab.id, r.tab.label) }
                MoveTargets(c, hub, s, r.tab)
                line()
                item("Close tab", Glyphs.Close, danger = true) { c.closeTab(hub, s, r.tab) }
            }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(aspect).background(Color(LocalTermTheme.current.background))) {
            r.pane?.let { Preview(c, hub, s.id, it.blockId) }
            // Sits over the preview, which is a plain view, to catch the tap.
            Box(Modifier.fillMaxSize().clickable(source, LocalIndication.current, onClickLabel = "Open ${r.title}", onClick = onOpen))
            // What it says takes the foot of the card, over whatever the terminal has there.
            if (asks) Row(
                Modifier.align(Alignment.BottomCenter).padding(6.dp).popIn().fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(if (r.state == ActivityState.Blocked) rx.warningSoft else rx.dangerSoft).padding(horizontal = 9.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusMark(r.state, size = 20.dp)
                Text(r.says, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else if (r.state == ActivityState.Working || r.state == ActivityState.Done && r.unread) Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).popIn().clip(CircleShape).background(rx.raised).padding(6.dp)) { StatusMark(r.state, progress = r.status?.progress, size = 18.dp) }
            if (r.tab.panes.size > 1) PaneCount(r.tab.panes.size, Modifier.align(Alignment.TopEnd).padding(7.dp).clip(CircleShape).background(rx.raised).padding(horizontal = 8.dp, vertical = 4.dp))
        }
    }
}

/** The lines of a terminal that's still on its way. */
@Composable
private fun PreviewSkeleton() = Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    for (w in floatArrayOf(0.46f, 0.82f, 0.64f, 0.3f, 0.72f)) Skeleton(Modifier.fillMaxWidth(w).height(7.dp), 4.dp)
}

private val bareNewline = Regex("(?<!\r)\n")

/** Draws a terminal's screen without attaching to it, refreshed every few seconds. */
@Composable
internal fun Preview(c: Controller, hub: HostHub, sessionId: String, blockId: String) {
    val context = LocalContext.current
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val theme = LocalTermTheme.current
    val fonts = remember(settings.font) { Fonts.load(context, c.graph.store.fontDir, settings.font) }
    var term by remember(blockId) { mutableStateOf<NativeTerminal?>(null) }
    val constrained by rememberUpdatedState(LocalConstrained.current)
    VisibleEffect(hub, sessionId, blockId, theme) {
        var last: String? = null
        var interval = 4_000L
        while (true) {
            hub.state.first { it.link == LinkState.Online }
            val text = hub.previewEnd(sessionId, blockId)
            if (text != null && text != last) {
                val size = runCatching { hub.terminal(sessionId, blockId, "size") }.getOrNull()
                val cols = size?.int("columns") ?: 80
                val rows = size?.int("rows") ?: 24
                val t = NativeTerminal()
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        t.openLocal(cols, rows)
                        t.setTheme(theme)
                        c.graph.applyText(t)
                        t.writeLocal(text.trimEnd('\r', '\n').replace(bareNewline, "\r\n").encodeToByteArray())
                    }
                } catch (e: Throwable) {
                    t.free()
                    throw e
                }
                val old = term
                term = t
                old?.free()
                last = text
                interval = 4_000L
            } else interval = minOf(interval * 2, 30_000L)
            // On a slow network a miniature isn't worth much of what there is.
            delay((if (constrained) interval * 2 else interval) + hub.rttMs * 10)
        }
    }
    DisposableEffect(blockId) { onDispose { term?.free(); term = null } }
    if (term == null) PreviewSkeleton()
    AndroidView(
        factory = { TerminalView(it) },
        update = { v ->
            v.configure(settings.copy(fontSize = 8f), theme, fonts)
            v.showPreview(term)
        },
        // A picture that has just arrived comes out of the background it's on.
        modifier = Modifier.play(term != null, tween(260), term != null) { k -> alpha = k }.graphicsLayer { alpha = if (term == null) 0f else 1f }.fillMaxSize(),
    )
}
