package dev.rexile.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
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
import kotlinx.coroutines.withContext

/** Browsing never changes the terminal or its connection to Rex. Only an explicit choice does. */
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
    val edge = with(LocalDensity.current) { 44.dp.toPx() }
    val folded = remember(grid, edge) { { grid.firstVisibleItemIndex > 0 || grid.firstVisibleItemScrollOffset > edge } }
    val showSearch by remember(grid, edge) {
        derivedStateOf { grid.firstVisibleItemIndex > 1 || grid.firstVisibleItemIndex == 1 && grid.firstVisibleItemScrollOffset > edge }
    }
    val search = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    var focusSearch by remember { mutableStateOf(false) }
    val feel = LocalFeel.current
    var add by remember { mutableStateOf(false) }
    var order by rememberSaveable { mutableStateOf(ThemeOrder.Recommended) }
    var pin by rememberSaveable { mutableStateOf<String?>(null) }
    val catalog by produceState<ThemeCatalog?>(null, customs) {
        value = withContext(Dispatchers.Default) { ThemeCatalog(c.graph.themes()) }
    }
    val chosen = if (dark) s.darkTheme else s.lightTheme
    // Keep the order stable under the finger after applying a theme.
    val recent = remember(dark) { listOf(chosen) + s.recentThemes }
    val results = remember(catalog, dark, query, order) { catalog?.find(query, dark, order, recent) }
    val current = catalog?.byName?.get(chosen) ?: Themes.builtIn[if (dark) 0 else 1]
    val pinned = catalog?.byName?.get(pin)
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    fun added(theme: TermTheme?) {
        requireNotNull(theme) { "That isn’t a theme. It needs at least a background and a foreground color." }
        val saved = theme.copy(name = freeName(c, theme.name))
        c.graph.store.themes.update { it + saved }
        desk.themeDark = saved.isDark
        desk.themeQuery = ""
        order = ThemeOrder.Recommended
        grid.requestScrollToItem(1)
        preview = saved.name
        c.toast("Added ${saved.name}")
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) c.attempt { added(withContext(Dispatchers.IO) { importTheme(c, uri) }) }
    }
    val board = rememberBoard(c)
    fun use(t: TermTheme) {
        focus.clearFocus()
        feel(Feel.Confirm)
        set { it.withTheme(t) }
        if (t.isDark != now || s.followRex) {
            val mode = if (t.isDark) "dark" else "light"
            c.toast("Set ${t.name} for $mode mode" + if (s.followRex) " · Match Rex off" else "")
        }
    }
    fun pinForComparison(t: TermTheme) {
        pin = t.name
        c.toast("Pinned ${t.name}. Hold another theme to compare.")
    }
    fun changeMode(toDark: Boolean) {
        focus.clearFocus()
        if (dark != toDark) {
            desk.themeDark = toDark
            if (grid.firstVisibleItemIndex > 1) grid.requestScrollToItem(1)
        }
    }
    Leaf(c, "themes", "Themes", scroll = false, folded = folded, width = 1_080.dp, actions = {
        if (showSearch && results != null) RoundButton(Glyphs.Search, "Search themes", {
            focusSearch = true
            grid.requestScrollToItem(1)
        }, Modifier.padding(end = 8.dp), size = 44.dp)
        Box {
            RoundButton(Glyphs.Plus, "Add a theme", { add = true }, size = 44.dp)
            Menu(add, { add = false }) {
                item("New from current", Glyphs.Copy) { c.push(Screen.ThemeEditor(if (catalog == null) chosen else current.name, duplicate = true)) }
                item("Import Ghostty or iTerm", Glyphs.File) { import.launch(arrayOf("*/*")) }
                item("Paste a Ghostty theme", Glyphs.Paste) {
                    c.attempt {
                        val clip = c.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                        added(withContext(Dispatchers.IO) {
                            val text = item?.coerceToText(c.context)?.toString().orEmpty()
                            Themes.fromGhostty("Pasted theme", text)
                        })
                    }
                }
            }
        }
    }) {
        if (results == null) {
            PageTitle("Themes")
            Skeleton(Modifier.fillMaxWidth().height(76.dp), 22.dp)
            Spacer(Modifier.height(24.dp))
            Skeleton(Modifier.fillMaxWidth().height(50.dp), 25.dp)
            Spacer(Modifier.height(12.dp))
            Skeleton(Modifier.fillMaxWidth().height(42.dp), 13.dp)
            return@Leaf
        }
        val minWidth = if (LocalDensity.current.fontScale > 1.3f) 178.dp else if (LocalBeside.current) 158.dp else 134.dp
        Box(Modifier.fillMaxSize().imePadding()) {
            LazyVerticalGrid(
                GridCells.Adaptive(minWidth), Modifier.fillMaxSize(), grid,
                contentPadding = PaddingValues(top = 6.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item("head", { GridItemSpan(maxLineSpan) }) {
                    Column {
                        PageTitle("Themes")
                        Group {
                            val source = when {
                                !s.followRex -> "Use your computer’s theme when Rexile connects."
                                s.rexScheme.isEmpty() -> "Waiting for a terminal on your computer."
                                s.rexFrom.isNotEmpty() -> "Now from ${s.rexFrom}"
                                else -> null
                            }
                            ToggleRow("Match Rex on Your Computer", s.followRex, source) { on ->
                                if (!on) set { it.copy(followRex = false) } else c.attempt {
                                    if (c.graph.rexTheme.followRex()) desk.themeDark = c.graph.isDark()
                                    else c.toast("No theme found yet. Open a terminal in Rex on your computer.")
                                }
                            }
                        }
                    }
                }
                item("controls", { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SearchField(query, {
                                desk.themeQuery = it
                                grid.requestScrollToItem(1)
                            }, "Search themes", Modifier.weight(1f), focus = search, onAction = { focus.clearFocus() })
                            if (focusSearch) LaunchedEffect(search) {
                                search.requestFocus()
                                focusSearch = false
                            }
                            ThemeSort(order) { order = it }
                        }
                        Segments(listOf(false to "Light · ${results.light}", true to "Dark · ${results.dark}"), dark, ::changeMode)
                        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (pinned != null) Glyphs.Pin else Glyphs.SquareSplitHorizontal, null, Modifier.size(16.dp), tint = if (pinned != null) rx.accent else rx.secondary)
                            Text(if (pinned != null) "Hold to compare with ${pinned.name}" else "Tap to apply · Hold to compare", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (pinned != null) IconTap(Glyphs.Close, "Unpin ${pinned.name}", { pin = null }, size = 16.dp)
                        }
                        if (dark != now) OtherMode(dark) { set { it.copy(colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) } }
                    }
                }
                results.shelves.forEach { shelf ->
                    item("title ${shelf.title}", { GridItemSpan(maxLineSpan) }, "title") {
                        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(shelf.title, Modifier.weight(1f, fill = false).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                            Text("${shelf.themes.size}", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                        }
                    }
                    items(shelf.themes, { "${shelf.title} ${it.name}" }, contentType = { "theme" }) { t ->
                        val isPinned = t.name == pinned?.name
                        ThemeCard(c, t, board, t.name == current.name, isPinned, order == ThemeOrder.Contrast, s.followRex,
                            onPreview = { focus.clearFocus(); preview = t.name },
                            onPin = { if (isPinned) pin = null else pinForComparison(t) },
                            onUse = { use(t) },
                        )
                    }
                }
                if (results.shelves.isEmpty()) item("none", { GridItemSpan(maxLineSpan) }) {
                    val other = if (dark) results.light else results.dark
                    val mode = if (dark) "light" else "dark"
                    EmptyState("No matching themes", if (other > 0) "Found $other in $mode mode." else "Try a shorter name or clear the search.", size = 76.dp) {
                        if (other > 0) BigButton("Show $mode themes", { changeMode(!dark) }, main = false)
                        else BigButton("Clear search", { desk.themeQuery = ""; focus.clearFocus(); grid.requestScrollToItem(1) }, main = false)
                    }
                }
            }
            if (results.labels.size > 60) Thumb(grid, results.labels, Modifier.align(Alignment.TopEnd).offset(x = 16.dp))
        }
        val comparison = remember(results, preview, pinned, current) { preview?.let { results.compare(it, pinned ?: current) } }
        if (comparison != null) {
            ThemePreviewSheet(comparison, current.name, board, s.followRex, now == dark,
                onClose = { preview = null }, onPin = ::pinForComparison, onUse = ::use)
        }
    }
}

@Composable
private fun ThemeSort(order: ThemeOrder, onSort: (ThemeOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundButton(Glyphs.Filter, "Sort themes. ${order.title}", { open = true }, size = 48.dp, badge = order != ThemeOrder.Recommended)
        Menu(open, { open = false }) {
            ThemeOrder.entries.forEach { option ->
                item(option.title, if (option == order) Glyphs.Check else null) { onSort(option) }
            }
        }
    }
}

@Composable
private fun OtherMode(dark: Boolean, onSwitch: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(rx.card).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(if (dark) "Rexile is in light mode." else "Rexile is in dark mode.", Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
    BigButton(if (dark) "Go dark" else "Go light", onSwitch, main = false, height = 44.dp)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThemeCard(
    c: Controller, t: TermTheme, board: Board, on: Boolean, pinned: Boolean, showContrast: Boolean, follow: Boolean,
    onPreview: () -> Unit, onPin: () -> Unit, onUse: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "theme")
    val ratio = if (showContrast) remember(t) { "%.1f:1".format(contrast(t.foreground, t.background)) } else null
    Column(
        Modifier.semantics {
            contentDescription = listOfNotNull(t.name, if (pinned) "Pinned" else null, ratio?.let { "Text contrast $it" }).joinToString(", ")
            selected = on
        }.combinedClickable(source, null, role = Role.Button, onClickLabel = if (follow) "Apply theme and turn off Match Rex" else "Apply theme", onLongClickLabel = "Compare themes",
            hapticFeedbackEnabled = false, onLongClick = { feel(Feel.Lift); onPreview() }, onClick = onUse),
    ) {
        Box(Modifier.springy(source, 0.95f).border(2.5.dp, edge, RoundedCornerShape(20.dp)).padding(4.5.dp)) {
            val shape = RoundedCornerShape(15.dp)
            Box(Modifier.fillMaxWidth().height(116.dp).clip(shape).drawBehind { drawRect(Color(t.background)); board.small(this, t) }.border(0.75.dp, rx.strokeSubtle, shape))
            if (on || pinned) Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 7.dp, bottom = 22.dp).popIn().size(24.dp).clip(CircleShape).background(rx.accent), Alignment.Center,
            ) { Icon(if (pinned) Glyphs.Pin else Glyphs.Check, null, Modifier.size(14.dp), tint = rx.onAccent) }
        }
        Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                Text(t.name, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 17.sp), color = if (on) rx.content else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (ratio != null) Text(ratio, style = MaterialTheme.typography.labelMedium, color = rx.secondary)
            }
            Box {
                IconTap(Glyphs.More, "Options for ${t.name}", { menu = true }, size = 17.dp, tint = rx.secondary)
                Menu(menu, { menu = false }) {
                    item("Compare themes", Glyphs.SquareSplitHorizontal, onClick = onPreview)
                    item(if (t.isDark) "Use for dark mode" else "Use for light mode", Glyphs.Check,
                        note = if (follow) "Turns off Match Rex" else null, onClick = onUse)
                    item(if (pinned) "Unpin" else "Pin for comparison", Glyphs.Pin, onClick = onPin)
                    if (t.custom) item("Edit", Glyphs.Pencil) { c.push(Screen.ThemeEditor(t.name, duplicate = false)) }
                    item("Duplicate and edit", Glyphs.Copy) { c.push(Screen.ThemeEditor(t.name, duplicate = true)) }
                    item("Copy as Ghostty theme", Glyphs.External) { c.copy(Themes.toGhostty(t)) }
                    if (t.custom) item("Delete", Glyphs.Trash, danger = true) {
                        c.confirm = Confirm("Delete ${t.name}?", "Copy it as a Ghostty theme first if you want to keep it.", "Delete") {
                            c.graph.store.updateSettings { it.withoutTheme(t.name) }
                            c.graph.store.themes.update { l -> l.filterNot { it.name == t.name } }
                            if (pinned) onPin()
                        }
                    }
                }
            }
        }
    }
}

/** Takes hold of the whole list at once. It comes when the list moves, and says where in it one is. */
@Composable
private fun Thumb(grid: LazyGridState, cells: List<String>, modifier: Modifier) = BoxWithConstraints(modifier.fillMaxHeight().width(120.dp)) {
    val feel = LocalFeel.current
    var held by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(grid.isScrollInProgress, held) { if (grid.isScrollInProgress || held) shown = true else { delay(1_100); shown = false } }
    val k = animateFloatAsState(if (shown) 1f else 0f, moving(tween(200)), label = "thumb")
    val wide = animateFloatAsState(if (held) 1f else 0f, moving(tween(140)), label = "held")
    if (maxHeight < 180.dp) return@BoxWithConstraints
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
        }.systemGestureExclusion().size(44.dp, 56.dp).clearAndSetSemantics {}.pointerInput(grid, run) {
            val room = run - 56.dp.toPx() - 90.dp.toPx()
            detectVerticalDragGestures({ held = true; pull.floatValue = (grid.firstVisibleItemIndex / last().toFloat()).coerceIn(0f, 1f); feel(Feel.Lift) }, { held = false }, { held = false }) { e, d ->
                e.consume()
                val was = list.getOrNull((pull.floatValue * last()).roundToInt())
                pull.floatValue = (pull.floatValue + d / room).coerceIn(0f, 1f)
                val to = (pull.floatValue * last()).roundToInt()
                if (list.getOrNull(to) != was) feel(Feel.Tick)
                grid.requestScrollToItem(to)
            }
        }.drawBehind {
            val w = (4 + 3 * wide.value).dp.toPx()
            drawRoundRect(color, Offset(size.width - w - 5.dp.toPx(), 4.dp.toPx()), Size(w, size.height - 8.dp.toPx()), CornerRadius(w / 2))
        },
    )
    if (held) Floating(Modifier.align(Alignment.TopEnd).graphicsLayer { translationY = 20.dp.toPx() + (run - 146.dp.toPx()) * pull.floatValue + 6.dp.toPx(); translationX = -44.dp.toPx() }.popIn(), RoundedCornerShape(14.dp), elevation = 10.dp) {
        val at by remember { derivedStateOf { list.getOrNull((pull.floatValue * last()).roundToInt()).orEmpty().ifEmpty { "Top" } } }
        Text(at, Modifier.widthIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
    }
}

// ---- The picture of a theme ----

/** Text on the picture, and which of the theme's colors it has. */
internal class Run(val row: Int, val col: Int, val text: String, val ink: String, val back: String? = null)

private fun runs(vararg rows: List<Triple<String, String, String?>>) = rows.flatMapIndexed { y, row ->
    var x = 0
    row.map { (text, ink, back) -> Run(y, x, text, ink, back).also { x += text.length } }
}

private fun ink(text: String, ink: String, back: String? = null) = Triple(text, ink, back)

private val smallRuns = runs(
    listOf(ink("~/rexile", "Green"), ink(" ❯ ", "Blue"), ink("git diff", "Foreground")),
    listOf(ink("- val retries = 1", "Red")),
    listOf(ink("+ val retries = 3", "Green")),
    listOf(ink(" M ", "Bright Black"), ink("src/", "Cyan"), ink("Client.kt", "Magenta")),
    listOf(ink("2 waiting ", "Yellow"), ink(" ", "Cursor text", "Cursor")),
)

internal val largeRuns = runs(
    listOf(ink("~/rexile", "Green"), ink(" main", "Magenta"), ink(" ❯ ", "Blue"), ink("git diff", "Foreground")),
    listOf(ink("- val retries = 1", "Red"), ink("  // old", "Bright Black")),
    listOf(ink("+ val retries = 3", "Green"), ink("  // new", "Bright Black")),
    listOf(ink(" M ", "Bright Yellow"), ink("src/", "Cyan"), ink("Client.kt", "Selected text", "Selection"), ink("  +1", "Bright Green"), ink(" -1", "Bright Red")),
    listOf(ink("12 ", "Bright Cyan"), ink("passed", "Bright White"), ink(" · ", "Bright Blue"), ink("2 ", "Bright Magenta"), ink("waiting", "Yellow")),
    listOf(ink("~/rexile", "Green"), ink(" ❯ ", "Blue"), ink("git ", "Foreground"), ink("s", "Cursor text", "Cursor"), ink("tatus", "White")),
)

/** Draws themes as small terminals. All of them share one paint, so that hundreds can fly past. */
internal class Board(face: Typeface) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = face; textSize = 100f }
    private val advance = (paint.measureText("M") / 100f).takeIf { it > 0f } ?: 0.6f

    fun small(d: DrawScope, t: TermTheme) = with(d) {
        val x = 11.dp.toPx()
        val room = size.width - x * 2
        if (room <= 21.dp.toPx()) return@with
        draw(this, t, smallRuns, Offset(x, 9.dp.toPx()), minOf(10.dp.toPx(), room / (19 * advance)), 1.5f)
        palette(this, t, x, size.height - 16.dp.toPx())
    }

    fun palette(d: DrawScope, t: TermTheme, x: Float, y: Float, bright: Boolean = false) = with(d) {
        val gap = 3.dp.toPx()
        val w = (size.width - x * 2 - gap * 7) / 8
        if (w <= 0f) return@with
        repeat(8) { i ->
            val color = t.ansi[if (bright) i + 8 else i]
            drawRoundRect(Color(color), Offset(x + i * (w + gap), y), Size(w, gap * 2), CornerRadius(gap))
        }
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
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val font = settings.font
    val board by produceState(remember { Board(Typeface.MONOSPACE) }, font) {
        value = withContext(Dispatchers.IO) { Board(Fonts.load(context, c.graph.store.fontDir, font).regular) }
    }
    return board
}

// ---- Adding themes ----

internal fun freeName(c: Controller, base: String): String {
    val own = c.graph.store.themes.value
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }
        .first { name -> own.none { it.name == name } && Themes.find(name) == null }
}

/** Reading a document may wait for its provider. Only the final name and the save belong on the UI thread. */
private fun importTheme(c: Controller, uri: Uri): TermTheme? {
    val r = c.context.contentResolver
    val name = runCatching {
        r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull().orEmpty()
    val data = runCatching { r.openInputStream(uri)?.use { it.readNBytesCompat(1 shl 20) } }.getOrNull()
        ?: throw IllegalArgumentException("Couldn’t read this file. Try another copy.")
    val base = name.removeSuffix(".itermcolors").removeSuffix(".conf").trim().ifEmpty { "Imported theme" }
    val head = data.decodeToString(0, minOf(200, data.size))
    return if (name.endsWith(".itermcolors", ignoreCase = true) || head.contains("<plist") || head.startsWith("<?xml")) {
        Themes.fromIterm(base, data)
    } else Themes.fromGhostty(base, data.decodeToString())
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
