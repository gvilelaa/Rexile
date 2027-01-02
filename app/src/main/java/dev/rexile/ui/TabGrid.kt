package dev.rexile.ui

import android.os.SystemClock
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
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
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
internal fun TabGrid(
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
