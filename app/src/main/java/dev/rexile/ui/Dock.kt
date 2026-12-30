package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Height of the row over the keys, whatever is in it, so that the terminal doesn't move when that changes. */
internal const val SLOT = 48

/** How wide a pane's place in the dock is, in dp. */
private const val PLACE = 44

/** Brings the key bar back next to a hardware keyboard, or puts it away again if it's [shown]. */
internal class BarSwitch(val shown: Boolean, private val hasDraft: Boolean = false, val flip: () -> Unit) {
    val label get() = if (shown) "Hide key bar" else if (hasDraft) "Show key bar, unfinished draft" else "Show key bar"
    val icon get() = if (shown) Glyphs.ChevronDown else Glyphs.Keyboard
}

/**
 * Every pane of the session, one tap away, with a line between tabs. The one on screen has its name next to it when
 * there's room. Holding one shows what it can do. In a [low] window it sits in the header.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Dock(c: Controller, hub: HostHub, st: HostState, s: SessionView, current: String, ink: Ink, generatedTitles: Boolean, low: Boolean = false, bar: BarSwitch? = null, modifier: Modifier = Modifier) {
    val panes = remember(s) { c.panesOf(s) }
    val i = panes.indexOfFirst { it.blockId == current }
    // A line between two tabs takes 7 dp, and there's one for each time the tab changes on the way.
    val tabOf = remember(s) { s.tabs.flatMap { t -> t.panes.map { it.blockId to t } }.toMap() }
    fun lines(to: Int) = (1..to).count { tabOf[panes[it].blockId]?.id != tabOf[panes[it - 1].blockId]?.id }
    val info = st.blocks[current]
    val stop = info?.takeIf { it.status?.state == ActivityState.Working && Programs.find(it).agent }?.let { stopOf(it, LocalServerOs.current) }
    val online = st.link == LinkState.Online
    BoxWithConstraints(modifier.then(if (low) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth()).height(SLOT.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        val rest = panes.size * PLACE + (if (panes.isEmpty()) 0 else lines(panes.lastIndex)) * 7 + 6
        val beside = 90 + 8 + (if (stop != null) 52 else 0) + if (bar != null) 45 else 0
        // What the name can have. A sliver of a word says nothing.
        val minimum = with(LocalDensity.current) { 45.sp.toDp().value + 15 }
        val room = (maxWidth.value.toInt() - beside - rest).coerceAtMost(150).takeIf { it >= minimum && i >= 0 && !low } ?: 0
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (panes.size > 1 || room > 0) Panes(c, hub, st, s, panes, i, tabOf, if (i > 0) lines(i) else 0, room, ink, generatedTitles, Modifier.weight(1f, fill = false))
            val moving = animated()
            AnimatedVisibility(stop != null && online, enter = if (moving) scaleIn(spring(0.6f, 520f), 0.4f) + fadeIn(tween(120)) else EnterTransition.None, exit = if (moving) scaleOut(tween(150), 0.5f) + fadeOut(tween(120)) else ExitTransition.None) {
                StopButton(Programs.find(info).name, current, ink) { stop?.let { Answers.stop(c, hub, s.id, current, st, it.steps) } }
            }
            Row(Modifier.clip(CircleShape).background(ink.chip).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    var add by remember { mutableStateOf(false) }
                    DockButton(Glyphs.Plus, "New tab", ink, { add = true }) { c.run("client.tab.new") }
                    Menu(add, { add = false }) {
                        tiles {
                            tile("Split right", Glyphs.SplitRight) { c.run("pane.split.right") }
                            tile("Split down", Glyphs.SplitDown) { c.run("pane.split.down") }
                            tile("Floating", Glyphs.Float) { c.run("pane.new_floating") }
                        }
                        item("New tab", Glyphs.NewTab) { c.run("client.tab.new") }
                        item("New tab in folder…", Glyphs.Folder) { c.run("pane.go_to_directory") }
                        item("New session…", Glyphs.Terminal) { c.newSessionOn = hub }
                    }
                }
                DockButton(Glyphs.Panels, "Arrange panes", ink) { c.arranging = true }
                if (bar != null) DockButton(bar.icon, bar.label, ink, onClick = bar.flip)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DockButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, ink: Ink, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    Box(
        Modifier.size(45.dp, 44.dp).clip(CircleShape).combinedClickable(source, LocalIndication.current, role = Role.Button, onLongClickLabel = "More to open".takeIf { onHold != null }, onLongClick = onHold?.let { { feel(Feel.Lift); it() } }, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.springy(source, 0.8f).size(19.dp), tint = ink.text) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Panes(c: Controller, hub: HostHub, st: HostState, s: SessionView, panes: List<Pane>, i: Int, tabOf: Map<String, Tab>, lines: Int, room: Int, ink: Ink, generatedTitles: Boolean, modifier: Modifier) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val slide = rememberSlide((i.coerceAtLeast(0) * PLACE + lines * 7).toFloat())
    val feel = LocalFeel.current
    // The name's width at rest. It's found by the name itself, and the mark behind it follows.
    val named = remember { mutableIntStateOf(0) }
    val wide = animateFloatAsState(if (i >= 0 && room > 0) named.intValue.toFloat() else 0f, moving(spring(0.9f, 520f)), label = "name")
    val motion = animated()
    // A narrow window may only have room for one tile. Keep it in view when panes move or the window changes.
    LaunchedEffect(i, lines, panes.size, scroll.viewportSize, density) {
        if (i < 0 || scroll.viewportSize <= 0) return@LaunchedEffect
        val center = with(density) { (3 + i * PLACE + lines * 7 + PLACE / 2).dp.roundToPx() }
        val to = (center - scroll.viewportSize / 2).coerceIn(0, scroll.maxValue)
        if (motion) scroll.animateScrollTo(to, Motion.size()) else scroll.scrollTo(to)
    }
    Row(
        modifier.clip(CircleShape).background(ink.chip).height(44.dp).fadeOverflow(scroll).horizontalScroll(scroll).padding(horizontal = 3.dp).drawBehind {
            // One mark that goes from pane to pane, under the tiles.
            if (i < 0) return@drawBehind
            val from = slide.start.dp.toPx()
            val pad = 3.dp.toPx()
            drawRoundRect(ink.pressed, Offset(from, pad), Size(slide.end.dp.toPx() - from + PLACE.dp.toPx() + wide.value, size.height - 2 * pad), CornerRadius(size.height / 2))
        }, verticalAlignment = Alignment.CenterVertically,
    ) {
        panes.forEachIndexed { n, p ->
            val info = st.blocks[p.blockId]
            val program = Programs.find(info)
            val tab = tabOf[p.blockId]
            val on = n == i
            if (n > 0 && tab?.id != tabOf[panes[n - 1].blockId]?.id) Box(Modifier.padding(horizontal = 3.dp).width(1.dp).height(16.dp).background(ink.line))
            key(p.blockId) {
                var menu by remember { mutableStateOf(false) }
                fun go() {
                    if (on) return
                    feel(Feel.Tick)
                    c.switchTo(p.blockId, towards = if (n >= i) 1 else -1)
                    c.attempt { hub.focusBlock(s.id, p.blockId) }
                }
                val source = remember { MutableInteractionSource() }
                val state = info?.status?.state?.takeIf { it != ActivityState.Idle }
                val name = remember(tab, info, generatedTitles) {
                    tab?.let { TabRow(it, st, generatedTitles, p.blockId).heading } ?: program.name.ifEmpty { p.label.ifEmpty { "Terminal" } }
                }
                // Its first word is better than half of the second.
                val short = if (room == 0 || name.length * with(density) { 7.4.sp.toDp().value } + 15 <= room) name else name.substringBefore(' ')
                Box {
                    Row(
                        Modifier.clip(CircleShape).combinedClickable(source, LocalIndication.current, onClickLabel = "Show $name", onLongClickLabel = "Pane options", onLongClick = { feel(Feel.Lift); menu = true }, onClick = ::go)
                            .semantics(mergeDescendants = true) {
                                contentDescription = listOfNotNull(name, "Pane ${n + 1} of ${panes.size}", state?.let { activityLabel(it, info.status.kind) }).joinToString(", ")
                                selected = on
                            }.fillMaxHeight(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(PLACE.dp), contentAlignment = Alignment.Center) {
                            ProgramTile(program, 22.dp, modifier = Modifier.springy(source, 0.84f).graphicsLayer { alpha = if (p.minimized) 0.5f else 1f }, behind = ink.back)
                            StateDot(state, info?.unread == true, on, ink, Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 5.dp))
                        }
                        // Only this name's width moves, in a row of five or six small things.
                        if (on) Box(Modifier.clearAndSetSemantics {}.layout { m, limits ->
                            val word = m.measure(limits.copy(minWidth = 0, maxWidth = (if (room > 0) room else 150).dp.roundToPx()))
                            named.intValue = word.width
                            layout(wide.value.roundToInt().coerceAtLeast(0), word.height) { word.placeWithLayer(0, 0) { alpha = (wide.value / word.width.coerceAtLeast(1)).coerceIn(0f, 1f) } }
                        }) { Text(short, Modifier.padding(end = 15.dp), color = ink.text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if (tab != null) Menu(menu, { menu = false }) { paneItems(c, Controller.Place(hub, s, tab, p), ::go) }
                }
            }
        }
    }
}

/** What the program in a pane is up to, on the corner of its tile. It breathes while the program works. */
@Composable
private fun StateDot(state: ActivityState?, unread: Boolean, on: Boolean, ink: Ink, modifier: Modifier) {
    // Someone who looks at it knows that it's done.
    val shown = state?.takeIf { it != ActivityState.Done || unread } ?: if (unread && !on) ActivityState.Idle else return
    val color = when (shown) {
        ActivityState.Blocked -> rx.warning
        ActivityState.Error -> rx.danger
        ActivityState.Done -> rx.success
        else -> rx.accent
    }
    var time by remember { mutableLongStateOf(0L) }
    val busy = shown == ActivityState.Working && animated()
    if (busy) Ticks(80) { time = it }
    Box(modifier.pop(shown).size(10.dp).drawBehind {
        drawCircle(ink.back)
        val k = if (busy) ((time % 1_600L) / 800f).let { if (it < 1f) it else 2f - it } else 1f
        drawCircle(color, size.minDimension / 2 - 1.75.dp.toPx(), alpha = 0.35f + 0.65f * k)
    })
}

/** The key that interrupts an agent, as that agent documents it. */
internal fun stopOf(info: BlockInfo, os: ServerOs): Suggestion? {
    val status = info.status ?: return null
    if (info.exited || status.state != ActivityState.Working || status.inferred || status.kind == "auth") return null
    return AgentKeys.of(Programs.find(info).logo, ActivityState.Working, os).firstOrNull()?.takeIf { it.note == "stop" }
}

@Composable
private fun StopButton(name: String, blockId: String, ink: Ink, onStop: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    // Until the agent says that it stopped, or for long enough to try again.
    var sent by remember(blockId) { mutableIntStateOf(0) }
    var waiting by remember(blockId) { mutableStateOf(false) }
    LaunchedEffect(sent) { if (sent > 0) { waiting = true; delay(3_000); waiting = false } }
    val tone = ink.tone(rx.danger)
    Box(
        Modifier.springy(source, 0.86f).size(44.dp).clip(CircleShape).background(tone.copy(alpha = if (ink.dark) 0.2f else 0.13f)).clickable(source, null, enabled = !waiting, role = Role.Button) { feel(Feel.Confirm); sent++; onStop() }
            .semantics { contentDescription = "Stop ${name.ifEmpty { "the agent" }}" },
        contentAlignment = Alignment.Center,
    ) {
        if (waiting) Spinner(Modifier.size(20.dp), tone, 2.dp)
        else Box(Modifier.pop(waiting).size(14.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).background(tone))
    }
}
