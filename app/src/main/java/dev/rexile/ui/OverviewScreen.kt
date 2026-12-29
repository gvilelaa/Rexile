package dev.rexile.ui

import android.os.SystemClock
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.term.Fonts
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TermTheme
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
    val hub = c.graph.hub(at.hostId)
    if (hub == null) {
        LaunchedEffect(at) { if (c.current == at) c.back() }
        return
    }
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val host = rememberRows(listOf(hub), settings.generatedTitles).single()
    val st = host.state
    val sessions = st.sessions
    val online = st.link == LinkState.Online
    val waiting = remember(host) { host.sessions.map { (_, tabs) -> tabs.any { it.state == ActivityState.Blocked } } }
    // The previous terminal may belong to another host after a switch.
    val currentBlock = remember(at) {
        val previous = c.stack.getOrNull(c.stack.lastIndexOf(at) - 1) as? Screen.Terminal
        previous?.takeIf { it.hostId == at.hostId }?.blockId
    }
    val pager = rememberPagerState(sessions.indexOfFirst { it.id == at.sessionId }.coerceAtLeast(0)) { sessions.size }
    val scope = rememberCoroutineScope()
    val motion = animated()
    val here = pager.targetPage.coerceIn(0, sessions.lastIndex.coerceAtLeast(0))
    val page = sessions.getOrNull(here)
    var more by remember(page?.id) { mutableStateOf(false) }
    val born = remember { SystemClock.uptimeMillis() }
    var creating by remember(hub) { mutableStateOf(false) }
    fun newTab(sessionId: String) {
        if (!online || creating || c.current != at) return
        creating = true
        c.newTab(hub, sessionId).invokeOnCompletion { creating = false }
    }
    fun pick(index: Int) {
        scope.launch {
            if (motion) pager.animateScrollToPage(index) else pager.scrollToPage(index)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        val low = maxHeight < 480.dp
        val wide = maxWidth >= 840.dp
        val railWidth = (maxWidth * 0.26f).coerceIn(224.dp, 304.dp)
        val inline = low && !wide && maxWidth >= 500.dp
        val search = maxWidth >= (if (inline) 620.dp else 360.dp)
        val needsYou = waiting.any { it }
        val canAdd = online && page != null && !creating
        val topAdd = inline || wide
        @Composable
        fun addButton() {
            if (page == null || !online) return
            val label = "New tab in ${page.label.ifBlank { "Session" }}"
            val padding = if (topAdd) Modifier.padding(horizontal = 8.dp) else Modifier.padding(start = 10.dp)
            if (creating) {
                Box(padding.size(if (topAdd) 44.dp else 54.dp), contentAlignment = Alignment.Center) {
                    Spinner(Modifier.size(22.dp).semantics { contentDescription = "Opening tab" }, rx.content, 2.dp)
                }
            } else if (topAdd) RoundButton(Glyphs.NewTab, label, { newTab(page.id) }, padding, size = 44.dp)
            else RoundButton(Glyphs.Plus, label, { newTab(page.id) }, padding, size = 54.dp, container = rx.content, tint = rx.page)
        }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Glyphs.Close, "Close overview", { c.back() }, size = 44.dp)
                HostSwitch(c, hub, Modifier.padding(horizontal = 6.dp).then(if (inline) Modifier.widthIn(max = 170.dp) else Modifier.weight(1f)))
                if (inline && page != null) {
                    SessionStrip(sessions, waiting, here, Modifier.weight(1f).padding(end = 8.dp), false, ::pick)
                } else if (inline) Spacer(Modifier.weight(1f))
                if (needsYou) IconTap(Glyphs.BellRing, "Needs you. Show activity", { c.palette = PalettePage.Activity }, Modifier.popIn(), tint = rx.warning)
                if (search) IconTap(Glyphs.Search, "Find a tab", { c.palette = PalettePage.Anywhere })
                if (topAdd) addButton()
                Box {
                    RoundButton(Glyphs.More, "More actions", { more = true }, size = 44.dp)
                    Menu(more, { more = false }) {
                        if (!search) item("Find a tab", Glyphs.Search) { c.palette = PalettePage.Anywhere }
                        if (!needsYou) item("Activity", Glyphs.Activity) { c.palette = PalettePage.Activity }
                        if (!online && hub.host.enabled) item("Reconnect", Glyphs.Refresh) { hub.restart() }
                        item("New tab", Glyphs.NewTab, enabled = canAdd) { page?.let { newTab(it.id) } }
                        item("New session…", Glyphs.Terminal, enabled = online) { c.newSessionOn = hub }
                        if (page != null) {
                            line()
                            label(page.label.ifBlank { "Session" })
                            item("Rename session…", Glyphs.Pencil, enabled = online) { c.rename = RenameRequest(hub, LabelKind.Session, page.id, page.id, page.label) }
                            item("Close session", Glyphs.Close, danger = true, enabled = online) { c.confirmClose(hub, page) }
                        }
                    }
                }
            }
            if (sessions.isEmpty()) {
                Box(Modifier.weight(1f).widthIn(max = 440.dp).verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    if (st.link == LinkState.Connecting || st.link == LinkState.Reconnecting || online && st.order.isNotEmpty()) {
                        Spinner(Modifier.padding(32.dp).size(28.dp).semantics { contentDescription = "Loading sessions" }, rx.secondary, 2.dp)
                    } else EmptyHost(c, hub, st, settings, Modifier.padding(16.dp))
                }
                return@Column
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (wide) {
                    Column(Modifier.width(railWidth).padding(start = 14.dp, top = 14.dp, bottom = 14.dp)
                        .clip(RoundedCornerShape(24.dp)).background(rx.card).padding(8.dp)) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Sessions", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
                            IconTap(Glyphs.Plus, "New session", { c.newSessionOn = hub }, enabled = online)
                        }
                        SessionStrip(sessions, waiting, here, Modifier.weight(1f), true, ::pick)
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    HorizontalPager(pager, Modifier.fillMaxSize(), key = { sessions.getOrNull(it)?.id ?: it }) { i ->
                        host.sessions.getOrNull(i)?.let { (session, rows) ->
                            CompositionLocalProvider(LocalTermTheme provides term) {
                                TabGrid(c, hub, st, session, rows, currentBlock, low, born, creating, settings.pinnedTabs) { newTab(session.id) }
                            }
                        }
                    }
                    Fade(22.dp, down = false, color = Color.Black)
                }
            }
            if (!topAdd) Row(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp, bottom = 12.dp).widthIn(max = 620.dp).fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                SessionStrip(sessions, waiting, here, Modifier.weight(1f, fill = false), false, ::pick)
                addButton()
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
    BoxWithConstraints(modifier) {
        val compact = maxWidth < 200.dp * LocalDensity.current.fontScale
        Row(Modifier.clip(CircleShape).clickable(onClickLabel = "Switch host", role = Role.Button) { pick = true }
            .heightIn(min = 44.dp).padding(horizontal = if (compact) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!compact) Icon(hub.host.icon.vector(), null, Modifier.size(18.dp), tint = rx.secondary)
            Text(hub.host.name, Modifier.padding(start = if (compact) 0.dp else 10.dp).weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (compact && (link == LinkState.Failed || link == LinkState.Off)) {
                Icon(Glyphs.WifiOff, linkWord(hub.host.enabled, link), Modifier.padding(start = 6.dp).size(17.dp),
                    tint = if (link == LinkState.Failed) rx.danger else rx.secondary)
            } else LinkMark(hub, link, Modifier.padding(start = 8.dp))
            Icon(Glyphs.UpDown, null, Modifier.padding(start = 6.dp).size(14.dp), tint = rx.tertiary)
        }
        Menu(pick, { pick = false }) {
            hubs.forEach { h ->
                val other by h.state.collectAsStateWithLifecycle()
                item(h.host.name, if (h === hub) Glyphs.Check else h.host.icon.vector(), note = if (other.order.isEmpty()) "No sessions" else count(other.order.size, "session")) {
                    if (h !== hub && c.current is Screen.Overview) {
                        c.stack[c.stack.lastIndex] = Screen.Overview(h.host.id, other.order.firstOrNull().orEmpty())
                    }
                }
            }
            line()
            item("Add host", Glyphs.Globe) { c.pairing = true }
        }
    }
}

/** The same choices form a rail on a tablet and a strip on a phone. */
@Composable
private fun SessionStrip(
    sessions: List<SessionView>, waiting: List<Boolean>, here: Int, modifier: Modifier, rail: Boolean, onPick: (Int) -> Unit,
) {
    val list = rememberLazyListState(here)
    val motion = animated()
    val ids = remember(sessions) { sessions.map { it.id } }
    val room by remember { derivedStateOf { list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset } }
    LaunchedEffect(here, ids, room, motion) {
        if (here !in ids.indices || room <= 0) return@LaunchedEffect
        if (list.layoutInfo.visibleItemsInfo.none { it.index == here }) list.scrollToItem(here, -room / 3)
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == here } ?: return@LaunchedEffect
        if (rail && item.offset >= layout.viewportStartOffset && item.offset + item.size <= layout.viewportEndOffset) return@LaunchedEffect
        val delta = item.offset + item.size / 2f - (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
        if (motion) list.animateScrollBy(delta) else list.scrollBy(delta)
    }

    @Composable
    fun choice(i: Int) {
        val session = sessions[i]
        val on = i == here
        val source = remember { MutableInteractionSource() }
        val back by animateColorAsState(if (on) rx.accentSoft else Color.Transparent, moving(Motion.tint()), label = "session")
        val ink by animateColorAsState(if (on) rx.accent else rx.secondary, moving(Motion.tint()), label = "session ink")
        val tap = LocalTap.current
        val shape = if (rail) RoundedCornerShape(16.dp) else CircleShape
        Row(
            Modifier.then(if (rail) Modifier.fillMaxWidth() else Modifier).springy(source, 0.96f).clip(shape).background(back)
                .selectable(on, source, LocalIndication.current, role = Role.Tab) {
                    if (!on) tap(false)
                    onPick(i)
                }.heightIn(min = if (rail) 52.dp else 44.dp).padding(horizontal = if (rail) 12.dp else 15.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (waiting[i]) Box(Modifier.padding(end = 8.dp).popIn().size(8.dp).clip(CircleShape).background(rx.warning).semantics { contentDescription = "Needs you" })
            Text(session.label.ifBlank { "Session" }, if (rail) Modifier.weight(1f) else Modifier.widthIn(max = 170.dp),
                style = MaterialTheme.typography.labelLarge, color = ink, maxLines = if (rail) 2 else 1, overflow = TextOverflow.Ellipsis)
            val n = session.tabs.size
            Rolling("$n", n, Modifier.padding(start = 7.dp).clearAndSetSemantics { contentDescription = count(n, "tab") }) {
                Text(it, style = MaterialTheme.typography.labelMedium, color = if (on) ink else rx.tertiary)
            }
        }
    }
    if (rail) LazyColumn(modifier.selectableGroup(), state = list, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items(ids.size, key = { ids[it] }) { choice(it) }
    } else Floating(modifier, elevation = 0.dp) {
        LazyRow(Modifier.selectableGroup(), state = list, contentPadding = PaddingValues(5.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            items(ids.size, key = { ids[it] }) { choice(it) }
        }
    }
}

private val tabGap = 14.dp
internal data class TabGridSize(val columns: Int, val width: Dp, val previewHeight: Dp)

/** Measure only the space left after the session rail, system bars and controls. */
internal fun tabGridSize(maxWidth: Dp, maxHeight: Dp, low: Boolean, size: Int, fontScale: Float): TabGridSize {
    val scale = fontScale.coerceIn(1f, 1.55f)
    val roomy = maxWidth >= 580.dp
    val gap = tabGap
    val minWidth = (if (roomy && !low) 248.dp else if (low) 198.dp else 150.dp) * scale
    val columns = ((maxWidth - 32.dp + gap) / (minWidth + gap)).toInt().coerceIn(1, minOf(size.coerceAtLeast(1), if (roomy) 5 else 2))
    val maxCard = when {
        low -> 300.dp
        roomy && columns == 1 -> 410.dp
        roomy -> 352.dp
        columns == 1 -> 292.dp
        else -> 238.dp
    }
    val width = minOf(maxWidth, maxCard * columns + 32.dp + gap * (columns - 1))
    val cardWidth = ((width - 32.dp - gap * (columns - 1)) / columns).coerceAtLeast(1.dp)
    // Keep the header and a useful preview in view, even in a short split-screen window.
    val previewHeight = minOf(cardWidth / (if (roomy || low) 1.32f else 0.72f), (maxHeight - 88.dp).coerceAtLeast(76.dp + 42.dp * scale))
    return TabGridSize(columns, width, previewHeight)
}

@Composable
private fun TabGrid(
    c: Controller, hub: HostHub, st: HostState, s: SessionView, rows: List<TabRow>, currentBlock: String?, low: Boolean, born: Long,
    creating: Boolean, pinnedTabs: List<String>, newTab: () -> Unit,
) {
    val online = st.link == LinkState.Online
    val motion = animated()
    val ids = remember(s.tabs) { s.tabs.map { it.id } }
    val order = remember(s.id, ids, online) { TabOrder(ids) }
    val cards = remember(rows, order.ids) {
        if (order.ids == ids) rows else order.ids.mapNotNull(rows.associateBy { it.tab.id }::get)
    }
    var chosen by remember { mutableStateOf<String?>(null) }
    val closing = remember(s.id) { mutableStateMapOf<String, Boolean>() }
    val scale = LocalDensity.current.fontScale

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (cards.isEmpty()) {
            Column(Modifier.widthIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                EmptyState("This session has no tabs", size = if (low) 64.dp else 96.dp) {
                    if (online) BigButton("New tab", newTab, icon = Glyphs.NewTab, busy = creating)
                    else if (hub.host.enabled) BigButton("Reconnect", { hub.restart() }, icon = Glyphs.Refresh)
                }
            }
            return@BoxWithConstraints
        }
        val (columns, width, previewHeight) = tabGridSize(maxWidth, maxHeight, low, cards.size, scale)
        val gap = tabGap
        val currentIndex = remember(ids, currentBlock) { rows.indexOfFirst { it.tab.panes.any { p -> p.blockId == currentBlock } } }
        val grid = rememberLazyGridState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0) / columns * columns)
        val gestures = order.gestures(grid, online) { order.commit(c, hub, s.id, it) }
        val scope = rememberCoroutineScope()
        fun move(id: String, slot: Int): Boolean {
            if (order.pending || slot !in order.ids.indices || id !in order.ids) return false
            order.move(id, slot)
            order.commit(c, hub, s.id, id)
            // A menu or TalkBack can move a tab beyond the visible rows.
            val layout = grid.layoutInfo
            val target = layout.visibleItemsInfo.firstOrNull { it.index == slot }
            if (target == null || target.offset.y < layout.viewportStartOffset ||
                target.offset.y + target.size.height > layout.viewportEndOffset) {
                scope.launch { if (motion) grid.animateScrollToItem(slot) else grid.scrollToItem(slot) }
            }
            return true
        }

        LazyVerticalGrid(
            GridCells.Fixed(columns), Modifier.width(width).fillMaxHeight().padding(horizontal = 16.dp).then(gestures),
            grid, contentPadding = PaddingValues(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
        ) {
            itemsIndexed(cards, key = { _, r -> r.tab.id }) { i, row ->
                val id = row.tab.id
                val lifted = order.held == id
                val current = row.tab.panes.any { it.blockId == currentBlock }
                val rise = animateFloatAsState(if (lifted) 1.05f else 1f, moving(spring(0.6f, Spring.StiffnessMedium)), label = "lift")
                val going = animateFloatAsState(if (chosen == null) 0f else 1f, moving(tween(240, easing = swift)), label = "going")
                val first = remember { SystemClock.uptimeMillis() - born < 500 }
                val stagger = remember { (i - grid.firstVisibleItemIndex).coerceIn(0, 6) * 24L }
                val placement = when {
                    lifted || chosen == id -> Modifier.zIndex(2f)
                    motion -> Modifier.animateItem()
                    else -> Modifier
                }
                Box(
                    placement.graphicsLayer {
                        val k = going.value
                        scaleX = rise.value * (if (chosen == id) 1f + 0.14f * k else 1f - 0.08f * k)
                        scaleY = scaleX
                        alpha = if (chosen == id) 1f else 1f - 0.75f * k
                        val shift = order.translation(grid, id)
                        translationX = shift.x
                        translationY = shift.y
                    }.play(Unit, spring(0.8f, 340f), first, first = true, after = if (current) 0L else stagger) { k ->
                        if (current) {
                            scaleX = 1.24f - 0.24f * k
                            scaleY = scaleX
                        } else {
                            scaleX = 0.88f + 0.12f * k
                            scaleY = scaleX
                            alpha = k.coerceIn(0f, 1f)
                            translationY = (1f - k) * 26.dp.toPx()
                        }
                    },
                ) {
                    fun close() {
                        val state = hub.state.value
                        val live = state.views[s.id] ?: return
                        val tab = live.tabs.firstOrNull { it.id == id } ?: return
                        if (state.link != LinkState.Online || id in closing) return
                        closing[id] = true
                        c.closeTab(hub, live, tab).invokeOnCompletion { closing.remove(id) }
                    }
                    PullAway({ online && id !in closing && order.held == null && !grid.canScrollForward }, ::close) {
                        TabCard(c, hub, st, s, row, currentBlock, previewHeight, i, order.pending, id in closing, "${hub.host.id}/$id" in pinnedTabs, ::move, ::close) { pane ->
                            chosen = id
                            c.open(hub, s.id, pane.blockId)
                        }
                    }
                }
            }
        }
    }
}

private enum class TabMenuPage { Actions, Sessions, Panes }

/** The header manages the tab. Its miniature opens the program that needs attention. */
@Composable
private fun TabCard(
    c: Controller, hub: HostHub, st: HostState, s: SessionView, r: TabRow, currentBlock: String?, height: Dp, position: Int,
    movingTab: Boolean, closing: Boolean, pinned: Boolean, onMove: (String, Int) -> Boolean, onClose: () -> Unit, onOpen: (Pane) -> Unit,
) {
    val current = r.tab.panes.any { it.blockId == currentBlock }
    val pinLabel = if (pinned) "Unpin tab" else "Pin tab"
    var menu by remember { mutableStateOf<TabMenuPage?>(null) }
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    val shape = RoundedCornerShape(22.dp)
    val asks = r.state == ActivityState.Blocked || r.state == ActivityState.Error
    val edge = if (current) rx.accent else if (r.state == ActivityState.Blocked) rx.warning.copy(alpha = 0.6f) else rx.strokeSubtle
    val online = st.link == LinkState.Online && !closing
    val canMove = online && !movingTab
    val earlier = canMove && position > 0
    val later = canMove && position < s.tabs.lastIndex
    val pane = r.pane
    fun move(by: Int): Boolean {
        if (!canMove || !onMove(r.tab.id, position + by)) return false
        feel(Feel.Tick)
        return true
    }
    Column(Modifier.springy(source, 0.97f).clip(shape).background(rx.card).border(if (current) 2.5.dp else 1.dp, edge, shape)) {
        Box {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Tab options") { menu = TabMenuPage.Actions }
                .heightIn(min = 48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                ProgramTile(r.program, 24.dp, r.others, r.unread)
                Column(Modifier.padding(start = 9.dp, top = 5.dp, bottom = 5.dp).weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (r.detail.isNotEmpty()) Text(r.detail, style = MaterialTheme.typography.labelSmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (pinned) Icon(Glyphs.Pin, "Pinned", Modifier.size(14.dp), tint = rx.secondary)
                if (closing) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Spinner(Modifier.size(18.dp).semantics { contentDescription = "Closing tab" }, rx.secondary, 2.dp)
                } else IconTap(Glyphs.Close, "Close ${r.title}", onClose, size = 16.dp, reach = 48.dp, enabled = online)
            }
            Menu(menu != null, { menu = null }) {
                when (menu) {
                    TabMenuPage.Sessions -> {
                        item("Move to session", Glyphs.ArrowLeft, stay = true) { menu = TabMenuPage.Actions }
                        line()
                        st.sessions.filter { it.id != s.id }.forEach { target ->
                            item(target.label.ifBlank { "Session" }, note = count(target.tabs.size, "tab"), enabled = online) {
                                c.attempt { hub.transferTab(s.id, r.tab.id, target.id) }
                            }
                        }
                    }
                    TabMenuPage.Panes -> {
                        label(r.title)
                        PaneChoices(r.tab, st, currentBlock, onOpen)
                    }
                    else -> {
                        label(r.title)
                        item(pinLabel, Glyphs.Pin, enabled = !closing) { c.pinTab(hub, r.tab, !pinned) }
                        item("Rename…", Glyphs.Pencil, enabled = online) { c.rename = RenameRequest(hub, LabelKind.Tab, s.id, r.tab.id, r.tab.label) }
                        if (pane != null) {
                            item("Pane details", Glyphs.Info) { c.details = Screen.Terminal(hub.host.id, s.id, pane.blockId) }
                            item("Arrange panes…", Glyphs.Panels, enabled = online) {
                                onOpen(pane)
                                c.arranging = true
                            }
                        }
                        if (s.tabs.size > 1 || st.sessions.size > 1) line()
                        if (s.tabs.size > 1) {
                            item("Move earlier", Glyphs.ArrowLeft, enabled = earlier) { move(-1) }
                            item("Move later", Glyphs.ArrowRight, enabled = later) { move(1) }
                        }
                        if (st.sessions.size > 1) item("Move to session", Glyphs.Terminal, enabled = canMove, more = true, stay = true) { menu = TabMenuPage.Sessions }
                        line()
                        item("Close tab", Glyphs.Close, danger = true, enabled = online, onClick = onClose)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(height).background(Color(LocalTermTheme.current.background))) {
            if (pane != null && pane.isTerminal && pane.unavailable == null) Preview(c, hub, s.id, pane.blockId)
            else Box(Modifier.fillMaxSize().background(rx.well).padding(14.dp), contentAlignment = Alignment.Center) {
                Text(pane?.unavailable ?: pane?.displayName ?: "No panes", style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            // A miniature is one focus stop, including the state spoken over the terminal.
            Box(Modifier.fillMaxSize().clickable(source, LocalIndication.current, enabled = pane != null, role = Role.Button, onClickLabel = "Open tab") {
                if (pane != null) onOpen(pane)
            }.semantics {
                contentDescription = "${r.title}, tab ${position + 1} of ${s.tabs.size}"
                selected = current
                stateDescription = listOfNotNull(
                    if (pinned) "Pinned" else null,
                    if (r.unread) "Unread" else null,
                    if (r.state != ActivityState.Idle) activityLabel(r.state, r.status?.kind) else null,
                    if (asks) r.says else null,
                ).distinct().joinToString(", ").ifBlank { if (current) "Current tab" else "Idle" }
                customActions = buildList {
                    add(CustomAccessibilityAction("Tab options") { menu = TabMenuPage.Actions; true })
                    if (!closing) add(CustomAccessibilityAction(pinLabel) { c.pinTab(hub, r.tab, !pinned); true })
                    if (earlier) add(CustomAccessibilityAction("Move earlier") { move(-1) })
                    if (later) add(CustomAccessibilityAction("Move later") { move(1) })
                    if (online) add(CustomAccessibilityAction("Close tab") { onClose(); true })
                }
            })
            if (asks) Row(
                Modifier.align(Alignment.BottomCenter).padding(6.dp).popIn().fillMaxWidth().clip(RoundedCornerShape(15.dp))
                    .background(if (r.state == ActivityState.Blocked) rx.warningSoft else rx.dangerSoft).padding(horizontal = 9.dp, vertical = 8.dp).clearAndSetSemantics {},
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusMark(r.state, size = 20.dp)
                Text(r.says, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else if (r.state == ActivityState.Working || r.state == ActivityState.Done && r.unread) {
                Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).popIn().clip(CircleShape).background(rx.raised).padding(6.dp).clearAndSetSemantics {}) {
                    StatusMark(r.state, progress = r.status?.progress, size = 18.dp)
                }
            }
            if (r.tab.panes.size > 1) {
                Box(Modifier.align(Alignment.TopEnd).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Choose pane") {
                    menu = TabMenuPage.Panes
                }.sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                    PaneCount(r.tab.panes.size, Modifier.clip(CircleShape).background(rx.raised).padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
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
    val link by hub.watch { it.link }
    var unavailable by remember(hub, sessionId, blockId) { mutableStateOf(false) }
    var term by remember(hub, sessionId, blockId) { mutableStateOf<NativeTerminal?>(null) }
    val constrained by rememberUpdatedState(LocalConstrained.current)
    VisibleEffect(hub, sessionId, blockId, theme) {
        var last: String? = null
        var interval = 4_000L
        while (true) {
            hub.state.first { it.link == LinkState.Online }
            val text = hub.previewEnd(sessionId, blockId)
            unavailable = text == null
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
    DisposableEffect(hub, sessionId, blockId) { onDispose { term?.free(); term = null } }
    if (term == null) {
        if (link == LinkState.Online && !unavailable) PreviewSkeleton()
        else Box(Modifier.fillMaxSize().background(rx.well).padding(10.dp), contentAlignment = Alignment.Center) {
            Text(if (link == LinkState.Online) "Preview unavailable" else linkWord(hub.host.enabled, link),
                style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    AndroidView(
        factory = { TerminalView(it).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO } },
        update = { v ->
            v.configure(settings.copy(fontSize = 8f), theme, fonts)
            v.showPreview(term)
        },
        // A picture that has just arrived comes out of the background it's on.
        modifier = Modifier.play(Unit, tween(260), first = true) { k -> alpha = k }.fillMaxSize(),
    )
}
