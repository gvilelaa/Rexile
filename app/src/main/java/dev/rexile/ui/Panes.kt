package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.TransformOrigin
import dev.rexile.data.EdgeColor
import dev.rexile.data.EdgeMotion
import dev.rexile.data.PaneMotion
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.LayoutNode
import dev.rexile.core.Layouts
import dev.rexile.core.Layouts.at
import dev.rexile.core.Pane
import dev.rexile.core.Programs
import dev.rexile.core.Rect4
import dev.rexile.core.SessionView
import dev.rexile.core.Side
import dev.rexile.core.Tab
import dev.rexile.core.splits

/** Ratios of the dividers that a finger is moving, ahead of the server's answer. */
class LiveSplits {
    val ratios = mutableStateMapOf<String, Float>()
    private var sent = 0L

    fun drag(hub: HostHub, sessionId: String, s: LayoutNode.Split, ratio: Float, last: Boolean) {
        // The middle is a common choice, so the divider catches there.
        val r = (if (kotlin.math.abs(ratio - 0.5f) < 0.018f) 0.5f else ratio).coerceIn(0.08f, 0.92f)
        ratios[s.id] = r
        val now = System.currentTimeMillis()
        if (!last && now - sent < 60) return
        sent = now
        hub.resizePane(sessionId, s.at(r))
    }
}

/** Keeps moved dividers in place until the layout that includes them arrives. */
@Composable
private fun rememberLiveSplits(tab: Tab): LiveSplits {
    val live = remember(tab.id) { LiveSplits() }
    LaunchedEffect(tab.layout) {
        kotlinx.coroutines.delay(400)
        live.ratios.clear()
    }
    return live
}

@Composable
private fun Dividers(hub: HostHub, sessionId: String, layout: LayoutNode, live: LiveSplits, w: Dp, h: Dp, grip: Boolean) {
    val frames = Layouts.frames(layout, live.ratios)
    layout.splits().forEach { s ->
        val f = frames[s.id] ?: return@forEach
        val k = live.ratios[s.id] ?: s.ratio
        val now by rememberUpdatedState(k)
        val reach = 26.dp
        key(s.id) {
            var held by remember { mutableStateOf(false) }
            val place = if (s.horizontal) Modifier.offset(w * (f.x + f.w * k) - reach / 2, h * f.y).size(reach, h * f.h) else Modifier.offset(w * f.x, h * (f.y + f.h * k) - reach / 2).size(w * f.w, reach)
            Box(
                place.semantics { contentDescription = "Divider. Drag to resize." }.pointerInput(s.id, s.horizontal, f.w, f.h) {
                    var r = 0f
                    val length = (if (s.horizontal) w.toPx() * f.w else h.toPx() * f.h).coerceAtLeast(1f)
                    detectDragGestures({ r = now; held = true }, { held = false; live.drag(hub, sessionId, s, r, last = true) }, { held = false }) { change, d ->
                        change.consume()
                        r += (if (s.horizontal) d.x else d.y) / length
                        live.drag(hub, sessionId, s, r, last = false)
                    }
                },
                contentAlignment = Alignment.Center,
            ) {
                if (grip || held) Box((if (s.horizontal) Modifier.size(4.dp, 30.dp) else Modifier.size(30.dp, 4.dp)).clip(CircleShape).background(if (held) rx.accent else rx.tertiary))
            }
        }
    }
}

// ---- Tablets ----

/** The mark around the pane that has the keyboard, in a color from the theme. */
@Composable
private fun edgeColor(s: dev.rexile.data.Settings): Color {
    val t = LocalTermTheme.current
    val c = when (s.activeEdgeColor) {
        EdgeColor.Accent -> rx.accent
        EdgeColor.Text -> rx.content
        else -> Color(t.ansi[listOf(EdgeColor.Red, EdgeColor.Green, EdgeColor.Yellow, EdgeColor.Blue, EdgeColor.Magenta, EdgeColor.Cyan).indexOf(s.activeEdgeColor) + 1])
    }
    return if (s.activeEdge) c.copy(alpha = s.activeEdgeOpacity) else rx.strokeSubtle
}

private fun motion(m: PaneMotion): FiniteAnimationSpec<Float> = when (m) {
    PaneMotion.Snappy -> spring(0.95f, Spring.StiffnessMedium)
    PaneMotion.Natural -> spring(0.82f, Spring.StiffnessMediumLow)
    PaneMotion.Off -> snap()
}

/**
 * Moves a pane from where it was to where it now is. It takes its new size at once and only its picture moves, so
 * the terminal in it reflows once.
 */
@Composable
private fun Modifier.gliding(r: Rect4, w: Dp, h: Dp, held: Boolean, how: PaneMotion): Modifier {
    val from = remember { arrayOf(r.copy(x = r.x + r.w * 0.04f, y = r.y + r.h * 0.04f, w = r.w * 0.92f, h = r.h * 0.92f), r) }
    val at = remember { Animatable(0f) }
    val allowed = animated()
    LaunchedEffect(r, held) {
        if (r != from[1]) {
            // From wherever the last move had got to.
            val k = at.value
            val (a, b) = from
            fun mid(x: Float, y: Float) = x + (y - x) * k
            from[0] = if (held) r else Rect4(mid(a.x, b.x), mid(a.y, b.y), mid(a.w, b.w), mid(a.h, b.h))
            from[1] = r
            at.snapTo(if (held) 1f else 0f)
        }
        if (how == PaneMotion.Off || !allowed) at.snapTo(1f) else at.animateTo(1f, motion(how))
    }
    return graphicsLayer {
        // The first frame after a change comes before the effect above has seen it.
        val k = if (r != from[1]) (if (held) 1f else 0f) else at.value
        val a = if (r != from[1]) from[1] else from[0]
        if (k == 1f) return@graphicsLayer
        transformOrigin = TransformOrigin(0f, 0f)
        translationX = (a.x - r.x) * w.toPx() * (1 - k)
        translationY = (a.y - r.y) * h.toPx() * (1 - k)
        scaleX = 1 + (a.w / r.w - 1) * (1 - k)
        scaleY = 1 + (a.h / r.h - 1) * (1 - k)
    }
}

/** Tablets and unfolded phones draw the tab as the desktop does: splits, with floating panes on top. */
@Composable
fun PaneLayout(c: Controller, hub: HostHub, s: SessionView, tab: Tab, focused: String, hooks: PaneHooks) {
    val live = rememberLiveSplits(tab)
    val st by hub.state.collectAsStateWithLifecycle()
    val moved = remember(tab.id) { mutableStateMapOf<String, Rect4>() }
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val edge = edgeColor(settings)
    val sliding = settings.activeEdge && settings.activeEdgeMotion == EdgeMotion.Move
    LaunchedEffect(tab.panes) {
        kotlinx.coroutines.delay(400)
        moved.clear()
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 6.dp).padding(bottom = 2.dp)) {
        val w = maxWidth
        val h = maxHeight
        val rects = tab.layout?.let { Layouts.rects(it, live.ratios) }.orEmpty()
        tab.panes.filter { it.isTerminal && !it.minimized }.sortedBy { it.floating }.forEach { p ->
            key(p.blockId) {
                val on = p.blockId == focused
                val r = moved[p.layerId] ?: rects[p.blockId]?.takeIf { !p.floating } ?: p.rect
                val shape = RoundedCornerShape(if (p.floating) 16.dp else 11.dp)
                val info = st.blocks[p.blockId]
                val program = Programs.find(info)
                val rect by rememberUpdatedState(r)
                val back = Color(LocalTermTheme.current.background)
                val line by animateColorAsState(if (on && !sliding) edge else rx.strokeSubtle, if (settings.activeEdgeMotion == EdgeMotion.Fade) tween(180) else snap(), label = "edge")
                Column(
                    Modifier.offset(w * r.x, h * r.y).size(w * r.w, h * r.h).gliding(r, w, h, held = live.ratios.isNotEmpty() || p.layerId in moved, settings.paneMotion).padding(3.dp).then(if (p.floating) Modifier.shadow(18.dp, shape) else Modifier).clip(shape).background(back)
                        .border(if (on && settings.activeEdge) 1.5.dp else 1.dp, line, shape).padding(1.5.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().height(30.dp).then(
                            if (!p.floating) Modifier else Modifier.pointerInput(p.layerId) {
                                detectDragGestures(onDragEnd = { hub.resizeLayer(s.id, p.layerId, rect) }) { change, d ->
                                    change.consume()
                                    moved[p.layerId] = rect.copy(x = (rect.x + d.x / w.toPx()).coerceIn(0f, 1 - rect.w), y = (rect.y + d.y / h.toPx()).coerceIn(0f, 1 - rect.h))
                                }
                            },
                        ).padding(start = 9.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProgramTile(program, 17.dp, behind = back)
                        Text(program.name.ifEmpty { p.label }, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = if (on) rx.content else rx.secondary, maxLines = 1)
                        Text(info?.cwd.orEmpty(), Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val place = Controller.Place(hub, s, tab, p)
                        IconTap(Glyphs.Zoom, "Zoom ${program.name}", { c.toggleZoom(place) }, size = 13.dp, reach = 30.dp)
                        IconTap(Glyphs.Close, "Close ${program.name}", { c.closePane(hub, s.id, p.blockId) }, size = 14.dp, reach = 30.dp)
                    }
                    PaneView(c, hub, s.id, p.blockId, on, Modifier.weight(1f), hooks = hooks, onFocus = {
                        if (c.place()?.pane?.blockId != p.blockId) {
                            c.switchTo(p.blockId)
                            c.attempt { hub.focusBlock(s.id, p.blockId) }
                        }
                    })
                }
                if (p.floating) Box(
                    Modifier.offset(w * (r.x + r.w) - 30.dp, h * (r.y + r.h) - 30.dp).size(34.dp).semantics { contentDescription = "Resize window" }.pointerInput(p.layerId) {
                        detectDragGestures(onDragEnd = { hub.resizeLayer(s.id, p.layerId, rect) }) { change, d ->
                            change.consume()
                            moved[p.layerId] = rect.copy(w = (rect.w + d.x / w.toPx()).coerceIn(0.2f, 1 - rect.x), h = (rect.h + d.y / h.toPx()).coerceIn(0.2f, 1 - rect.y))
                        }
                    },
                )
            }
        }
        if (sliding) tab.panes.firstOrNull { it.blockId == focused && !it.minimized }?.let { p ->
            val r = moved[p.layerId] ?: rects[p.blockId]?.takeIf { !p.floating } ?: p.rect
            val spec = spring<Float>(0.9f, Spring.StiffnessMedium)
            val x by animateFloatAsState(r.x, spec, label = "edge x")
            val y by animateFloatAsState(r.y, spec, label = "edge y")
            val wide by animateFloatAsState(r.w, spec, label = "edge w")
            val tall by animateFloatAsState(r.h, spec, label = "edge h")
            Box(Modifier.offset(w * x, h * y).size(w * wide, h * tall).padding(3.dp).border(1.5.dp, edge, RoundedCornerShape(if (p.floating) 16.dp else 11.dp)))
        }
        tab.layout?.let { if (tab.panes.none { p -> p.floating && !p.minimized }) Dividers(hub, s.id, it, live, w, h, grip = false) }
    }
}

// ---- The map ----

private sealed interface Drop {
    val target: String

    data class Swap(override val target: String) : Drop
    data class Beside(override val target: String, val side: Side) : Drop
}

/** What letting go at a point would do: near an edge it splits that pane, and in the middle it trades places. */
private fun dropAt(rects: Map<String, Rect4>, from: String, x: Float, y: Float): Drop? {
    val (id, r) = rects.entries.firstOrNull { (id, r) -> id != from && x in r.x..r.x + r.w && y in r.y..r.y + r.h } ?: return null
    val dx = (x - r.x) / r.w
    val dy = (y - r.y) / r.h
    val near = listOf(Side.Left to dx, Side.Right to 1 - dx, Side.Up to dy, Side.Down to 1 - dy).minBy { it.second }
    return if (near.second < 0.27f) Drop.Beside(id, near.first) else Drop.Swap(id)
}

private fun Drop.area(r: Rect4): Rect4 = when (this) {
    is Drop.Swap -> r
    is Drop.Beside -> when (side) {
        Side.Left -> r.copy(w = r.w / 2)
        Side.Right -> r.copy(x = r.x + r.w / 2, w = r.w / 2)
        Side.Up -> r.copy(h = r.h / 2)
        Side.Down -> r.copy(y = r.y + r.h / 2, h = r.h / 2)
    }
}

/**
 * The tab as the desktop lays it out, small enough to rearrange with a thumb: drag a pane onto another to trade
 * places or onto its edge to split it, and drag the dividers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArrangeSheet(c: Controller, p: Controller.Place, onClose: () -> Unit) {
    val hub = p.hub
    val s = p.session
    val tab = p.tab
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), shape = Sheet, containerColor = rx.raised, dragHandle = null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 20.dp, bottom = 14.dp).navigationBarsPadding()) {
            Row(Modifier.padding(start = 4.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Arrange panes", style = MaterialTheme.typography.titleLarge)
                    Text(if (tab.panes.size > 1) "Drag a pane to move it, or a divider to resize" else "Split this tab to put programs side by side", style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                }
                RoundButton(Glyphs.Close, "Done", onClose, size = 36.dp, container = rx.control)
            }
            PaneMap(c, hub, s, tab, p.pane.blockId)
            Spacer(Modifier.height(16.dp))
            val many = tab.panes.size > 1
            val zoomed = tab.zoomedBlock == p.pane.blockId
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tool("Split right", Glyphs.SplitRight, Modifier.weight(1f)) { c.run("pane.split.right") }
                Tool("Split down", Glyphs.SplitDown, Modifier.weight(1f)) { c.run("pane.split.down") }
                Tool("Balance", Glyphs.Balance, Modifier.weight(1f), many) { c.balance(p) }
                Tool(if (zoomed) "Restore" else "Zoom", if (zoomed) Glyphs.Unzoom else Glyphs.Zoom, Modifier.weight(1f), many) { c.toggleZoom(p) }
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tool(if (p.pane.floating) "Dock" else "Float", Glyphs.Float, Modifier.weight(1f), many) { c.float(p) }
                Tool("New tab", Glyphs.NewTab, Modifier.weight(1f), many) { c.breakOut(p) }
                Tool("Rename", Glyphs.Pencil, Modifier.weight(1f)) { c.run("pane.rename") }
                Tool("Close", Glyphs.Close, Modifier.weight(1f), danger = true) { if (!many) onClose(); c.run("pane.close") }
            }
        }
    }
}

@Composable
private fun Tool(label: String, icon: ImageVector, modifier: Modifier, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) = Column(
    modifier.clip(RoundedCornerShape(16.dp)).background(rx.control).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = 12.dp).alpha(if (enabled) 1f else 0.35f),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    val color = if (danger) rx.danger else rx.content
    Icon(icon, null, Modifier.size(20.dp), tint = color)
    Text(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
}

@Composable
private fun PaneMap(c: Controller, hub: HostHub, s: SessionView, tab: Tab, focused: String) {
    val live = rememberLiveSplits(tab)
    val st by hub.state.collectAsStateWithLifecycle()
    var held by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    val haptics = LocalView.current
    val tiled = tab.layout?.let { Layouts.rects(it, live.ratios) }.orEmpty()
    val rects by rememberUpdatedState(tiled)
    val drop = held?.let { dropAt(tiled, it, finger.x, finger.y) }
    LaunchedEffect(drop) { if (drop != null) haptics.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    BoxWithConstraints(
        Modifier.fillMaxWidth().aspectRatio(1.5f).clip(RoundedCornerShape(20.dp)).background(rx.page).border(0.75.dp, rx.strokeSubtle, RoundedCornerShape(20.dp)).padding(5.dp)
            // Read here, on what stays still. The pane under the finger moves and shrinks as it's dragged.
            .pointerInput(tab.id) {
                fun share(o: Offset) = Offset(o.x / size.width, o.y / size.height)
                fun finish(done: Boolean) {
                    val from = held
                    held = null
                    val to = from?.let { dropAt(rects, it, finger.x, finger.y) }
                    if (done && to != null) c.attempt {
                        when (to) {
                            is Drop.Swap -> hub.swap(s.id, from, to.target)
                            is Drop.Beside -> hub.moveBlock(s.id, from, to.target, to.side)
                        }
                    }
                }
                detectDragGestures(
                    { at ->
                        finger = share(at)
                        held = rects.takeIf { it.size > 1 }?.entries?.firstOrNull { (_, r) -> finger.x in r.x..r.x + r.w && finger.y in r.y..r.y + r.h }?.key
                    },
                    { finish(true) }, { finish(false) },
                ) { change, _ ->
                    change.consume()
                    finger = share(change.position)
                }
            },
    ) {
        val w = maxWidth
        val h = maxHeight
        tab.panes.filter { it.isTerminal }.sortedBy { it.floating }.forEach { p ->
            key(p.blockId) {
                MapPane(p, tiled[p.blockId]?.takeIf { !p.floating } ?: p.rect, w, h, on = p.blockId == focused, info = st.blocks[p.blockId], finger = finger.takeIf { held == p.blockId }) {
                    c.switchTo(p.blockId)
                    c.attempt { hub.focusBlock(s.id, p.blockId) }
                }
            }
        }
        if (drop != null) tiled[drop.target]?.let { drop.area(it) }?.let { a ->
            Box(Modifier.zIndex(2f).offset(w * a.x, h * a.y).size(w * a.w, h * a.h).padding(4.dp).clip(RoundedCornerShape(12.dp)).background(rx.accent.copy(alpha = 0.22f)).border(2.dp, rx.accent, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Icon(if (drop is Drop.Swap) Glyphs.Swap else Glyphs.Plus, null, Modifier.size(22.dp), tint = rx.accent)
            }
        }
        tab.layout?.let { if (held == null) Dividers(hub, s.id, it, live, w, h, grip = true) }
    }
}

/** A pane on the map. While it's dragged, [finger] is where, as a share of the map. */
@Composable
private fun MapPane(p: Pane, r: Rect4, w: Dp, h: Dp, on: Boolean, info: dev.rexile.core.BlockInfo?, finger: Offset?, onShow: () -> Unit) {
    val program = Programs.find(info)
    val held = finger != null
    val shape = RoundedCornerShape(13.dp)
    val back = Color(LocalTermTheme.current.background)
    // Follows a finger exactly, and glides when the layout changes.
    val glide = if (held) snap<Dp>() else spring(0.82f, Spring.StiffnessMediumLow)
    val x by animateDpAsState(if (finger != null) w * (finger.x - r.w / 2) else w * r.x, glide, label = "x")
    val y by animateDpAsState(if (finger != null) h * (finger.y - r.h / 2) else h * r.y, glide, label = "y")
    val grow by animateFloatAsState(if (held) 0.62f else 1f, spring(0.7f, Spring.StiffnessMedium), label = "grow")
    Column(
        Modifier.zIndex(if (held) 3f else if (p.floating) 1f else 0f).offset(x, y).size(w * r.w, h * r.h).graphicsLayer { scaleX = grow; scaleY = grow; alpha = if (held) 0.92f else if (p.minimized) 0.5f else 1f }
            .padding(3.dp).then(if (p.floating || held) Modifier.shadow(10.dp, shape) else Modifier).clip(shape).background(back)
            .border(if (on) 2.dp else 0.75.dp, if (on) rx.accent else rx.stroke, shape).clickable(onClickLabel = "Show ${program.name}", onClick = onShow).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        ProgramTile(program, 30.dp, dot = info?.unread == true, behind = back)
        if (r.h > 0.3f) {
            Text(program.name.ifEmpty { p.label }, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.labelMedium, color = rx.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.h > 0.45f) Text(info?.cwd.orEmpty(), style = MaterialTheme.typography.labelSmall, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
