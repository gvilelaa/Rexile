package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.core.Layouts.at
import dev.rexile.data.EdgeColor
import dev.rexile.data.EdgeMotion
import dev.rexile.data.PaneMotion
import kotlin.math.roundToInt

/** The desktop and touch positions both start at the left. Text and controls keep the device's direction. */
internal val paneOrigin = AbsoluteAlignment.TopLeft

internal fun Modifier.paneBounds(r: Rect4, w: Dp, h: Dp) =
    absoluteOffset(w * r.x, h * r.y).size(w * r.w, h * r.h)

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
internal fun rememberLiveSplits(tab: Tab): LiveSplits {
    val live = remember(tab.id) { LiveSplits() }
    LaunchedEffect(tab.layout) {
        kotlinx.coroutines.delay(400)
        live.ratios.clear()
    }
    return live
}

/** The dividers of a tab. Each shows a grip to hold, catches in the middle, and goes there by itself after two taps. */
@Composable
internal fun Dividers(hub: HostHub, sessionId: String, layout: LayoutNode, live: LiveSplits, w: Dp, h: Dp, small: Boolean = false) {
    val frames = Layouts.frames(layout, live.ratios)
    val feel by rememberUpdatedState(LocalFeel.current)
    layout.splits().forEach { s ->
        val f = frames[s.id] ?: return@forEach
        val k = live.ratios[s.id] ?: s.ratio
        val reach = 28.dp
        key(s.id) {
            val now by rememberUpdatedState(k)
            var held by remember { mutableStateOf(false) }
            val place = if (s.horizontal) {
                Modifier.absoluteOffset(w * (f.x + f.w * k) - reach / 2, h * f.y).size(reach, h * f.h)
            } else {
                Modifier.absoluteOffset(w * f.x, h * (f.y + f.h * k) - reach / 2).size(w * f.w, reach)
            }
            fun even() { live.drag(hub, sessionId, s, 0.5f, last = true); feel(Feel.Drop) }
            Box(
                place.semantics {
                    contentDescription = if (s.horizontal) "Width of left pane" else "Height of top pane"
                    progressBarRangeInfo = ProgressBarRangeInfo(k.coerceIn(0.08f, 0.92f), 0.08f..0.92f)
                    setProgress { fraction ->
                        live.drag(hub, sessionId, s, fraction, last = true)
                        true
                    }
                    customActions = listOf(CustomAccessibilityAction("Make both sides even") { even(); true })
                }.pointerInput(s.id) { detectTapGestures(onDoubleTap = { even() }) }.pointerInput(s.id, s.horizontal, f.w, f.h, w, h) {
                    var r = 0f
                    val length = (if (s.horizontal) w.toPx() * f.w else h.toPx() * f.h).coerceAtLeast(1f)
                    detectDragGestures({ r = now; held = true; feel(Feel.Lift) }, { held = false; live.drag(hub, sessionId, s, r, last = true); feel(Feel.Drop) }, { held = false }) { change, d ->
                        change.consume()
                        val was = live.ratios[s.id]
                        r = (r + (if (s.horizontal) d.x else d.y) / length).coerceIn(0.08f, 0.92f)
                        live.drag(hub, sessionId, s, r, last = false)
                        if (was != 0.5f && live.ratios[s.id] == 0.5f) feel(Feel.Tick)
                    }
                },
                contentAlignment = Alignment.Center,
            ) {
                val grow = animateFloatAsState(if (held) 1f else 0f, moving(Motion.pop()), label = "grip")
                val rest = rx.tertiary
                val lit = rx.accent
                Canvas(Modifier.fillMaxSize()) {
                    val g = grow.value
                    val long = ((if (small) 24 else 34) + 18 * g).dp.toPx().coerceAtMost(if (s.horizontal) size.height else size.width)
                    val thick = (3.5f + 1.5f * g).dp.toPx()
                    val area = if (s.horizontal) Size(thick, long) else Size(long, thick)
                    drawRoundRect(lerp(rest, lit, g.coerceIn(0f, 1f)), center - Offset(area.width / 2, area.height / 2), area, CornerRadius(thick / 2))
                }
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
    LaunchedEffect(r, held, allowed, how) {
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
        if (k == 1f || !allowed || how == PaneMotion.Off || r.w <= 0 || r.h <= 0) return@graphicsLayer
        transformOrigin = TransformOrigin(0f, 0f)
        translationX = (a.x - r.x) * w.toPx() * (1 - k)
        translationY = (a.y - r.y) * h.toPx() * (1 - k)
        scaleX = 1 + (a.w / r.w - 1) * (1 - k)
        scaleY = 1 + (a.h / r.h - 1) * (1 - k)
    }
}

/** Tablets and unfolded phones draw the tab as the desktop does: splits, with floating panes on top. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PaneLayout(c: Controller, hub: HostHub, s: SessionView, tab: Tab, focused: String, hooks: PaneHooks) {
    val live = rememberLiveSplits(tab)
    val st by hub.state.collectAsStateWithLifecycle()
    val moved = remember(tab.id) { mutableStateMapOf<String, Rect4>() }
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val edge = edgeColor(settings)
    val grip = rx.tertiary
    val sliding = settings.activeEdge && settings.activeEdgeMotion == EdgeMotion.Move
    LaunchedEffect(tab.panes) {
        kotlinx.coroutines.delay(400)
        moved.clear()
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().padding(horizontal = 6.dp).padding(bottom = 2.dp),
        contentAlignment = paneOrigin,
    ) {
        val w = maxWidth
        val h = maxHeight
        val rects = tab.layout?.let { Layouts.rects(it, live.ratios) }.orEmpty()
        tab.panes.filter { it.isTerminal && !it.minimized }.sortedBy { it.floating }.forEach { p ->
            key(p.blockId) {
                val on = p.blockId == focused
                val r = moved[p.layerId]?.let { p.rect.along(p.bounds, it) } ?: rects[p.blockId]?.takeIf { !p.floating } ?: p.rect
                val shape = RoundedCornerShape(if (p.floating) 16.dp else 11.dp)
                val shown = st
                val info = shown.blocks[p.blockId]
                val program = Programs.find(info)
                // The whole window moves, with every pane that's in it.
                val rect by rememberUpdatedState(moved[p.layerId] ?: p.bounds)
                val back = Color(LocalTermTheme.current.background)
                val line by animateColorAsState(if (on && !sliding) edge else rx.strokeSubtle, if (settings.activeEdgeMotion == EdgeMotion.Fade) moving(Motion.tint()) else snap(), label = "edge")
                val paneWidth = w * r.w
                Column(
                    Modifier.paneBounds(r, w, h).gliding(r, w, h, held = live.ratios.isNotEmpty() || p.layerId in moved, settings.paneMotion).padding(3.dp).then(if (p.floating) Modifier.shadow(18.dp, shape) else Modifier).clip(shape).background(back)
                        .border(if (on && settings.activeEdge) 1.5.dp else 1.dp, line, shape).padding(1.5.dp),
                ) {
                    val place = Controller.Place(hub, s, tab, p)
                    var menu by remember { mutableStateOf(false) }
                    fun show() {
                        if (c.place()?.pane?.blockId == p.blockId) return
                        c.switchTo(p.blockId)
                        c.attempt { hub.focusBlock(s.id, p.blockId) }
                    }
                    val source = remember { MutableInteractionSource() }
                    val tapped = remember { LongArray(1) }
                    val feel = LocalFeel.current
                    // A short split above the keyboard needs room for its program. Pane options remain in the dock.
                    val titled = h * r.h >= 96.dp || p.floating
                    if (titled) Row(
                        Modifier.fillMaxWidth().height(44.dp).combinedClickable(source, null, onClickLabel = "Focus", onLongClickLabel = "Pane options", onLongClick = { feel(Feel.Lift); menu = true }) {
                            // The first of two taps counts at once, because focus shouldn't wait to see if there's a second.
                            val t = System.currentTimeMillis()
                            if (t - tapped[0] < 300) c.toggleZoom(place) else show()
                            tapped[0] = t
                        }.then(
                            if (!p.floating) Modifier else Modifier.pointerInput(p.layerId, w, h) {
                                detectDragGestures(onDragStart = { feel(Feel.Lift) }, onDragCancel = { moved.remove(p.layerId) }, onDragEnd = { feel(Feel.Drop); hub.resizeLayer(s.id, p.layerId, moved[p.layerId] ?: rect) }) { change, d ->
                                    change.consume()
                                    val from = moved[p.layerId] ?: rect
                                    moved[p.layerId] = from.copy(
                                        x = (from.x + d.x / w.toPx()).coerceIn(0f, maxOf(0f, 1 - from.w)),
                                        y = (from.y + d.y / h.toPx()).coerceIn(0f, maxOf(0f, 1 - from.h)),
                                    )
                                }
                            },
                        ).padding(start = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The pane with the keyboard has its header in full ink, and the others step back.
                        val ink by animateColorAsState(if (on) rx.content else rx.secondary, moving(Motion.tint()), label = "pane name")
                        val state = info?.status?.state ?: ActivityState.Idle
                        val name = remember(tab, info, settings.generatedTitles) {
                            TabRow(tab, st, settings.generatedTitles, p.blockId).heading ?: program.name.ifEmpty { p.label.ifEmpty { "Terminal" } }
                        }
                        val tint = if (on) rx.secondary else rx.tertiary
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            ProgramTile(program, 20.dp, modifier = Modifier.springy(source, 0.86f), behind = back)
                            if (state != ActivityState.Idle) StatusMark(state, Modifier.padding(start = 6.dp), info?.status?.progress, 15.dp)
                            if (paneWidth >= 152.dp) Text(name, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (paneWidth >= 320.dp) Text(info?.cwd.orEmpty(), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        // What stops an agent is on the pane that it's in.
                        val stop = info?.takeIf { state == ActivityState.Working && program.agent }?.let { stopOf(it, LocalServerOs.current) }
                        if (stop != null && paneWidth >= 130.dp && st.link == LinkState.Online) IconTap(Glyphs.CircleStop, "Stop $name", {
                            feel(Feel.Confirm)
                            Answers.stop(c, hub, s.id, p.blockId, shown, stop.steps)
                        }, Modifier.popIn(), tint = rx.danger, size = 18.dp)
                        Box {
                            IconTap(Glyphs.More, "Options for $name", { menu = true }, tint = tint, size = 18.dp)
                            Menu(menu, { menu = false }) { paneItems(c, place, ::show) }
                        }
                        if (paneWidth >= 220.dp) IconTap(Glyphs.Zoom, "Zoom $name", { c.toggleZoom(place) }, tint = tint, size = 16.dp)
                        if (paneWidth >= 336.dp) IconTap(Glyphs.Close, "Close $name", { c.closePane(hub, s.id, p.blockId) }, tint = tint, size = 17.dp)
                    }
                    val density = LocalDensity.current
                    PaneView(c, hub, s.id, p.blockId, on, Modifier.weight(1f), small = true, share = { lost ->
                        with(density) {
                            // With all of its height back, the pane may have its title again.
                            val title = if (!titled && (h.toPx() + lost) * r.h >= 96.dp.toPx()) 44.dp.toPx() else 0f
                            (lost * r.h - title).roundToInt()
                        }
                    }, hooks = hooks, onFocus = {
                        // Android also moves the focus by itself, when the view that had it goes. Only a touch or a key means it.
                        if (!settings.followFocus || c.following.idleMs(0) < 3_000) show()
                    })
                }
                if (p.floating) Box(
                    Modifier.absoluteOffset(w * (r.x + r.w) - 40.dp, h * (r.y + r.h) - 40.dp).size(44.dp).semantics { contentDescription = "Resize window" }.drawBehind {
                        // Two strokes across the corner that can be held.
                        for (d in listOf(11, 17)) drawLine(grip, Offset(size.width - 8.dp.toPx(), size.height - (8 + d).dp.toPx() + 3.dp.toPx()), Offset(size.width - (8 + d).dp.toPx() + 3.dp.toPx(), size.height - 8.dp.toPx()), 1.75.dp.toPx(), StrokeCap.Round)
                    }.pointerInput(p.layerId, w, h) {
                        detectDragGestures(onDragCancel = { moved.remove(p.layerId) }, onDragEnd = { hub.resizeLayer(s.id, p.layerId, moved[p.layerId] ?: rect) }) { change, d ->
                            change.consume()
                            val from = moved[p.layerId] ?: rect
                            moved[p.layerId] = from.copy(
                                w = (from.w + d.x / w.toPx()).coerceAtLeast(0.2f).coerceAtMost(1 - from.x),
                                h = (from.h + d.y / h.toPx()).coerceAtLeast(0.2f).coerceAtMost(1 - from.y),
                            )
                        }
                    },
                )
            }
        }
        if (sliding) tab.panes.firstOrNull { it.blockId == focused && !it.minimized }?.let { p ->
            val r = moved[p.layerId]?.let { p.rect.along(p.bounds, it) } ?: rects[p.blockId]?.takeIf { !p.floating } ?: p.rect
            val spec = if (live.ratios.isNotEmpty() || p.layerId in moved) snap<Float>() else moving(spring(0.9f, Spring.StiffnessMedium))
            val x by animateFloatAsState(r.x, spec, label = "edge x")
            val y by animateFloatAsState(r.y, spec, label = "edge y")
            val wide by animateFloatAsState(r.w, spec, label = "edge w")
            val tall by animateFloatAsState(r.h, spec, label = "edge h")
            // Only the stroke moves. Measuring the terminal on every animation frame would reflow its text.
            Canvas(Modifier.matchParentSize()) {
                val stroke = 1.5.dp.toPx()
                val inset = 3.dp.toPx() + stroke / 2
                val area = Size(size.width * wide - 2 * inset, size.height * tall - 2 * inset)
                if (area.width > 0f && area.height > 0f) {
                    val corner = (if (p.floating) 16.dp else 11.dp).toPx() - stroke / 2
                    drawRoundRect(edge, Offset(size.width * x + inset, size.height * y + inset), area, CornerRadius(corner), style = Stroke(stroke))
                }
            }
        }
        tab.layout?.let { if (tab.panes.none { p -> p.floating && !p.minimized }) Dividers(hub, s.id, it, live, w, h) }
    }
}
