package dev.rexile.ui

import android.graphics.Typeface
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.rexile.data.*
import dev.rexile.term.*
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun TerminalPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit, actions: @Composable RowScope.() -> Unit) {
    val fresh = LocalCascade.current != null
    val scroll = remember { c.desk.scroll("terminal rows", fresh) }
    Leaf(c, "terminal", "Terminal", actions = actions, scroll = false) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Keep the live preview in sight unless it would crowd out the controls in a short window.
            val pin = maxHeight >= 360.dp
            val tall = (maxHeight * 0.30f).coerceIn(112.dp, 206.dp)
            @Composable fun preview() = LiveTerminal(c, s, LocalTermTheme.current, Modifier.padding(top = 8.dp).fillMaxWidth().height(tall))
            Column {
                if (pin) preview()
                Box(Modifier.weight(1f)) {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        if (!pin) preview()
                        Spacer(Modifier.height(16.dp))
                        TerminalRows(c, s, set)
                        Spacer(Modifier.height(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp))
                    }
                    if (pin) Fade(16.dp, down = false)
                }
            }
        }
    }
}

@Composable
private fun TerminalRows(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val theme = LocalTermTheme.current
    Group("Text size and spacing") {
        SliderRow("Font Size", s.fontSize, 6f..28f, 43, { "%.1f".format(it) }, live = true) { v -> set { it.copy(fontSize = v) } }
        SliderRow("Line Height", s.lineHeight.toFloat(), -15f..50f, 12, { "%+d%%".format(it.toInt()) }, live = true) { v -> set { it.copy(lineHeight = v.toInt()) } }
    }
    FontRows(c, s, set)
    Group("Cursor") {
        PictureRow("Cursor Style", CursorPref.entries.map { it to it.name }, s.cursor, { v -> set { it.copy(cursor = v) } }) { v, _ -> CursorPicture(v, s, theme) }
        RowDivider()
        SliderRow("Thickness", s.cursorThickness, 0.5f..3f, 9, { "%.2g dp".format(it) }, live = true) { v -> set { it.copy(cursorThickness = v) } }
        RowDivider()
        ToggleRow("Rounded Corners", s.cursorRounded) { v -> set { it.copy(cursorRounded = v) } }
        RowDivider()
        ToggleRow("Force Style", s.cursorForce, "Keep this style when programs ask for another") { v -> set { it.copy(cursorForce = v) } }
        RowDivider()
        SegmentRow("Blink Speed", BlinkPref.entries.map { it to it.name }, s.cursorBlink) { v -> set { it.copy(cursorBlink = v) } }
        Note(Glyphs.Info, "Applies when a program requests a blinking cursor.", Modifier.padding(bottom = 6.dp))
        RowDivider()
        ToggleRow("Smooth Movement", s.cursorSmooth) { v -> set { it.copy(cursorSmooth = v) } }
        RowDivider()
        PictureRow("Cursor Shader", CursorTrail.entries.map { it to it.title }, s.cursorTrail, { v -> set { it.withTrail(v) } }, height = 62.dp, wide = 96.dp, subtitle = "A trail behind the cursor as it moves") { v, _ -> TrailPicture(v, theme) }
    }
    Group("Colors") {
        ToggleRow("Improve Text Contrast", s.improveContrast, "Adjust text that’s hard to read") { v -> set { it.copy(improveContrast = v) } }
        RowDivider()
        ToggleRow("Force Theme Palette for Text", s.forcePalette, "Use the nearest theme color for every text color") { v -> set { it.copy(forcePalette = v) } }
    }
    Group("Bold Text Uses Bright Colors") {
        ChoiceRows(listOf(BoldBrightPref.Off to "Never", BoldBrightPref.Always to "Always", BoldBrightPref.LightThemes to "In light themes", BoldBrightPref.DarkThemes to "In dark themes"), s.boldBright) { v -> set { it.copy(boldBright = v) } }
    }
    Group("Scrolling and size") {
        ToggleRow("Smooth Scrolling", s.smoothScroll, "Move by pixels instead of lines") { v -> set { it.copy(smoothScroll = v) } }
        RowDivider()
        SegmentRow("Pinch", listOf(PinchPref.TextSize to "Text size", PinchPref.Overview to "Tab overview"), s.pinch) { v -> set { it.copy(pinch = v) } }
        RowDivider()
        ToggleRow("Smooth Terminal Resizing", s.smoothResize, "Preview wrapped text while the server catches up") { v -> set { it.copy(smoothResize = v) } }
        RowDivider()
        ToggleRow("Fit Terminals to This Screen", s.resizeOnOpen, if (s.followFocus) "While following, only when you tap Fit here" else "When off, keeps the desktop’s size and scales it down") { v -> set { it.copy(resizeOnOpen = v) } }
    }
    Group("Following", "It waits while you type, select or read back, and pauses when you go to another pane.") {
        ToggleRow("Follow the Computer’s Focus", s.followFocus, "Go to the pane in use there, at the size it has") { v -> set { it.copy(followFocus = v) } }
        SearchHint(s.followFocus, "Follow the Computer’s Focus", "Follow Tabs and Sessions Too")
        Reveal(s.followFocus) {
            RowDivider()
            ToggleRow("Follow Tabs and Sessions Too", s.followTabs, "When off, stays in the tab you opened") { v -> set { it.copy(followTabs = v) } }
        }
    }
    Group("Titles") {
        ToggleRow("Prefer Generated Titles", s.generatedTitles, "Show the program and its folder instead of shell titles") { v -> set { it.copy(generatedTitles = v) } }
    }
    Group("Screen") {
        ToggleRow("Keep Screen On While Working", s.keepScreenOn, "Uses more battery while an agent or program in view is busy") { v -> set { it.copy(keepScreenOn = v) } }
        SearchHint(s.keepScreenOn, "Keep Screen On While Working", "Time Limit")
        Reveal(s.keepScreenOn) {
            RowDivider()
            SegmentRow("Time Limit", listOf(5, 15, 30).map { it to "$it min" }, s.screenOnMinutes) { v -> set { it.copy(screenOnMinutes = v) } }
            Note(Glyphs.Info, "Counts from your last touch or key. Battery Saver turns this off.", Modifier.padding(bottom = 8.dp))
        }
    }
    Group("Screen readers") {
        ToggleRow("Read New Output", s.speakOutput, "Aloud, once it pauses, while a screen reader is on. Long output is only counted.") { v -> set { it.copy(speakOutput = v) } }
    }
}

// ---- Fonts ----

@Composable
private fun FontRows(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val dir = c.graph.store.fontDir
    var fonts by remember { mutableStateOf(Fonts.names(dir)) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        c.attempt {
            val r = c.context.contentResolver
            val name = r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().substringAfterLast('/')
            require(name.lowercase().endsWith(".ttf") || name.lowercase().endsWith(".otf")) { "Choose a .ttf or .otf file." }
            val file = File(dir, name)
            withContext(Dispatchers.IO) { r.openInputStream(uri)!!.use { i -> file.outputStream().use { i.copyTo(it) } } }
            if (runCatching { android.graphics.fonts.Font.Builder(file).build() }.isFailure) {
                file.delete()
                throw IllegalArgumentException("Android can’t read that font. Try another .ttf or .otf file.")
            }
            Fonts.forget(file.nameWithoutExtension)
            fonts = Fonts.names(dir)
            set { it.copy(font = file.nameWithoutExtension) }
        }
    }
    Group("Font", "For the best fit, import a monospaced font. Icons from Nerd Fonts always work.", fluid = true) {
        fonts.forEachIndexed { i, name ->
            key(name) {
                if (i > 0) RowDivider()
                FontRow(c, name, name == s.font, if (name in Fonts.bundled) null else {
                    {
                        c.confirm = Confirm("Remove $name?", "Terminals go back to ${Settings().font} if they use it.", "Remove") {
                            Fonts.custom(dir).filter { it.nameWithoutExtension == name }.forEach { it.delete() }
                            Fonts.forget(name)
                            fonts = Fonts.names(dir)
                            if (s.font == name) set { it.copy(font = Settings().font) }
                        }
                    }
                }) { set { it.copy(font = name) } }
            }
        }
        RowDivider()
        SettingRow("Import a font", icon = { Icon(Glyphs.Plus, null, Modifier.size(20.dp), tint = rx.accent) }, chevron = false, onClick = { import.launch(arrayOf("font/*", "application/octet-stream", "application/x-font-ttf")) })
    }
}

/** A font's name, written in it, and the letters that tell fonts for code apart. */
@Composable
private fun FontRow(c: Controller, name: String, on: Boolean, onRemove: (() -> Unit)?, onPick: () -> Unit) {
    val face by produceState<Typeface?>(null, name) { value = withContext(Dispatchers.Default) { Fonts.load(c.context, c.graph.store.fontDir, name).regular } }
    val family = remember(face) { face?.let { FontFamily(it) } ?: FontFamily.Monospace }
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    Row(
        Modifier.fillMaxWidth().selectable(on, source, LocalIndication.current, role = Role.RadioButton) { if (!on) tap(false); onPick() }.heightIn(min = 68.dp).padding(start = 16.dp, end = if (onRemove != null) 6.dp else 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = family, fontSize = 17.sp, letterSpacing = 0.sp), maxLines = 1)
            Text("if (O0 != l1I) { ~/@# }", Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = family, letterSpacing = 0.sp), color = rx.secondary, maxLines = 1, softWrap = false)
        }
        Tick(on)
        if (onRemove != null) IconTap(Glyphs.Trash, "Remove $name", onRemove, size = 18.dp)
    }
}

// ---- The terminal that shows what changes ----

private const val E = "\u001b["

/** A few lines that have something for each setting: bold and faint text, colors from the theme and from outside it. */
private fun sample(dark: Boolean): String {
    val prompt = "${E}32m~/rexile$E${"0m"} ${E}35m\uE0A0 main${E}0m ${E}34m❯${E}0m "
    val faint = if (dark) 238 else 252
    return listOf(
        "${prompt}git diff",
        "  fun greet() {",
        "${E}31m-   println(\"Hi\")${E}0m",
        "${E}32m+   println(\"Hello, Rex\")${E}0m",
        "  }  ${E}38;5;${faint}m// hard to read${E}0m",
        "${prompt}ls",
        "${E}1;34mapp${E}0m  ${E}1;34mdocs${E}0m  ${E}1;32mgradlew${E}0m  README.md",
        "${E}33m3 warnings${E}0m ${E}38;2;255;150;90mpeach${E}0m ${E}3mitalic${E}0m",
        "${prompt}cla",
    ).joinToString("\r\n")
}

private class Still(val term: NativeTerminal, val cols: Int, val m: CellMetrics, val x: Int, val y: Int, val used: Int, val rows: Int)

/** A real terminal with [s] and [theme]. Its cursor takes a short walk after each change to it, or when it's tapped. */
@Composable
internal fun LiveTerminal(c: Controller, s: Settings, theme: TermTheme, modifier: Modifier) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(22.dp)
    val faces by produceState<TermTypefaces?>(null, s.font) { value = withContext(Dispatchers.Default) { Fonts.load(context, c.graph.store.fontDir, s.font) } }
    var walk by remember { mutableIntStateOf(0) }
    BoxWithConstraints(modifier.clip(shape).background(Color(theme.background)).border(0.75.dp, rx.stroke, shape).clickable(null, null, onClickLabel = "Move the cursor") { walk++ }.semantics(mergeDescendants = true) { contentDescription = "Preview of a terminal" }.padding(horizontal = 6.dp, vertical = 10.dp)) {
        val density = LocalDensity.current
        val pad = (6 * density.density).toInt()
        val wide = with(density) { maxWidth.roundToPx() } - 2 * pad
        val high = with(density) { maxHeight.roundToPx() }
        val face = faces ?: return@BoxWithConstraints
        val px = with(density) { s.fontSize.sp.toPx() }
        val m = remember(face, px, s.lineHeight) { CellMetrics(face, px, s.lineHeight) }
        val cols = (wide / m.cellW).coerceAtLeast(8)
        val rows = (high / m.cellH).coerceAtLeast(2)
        var shot by remember { mutableStateOf<Still?>(null) }
        LaunchedEffect(cols, rows, m, theme, s.improveContrast, s.forcePalette, s.boldBright) {
            val t = NativeTerminal()
            val next = try {
                withContext(Dispatchers.Default) {
                    t.openLocal(cols, rows)
                    t.setTheme(theme)
                    c.graph.applyText(t)
                    t.writeLocal(sample(theme.isDark).encodeToByteArray())
                    val f = NativeTerminal.Frame()
                    t.update(f)
                    // The view reads all of it again.
                    t.invalidate()
                    Still(t, cols, m, f.cursorX, f.cursorY, f.used(), f.rows)
                }
            } catch (e: Throwable) {
                t.free()
                throw e
            }
            val old = shot
            shot = next
            old?.term?.free()
        }
        DisposableEffect(Unit) { onDispose { shot?.term?.free(); shot = null } }
        AndroidView(
            factory = { TerminalView(it).apply { importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO } },
            update = { v ->
                v.configure(s, theme, face)
                v.showPreview(shot?.term)
            },
            modifier = Modifier.play(shot != null, tween(240), shot != null) { k -> alpha = k }.fillMaxSize(),
        )
        shot?.let { WalkingCursor(it, s, theme, walk, pad, wide, high) }
    }
}

/** A preview has no cursor of its own, so this one stands in. It moves and looks as the one in a terminal does. */
@Composable
private fun WalkingCursor(shot: Still, s: Settings, theme: TermTheme, walk: Int, pad: Int, wide: Int, high: Int) {
    val scale = wide / (shot.cols * shot.m.cellW).toFloat()
    val w = shot.m.cellW * scale
    val h = shot.m.cellH * scale
    val lift = (minOf(shot.rows, shot.used + 1) * h - high).coerceAtLeast(0f)
    fun at(x: Int, y: Int) = Offset(pad + x * w, y * h - lift)
    val rest = at(shot.x, shot.y)
    var head by remember(shot) { mutableStateOf(rest) }
    var tail by remember(shot) { mutableStateOf(rest) }
    var lit by remember { mutableStateOf(true) }
    val moving = animated()
    val look = listOf(s.cursor, s.cursorTrail, s.cursorSmooth, walk)
    var seen by remember { mutableStateOf(look) }
    VisibleEffect(shot, look, s.cursorBlink, moving) {
        lit = true
        head = rest
        tail = rest
        if (!moving) return@VisibleEffect
        if (seen != look) {
            seen = look
            for (to in listOf(at((shot.cols * 0.72f).toInt(), shot.y - 3), at(2, shot.y - 1), rest)) {
                if (!s.cursorSmooth) head = to
                var last = withFrameNanos { it }
                while ((head - to).getDistance() > 0.5f || (tail - to).getDistance() > 1f) {
                    val now = withFrameNanos { it }
                    val dt = ((now - last) / 1e6f).coerceIn(0f, 50f)
                    last = now
                    head = if ((head - to).getDistance() > 0.5f) head + (to - head) * (1 - exp(-dt / 28f)) else to
                    tail += (head - tail) * (1 - exp(-dt / 90f))
                }
                delay(240)
            }
        }
        // It rests after a while, as in a terminal that nobody types in.
        val beat = s.cursorBlink.periodMs
        if (beat > 0) { repeat((12_000 / beat).toInt()) { delay(beat); lit = !lit }; lit = true }
    }
    val color = Color(theme.cursor)
    Canvas(Modifier.fillMaxSize()) {
        if (s.cursorTrail != CursorTrail.Off && (head - tail).getDistance() > 1f) trail(s.cursorTrail, head, tail, Size(w, h), theme)
        if (lit) cursor(s.cursor, head, Size(w, h), s.cursorThickness.dp.toPx(), s.cursorRounded, color)
    }
}

private fun DrawScope.cursor(style: CursorPref, at: Offset, cell: Size, thick: Float, round: Boolean, color: Color) {
    val th = thick.coerceAtLeast(1f)
    val r = if (round) CornerRadius(minOf(cell.width, cell.height) * 0.25f) else CornerRadius.Zero
    when (style) {
        CursorPref.Bar -> drawRoundRect(color, at, Size(th, cell.height), r)
        CursorPref.Underline -> drawRoundRect(color, at + Offset(0f, cell.height - th), Size(cell.width, th), r)
        CursorPref.Block -> drawRoundRect(color, at, cell, r)
    }
}

/** The same shapes and colors as the terminal's own trails. */
private fun DrawScope.trail(kind: CursorTrail, head: Offset, tail: Offset, cell: Size, theme: TermTheme) {
    val d = head - tail
    val len = d.getDistance()
    if (len < 1f) return
    val n = Offset(-d.y / len, d.x / len)
    val half = (abs(n.x) * cell.width + abs(n.y) * cell.height) / 2
    val a = head + Offset(cell.width / 2, cell.height / 2)
    val b = tail + Offset(cell.width / 2, cell.height / 2)
    val color = Color(theme.cursor)
    fun f(alpha: Int) = color.copy(alpha = alpha / 255f)
    fun ansi(i: Int, alpha: Int) = Color(theme.ansi[i]).copy(alpha = alpha / 255f)
    val thin = when (kind) {
        CursorTrail.Warp, CursorTrail.Gradient -> 0.85f
        CursorTrail.Comet -> 0.1f
        CursorTrail.Sweep, CursorTrail.BlazeTapered -> 0.02f
        else -> 0.45f
    }
    val stops = when (kind) {
        CursorTrail.Blaze, CursorTrail.BlazeTapered, CursorTrail.BlazeNoTrail -> listOf(f(0xB0), Color(0x90FF8A3D), Color(0x00FF3D2E))
        CursorTrail.Rainbow -> listOf(Color(0xC0FF5E5E), Color(0xB0FFC24B), Color(0xA05FE08A), Color(0x8052B6FF), Color(0x60B07CFF), Color(0x00B07CFF))
        CursorTrail.Gradient -> listOf(f(0xC0), ansi(5, 0x90), ansi(6, 0x50), ansi(6, 0))
        CursorTrail.Frozen -> listOf(Color(0xC0E8FBFF), Color(0x908FD8FF), Color(0x003F8FE0))
        CursorTrail.Sweep -> listOf(f(0x90), f(0x30), f(0))
        else -> listOf(f(0xB0), f(0x50), f(0))
    }
    val mode = if (kind in setOf(CursorTrail.Blaze, CursorTrail.BlazeTapered, CursorTrail.BlazeNoTrail, CursorTrail.Frozen)) BlendMode.Plus else BlendMode.SrcOver
    if (kind != CursorTrail.BlazeNoTrail) {
        val p = Path()
        p.moveTo(a.x + n.x * half, a.y + n.y * half)
        p.lineTo(b.x + n.x * half * thin, b.y + n.y * half * thin)
        p.lineTo(b.x - n.x * half * thin, b.y - n.y * half * thin)
        p.lineTo(a.x - n.x * half, a.y - n.y * half)
        p.close()
        drawPath(p, Brush.linearGradient(stops, a, b), blendMode = mode)
    }
    if (kind == CursorTrail.Comet || kind == CursorTrail.BlazeNoTrail || kind == CursorTrail.Frozen) {
        val glow = (if (kind == CursorTrail.Comet) color else stops[1]).copy(alpha = 0.44f * (len / (cell.height * 2)).coerceIn(0f, 1f))
        val r = cell.height * 1.1f
        drawCircle(Brush.radialGradient(listOf(glow, glow.copy(alpha = 0f)), a, r), r, a, blendMode = mode)
    }
}

/** Half a word with the cursor after it, in the thickness and the corners it has now. */
@Composable
private fun CursorPicture(style: CursorPref, s: Settings, theme: TermTheme) = Box(Modifier.fillMaxSize().background(Color(theme.background)), contentAlignment = Alignment.Center) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ls", style = MaterialTheme.typography.titleLarge.copy(fontFamily = LocalMono.current, letterSpacing = 0.sp), color = Color(theme.foreground))
        Canvas(Modifier.padding(start = 2.dp).size(12.dp, 25.dp)) { cursor(style, Offset.Zero, size, s.cursorThickness.dp.toPx() * 1.15f, s.cursorRounded, Color(theme.cursor)) }
    }
}

/** The trail as it is halfway through a jump. */
@Composable
private fun TrailPicture(kind: CursorTrail, theme: TermTheme) = Canvas(Modifier.fillMaxSize().background(Color(theme.background))) {
    val cell = Size(8.dp.toPx(), 17.dp.toPx())
    val head = Offset(size.width - 26.dp.toPx(), size.height - 27.dp.toPx())
    val tail = Offset(16.dp.toPx(), 11.dp.toPx())
    if (kind == CursorTrail.Off) return@Canvas cursor(CursorPref.Block, center - Offset(cell.width / 2, cell.height / 2), cell, 0f, false, Color(theme.cursor))
    trail(kind, head, tail, cell, theme)
    cursor(CursorPref.Block, head, cell, 0f, false, Color(theme.cursor))
}
