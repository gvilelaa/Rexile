package dev.rexile.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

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
        withTimeoutOrNull(4_000) { p.hub.state.first { it.findBlock(b) != null } }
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
    val many = tab.panes.size > 1
    val zoomed = tab.zoomedBlock == p.pane.blockId
    RexSheet(onClose, "Arrange panes", if (many) "Drag a pane to move it, or a divider to resize" else "Split this tab to put programs side by side") {
        val hide = LocalSheet.current
        if (many) PaneMap(c, p.hub, p.session, tab, p.pane.blockId)
        else Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Template.entries.forEachIndexed { i, t -> TemplateTile(t, Modifier.weight(1f).arrive(i)) { c.share(p, t) } }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile("Split right", Glyphs.SplitRight, Modifier.weight(1f)) { c.run("pane.split.right") }
            ActionTile("Split down", Glyphs.SplitDown, Modifier.weight(1f)) { c.run("pane.split.down") }
            ActionTile("Balance", Glyphs.Balance, Modifier.weight(1f), many) { c.balance(p) }
            ActionTile(if (zoomed) "Restore" else "Zoom", if (zoomed) Glyphs.Unzoom else Glyphs.Zoom, Modifier.weight(1f), many, on = zoomed) { c.toggleZoom(p) }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile(if (p.pane.floating) "Dock" else "Float", Glyphs.Float, Modifier.weight(1f), many, on = p.pane.floating) { c.float(p) }
            ActionTile("New tab", Glyphs.NewTab, Modifier.weight(1f), many) { c.breakOut(p) }
            ActionTile("Rename", Glyphs.Pencil, Modifier.weight(1f)) { hide { c.run("pane.rename") } }
            ActionTile("Close", Glyphs.Close, Modifier.weight(1f), danger = true) { if (many) c.run("pane.close") else hide { c.run("pane.close") } }
        }
    }
}

/** A layout as a small picture of itself. */
@Composable
private fun TemplateTile(t: Template, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    Column(modifier.springy(source, 0.94f).clip(RoundedCornerShape(18.dp)).background(rx.control).clickable(source, LocalIndication.current, role = Role.Button) { feel(Feel.Confirm); onClick() }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val first = rx.accent
        val rest = rx.tertiary
        val well = rx.well
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.25f)) {
            val gap = 3.dp.toPx()
            drawRoundRect(well, cornerRadius = CornerRadius(11.dp.toPx()))
            t.shape.forEachIndexed { i, r ->
                val inner = Size(size.width - gap * 2, size.height - gap * 2)
                val at = Offset(gap + r.x * inner.width + gap / 2, gap + r.y * inner.height + gap / 2)
                val area = Size(r.w * inner.width - gap, r.h * inner.height - gap)
                drawRoundRect(if (i == 0) first else rest, at, area, CornerRadius(6.dp.toPx()), alpha = if (i == 0) 0.55f else 0.3f)
                drawRoundRect(if (i == 0) first else rest, at, area, CornerRadius(6.dp.toPx()), Stroke(1.25.dp.toPx()), alpha = 0.9f)
            }
        }
        Text(t.title, Modifier.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PaneMap(c: Controller, hub: HostHub, s: SessionView, tab: Tab, focused: String) {
    val live = rememberLiveSplits(tab)
    val st by hub.state.collectAsStateWithLifecycle()
    var held by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    val feel by rememberUpdatedState(LocalFeel.current)
    val tiled = tab.layout?.let { Layouts.rects(it, live.ratios) }.orEmpty()
    val rects by rememberUpdatedState(tiled)
    val drop = held?.let { dropAt(tiled, it, finger.x, finger.y) }
    LaunchedEffect(drop) { if (drop != null) feel(Feel.Tick) }
    // As large as the sheet can have it and still show the tiles under it.
    val tall = (LocalConfiguration.current.screenHeightDp * 0.42f).dp.coerceIn(150.dp, 330.dp)
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(tall).clip(RoundedCornerShape(22.dp)).background(rx.well).border(0.75.dp, rx.strokeSubtle, RoundedCornerShape(22.dp)).padding(5.dp)
            // Read here, on what stays still. The pane under the finger moves and shrinks as it's dragged.
            .pointerInput(tab.id) {
                fun share(o: Offset) = Offset(o.x / size.width, o.y / size.height)
                fun finish(done: Boolean) {
                    val from = held
                    held = null
                    val to = from?.let { dropAt(rects, it, finger.x, finger.y) }
                    if (from != null) feel(if (done && to != null) Feel.Confirm else Feel.Drop)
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
                        if (held != null) feel(Feel.Lift)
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
        // Where it came from stays marked, so that it's plain what letting go elsewhere would do.
        held?.let { tiled[it] }?.let { r ->
            val line = rx.stroke
            Canvas(Modifier.offset(w * r.x, h * r.y).size(w * r.w, h * r.h).padding(4.dp)) { drawRoundRect(line, cornerRadius = CornerRadius(13.dp.toPx()), style = Stroke(1.25.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())))) }
        }
        tab.panes.filter { it.isTerminal }.sortedBy { it.floating }.forEach { p ->
            key(p.blockId) {
                MapPane(p, tiled[p.blockId]?.takeIf { !p.floating } ?: p.rect, w, h, on = p.blockId == focused, info = st.blocks[p.blockId], finger = finger.takeIf { held == p.blockId }) {
                    feel(Feel.Tick)
                    c.switchTo(p.blockId)
                    c.attempt { hub.focusBlock(s.id, p.blockId) }
                }
            }
        }
        if (drop != null) tiled[drop.target]?.let { drop.area(it) }?.let { a ->
            // It glides to the next place that would take the pane.
            val spec = moving(spring<Dp>(0.84f, 700f))
            val x by animateDpAsState(w * a.x, spec, label = "drop x")
            val y by animateDpAsState(h * a.y, spec, label = "drop y")
            val wide by animateDpAsState(w * a.w, spec, label = "drop w")
            val high by animateDpAsState(h * a.h, spec, label = "drop h")
            Box(Modifier.zIndex(2f).offset(x, y).size(wide.coerceAtLeast(0.dp), high.coerceAtLeast(0.dp)).play(Unit, tween(140), first = true) { k -> alpha = k }.padding(4.dp).clip(RoundedCornerShape(13.dp)).background(rx.accent.copy(alpha = 0.24f)).border(2.dp, rx.accent, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                val swap = drop is Drop.Swap
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    SwapIcon(if (swap) Glyphs.Swap else Glyphs.Plus, rx.accent, Modifier.size(24.dp))
                    if (high > 64.dp && wide > 84.dp) Text(if (swap) "Trade places" else "Put it here", Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium, color = rx.accent, maxLines = 1)
                }
            }
        }
        tab.layout?.let { if (held == null) Dividers(hub, s.id, it, live, w, h, small = true) }
    }
}

/** A pane on the map. While it's dragged, [finger] is where, as a share of the map. */
@Composable
private fun MapPane(p: Pane, r: Rect4, w: Dp, h: Dp, on: Boolean, info: BlockInfo?, finger: Offset?, onShow: () -> Unit) {
    val program = Programs.find(info)
    val held = finger != null
    val shape = RoundedCornerShape(14.dp)
    val back = Color(LocalTermTheme.current.background)
    val source = remember { MutableInteractionSource() }
    // Follows a finger exactly, and glides when the layout changes.
    val glide = if (held) snap<Dp>() else moving(spring(0.82f, Spring.StiffnessMediumLow))
    val x by animateDpAsState(if (finger != null) w * (finger.x - r.w / 2) else w * r.x, glide, label = "x")
    val y by animateDpAsState(if (finger != null) h * (finger.y - r.h / 2) else h * r.y, glide, label = "y")
    val grow = animateFloatAsState(if (held) 0.6f else 1f, moving(spring(0.7f, Spring.StiffnessMedium)), label = "grow")
    Column(
        Modifier.zIndex(if (held) 3f else if (p.floating) 1f else 0f).offset(x, y).size(w * r.w, h * r.h).graphicsLayer { scaleX = grow.value; scaleY = grow.value; alpha = if (held) 0.94f else if (p.minimized) 0.5f else 1f }.springy(source, 0.97f)
            .padding(3.dp).then(if (p.floating || held) Modifier.shadow(12.dp, shape) else Modifier).clip(shape).background(back)
            .border(if (on) 2.dp else 0.75.dp, if (on) rx.accent else rx.stroke, shape).clickable(source, LocalIndication.current, onClickLabel = "Show ${program.name}", role = Role.Button, onClick = onShow).semantics { if (on) stateDescription = "On screen" }.padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box {
            ProgramTile(program, 32.dp, behind = back)
            info?.status?.state?.takeIf { it != ActivityState.Idle }?.let { StatusMark(it, Modifier.align(Alignment.TopEnd).offset(10.dp, (-7).dp).clip(androidx.compose.foundation.shape.CircleShape).background(back).padding(1.dp), info.status.progress, 16.dp) }
        }
        if (r.h * h.value > 84) {
            Text(program.name.ifEmpty { p.label }, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.labelMedium, color = rx.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.h * h.value > 118) Text(info?.cwd.orEmpty(), style = MaterialTheme.typography.labelSmall, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
