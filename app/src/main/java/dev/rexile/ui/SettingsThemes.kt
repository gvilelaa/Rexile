package dev.rexile.ui

import android.graphics.Paint
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.term.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Shelf(val title: String, val themes: List<TermTheme>)

/** Every theme as a small terminal. A tap puts it on, and the app takes its colors from under the finger. */
@Composable
internal fun ThemesPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val customs by c.graph.store.themes.flow.collectAsStateWithLifecycle()
    val desk = c.desk
    val fresh = LocalCascade.current != null
    remember { if (fresh) { desk.themes = LazyGridState(); desk.themeQuery = ""; desk.themeDark = null }; fresh }
    val grid = desk.themes
    val now = c.graph.isDark(s)
    val dark = desk.themeDark ?: now
    val query = desk.themeQuery
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importTheme(c, uri) }
    val folded = remember(grid) { { grid.firstVisibleItemIndex > 0 || grid.firstVisibleItemScrollOffset > 110 } }
    var add by remember { mutableStateOf(false) }
    Leaf(c, "themes", "Themes", scroll = false, folded = folded, width = 1_080.dp, actions = {
        Box {
            RoundButton(Glyphs.Plus, "Add a theme", { add = true }, size = 44.dp)
            Menu(add, { add = false }) {
                item("New from current", Glyphs.Copy) { c.push(Screen.ThemeEditor(if (dark) s.darkTheme else s.lightTheme, duplicate = true)) }
                item("Import Ghostty or iTerm", Glyphs.File) { import.launch(arrayOf("*/*")) }
                item("Paste a Ghostty theme", Glyphs.Paste) {
                    val clip = c.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c.context)?.toString().orEmpty()
                    save(c, Themes.fromGhostty(freeName(c, "Pasted theme"), text))
                }
            }
        }
    }) {
        val all by produceState<List<TermTheme>?>(null, customs) { value = withContext(Dispatchers.Default) { c.graph.themes() } }
        val words = remember(query) { query.trim().lowercase().split(' ').filter(String::isNotEmpty) }
        val chosen = if (dark) s.darkTheme else s.lightTheme
        // As it was on the way in, so that a tap doesn't move the theme that it's on.
        val recent = remember(dark) { (listOf(chosen) + (s.recentThemes - chosen)).take(8) }
        val shelves = remember(all, dark, words) {
            val list = all.orEmpty().filter { it.isDark == dark && (words.isEmpty() || it.name.lowercase().let { name -> words.all { w -> w in name } }) }
            val (own, bundled) = list.partition { it.custom }
            val (known, rest) = bundled.partition { t -> t.name in Themes.popular || Themes.builtIn.any { it.name == t.name } }
            // One that's by itself has a place of its own only if it would be hard to find among the rest.
            val used = if (words.isEmpty()) recent.mapNotNull { n -> list.firstOrNull { it.name == n } }.takeIf { l -> l.size > 1 || l.any { it in rest } }.orEmpty() else emptyList()
            listOf(Shelf("Recently used", used), Shelf("Your themes", own), Shelf("Popular", known), Shelf("All themes", rest)).filter { it.themes.isNotEmpty() }
        }
        // What each cell of the grid is, for the letter next to the thumb.
        val cells = remember(shelves) { listOf("") + shelves.flatMap { shelf -> listOf(shelf.title) + shelf.themes.map { if (shelf.title == "All themes") it.name.take(1).uppercase() else shelf.title } } }
        val board = rememberBoard(c)
        Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                GridCells.Adaptive(if (LocalBeside.current) 164.dp else 150.dp), Modifier.fillMaxSize().imePadding(), grid, contentPadding = PaddingValues(top = 6.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item("head", { GridItemSpan(maxLineSpan) }) {
                    Column {
                        PageTitle("Themes")
                        Group(footer = "Uses the theme that Rex has on your Mac or PC, each time Rexile connects. Choosing one below turns this off.") {
                            ToggleRow("Match Rex on Your Computer", s.followRex, if (s.followRex && s.rexFrom.isNotEmpty()) "Now from ${s.rexFrom}" else null) { on ->
                                if (!on) set { it.copy(followRex = false) } else c.attempt {
                                    if (c.graph.followRex()) desk.themeDark = c.graph.isDark()
                                    else c.toast("No theme found yet. Open a terminal in Rex on your computer.")
                                }
                            }
                        }
                        SearchField(query, { desk.themeQuery = it }, "Search themes", Modifier.padding(bottom = 12.dp))
                        Segments(listOf(false to "Light", true to "Dark"), dark, { desk.themeDark = it })
                        Reveal(dark != now) { OtherMode(dark) { set { it.copy(colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) } } }
                    }
                }
                shelves.forEach { shelf ->
                    item("title ${shelf.title}", { GridItemSpan(maxLineSpan) }, "title") {
                        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(shelf.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                            Text("${shelf.themes.size}", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.bodyMedium, color = rx.tertiary)
                        }
                    }
                    items(shelf.themes, { "${shelf.title} ${it.name}" }, contentType = { "theme" }) { t -> ThemeCard(c, t, board, t.name == chosen) { set { it.withTheme(t) } } }
                }
                if (all != null && shelves.isEmpty()) item("none", { GridItemSpan(maxLineSpan) }) { EmptyState("No theme matches “${query.trim()}”", if (dark) "Look among the light ones too." else "Look among the dark ones too.") }
            }
            if (cells.size > 60) Thumb(grid, cells, Modifier.align(Alignment.TopEnd).offset(x = 16.dp))
        }
    }
}

/** Says when a theme from the other half shows, because choosing one changes nothing on screen. */
@Composable
private fun OtherMode(dark: Boolean, onSwitch: () -> Unit) = Row(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(rx.card).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(if (dark) Glyphs.Moon else Glyphs.Sun, null, Modifier.size(18.dp), tint = rx.secondary)
    Text(if (dark) "For when the app is dark. It’s light now." else "For when the app is light. It’s dark now.", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
    BigButton(if (dark) "Go dark" else "Go light", onSwitch, main = false, height = 38.dp)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThemeCard(c: Controller, t: TermTheme, board: Board, on: Boolean, onPick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    val feel = LocalFeel.current
    val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "theme")
    val line = rx.strokeSubtle
    Column {
        Box(
            Modifier.springy(source, 0.95f).semantics { contentDescription = t.name; selected = on; role = Role.RadioButton }.combinedClickable(source, null, onLongClickLabel = "Options", onLongClick = { feel(Feel.Lift); menu = true }) { tap(false); onPick() }
                .border(2.5.dp, edge, RoundedCornerShape(20.dp)).padding(4.5.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(116.dp).clip(RoundedCornerShape(15.dp)).drawBehind { drawRect(Color(t.background)); board.small(this, t) }.border(0.75.dp, line, RoundedCornerShape(15.dp)))
            if (on) Box(Modifier.align(Alignment.TopEnd).padding(7.dp).popIn().size(24.dp).clip(CircleShape).background(rx.accent), Alignment.Center) { Icon(Glyphs.Check, null, Modifier.size(14.dp), tint = rx.onAccent) }
        }
        Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t.name, Modifier.weight(1f).clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 17.sp), color = if (on) rx.content else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box {
                IconTap(Glyphs.More, "Options for ${t.name}", { menu = true }, size = 17.dp, tint = rx.tertiary)
                Menu(menu, { menu = false }) {
                    if (t.custom) item("Edit", Glyphs.Pencil) { c.push(Screen.ThemeEditor(t.name, duplicate = false)) }
                    item("Duplicate and edit", Glyphs.Copy) { c.push(Screen.ThemeEditor(t.name, duplicate = true)) }
                    item("Copy as Ghostty theme", Glyphs.External) { c.copy(Themes.toGhostty(t)) }
                    if (t.custom) item("Delete", Glyphs.Trash, danger = true) {
                        c.confirm = Confirm("Delete ${t.name}?", "Copy it as a Ghostty theme first if you want to keep it.", "Delete") { c.graph.store.themes.update { l -> l.filterNot { it.name == t.name } } }
                    }
                }
            }
        }
    }
}

/** Takes hold of the whole list at once. It comes when the list moves, and says where in it one is. */
@Composable
private fun Thumb(grid: LazyGridState, cells: List<String>, modifier: Modifier) = BoxWithConstraints(modifier.fillMaxHeight().width(120.dp)) {
    val scope = rememberCoroutineScope()
    val feel = LocalFeel.current
    var held by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(grid.isScrollInProgress, held) { if (grid.isScrollInProgress || held) shown = true else { delay(1_100); shown = false } }
    val k = animateFloatAsState(if (shown) 1f else 0f, moving(tween(200)), label = "thumb")
    val wide = animateFloatAsState(if (held) 1f else 0f, moving(tween(140)), label = "held")
    val run = constraints.maxHeight.toFloat()
    val list by rememberUpdatedState(cells)
    fun last() = (grid.layoutInfo.totalItemsCount - grid.layoutInfo.visibleItemsInfo.size).coerceAtLeast(1)
    val pull = remember { mutableFloatStateOf(0f) }
    val color = rx.secondary
    val gone by remember { derivedStateOf { k.value == 0f } }
    if (!shown && gone) return@BoxWithConstraints
    Box(
        Modifier.align(Alignment.TopEnd).graphicsLayer {
            val room = run - 56.dp.toPx() - 90.dp.toPx()
            translationY = 20.dp.toPx() + room * (if (held) pull.floatValue else (grid.firstVisibleItemIndex / last().toFloat()).coerceIn(0f, 1f))
            alpha = k.value
        }.systemGestureExclusion().size(34.dp, 56.dp).clearAndSetSemantics {}.pointerInput(grid) {
            val room = run - 56.dp.toPx() - 90.dp.toPx()
            detectVerticalDragGestures({ held = true; pull.floatValue = (grid.firstVisibleItemIndex / last().toFloat()).coerceIn(0f, 1f); feel(Feel.Lift) }, { held = false }, { held = false }) { e, d ->
                e.consume()
                val was = list.getOrNull((pull.floatValue * last()).roundToInt())
                pull.floatValue = (pull.floatValue + d / room).coerceIn(0f, 1f)
                val to = (pull.floatValue * last()).roundToInt()
                if (list.getOrNull(to) != was) feel(Feel.Tick)
                scope.launch { grid.scrollToItem(to) }
            }
        }.drawBehind {
            val w = (4 + 3 * wide.value).dp.toPx()
            drawRoundRect(color, Offset(size.width - w - 5.dp.toPx(), 4.dp.toPx()), Size(w, size.height - 8.dp.toPx()), CornerRadius(w / 2))
        },
    )
    if (held) Floating(Modifier.align(Alignment.TopEnd).graphicsLayer { translationY = 20.dp.toPx() + (run - 146.dp.toPx()) * pull.floatValue + 6.dp.toPx(); translationX = -34.dp.toPx() }.popIn(), RoundedCornerShape(14.dp), elevation = 10.dp) {
        val at by remember { derivedStateOf { list.getOrNull((pull.floatValue * last()).roundToInt()).orEmpty().ifEmpty { "Top" } } }
        Text(at, Modifier.widthIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
    }
}

// ---- The picture of a theme ----

/** The colors of a theme by the names that the editor has for them. */
internal val colorNames = listOf("Black", "Red", "Green", "Yellow", "Blue", "Magenta", "Cyan", "White").let { l -> l + l.map { "Bright $it" } }

internal fun TermTheme.named(k: String): Int = when (k) {
    "Background" -> background
    "Foreground" -> foreground
    "Cursor" -> cursor
    "Cursor text" -> cursorText ?: background
    "Selection" -> selectionFill
    "Selected text" -> selectionText ?: foreground
    else -> ansi[colorNames.indexOf(k)]
}

/** Text on the picture, and which of the theme's colors it has. */
internal class Run(val row: Int, val col: Int, val text: String, val ink: String, val back: String? = null)

private fun runs(vararg rows: List<Triple<String, String, String?>>) = rows.flatMapIndexed { y, row ->
    var x = 0
    row.map { (text, ink, back) -> Run(y, x, text, ink, back).also { x += text.length } }
}

private fun ink(text: String, ink: String, back: String? = null) = Triple(text, ink, back)

private val smallRuns = runs(
    listOf(ink("~/rexile", "Green"), ink(" ❯ ", "Blue"), ink("git diff", "Foreground")),
    listOf(ink("- let agents = 1", "Red")),
    listOf(ink("+ let agents = 9", "Green")),
    listOf(ink("# note  ", "Bright Black"), ink("cyan ", "Cyan"), ink("pink", "Magenta")),
    listOf(ink("2 waiting ", "Yellow"), ink(" ", "Cursor text", "Cursor")),
)

internal val largeRuns = runs(
    listOf(ink("~/rexile", "Green"), ink(" main", "Magenta"), ink(" ❯ ", "Blue"), ink("git diff", "Foreground")),
    listOf(ink("- let agents = 1", "Red"), ink("  # one", "Bright Black")),
    listOf(ink("+ let agents = 9", "Green"), ink("  # more", "Bright Black")),
    listOf(ink("2 waiting", "Yellow"), ink("  docs/", "Cyan"), ink("  "  , "Foreground"), ink(" selected ", "Selected text", "Selection")),
    listOf(ink("Red ", "Bright Red"), ink("Grn ", "Bright Green"), ink("Yel ", "Bright Yellow"), ink("Blu ", "Bright Blue"), ink("Mag ", "Bright Magenta"), ink("Cyn ", "Bright Cyan"), ink("Wht", "Bright White")),
    listOf(ink("~/rexile", "Green"), ink(" ❯ ", "Blue"), ink("cla", "Foreground"), ink("u", "Cursor text", "Cursor"), ink("de", "White")),
)

/** Draws themes as small terminals. All of them share one paint, so that hundreds can fly past. */
internal class Board(faces: TermTypefaces) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = faces.regular; textSize = 100f }
    private val advance = paint.measureText("M") / 100f

    fun small(d: DrawScope, t: TermTheme) = with(d) {
        val x = 11.dp.toPx()
        val room = size.width - x * 2
        draw(this, t, smallRuns, Offset(x, 9.dp.toPx()), minOf(10.dp.toPx(), room / (19 * advance)), 1.5f)
        val gap = 3.dp.toPx()
        val w = (room - gap * 7) / 8
        repeat(8) { i -> drawRoundRect(Color(t.ansi[i]), Offset(x + i * (w + gap), size.height - 16.dp.toPx()), Size(w, 6.dp.toPx()), CornerRadius(3.dp.toPx())) }
    }

    fun cell(text: Float, line: Float) = Size(advance * text, text * line)

    fun draw(d: DrawScope, t: TermTheme, runs: List<Run>, at: Offset, text: Float, line: Float) = with(d) {
        paint.textSize = text
        val cell = cell(text, line)
        for (r in runs) {
            val x = at.x + r.col * cell.width
            val y = at.y + r.row * cell.height
            if (r.back != null) drawRect(Color(t.named(r.back)), Offset(x, y), Size(cell.width * r.text.length, cell.height))
            paint.color = t.named(r.ink)
            drawContext.canvas.nativeCanvas.drawText(r.text, x, y + cell.height * 0.5f + text * 0.35f, paint)
        }
    }
}

@Composable
internal fun rememberBoard(c: Controller): Board {
    val context = LocalContext.current
    return remember { Board(Fonts.load(context, c.graph.store.fontDir, Fonts.bundled[0])) }
}

// ---- Adding themes ----

internal fun freeName(c: Controller, base: String): String {
    val taken = c.graph.themes().map { it.name }.toSet()
    return if (base !in taken) base else (2..999).map { "$base $it" }.first { it !in taken }
}

private fun save(c: Controller, t: TermTheme?) {
    if (t == null) {
        c.attempt { throw IllegalArgumentException("That isn’t a theme. It needs at least a background and a foreground color.") }
        return
    }
    c.graph.store.themes.update { it + t }
    c.graph.store.updateSettings { it.withTheme(t) }
    c.toast("Added ${t.name}")
}

private fun importTheme(c: Controller, uri: Uri) {
    val r = c.context.contentResolver
    val name = r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Imported theme"
    val data = runCatching { r.openInputStream(uri)?.use { it.readNBytesCompat(1 shl 20) } }.getOrNull() ?: return
    val base = freeName(c, name.removeSuffix(".itermcolors").removeSuffix(".conf"))
    val head = data.decodeToString(0, minOf(200, data.size))
    save(c, if (name.endsWith(".itermcolors") || head.contains("<plist") || head.startsWith("<?xml")) Themes.fromIterm(base, data) else Themes.fromGhostty(base, data.decodeToString()))
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
