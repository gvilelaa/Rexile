package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.rexile.data.Settings
import dev.rexile.term.*

private val baseNames = listOf("Background", "Foreground", "Cursor", "Cursor text", "Selection", "Selected text")

@Composable
fun ThemeEditorScreen(c: Controller, at: Screen.ThemeEditor) {
    val source = remember { c.graph.themes().firstOrNull { it.name == at.name } ?: Themes.builtIn[0] }
    val first = remember { if (at.duplicate) freeName(c, "${source.name} copy") else source.name }
    var name by remember { mutableStateOf(first) }
    val start = remember { (baseNames + colorNames).associateWith { k -> hex(if (k == "Selection") source.selection else source.named(k)) } }
    val colors = remember { mutableStateMapOf<String, String>().apply { putAll(start) } }
    var picked by remember { mutableStateOf("Background") }
    fun of(k: String) = parseHex(colors[k].orEmpty()) ?: parseHex(start.getValue(k))!!
    val draft = TermTheme(name.trim(), of("Background"), of("Foreground"), of("Cursor"), of("Selection"), colorNames.map(::of), custom = true, cursorText = of("Cursor text"), selectionText = of("Selected text"), extended = source.extended)
    val dirty = name != first || start.any { (k, v) -> colors[k] != v }
    val clash = remember(name) { c.graph.themes().any { it.name == name.trim() && (at.duplicate || it.name != at.name) } }
    val wrong = if (name.isBlank()) "Give the theme a name" else if (clash) "Another theme already has that name" else null
    val leave = rememberLeave(c, dirty, "Discard your changes?", if (at.duplicate) "The new theme isn’t saved yet." else "${source.name} stays as it was.")
    val feel = LocalFeel.current
    fun done() {
        c.graph.store.themes.update { l -> if (at.duplicate) l + draft else l.map { if (it.name == at.name) draft else it } }
        c.graph.store.updateSettings { s ->
            val was = if (at.duplicate) null else at.name
            when {
                at.duplicate -> s.withTheme(draft)
                was != s.darkTheme && was != s.lightTheme -> s
                // An edit can turn a dark theme into a light one, which then belongs to the other mode.
                else -> s.copy(
                    darkTheme = if (was == s.darkTheme) Settings().darkTheme else s.darkTheme, lightTheme = if (was == s.lightTheme) Settings().lightTheme else s.lightTheme,
                ).withTheme(draft)
            }
        }
        feel(Feel.Confirm)
        c.back()
    }
    Leaf(c, "theme", if (at.duplicate) "New theme" else "Edit theme", onBack = leave, scroll = false, actions = { BigButton("Save", ::done, enabled = wrong == null && (dirty || at.duplicate), height = 42.dp) }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val short = maxHeight < 420.dp
            val beside = maxWidth >= 560.dp
            Column {
                EditorPreview(c, draft, picked, if (short) 104.dp else 158.dp) { picked = it }
                Box(Modifier.weight(1f)) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(top = 18.dp)) {
                        RexField("Name", name, { name = it }, Modifier.padding(bottom = 16.dp), error = wrong, icon = Glyphs.Palette)
                        val swatches = @Composable { m: Modifier -> Column(m) {
                            Swatches(baseNames, 6, picked, ::of) { picked = it }
                            Spacer(Modifier.height(10.dp))
                            Swatches(colorNames, 8, picked, ::of) { picked = it }
                        } }
                        val picker = @Composable { m: Modifier -> ColorPicker(c, picked, colors[picked].orEmpty(), of(picked), { colors[picked] = it }, draft, m) }
                        if (beside) Row { swatches(Modifier.weight(1f)); Spacer(Modifier.width(20.dp)); picker(Modifier.weight(1f)) }
                        else { swatches(Modifier); Spacer(Modifier.height(18.dp)); picker(Modifier) }
                        Spacer(Modifier.height(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp))
                    }
                    Fade(18.dp, down = false)
                }
            }
        }
    }
}

/** The theme as it is now. A tap on something in it picks its color. */
@Composable
private fun EditorPreview(c: Controller, t: TermTheme, picked: String, tall: Dp, onPick: (String) -> Unit) {
    val board = rememberBoard(c)
    val feel = LocalFeel.current
    val shape = RoundedCornerShape(22.dp)
    val mark = rx.accent
    Canvas(
        Modifier.padding(top = 12.dp).fillMaxWidth().height(tall).clip(shape).background(Color(t.background)).border(0.75.dp, rx.stroke, shape).semantics { contentDescription = "Preview of the theme" }.pointerInput(board) {
            detectTapGestures { p ->
                val (at, text, line) = place(size.width.toFloat(), size.height.toFloat(), board, density)
                val cell = board.cell(text, line)
                val col = ((p.x - at.x) / cell.width).toInt()
                val row = ((p.y - at.y) / cell.height).toInt()
                val hit = largeRuns.firstOrNull { it.row == row && col in it.col until it.col + it.text.length && it.text.isNotBlank() }
                feel(Feel.Key)
                // A second tap on something with two colors goes to the one behind it.
                onPick(if (hit == null) "Background" else if (hit.back != null && picked != hit.back) hit.back else hit.ink)
            }
        },
    ) {
        val (at, text, line) = place(size.width, size.height, board, density)
        val cell = board.cell(text, line)
        board.draw(this, t, largeRuns, at, text, line)
        for (r in largeRuns) if ((r.ink == picked || r.back == picked) && r.text.isNotBlank()) {
            drawLine(mark, Offset(at.x + r.col * cell.width, at.y + (r.row + 1) * cell.height - 1.dp.toPx()), Offset(at.x + (r.col + r.text.trimEnd().length) * cell.width, at.y + (r.row + 1) * cell.height - 1.dp.toPx()), 1.75.dp.toPx())
        }
    }
}

/** Where the text of the preview starts, its size and its lines' height. It fills whatever room there is. */
private fun place(w: Float, h: Float, board: Board, density: Float): Triple<Offset, Float, Float> {
    val pad = 15f * density
    val rows = largeRuns.maxOf { it.row } + 1
    val cols = largeRuns.maxOf { it.col + it.text.length }
    val text = minOf((w - pad * 2) / (board.cell(1f, 1f).width * cols), (h - pad * 1.5f) / rows / 1.35f, 15f * density)
    val line = ((h - pad * 1.7f) / rows / text).coerceAtMost(1.6f)
    return Triple(Offset(pad, (h - text * line * rows) / 2), text, line)
}

@Composable
private fun Swatches(names: List<String>, columns: Int, picked: String, of: (String) -> Int, onPick: (String) -> Unit) = Column(Modifier.selectableGroup()) {
    val feel = LocalFeel.current
    names.chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth()) {
            row.forEach { k ->
                val on = picked == k
                val source = remember { MutableInteractionSource() }
                val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "swatch")
                Box(Modifier.weight(1f).height(48.dp).springy(source, 0.86f).selectable(on, source, null, role = Role.RadioButton) { if (!on) feel(Feel.Key); onPick(k) }.semantics { contentDescription = k }.padding(horizontal = 1.dp, vertical = 3.dp).border(2.5.dp, edge, RoundedCornerShape(14.dp)).padding(4.dp)) {
                    Box(Modifier.pop(on, on).fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(of(k))).border(0.75.dp, rx.stroke, RoundedCornerShape(10.dp)))
                }
            }
        }
    }
}

/** Saturation and lightness on a field, the hue on a strip under it, and the same color in digits. */
@Composable
private fun ColorPicker(c: Controller, name: String, written: String, color: Int, onChange: (String) -> Unit, t: TermTheme, modifier: Modifier) = Column(modifier) {
    // A gray has no hue, so the one it had stays here.
    var hsv by remember(name) { mutableStateOf(FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }) }
    if (android.graphics.Color.HSVToColor(hsv) != color) {
        val next = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
        // Rounding to a color and back moves it by a hair, and that isn't a change.
        if (kotlin.math.abs(next[1] - hsv[1]) > 0.02f || kotlin.math.abs(next[2] - hsv[2]) > 0.02f || next[1] > 0.05f && kotlin.math.abs(next[0] - hsv[0]) > 3f) hsv = next
    }
    fun set(h: Float = hsv[0], s: Float = hsv[1], v: Float = hsv[2]) {
        hsv = floatArrayOf(h.coerceIn(0f, 359.9f), s.coerceIn(0f, 1f), v.coerceIn(0f, 1f))
        onChange(hex(android.graphics.Color.HSVToColor(hsv)))
    }
    val setNow by rememberUpdatedState { h: Float, s: Float, v: Float -> set(h, s, v) }
    val now by rememberUpdatedState(hsv)
    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Swap(name, Modifier.weight(1f), 0.96f) { Text(it, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium) }
        Reading(name, t)
    }
    val hue = Color.hsv(hsv[0], 1f, 1f)
    val at = Color(color)
    Canvas(
        Modifier.fillMaxWidth().height(172.dp).clip(RoundedCornerShape(18.dp)).semantics {
            contentDescription = "Saturation and brightness"
            stateDescription = "Saturation ${(now[1] * 100).toInt()}%, brightness ${(now[2] * 100).toInt()}%"
            customActions = listOf(
                CustomAccessibilityAction("Brighter") { set(v = now[2] + 0.1f); true }, CustomAccessibilityAction("Darker") { set(v = now[2] - 0.1f); true },
                CustomAccessibilityAction("More color") { set(s = now[1] + 0.1f); true }, CustomAccessibilityAction("Less color") { set(s = now[1] - 0.1f); true },
            )
        }.dragged { p, size -> setNow(now[0], p.x / size.width, 1f - p.y / size.height) },
    ) {
        drawRect(Brush.horizontalGradient(listOf(Color.White, hue)))
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
        val r = 11.dp.toPx()
        val p = Offset((size.width * hsv[1]).coerceIn(r, size.width - r), (size.height * (1 - hsv[2])).coerceIn(r, size.height - r))
        drawCircle(at, r, p)
        drawCircle(Color.Black.copy(alpha = 0.3f), r + 1.5.dp.toPx(), p, style = Stroke(1.dp.toPx()))
        drawCircle(Color.White, r, p, style = Stroke(2.5.dp.toPx()))
    }
    val wheel = remember { (0..6).map { Color.hsv(it * 60f % 360f, 0.95f, 1f) } }
    Canvas(
        Modifier.padding(top = 6.dp).fillMaxWidth().height(44.dp).semantics {
            contentDescription = "Hue"
            progressBarRangeInfo = ProgressBarRangeInfo(now[0], 0f..360f)
            setProgress { set(h = it); true }
        }.dragged { p, size -> setNow(p.x / size.width * 360f, now[1], now[2]) },
    ) {
        val tall = 20.dp.toPx()
        drawRoundRect(Brush.horizontalGradient(wheel), Offset(0f, (size.height - tall) / 2), Size(size.width, tall), CornerRadius(tall / 2))
        val r = 13.dp.toPx()
        val p = Offset((size.width * hsv[0] / 360f).coerceIn(r, size.width - r), center.y)
        drawCircle(hue, r, p)
        drawCircle(Color.Black.copy(alpha = 0.3f), r + 1.5.dp.toPx(), p, style = Stroke(1.dp.toPx()))
        drawCircle(Color.White, r, p, style = Stroke(2.5.dp.toPx()))
    }
    RexField(
        "Hex color", written, { v -> onChange(v.trim().take(9)) }, Modifier.padding(top = 8.dp), error = if (parseHex(written) == null) "Six hex digits, such as #1f8a56" else null, mono = true, keyboard = KeyboardType.Ascii,
        trailing = { IconTap(Glyphs.Copy, "Copy the color", { c.copy(written) }, size = 18.dp) },
    )
}

/** Follows a finger from the moment it's down, and doesn't let the page have it. */
@Composable
private fun Modifier.dragged(to: (Offset, androidx.compose.ui.unit.IntSize) -> Unit): Modifier {
    val go by rememberUpdatedState(to)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            go(down.position, size)
            while (true) {
                val e = awaitPointerEvent().changes.first()
                if (!e.pressed) break
                e.consume()
                go(e.position, size)
            }
        }
    }
}

/** How well the color can be read where it's used. */
@Composable
private fun Reading(name: String, t: TermTheme) {
    val (a, b) = when (name) {
        "Background" -> t.foreground to t.background
        "Cursor text", "Cursor" -> (t.cursorText ?: t.background) to t.cursor
        "Selected text", "Selection" -> (t.selectionText ?: t.foreground) to t.selection
        else -> t.named(name) to t.background
    }
    val k = contrast(a, b)
    val tone = if (k >= 4.5) rx.success else if (k >= 3) rx.warning else rx.danger
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (k >= 4.5) Glyphs.CircleCheck else Glyphs.TriangleAlert, null, Modifier.size(15.dp), tint = tone)
        Text(
            (if (k >= 7) "Reads very well" else if (k >= 4.5) "Reads well" else if (k >= 3) "Only just readable" else "Hard to read") + " · %.1f".format(k), Modifier.padding(start = 6.dp),
            style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
