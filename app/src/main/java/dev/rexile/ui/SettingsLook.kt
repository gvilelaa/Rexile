package dev.rexile.ui

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.rexile.R
import dev.rexile.data.*
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// ---- General ----

@Composable
internal fun GeneralPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    var label by rememberSaveable { mutableStateOf(s.deviceLabel) }
    Column(Modifier.cascade().fillMaxWidth().spotted("Label").padding(bottom = 24.dp)) {
        RexField("Label", label, { label = it.take(40); set { o -> o.copy(deviceLabel = label.trim()) } }, hint = Build.MODEL ?: "Android", icon = Glyphs.Smartphone,
            // Without one of its own, the phone goes by its model.
            trailing = if (label.isEmpty()) { { Text(Build.MODEL ?: "Android", Modifier.padding(end = 14.dp).widthIn(max = 180.dp), style = MaterialTheme.typography.bodyMedium, color = rx.tertiary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) } } else null)
        Text("How this phone appears to Rex servers and in rex\u00a0client\u00a0ls.", Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp), style = MaterialTheme.typography.bodySmall, color = rx.tertiary)
    }
    AppIcons(c, s, set)
    Group {
        ToggleRow("Remote Control", s.remoteControl, "Let your other Rex clients run actions in this app, as with rex do") { v -> set { it.copy(remoteControl = v) } }
    }
}

/** Launcher entries by the end of their component name. Each has a title and an icon. */
internal val icons = listOf(
    "Fern" to ("Neon" to R.mipmap.ic_neon), "Prism" to ("Prism" to R.mipmap.ic_prism), "Light" to ("Light" to R.mipmap.ic_light),
    "Dusk" to ("Dusk" to R.mipmap.ic_dusk), "Moss" to ("Moss" to R.mipmap.ic_moss),
)

private fun setIcon(c: Controller, name: String) {
    val pm = c.context.packageManager
    // Turn the new entry on before the old one goes, so the launcher always has one.
    fun state(n: String, on: Boolean) = pm.setComponentEnabledSetting(
        ComponentName(c.context, "dev.rexile.Icon$n"), if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
    )
    state(name, true)
    icons.map { it.first }.filter { it != name }.forEach { state(it, false) }
}

/** The chosen icon as large as it gets, on a home screen's light, with the others under it. */
@Composable
private fun AppIcons(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) = Group("App Icon", "Your home screen may take a moment to show the new one.") {
    val name = icons.firstOrNull { it.first == s.appIcon }?.second?.first ?: icons[0].second.first
    Box(Modifier.fillMaxWidth().height(188.dp), contentAlignment = Alignment.Center) {
        Aurora(rx.isDark, Modifier.matchParentSize(), moving = false)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Swap(s.appIcon, from = 0.7f, turn = 10f) { AppIcon(it, 104.dp) }
            Swap(name, Modifier.padding(top = 10.dp), 0.95f) { Text(it, Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.28f)).padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge, color = Color.White) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 14.dp).selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween) {
        icons.forEach { (id, icon) ->
            val on = s.appIcon == id
            val source = remember { MutableInteractionSource() }
            val tap = LocalTap.current
            val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "icon")
            Box(
                Modifier.weight(1f).springy(source, 0.88f).selectable(on, source, null, role = Role.RadioButton) { if (!on) { tap(false); setIcon(c, id); set { it.copy(appIcon = id) } } }.semantics { contentDescription = icon.first }, contentAlignment = Alignment.Center,
            ) { AppIcon(id, 60.dp, Modifier.border(2.5.dp, edge, CircleShape).padding(5.dp)) }
        }
    }
}

// ---- Interface ----

@Composable
internal fun InterfacePage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    // What the person has chosen for each mode, whichever is on now.
    val customs = c.graph.store.themes.value
    fun named(name: String, i: Int) = customs.firstOrNull { it.name == name } ?: Themes.find(name) ?: Themes.builtIn[i]
    val day = remember(s.lightTheme, s.tintWithTheme) { if (s.tintWithTheme) named(s.lightTheme, 1) else Themes.builtIn[1] }
    val night = remember(s.darkTheme, s.tintWithTheme) { if (s.tintWithTheme) named(s.darkTheme, 0) else Themes.builtIn[0] }
    Group {
        PictureRow("Color Scheme", ColorSchemePref.entries.map { it to it.name }, s.colorScheme, { v -> set { it.copy(colorScheme = v) } }, height = 128.dp) { v, _ ->
            val a = remember(day) { Tokens(day) }
            val b = remember(night) { Tokens(night) }
            Canvas(Modifier.fillMaxSize()) {
                when (v) {
                    ColorSchemePref.Light -> phone(a)
                    ColorSchemePref.Dark -> phone(b)
                    ColorSchemePref.Auto -> {
                        phone(a)
                        val half = Path().apply { val slant = minOf(size.width, size.height * 0.78f) * 0.18f; moveTo(center.x + slant, 0f); lineTo(size.width, 0f); lineTo(size.width, size.height); lineTo(center.x - slant, size.height); close() }
                        clipPath(half) { phone(b) }
                    }
                }
            }
        }
        RowDivider()
        ToggleRow("Tint with Theme", s.tintWithTheme, "Color the app to match the terminal") { v -> set { it.copy(tintWithTheme = v) } }
        RowDivider()
        ToggleRow("Match Program Backgrounds", s.matchProgramBackground, "Color the whole screen like a full-screen program") { v -> set { it.copy(matchProgramBackground = v) } }
        RowDivider()
        ToggleRow("Opening Animation", s.opening, "When the app starts from scratch") { v -> set { it.copy(opening = v) } }
    }
    Group("Panes on wide screens", "Tablets and unfolded phones show a tab’s panes side by side.") {
        PanesDemo(s)
        RowDivider(0.dp)
        ToggleRow("Highlight Active Pane Edges", s.activeEdge) { v -> set { it.copy(activeEdge = v) } }
        Reveal(s.activeEdge) {
            EdgeColors(s) { v -> set { it.copy(activeEdgeColor = v) } }
            SliderRow("Highlight Opacity", s.activeEdgeOpacity, 0.1f..1f, 8, { "${(it * 100).roundToInt()}%" }, live = true) { v -> set { it.copy(activeEdgeOpacity = v) } }
            SegmentRow("Animate Highlight", EdgeMotion.entries.map { it to it.name }, s.activeEdgeMotion) { v -> set { it.copy(activeEdgeMotion = v) } }
        }
        RowDivider()
        SegmentRow("Animation Style", PaneMotion.entries.map { it to it.name }, s.paneMotion) { v -> set { it.copy(paneMotion = v) } }
        RowDivider()
        ToggleRow("Autobalance Splits", s.autobalance, "Give panes equal shares when one opens or closes") { v -> set { it.copy(autobalance = v) } }
    }
    Group("Closing Last Tab") {
        ChoiceRows(listOf(CloseLastTab.CloseSession to "Closes the session", CloseLastTab.KeepSession to "Keeps the session open, with no tabs"), s.closeLastTab) { v -> set { it.copy(closeLastTab = v) } }
    }
}

/** The app in small, in the colors it would have: the list, with one program that waits. */
private fun DrawScope.phone(t: Tokens) {
    // On a wide page the picture is wider than a phone is, and the phone stays in its middle.
    val wide = minOf(size.width, size.height * 0.78f)
    val left = (size.width - wide) / 2
    if (left > 0) {
        drawRoundRect(t.page, Offset(left, 10.dp.toPx()), Size(wide, size.height), CornerRadius(14.dp.toPx()))
        drawRoundRect(t.stroke, Offset(left, 10.dp.toPx()), Size(wide, size.height), CornerRadius(14.dp.toPx()), Stroke(1.dp.toPx()))
    } else drawRect(t.page)
    val u = wide / 100f
    val x = left + 11 * u
    val w = 78 * u
    val top = if (left > 0) 10.dp.toPx() else 0f
    drawRoundRect(t.content, Offset(x, top + 13 * u), Size(30 * u, 6 * u), CornerRadius(3 * u))
    var y = top + 27 * u
    repeat(5) { i ->
        if (y > size.height) return
        drawRoundRect(t.card, Offset(x, y), Size(w, 22 * u), CornerRadius(6 * u))
        drawRoundRect(if (i == 0) t.warning else t.control, Offset(x + 5 * u, y + 6 * u), Size(10 * u, 10 * u), CornerRadius(3 * u))
        drawRoundRect(t.content, Offset(x + 21 * u, y + 6 * u), Size((if (i % 2 == 0) 34 else 26) * u, 3.4f * u), CornerRadius(2 * u), alpha = 0.85f)
        drawRoundRect(t.secondary, Offset(x + 21 * u, y + 12.5f * u), Size((if (i % 2 == 0) 44 else 40) * u, 2.8f * u), CornerRadius(2 * u), alpha = 0.6f)
        y += 26 * u
    }
}

@Composable
private fun EdgeColors(s: Settings, onPick: (EdgeColor) -> Unit) {
    val t = LocalTermTheme.current
    val tap = LocalTap.current
    Column(Modifier.fillMaxWidth().spotted("Highlight Color").padding(horizontal = 16.dp).padding(top = 6.dp, bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text("Highlight Color", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Swap(s.activeEdgeColor.name, from = 0.94f) { Text(it, style = MaterialTheme.typography.bodyMedium, color = rx.secondary) }
        }
        Row(Modifier.padding(top = 6.dp).fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween) {
            EdgeColor.entries.forEach { e ->
                val on = s.activeEdgeColor == e
                val source = remember { MutableInteractionSource() }
                val color = edgeTone(e, t)
                val ring by animateColorAsState(if (on) color else Color.Transparent, moving(Motion.tint()), label = "edge color")
                Box(Modifier.weight(1f).height(44.dp).springy(source, 0.85f).selectable(on, source, null, role = Role.RadioButton) { if (!on) tap(false); onPick(e) }.semantics { contentDescription = e.name }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(32.dp).border(2.dp, ring, CircleShape).padding(5.dp).clip(CircleShape).background(color))
                }
            }
        }
    }
}

@Composable
private fun edgeTone(e: EdgeColor, t: TermTheme): Color = when (e) {
    EdgeColor.Accent -> rx.accent
    EdgeColor.Text -> rx.content
    else -> Color(t.ansi[listOf(EdgeColor.Red, EdgeColor.Green, EdgeColor.Yellow, EdgeColor.Blue, EdgeColor.Magenta, EdgeColor.Cyan).indexOf(e) + 1])
}

/** A tab in small. After each change it opens a pane and goes through them once, to show how that looks now. */
@Composable
private fun PanesDemo(s: Settings) {
    val t = LocalTermTheme.current
    val split = remember { Animatable(1f) }
    val edge = remember { Animatable(0f) }
    var on by remember { mutableIntStateOf(0) }
    var from by remember { mutableIntStateOf(0) }
    val moving = animated()
    val how = s.activeEdgeMotion
    val style = s.paneMotion
    val spec: FiniteAnimationSpec<Float> = when (style) {
        PaneMotion.Snappy -> spring(0.95f, Spring.StiffnessMedium)
        PaneMotion.Natural -> spring(0.82f, Spring.StiffnessMediumLow)
        PaneMotion.Off -> snap()
    }
    var opened by remember { mutableStateOf(style) }
    VisibleEffect(style, how, s.activeEdgeColor, s.activeEdge, moving) {
        suspend fun go(to: Int) {
            from = on
            on = to
            edge.snapTo(0f)
            if (how == EdgeMotion.Off) edge.snapTo(1f) else edge.animateTo(1f, if (how == EdgeMotion.Move) spring(0.86f, 420f) else tween(180))
        }
        edge.snapTo(1f)
        split.snapTo(1f)
        if (!moving) return@VisibleEffect
        delay(350)
        if (opened != style) {
            opened = style
            split.snapTo(0f)
            split.animateTo(1f, spec)
            delay(200)
        }
        if (s.activeEdge) for (i in listOf(1, 2, 0)) { go(i); delay(520) }
    }
    val back = Color(t.background)
    val ink = Color(t.foreground)
    val tone = if (s.activeEdge) edgeTone(s.activeEdgeColor, t).copy(alpha = s.activeEdgeOpacity) else rx.strokeSubtle
    val line = rx.strokeSubtle
    val well = rx.well
    val marks = listOf(2, 4, 3, 5).map { Color(t.ansi[it]) }
    Canvas(Modifier.fillMaxWidth().height(168.dp)) {
        drawRect(well)
        val pad = 14.dp.toPx()
        val gap = 7.dp.toPx()
        val round = CornerRadius(10.dp.toPx())
        val w = minOf(size.width - pad * 2, 420.dp.toPx())
        val h = size.height - pad * 2
        val left = (size.width - w) / 2
        val k = split.value
        // Two at first. The third opens under the second, which gives it half of its height.
        val half = (w - gap) / 2
        val short = h - (h + gap) / 2 * k
        val rects = listOf(
            Offset(left, pad) to Size(half, h), Offset(left + half + gap, pad) to Size(half, short),
            Offset(left + half + gap, pad + short + gap) to Size(half, ((h - gap) / 2).coerceAtMost((h - short - gap).coerceAtLeast(0f))),
        )
        rects.forEachIndexed { i, (at, area) ->
            if (area.height < 4) return@forEachIndexed
            drawRoundRect(back, at, area, round)
            drawRoundRect(line, at, area, round, style = Stroke(1.dp.toPx()))
            var y = at.y + 13.dp.toPx()
            var n = 0
            while (y < at.y + area.height - 10.dp.toPx()) {
                val share = floatArrayOf(0.5f, 0.72f, 0.38f, 0.6f, 0.45f)[(n + i * 2) % 5]
                drawRoundRect(if (n % 3 == 0) marks[(n / 3 + i) % 4] else ink, Offset(at.x + 12.dp.toPx(), y), Size((area.width - 24.dp.toPx()) * share, 3.5.dp.toPx()), CornerRadius(2.dp.toPx()), alpha = if (n % 3 == 0) 0.9f else 0.32f)
                y += 10.dp.toPx()
                n++
            }
        }
        fun ring(at: Offset, area: Size, alpha: Float) { if (area.height > 4) drawRoundRect(tone, at, area, round, Stroke(2.25.dp.toPx()), alpha) }
        val e = edge.value
        val (a, sizeA) = rects[from]
        val (b, sizeB) = rects[on]
        if (how == EdgeMotion.Move) ring(a + (b - a) * e, Size(sizeA.width + (sizeB.width - sizeA.width) * e, sizeA.height + (sizeB.height - sizeA.height) * e), 1f)
        else {
            if (e < 1f) ring(a, sizeA, 1f - e)
            ring(b, sizeB, e.coerceIn(0f, 1f))
        }
    }
}
