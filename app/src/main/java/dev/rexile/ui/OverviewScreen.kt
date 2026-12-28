package dev.rexile.ui

import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.fillMaxHeight
import dev.rexile.term.TermTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.HostState
import dev.rexile.core.LabelKind
import dev.rexile.core.SessionView
import dev.rexile.core.int
import dev.rexile.term.Fonts
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Every tab of a session as a live miniature, on black whatever the theme. Swipe sideways for other sessions,
 * and hold a tab to move it.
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
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val st by hub.state.collectAsStateWithLifecycle()
    val sessions = st.sessions
    val currentBlock = (c.stack.getOrNull(c.stack.size - 2) as? Screen.Terminal)?.blockId
    val pager = rememberPagerState(sessions.indexOfFirst { it.id == at.sessionId }.coerceAtLeast(0)) { sessions.size }
    var pick by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val page = sessions.getOrNull(pager.currentPage)
    // The tab that was on screen, or the session's own choice on the pages to the side.
    val tab = page?.tabs?.firstOrNull { t -> t.panes.any { it.blockId == currentBlock } } ?: page?.tabs?.firstOrNull { it.id == page.activeTab } ?: page?.tabs?.firstOrNull()
    val row = tab?.let { TabRow(it, st, true) }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Glyphs.Close, "Close overview", { c.back() }, size = 42.dp)
            Row(Modifier.weight(1f).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (row != null) ProgramTile(row.program, 30.dp, row.others, behind = Color.Black)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(row?.title.orEmpty(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(page?.label.orEmpty(), style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box {
                RoundButton(Glyphs.More, "More actions", { more = true }, size = 42.dp)
                Menu(more, { more = false }) {
                    item("New tab", Glyphs.NewTab) { page?.let { c.newTab(hub, it.id) } }
                    item("Rename session…", Glyphs.Pencil) { page?.let { c.rename = RenameRequest(hub, LabelKind.Session, it.id, it.id, it.label) } }
                    line()
                    item("Close session", Glyphs.Close, danger = true) { page?.let { c.confirmClose(hub, it) } }
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(1f), key = { sessions.getOrNull(it)?.id ?: it }) { i ->
            sessions.getOrNull(i)?.let { s -> CompositionLocalProvider(LocalTermTheme provides term) { TabGrid(c, hub, st, s, currentBlock) } }
        }
        Box {
            Floating {
                Row(Modifier.clickable { pick = true }.padding(horizontal = 18.dp).height(42.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(hub.host.icon.vector(), null, Modifier.size(17.dp), tint = rx.secondary)
                    Text(hub.host.name, Modifier.padding(horizontal = 9.dp), style = MaterialTheme.typography.titleSmall)
                    Icon(Glyphs.UpDown, "Switch host", Modifier.size(14.dp), tint = rx.tertiary)
                }
            }
            Menu(pick, { pick = false }) {
                hubs.forEach { h ->
                    val other by h.state.collectAsStateWithLifecycle()
                    item(h.host.name, if (h === hub) Glyphs.Check else h.host.icon.vector(), enabled = h === hub || other.order.isNotEmpty()) {
                        if (h !== hub) other.order.firstOrNull()?.let { c.stack[c.stack.lastIndex] = Screen.Overview(h.host.id, it) }
                    }
                }
                line()
                item("Add Host", Glyphs.Globe) { c.pairing = true }
            }
        }
        Text(page?.label.orEmpty(), Modifier.padding(top = 14.dp, start = 24.dp, end = 24.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.height(34.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (sessions.size in 2..12) repeat(sessions.size) { i ->
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (i == pager.currentPage) Color.White else Color.White.copy(alpha = 0.3f)))
            }
        }
    }
}

@Composable
private fun TabGrid(c: Controller, hub: HostHub, st: HostState, s: SessionView, currentBlock: String?) {
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val haptics = LocalView.current
    // The order under the finger, until the server's catches up with it.
    var order by remember(s.tabs.map { it.id }) { mutableStateOf(s.tabs.map { it.id }) }
    var held by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grip by remember { mutableStateOf(Offset.Zero) }
    val latest by rememberUpdatedState(s)
    val tabs = order.mapNotNull { id -> s.tabs.firstOrNull { it.id == id } }
    // A tab on its own sits in the middle, not in the first column.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    if (tabs.isEmpty()) Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("This session has no tabs", color = rx.secondary)
        BigButton("New tab", { c.newTab(hub, s.id) }, Modifier.padding(top = 16.dp), Glyphs.NewTab)
    }
    LazyVerticalGrid(
        GridCells.Adaptive(152.dp),
        (if (tabs.size == 1) Modifier.fillMaxHeight().width(220.dp) else Modifier.fillMaxSize()).pointerInput(s.id) {
            detectDragGesturesAfterLongPress(
                onDragStart = { at ->
                    grid.layoutInfo.visibleItemsInfo.firstOrNull { i -> androidx.compose.ui.geometry.Rect(i.offset.toOffset(), i.size.toSize()).contains(at) }?.let {
                        held = it.key as? String
                        finger = at
                        grip = at - it.offset.toOffset()
                        haptics.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                },
                onDragEnd = {
                    val id = held
                    held = null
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
                    haptics.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
                val edge = 80.dp.toPx()
                if (finger.y < edge) scope.launch { grid.scrollBy(-12f) } else if (finger.y > size.height - edge) scope.launch { grid.scrollBy(12f) }
            }
        },
        grid, contentPadding = PaddingValues(18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        items(tabs, key = { it.id }) { t ->
            val lifted = held == t.id
            val rise by animateFloatAsState(if (lifted) 1.05f else 1f, spring(0.6f, Spring.StiffnessMedium), label = "lift")
            Box(
                (if (lifted) Modifier.zIndex(2f) else Modifier.animateItem()).graphicsLayer {
                    scaleX = rise
                    scaleY = rise
                    if (lifted) grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == t.id }?.let { i ->
                        translationX = finger.x - grip.x - i.offset.x
                        translationY = finger.y - grip.y - i.offset.y
                    }
                },
            ) { TabCard(c, hub, s, TabRow(t, st, true), t.panes.any { p -> p.blockId == currentBlock }) }
        }
    }
    }
}

@Composable
private fun TabCard(c: Controller, hub: HostHub, s: SessionView, r: TabRow, current: Boolean) {
    var menu by remember { mutableStateOf(false) }
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.7f).border(if (current) 2.5.dp else 0.75.dp, if (current) Color.White else rx.strokeSubtle, RoundedCornerShape(22.dp))
                .padding(if (current) 4.5.dp else 0.75.dp).clip(RoundedCornerShape(if (current) 17.5.dp else 21.dp)).background(Color(LocalTermTheme.current.background)),
        ) {
            r.pane?.let { Preview(c, hub, s.id, it.blockId) }
            // Sits over the preview, which is a plain view, to catch the tap.
            Box(Modifier.fillMaxSize().clickable(onClickLabel = "Open ${r.title}") { r.pane?.let { c.open(hub, s.id, it.blockId) } })
            when (r.state) {
                ActivityState.Blocked -> Box(Modifier.align(Alignment.BottomStart).padding(8.dp)) { Pill("Needs you", rx.warning, rx.warningSoft) }
                ActivityState.Working -> Box(Modifier.align(Alignment.BottomStart).padding(8.dp).clip(CircleShape).background(rx.raised).padding(horizontal = 9.dp, vertical = 7.dp)) { WorkingDots() }
                else -> {}
            }
            RoundButton(Glyphs.Close, "Close ${r.title}", { c.closeTab(hub, s, r.tab) }, Modifier.align(Alignment.TopEnd).padding(7.dp), size = 28.dp)
        }
        Box {
            Row(Modifier.padding(top = 10.dp).clip(RoundedCornerShape(9.dp)).clickable(onClickLabel = "Tab options") { menu = true }.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ProgramTile(r.program, 23.dp, r.others, r.unread, behind = Color.Black)
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.titleSmall.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (r.detail.isNotEmpty()) Text(r.detail, style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Glyphs.More, "Tab options", Modifier.padding(horizontal = 4.dp).size(17.dp), tint = rx.tertiary)
            }
            Menu(menu, { menu = false }) {
                item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(hub, LabelKind.Tab, s.id, r.tab.id, r.tab.label) }
                val live by hub.state.collectAsStateWithLifecycle()
                live.sessions.filter { it.id != s.id }.take(6).forEach { o -> item("Move to ${o.label}", Glyphs.ArrowRight) { c.attempt { hub.transferTab(s.id, r.tab.id, o.id) } } }
                line()
                item("Close tab", Glyphs.Close, danger = true) { c.closeTab(hub, s, r.tab) }
            }
        }
    }
}

private val bareNewline = Regex("(?<!\r)\n")

/** Draws a terminal's screen without attaching to it, refreshed every few seconds. */
@Composable
private fun Preview(c: Controller, hub: HostHub, sessionId: String, blockId: String) {
    val context = LocalContext.current
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val theme = LocalTermTheme.current
    val fonts = remember(settings.font) { Fonts.load(context, c.graph.store.fontDir, settings.font) }
    var term by remember(blockId) { mutableStateOf<NativeTerminal?>(null) }
    VisibleEffect(hub, sessionId, blockId, theme) {
        var last: String? = null
        var interval = 4_000L
        while (true) {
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
            delay(interval + hub.rttMs * 10)
        }
    }
    DisposableEffect(blockId) { onDispose { term?.free(); term = null } }
    AndroidView(
        factory = { TerminalView(it) },
        update = { v ->
            v.configure(settings.copy(fontSize = 8f), theme, fonts)
            v.showPreview(term)
        },
        modifier = Modifier.fillMaxSize(),
    )
}
