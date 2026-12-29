package dev.rexile.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface PaneDrop {
    val target: String

    data class Swap(override val target: String) : PaneDrop
    data class Beside(override val target: String, val side: Side) : PaneDrop
}

/** What letting go at a point would do: near an edge it splits that pane, and in the middle it trades places. */
internal fun dropAt(rects: Map<String, Rect4>, from: String, x: Float, y: Float): PaneDrop? {
    if (from !in rects || x !in 0f..1f || y !in 0f..1f) return null
    val (id, r) = rects.entries.firstOrNull { (_, r) -> r.contains(x, y) } ?: return null
    if (id == from) return null
    val dx = (x - r.x) / r.w
    val dy = (y - r.y) / r.h
    val near = listOf(Side.Left to dx, Side.Right to 1 - dx, Side.Up to dy, Side.Down to 1 - dy).minBy { it.second }
    return if (near.second < 0.27f) PaneDrop.Beside(id, near.first) else PaneDrop.Swap(id)
}

private fun Rect4.contains(px: Float, py: Float) =
    w > 0 && h > 0 && px >= x && py >= y && px < x + w && py < y + h

internal fun PaneDrop.area(r: Rect4): Rect4 = when (this) {
    is PaneDrop.Swap -> r
    is PaneDrop.Beside -> when (side) {
        Side.Left -> r.copy(w = r.w / 2)
        Side.Right -> r.copy(x = r.x + r.w / 2, w = r.w / 2)
        Side.Up -> r.copy(h = r.h / 2)
        Side.Down -> r.copy(y = r.y + r.h / 2, h = r.h / 2)
    }
}

private fun Controller.placePane(p: Controller.Place, from: String, drop: PaneDrop) = attempt {
    val state = p.hub.state.value
    val tab = state.views[p.session.id]?.tabs?.firstOrNull { it.id == p.tab.id } ?: return@attempt
    val tiled = tab.layout?.leaves().orEmpty()
    if (state.link != LinkState.Online || from !in tiled || drop.target !in tiled || drop.target == from) return@attempt
    when (drop) {
        is PaneDrop.Swap -> p.hub.swap(p.session.id, from, drop.target)
        is PaneDrop.Beside -> p.hub.moveBlock(p.session.id, from, drop.target, drop.side)
    }
}

/** The divider moves in the opposite direction for a pane after it. */
internal fun LayoutNode.Split.paneRatio(id: String, current: Float, grow: Boolean): Float {
    val sign = when (id) {
        in before.leaves() -> 1f
        in after.leaves() -> -1f
        else -> return current
    }
    val change = sign * if (grow) 0.1f else -0.1f
    // Some desktop layouts already lie beyond the touch divider's stops.
    return (current + change).coerceIn(minOf(current, 0.08f), maxOf(current, 0.92f))
}

/** A way to share a tab, made by splitting: which pane, counted from 0 as they're made, and to which side. */
private enum class Template(val title: String, val cuts: List<Pair<Int, Side>>, val shape: List<Rect4>) {
    Columns("Side by side", listOf(0 to Side.Right), listOf(Rect4(0f, 0f, 0.5f, 1f), Rect4(0.5f, 0f, 0.5f, 1f))),
    Rows("Stacked", listOf(0 to Side.Down), listOf(Rect4(0f, 0f, 1f, 0.5f), Rect4(0f, 0.5f, 1f, 0.5f))),
    Main("One and two", listOf(0 to Side.Right, 1 to Side.Down), listOf(Rect4(0f, 0f, 0.5f, 1f), Rect4(0.5f, 0f, 0.5f, 0.5f), Rect4(0.5f, 0.5f, 0.5f, 0.5f))),
    Grid("Four", listOf(0 to Side.Right, 0 to Side.Down, 1 to Side.Down), listOf(Rect4(0f, 0f, 0.5f, 0.5f), Rect4(0.5f, 0f, 0.5f, 0.5f), Rect4(0f, 0.5f, 0.5f, 0.5f), Rect4(0.5f, 0.5f, 0.5f, 0.5f))),
}

private fun Controller.share(p: Controller.Place, t: Template) = attempt {
    val cwd = p.hub.state.value.blocks[p.pane.blockId]?.process?.cwd
    val made = mutableListOf(p.pane.blockId)
    for ((from, side) in t.cuts) {
        val b = p.hub.split(p.session.id, made[from], side.horizontal, before = side.before, cwd = cwd)
        // The next cut needs this pane to be there.
        withTimeoutOrNull(4_000) { p.hub.state.first { it.findBlock(b)?.second?.id == p.tab.id } }
            ?: throw IllegalStateException("The new pane hasn’t appeared yet. Check the layout before splitting again.")
        made += b
    }
    p.hub.focusBlock(p.session.id, p.pane.blockId)
}

/**
 * The tab as the desktop lays it out, small enough to rearrange with a thumb: drag a pane onto another to trade
 * places or onto its edge to split it, and drag the dividers. A tab with one pane gets whole layouts to choose from.
 */
@Composable
fun ArrangeSheet(c: Controller, p: Controller.Place, onClose: () -> Unit) {
    val tab = p.tab
    val pane = p.pane
    val many = tab.panes.size > 1
    val zoomed = tab.zoomedBlock == pane.blockId
    val st by p.hub.state.collectAsStateWithLifecycle()
    val online = st.link == LinkState.Online
    val live = rememberLiveSplits(tab)
    LaunchedEffect(online) { if (!online) live.ratios.clear() }
    var applying by remember(tab.id) { mutableStateOf(false) }
    var closing by remember(tab.id) { mutableStateOf(false) }
    val enabled = online && !applying && !closing
    val feel = LocalFeel.current
    val short = roomHeight() < 480.dp
    val subtitle = when {
        !online -> linkWord(p.hub.host.enabled, st.link)
        applying -> "Creating panes…"
        short -> null
        many && tab.layout is LayoutNode.Split -> "Drag to swap, or drop at an edge to move."
        many -> "Select a pane to manage it."
        else -> "Choose a layout for this tab."
    }
    RexSheet(onClose, "Arrange panes", subtitle) {
        val hide = LocalSheet.current
        fun select(target: Pane) {
            if (target.blockId == pane.blockId) return
            feel(Feel.Tick)
            c.switchTo(target.blockId, p.session.id)
            if (online) c.attempt { p.hub.focusBlock(p.session.id, target.blockId) }
        }
        @Composable
        fun map() {
            PaneMap(c, p, st, live, enabled, ::select)
            PaneSelector(tab, pane, st, ::select) { hide { c.details = Screen.Terminal(p.hub.host.id, p.session.id, pane.blockId) } }
        }
        @Composable
        fun controls(width: Dp) {
            val scale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
            val columns = if (width >= 312.dp * scale) 4 else 2
            val perRow = if (width >= 392.dp * scale) 4 else 2
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!many) {
                    Template.entries.chunked(perRow).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { t ->
                                TemplateTile(t, Modifier.weight(1f).arrive(t.ordinal), enabled) {
                                    if (!applying) {
                                        applying = true
                                        c.share(p, t).invokeOnCompletion { applying = false }
                                    }
                                }
                            }
                        }
                    }
                }
                if (applying) Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    Spinner(Modifier.size(24.dp).semantics { contentDescription = "Creating panes" }, rx.accent, 2.dp)
                }
                FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val tile = Modifier.weight(1f)
                    ActionTile("Split right", Glyphs.SplitRight, tile, enabled) { c.split(Side.Right) }
                    ActionTile("Split down", Glyphs.SplitDown, tile, enabled) { c.split(Side.Down) }
                    if (many) {
                        MovePaneTile(c, p, st, tile, enabled)
                        ResizePaneTile(p, live, tile, enabled)
                        ActionTile("Balance", Glyphs.Balance, tile, enabled && tab.layout is LayoutNode.Split) { c.balance(p) }
                        if (pane.minimized) ActionTile("Restore", Glyphs.Eye, tile, enabled) {
                            c.attempt { p.hub.minimize(p.session.id, pane.layerId, false) }
                        } else ActionTile(if (zoomed) "Restore" else "Zoom", if (zoomed) Glyphs.Unzoom else Glyphs.Zoom, tile, enabled, on = zoomed) { c.toggleZoom(p) }
                        ActionTile(if (pane.floating) "Dock" else "Float", Glyphs.Float, tile, enabled, on = pane.floating) { c.float(p) }
                        ActionTile("New tab", Glyphs.NewTab, tile.semantics { contentDescription = "Move pane to a new tab" }, enabled) { c.breakOut(p) }
                    }
                    ActionTile("Rename", Glyphs.Pencil, tile, enabled) {
                        hide { c.rename = RenameRequest(p.hub, LabelKind.Pane, p.session.id, pane.blockId, pane.label) }
                    }
                    ActionTile("Close", Glyphs.Close, tile, enabled, danger = true) {
                        fun close() {
                            if (closing) return
                            closing = true
                            c.closePane(p.hub, p.session.id, pane.blockId).invokeOnCompletion { closing = false }
                        }
                        if (many) close() else hide { close() }
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxWidth
            // Leave a scrollable path beside the map in landscape, where the map alone can fill the sheet.
            if (many && short && width >= 520.dp) {
                val right = (width - 12.dp) * 0.58f
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) { map() }
                    Box(Modifier.width(right)) { controls(right) }
                }
            } else Column {
                if (many) map()
                controls(width)
            }
        }
    }
}

/** The selector also reaches panes too small to tap or hidden behind a floating window. */
@Composable
private fun PaneSelector(tab: Tab, pane: Pane, st: HostState, onPick: (Pane) -> Unit, details: () -> Unit) {
    var open by remember(tab.id) { mutableStateOf(false) }
    val info = st.blocks[pane.blockId]
    val question = blockedText(info?.status)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClickLabel = "Select pane") { open = true }
                .heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val status = info?.status
                if (status != null) StatusMark(status.state, progress = status.progress)
                else ProgramTile(Programs.find(info), 24.dp, behind = rx.raised)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(paneName(pane, info), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(question ?: panePosition(tab, pane), style = MaterialTheme.typography.bodySmall,
                        color = if (question != null) rx.warning else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(Glyphs.UpDown, null, Modifier.size(16.dp), tint = rx.tertiary)
            }
            Menu(open, { open = false }) { PaneChoices(tab, st, pane.blockId, onPick) }
        }
        IconTap(Glyphs.Info, "Pane details", details, reach = 48.dp)
    }
}

@Composable
private fun MovePaneTile(c: Controller, p: Controller.Place, st: HostState, modifier: Modifier, enabled: Boolean) {
    val id = p.pane.blockId
    val tiled = p.tab.layout?.leaves().orEmpty()
    val canMove = enabled && id in tiled && tiled.size > 1
    var open by remember(id, canMove) { mutableStateOf(false) }
    var target by remember(id, open) { mutableStateOf<Pane?>(null) }
    Box(modifier) {
        ActionTile("Move", Glyphs.Swap, Modifier.fillMaxWidth(), canMove) { open = true }
        Menu(open, { open = false }) {
            val to = target?.takeIf { it.blockId in tiled }
            if (to == null) {
                label("Choose another pane")
                p.tab.panes.forEachIndexed { i, other ->
                    if (other.blockId != id && other.blockId in tiled) {
                        val info = st.blocks[other.blockId]
                        item("${i + 1}. ${paneName(other, info)}", note = info?.cwd, more = true, stay = true) { target = other }
                    }
                }
            } else {
                item(paneName(to, st.blocks[to.blockId]), Glyphs.ArrowLeft, stay = true) { target = null }
                line()
                item("Swap places", Glyphs.Swap) { c.placePane(p, id, PaneDrop.Swap(to.blockId)) }
                fun move(side: Side) { c.placePane(p, id, PaneDrop.Beside(to.blockId, side)) }
                item("Move to its left", Glyphs.ArrowLeft) { move(Side.Left) }
                item("Move to its right", Glyphs.ArrowRight) { move(Side.Right) }
                item("Move above", Glyphs.ArrowUp) { move(Side.Up) }
                item("Move below", Glyphs.ArrowDown) { move(Side.Down) }
            }
        }
    }
}

@Composable
private fun ResizePaneTile(p: Controller.Place, live: LiveSplits, modifier: Modifier, enabled: Boolean) {
    val id = p.pane.blockId
    val splits = p.tab.layout?.splits().orEmpty().filter { id in it.leaves() }
    val canResize = enabled && splits.isNotEmpty()
    var open by remember(id, canResize) { mutableStateOf(false) }
    val feel = LocalFeel.current
    Box(modifier) {
        ActionTile("Resize", Glyphs.SlidersHorizontal, Modifier.fillMaxWidth(), canResize) { open = true }
        Menu(open, { open = false }) {
            for (horizontal in listOf(true, false)) {
                val split = splits.lastOrNull { it.horizontal == horizontal } ?: continue
                val current = live.ratios[split.id] ?: split.ratio
                val share = if (id in split.before.leaves()) current else 1f - current
                label("${if (horizontal) "Width" else "Height"} · ${(share * 100).roundToInt()}% of split")
                for (grow in listOf(true, false)) {
                    val ratio = split.paneRatio(id, current, grow)
                    val title = if (horizontal) (if (grow) "Wider" else "Narrower") else (if (grow) "Taller" else "Shorter")
                    item(title, if (grow) Glyphs.Plus else Glyphs.Minus, enabled = ratio != current, stay = true) {
                        feel(Feel.Tick)
                        live.drag(p.hub, p.session.id, split, ratio, last = true)
                    }
                }
            }
        }
    }
}

/** A layout as a small picture of itself. */
@Composable
private fun TemplateTile(t: Template, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    Column(modifier.alpha(if (enabled) 1f else 0.45f).springy(source, 0.94f).clip(RoundedCornerShape(18.dp)).background(rx.control).clickable(source, LocalIndication.current, enabled, role = Role.Button, onClickLabel = "Create ${count(t.shape.size, "pane")}") { feel(Feel.Confirm); onClick() }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val first = rx.accent
        val rest = rx.tertiary
        val well = rx.well
        Canvas(Modifier.fillMaxWidth().height(76.dp)) {
            val gap = 3.dp.toPx().coerceAtMost(size.minDimension / 8)
            drawRoundRect(well, cornerRadius = CornerRadius(11.dp.toPx()))
            t.shape.forEachIndexed { i, r ->
                val inner = Size(size.width - gap * 2, size.height - gap * 2)
                val at = Offset(gap + r.x * inner.width + gap / 2, gap + r.y * inner.height + gap / 2)
                val area = Size(r.w * inner.width - gap, r.h * inner.height - gap)
                drawRoundRect(if (i == 0) first else rest, at, area, CornerRadius(6.dp.toPx()), alpha = if (i == 0) 0.55f else 0.3f)
                drawRoundRect(if (i == 0) first else rest, at, area, CornerRadius(6.dp.toPx()), Stroke(1.25.dp.toPx()), alpha = 0.9f)
            }
        }
        Text(t.title, Modifier.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PaneMap(
    c: Controller, place: Controller.Place, state: HostState, live: LiveSplits, enabled: Boolean, onPick: (Pane) -> Unit,
) {
    val tab = place.tab
    val layout = tab.layout
    var held by remember(tab.id) { mutableStateOf<String?>(null) }
    val finger = remember { mutableStateOf(Offset.Zero) }
    val feel by rememberUpdatedState(LocalFeel.current)
    val tiled = layout?.let { Layouts.rects(it, live.ratios) }.orEmpty()
    val windows = remember(tab.panes) { tab.panes.filter { it.floating && !it.minimized }.map { it.rect } }
    fun covered(at: Offset) = windows.any { it.contains(at.x, at.y) }
    val drop by remember(held, tiled, windows) {
        derivedStateOf {
            val at = finger.value
            held?.takeUnless { covered(at) }?.let { dropAt(tiled, it, at.x, at.y) }
        }
    }
    LaunchedEffect(drop) { if (drop != null) feel(Feel.Tick) }
    val tall = (roomHeight() * 0.38f).coerceIn(150.dp, 330.dp)
    val shape = RoundedCornerShape(22.dp)
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(tall).clip(shape).background(rx.well).border(0.75.dp, rx.strokeSubtle, shape).padding(5.dp)
            .pointerInput(tab.id, tiled, windows, enabled) {
                if (!enabled || tiled.size < 2) return@pointerInput
                fun fraction(at: Offset) = Offset(at.x / size.width, at.y / size.height)
                awaitEachGesture {
                    // Pick the pane under the original touch, before crossing the drag threshold.
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start = fraction(down.position)
                    if (covered(start)) return@awaitEachGesture
                    val from = tiled.entries.firstOrNull { it.value.contains(start.x, start.y) }?.key ?: return@awaitEachGesture
                    val dragStart = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } ?: return@awaitEachGesture
                    finger.value = fraction(dragStart.position)
                    held = from
                    feel(Feel.Lift)
                    try {
                        val done = drag(dragStart.id) { change ->
                            finger.value = fraction(change.position)
                            change.consume()
                        }
                        val end = finger.value
                        val to = if (done && !covered(end)) dropAt(tiled, from, end.x, end.y) else null
                        feel(if (to != null) Feel.Confirm else Feel.Drop)
                        if (to != null) c.placePane(place, from, to)
                    } finally {
                        held = null
                    }
                }
            },
        contentAlignment = paneOrigin,
    ) {
        val w = maxWidth
        val h = maxHeight
        held?.let { tiled[it] }?.let { r ->
            val line = rx.stroke
            Canvas(Modifier.paneBounds(r, w, h).padding(4.dp)) {
                drawRoundRect(line, cornerRadius = CornerRadius(13.dp.toPx()),
                    style = Stroke(1.25.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))))
            }
        }
        tab.panes.filterNot { it.minimized }.forEach { pane ->
            key(pane.blockId) {
                val r = tiled[pane.blockId]?.takeUnless { pane.floating } ?: pane.rect
                MapPane(pane, r, w, h, pane.blockId == place.pane.blockId, state.blocks[pane.blockId],
                    finger.takeIf { held == pane.blockId }, live.ratios.isNotEmpty(), panePosition(tab, pane)) { onPick(pane) }
            }
        }
        drop?.let { target ->
            tiled[target.target]?.let { rect ->
                val area = target.area(rect)
                val highlight = RoundedCornerShape(13.dp)
                Box(Modifier.zIndex(2f).paneBounds(area, w, h)
                    .play(target, tween(120), first = true) { k -> alpha = k }
                    .padding(4.dp).clip(highlight).background(rx.accent.copy(alpha = 0.24f)).border(2.dp, rx.accent, highlight),
                    contentAlignment = Alignment.Center) {
                    val icon = when (target) {
                        is PaneDrop.Swap -> Glyphs.Swap
                        is PaneDrop.Beside -> when (target.side) {
                            Side.Left -> Glyphs.ArrowLeft
                            Side.Right -> Glyphs.ArrowRight
                            Side.Up -> Glyphs.ArrowUp
                            Side.Down -> Glyphs.ArrowDown
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        SwapIcon(icon, rx.accent, Modifier.size(24.dp))
                        if (h * area.h > 64.dp && w * area.w > 84.dp) {
                            Text(if (target is PaneDrop.Swap) "Swap" else "Move here", Modifier.padding(top = 5.dp),
                                style = MaterialTheme.typography.labelMedium, color = rx.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (layout != null && enabled && held == null) Dividers(place.hub, place.session.id, layout, live, w, h, small = true)
    }
}

/** Read finger positions in the graphics layer so dragging never remeasures the map. */
@Composable
private fun MapPane(
    p: Pane, r: Rect4, w: Dp, h: Dp, on: Boolean, info: BlockInfo?, finger: State<Offset>?, resizing: Boolean,
    position: String, onShow: () -> Unit,
) {
    val program = Programs.find(info)
    val name = paneName(p, info)
    val held = finger != null
    val shape = RoundedCornerShape(14.dp)
    val back = Color(LocalTermTheme.current.background)
    val ink = remember(back) { Ink(back) }
    val source = remember { MutableInteractionSource() }
    val glide = if (resizing) snap<Float>() else moving(spring(0.82f, Spring.StiffnessMediumLow))
    val x = animateFloatAsState(r.x, glide, label = "pane x")
    val y = animateFloatAsState(r.y, glide, label = "pane y")
    val grow = animateFloatAsState(if (held) 0.60f else 1f, moving(spring(0.7f, Spring.StiffnessMedium)), label = "grow")
    val status = info?.status
    val edge = when {
        on -> rx.accent
        status?.state == ActivityState.Blocked -> rx.warning
        else -> rx.stroke
    }
    val wide = w * r.w
    val tall = h * r.h
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(
        Modifier.zIndex(if (held) 3f else if (p.floating) 1f else 0f).paneBounds(r, w, h)
            .graphicsLayer {
                val at = finger?.value
                val left = if (at == null) x.value else at.x - r.w / 2
                val top = if (at == null) y.value else at.y - r.h / 2
                translationX = (left - r.x) * w.toPx()
                translationY = (top - r.y) * h.toPx()
                scaleX = grow.value
                scaleY = grow.value
                alpha = if (held) 0.94f else 1f
            }.springy(source, 0.97f).padding(3.dp)
            .then(if (p.floating || held) Modifier.shadow(12.dp, shape) else Modifier).clip(shape).background(back)
            .border(if (on) 2.dp else 1.dp, edge, shape)
            .clickable(source, LocalIndication.current, onClickLabel = "Select pane", role = Role.Button, onClick = onShow)
            .semantics {
                contentDescription = "$name, $position"
                selected = on
                if (status != null) stateDescription = blockedText(status) ?: activityLabel(status.state, status.kind)
            }.padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            ProgramTile(program, if (wide < 62.dp || tall < 62.dp) 22.dp else 32.dp, behind = back)
            if (status != null) StatusMark(status.state, Modifier.align(Alignment.TopEnd).offset(7.dp, (-6).dp)
                .clip(androidx.compose.foundation.shape.CircleShape).background(back).padding(1.dp), status.progress, 16.dp)
        }
        if (wide > 68.dp && tall > 62.dp + 20.dp * scale) {
            Text(name, Modifier.padding(top = 7.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium,
                color = ink.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tall > 66.dp + 40.dp * scale) info?.cwd?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
