package dev.rexile.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.data.Settings
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

// ---- What a page consists of ----

/** Something in the list of the palette. Those with [entries] can be reached with the arrow keys. */
internal sealed class PaletteLine(val key: String, val entries: List<PaletteEntry>) {
    class One(val entry: PaletteEntry, val hit: PaletteHit? = null) : PaletteLine(entry.key, listOf(entry))

    /** A few entries side by side, as cards that scroll sideways or as a line of a grid. */
    class Several(key: String, val look: Look, entries: List<PaletteEntry>, val hits: List<PaletteHit>? = null, val across: Int = entries.size) : PaletteLine(key, entries)

    /** An entry with more to it than a row. */
    class Ask(val entry: PaletteEntry, val content: @Composable (Boolean) -> Unit) : PaletteLine("ask:${entry.key}", listOf(entry))
    class Free(key: String, val content: @Composable () -> Unit) : PaletteLine(key, emptyList())

    enum class Look { Tabs, Actions, Themes }
}

internal class PaletteSection(val title: String?, val lines: List<PaletteLine>)

/**
 * A page of the palette. The first section is the nearest to the thumb. With [own] the page has searched by itself.
 * [strip] lies between the list and the search. [rescue] is what else can be done with words that nothing matches.
 */
internal class PaletteShown(val sections: List<PaletteSection>, val empty: (@Composable () -> Unit)? = null, val own: Boolean = false, val strip: (@Composable () -> Unit)? = null, val rescue: (String) -> List<PaletteExtra> = { emptyList() })

/** What to look through. Typing its [mark] first chooses it too. */
private enum class Scope(val label: String, val mark: Char?) { All("All", null), Tabs("Tabs", '@'), Actions("Actions", '>'), Files("Files", '/'), Themes("Themes", null), Settings("Settings", ':') }

/** One tab of a host, as the palette shows it. */
private data class Place(val hub: HostHub, val session: SessionView, val row: TabRow) {
    val blockId get() = row.pane!!.blockId
}

@Composable
fun CommandPalette(c: Controller, page: PalettePage) {
    var field by remember(page) { mutableStateOf(TextFieldValue()) }
    var scope by remember(page) { mutableStateOf(Scope.All) }
    val query = field.text
    val spot = remember(c.current) { c.place() }
    val shell = spot?.pane?.creator == TERMINAL
    // Pages that were opened from another one lead back to it.
    val trail = remember { mutableStateListOf<PalettePage>() }
    var before by remember { mutableStateOf(page) }
    if (before != page) {
        if (trail.lastOrNull() == page) trail.removeAt(trail.lastIndex) else trail += before
        before = page
    }
    val at = when {
        page != PalettePage.Commands -> page
        scope == Scope.Files -> remember { PalettePage.Folder(insert = true, browse = true) }
        scope == Scope.Themes -> PalettePage.Themes
        else -> page
    }
    fun close() { c.palette = null }
    fun write(s: String) { field = TextFieldValue(s, TextRange(s.length)) }
    val out = remember { PaletteOut() }
    fun dismiss() = out.go(::close)

    Dialog(::dismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) }
        val shown = pageOf(c, at, scope, spot, query, ::write, ::close)
        PaletteFrame(
            out, ::close, field, back = trail.lastOrNull()?.let { to -> { c.palette = to } }, title = title(at.takeIf { page != PalettePage.Commands }, spot), icon = pageSign(at, commandGlyph),
            hint = hint(at, scope, shell), shown = shown, tall = page == PalettePage.Commands || at is PalettePage.Folder || at == PalettePage.Themes || at == PalettePage.Anywhere, fresh = at to scope,
            scopes = if (page == PalettePage.Commands) Scope.entries.filter { it != Scope.Files || shell }.map { it.label to it.mark } else emptyList(), chosen = Scope.entries.filter { it != Scope.Files || shell }.indexOf(scope),
            onScope = { i -> scope = Scope.entries.filter { it != Scope.Files || shell }[i]; field = TextFieldValue() },
            onField = { f ->
                val to = if (page == PalettePage.Commands && scope == Scope.All && query.isEmpty()) Scope.entries.firstOrNull { s -> s.mark != null && f.text == "${s.mark}" && (s != Scope.Files || shell) } else null
                if (to != null) { scope = to; field = TextFieldValue() } else field = f
            },
            onErase = { if (scope != Scope.All) { scope = Scope.All; true } else false },
        )
    }
}

private fun pageSign(page: PalettePage, command: ImageVector) = when (page) {
    PalettePage.BlockActions -> Glyphs.Keyboard
    PalettePage.Commands -> command
    PalettePage.Themes -> Glyphs.Palette
    PalettePage.Activity -> Glyphs.Activity
    PalettePage.Ports -> Glyphs.Globe
    PalettePage.Forwards -> Glyphs.Unplug
    PalettePage.RemoveHost -> Glyphs.Trash
    PalettePage.Sessions -> Glyphs.Terminal
    PalettePage.MoveToTab -> Glyphs.CornerDownRight
    is PalettePage.Folder -> Glyphs.Folder
    PalettePage.Anywhere -> Glyphs.Search
}

private fun title(page: PalettePage?, p: Controller.Place?): String? = when (page) {
    null -> null
    PalettePage.BlockActions -> "Block shortcuts"
    PalettePage.Commands -> null
    PalettePage.Themes -> "Themes"
    PalettePage.Activity -> "Activity"
    PalettePage.Ports -> p?.let { "Listening on ${it.hub.host.name}" } ?: "Listening ports"
    PalettePage.Forwards -> "Port forwards"
    PalettePage.RemoveHost -> "Remove a host"
    PalettePage.Sessions -> "Sessions"
    PalettePage.MoveToTab -> "Move this pane beside"
    is PalettePage.Folder -> if (page.browse) "Files on ${p?.hub?.host?.name ?: "this host"}" else if (page.insert) "Insert a path" else "Open a folder in a new tab"
    PalettePage.Anywhere -> "Go to"
}

private fun hint(page: PalettePage, scope: Scope, shell: Boolean) = when (page) {
    PalettePage.BlockActions -> "Find a block shortcut"
    PalettePage.Commands -> when (scope) {
        Scope.Tabs -> "Go to a tab"
        Scope.Actions -> "Run a command"
        Scope.Settings -> "Find a setting"
        else -> "Run a command or go to a tab"
    }
    PalettePage.Anywhere -> "Go to a tab, program or folder"
    PalettePage.Activity -> "Filter activity"
    PalettePage.Sessions -> "Go to a session"
    PalettePage.Themes -> "Try a theme"
    PalettePage.MoveToTab -> "Find a tab"
    PalettePage.RemoveHost -> "Find a host"
    PalettePage.Forwards -> "Find a port"
    PalettePage.Ports -> "Find a port"
    is PalettePage.Folder -> "A name, ~/ or a path"
}

// ---- The panel ----

/** Lets whoever closes the panel show it out first. */
private class PaletteOut {
    var play: ((() -> Unit) -> Unit)? = null
    fun go(then: () -> Unit) = play?.invoke(then) ?: then()
}

/**
 * On a phone it stands on the keyboard: the search at its foot, and what fits best right above it. Where there's room
 * it's a panel in the middle that reads from the top down.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteFrame(
    out: PaletteOut, onClose: () -> Unit, field: TextFieldValue, back: (() -> Unit)?, title: String?, icon: ImageVector, hint: String, shown: PaletteShown, tall: Boolean, fresh: Any, scopes: List<Pair<String, Char?>>, chosen: Int,
    onScope: (Int) -> Unit, onField: (TextFieldValue) -> Unit, onErase: () -> Boolean,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= 600.dp && maxHeight >= 480.dp
    // A phone on its side has little left above its keyboard. That goes to the best match.
    val short = !wide && with(LocalDensity.current) { maxHeight - WindowInsets.imeAnimationTarget.getBottom(this).toDp() } < 300.dp
    val query = field.text
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val still = !animated()
    val feel = LocalFeel.current
    val rise = remember { Animatable(if (still) 1f else 0f) }
    var pull by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableIntStateOf(1) }
    var leaving by remember { mutableStateOf(false) }
    val far = with(LocalDensity.current) { 110.dp.toPx() }

    fun leave(speed: Float = 0f, then: () -> Unit) {
        if (still) return then()
        if (leaving) return
        leaving = true
        scope.launch {
            if (wide) rise.animateTo(0f, tween(110)) else animate(pull, height.toFloat(), speed, spring(1f, 700f)) { v, _ -> pull = v }
            then()
        }
    }
    out.play = { leave(then = it) }
    fun settle(speed: Float) {
        if (leaving) return
        if (pull > far && speed > -400f || speed > 1_800f && pull > 0f) { feel(Feel.Drop); leave(speed, onClose) }
        else if (pull > 0f) scope.launch { animate(pull, 0f, speed, spring(0.72f, 480f)) { v, _ -> if (!leaving) pull = v } }
    }
    fun drag(d: Float) {
        val was = pull
        pull = (pull + d).coerceAtLeast(0f)
        if (was <= far && pull > far) feel(Feel.Tick)
    }
    val nested = remember(list) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pull <= 0f || available.y >= 0f) return Offset.Zero
                val take = maxOf(available.y, -pull)
                drag(take)
                return Offset(0f, take)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                drag(available.y)
                return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pull <= 0f) return Velocity.Zero
                settle(available.y)
                return available
            }
        }
    }
    val dragging = Modifier.draggable(rememberDraggableState { drag(it) }, Orientation.Vertical, onDragStopped = { settle(it) })
    LaunchedEffect(Unit) { if (!still) rise.animateTo(1f, spring(0.82f, 620f)) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    PredictiveBackHandler(!leaving) { progress ->
        try {
            progress.collect { if (!still && !wide && back == null) pull = it.progress * far }
            if (back != null) back() else leave(then = onClose)
        } catch (e: CancellationException) {
            pull = 0f
            throw e
        }
    }

    // ---- What's chosen ----
    val filter = if (shown.own) "" else query
    val lines = remember(shown.sections, filter, wide) {
        val flat = if (filter.isBlank()) shown.sections else listOf(PaletteSection(null, results(shown.sections, filter)))
        flat.filter { it.lines.isNotEmpty() }.flatMapIndexed { i, s ->
            val head = s.title?.let { t -> listOf<PaletteLine>(PaletteLine.Free("head:$i") { Heading(t) }) }.orEmpty()
            // Upside down, what's under a heading comes before it.
            if (wide) head + s.lines else s.lines + head
        }.distinctBy { it.key }
    }
    val spots = remember(lines) { lines.flatMapIndexed { i, l -> l.entries.indices.map { i to it } } }
    var index by remember(fresh) { mutableIntStateOf(-1) }
    var byKeys by remember(fresh) { mutableStateOf(false) }
    var opened by remember(fresh) { mutableStateOf<String?>(null) }
    // Return runs what's nearest once something was typed. Before that there's nothing chosen that it could run by mistake.
    val sel = (if (index < 0 && query.isNotBlank()) spots.indexOfFirst { (l, k) -> lines[l].entries[k].key != "here" }.coerceAtLeast(0) else index).coerceAtMost(spots.lastIndex)
    val on = spots.getOrNull(sel)?.let { (l, k) -> lines[l].entries[k] }
    LaunchedEffect(query, fresh) { index = -1; byKeys = false; opened = null; list.scrollToItem(0) }
    fun run(e: PaletteEntry) {
        if (!e.stay) onClose()
        e.run()
    }
    fun step(line: Int, side: Int) {
        val now = spots.getOrNull(sel)
        byKeys = true
        index = when {
            now == null -> 0
            side != 0 -> (sel + side).coerceIn(spots.indices)
            else -> {
                val to = generateSequence(now.first + line) { it + line }.takeWhile { it in lines.indices }.firstOrNull { lines[it].entries.isNotEmpty() } ?: return
                spots.indexOf(to to now.second.coerceAtMost(lines[to].entries.lastIndex))
            }
        }
    }
    LaunchedEffect(sel, byKeys, lines) { if (byKeys) spots.getOrNull(sel)?.let { list.reveal(it.first) } }
    LaunchedEffect(on?.key, byKeys) { if (byKeys && on?.look != null) { delay(150); on.look.invoke() } }
    // Next to a keyboard on the screen, nobody presses Ctrl.
    val ime = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current) > 0
    var caps by remember { mutableStateOf(false) }
    val real = hasKeyboard()
    LaunchedEffect(ime, real) { if (ime || !real) caps = false else { delay(350); caps = true } }

    val keys = Modifier.onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val row = spots.getOrNull(sel)?.let { s -> lines[s.first].entries.size > 1 } == true && query.isEmpty() && byKeys
        when (it.key) {
            Key.DirectionDown -> { step(if (wide) 1 else -1, 0); true }
            Key.DirectionUp -> { step(if (wide) -1 else 1, 0); true }
            Key.DirectionRight -> if (row) { step(0, 1); true } else false
            Key.DirectionLeft -> if (row) { step(0, -1); true } else false
            Key.Enter, Key.NumPadEnter, Key.Tab -> { on?.let(::run); true }
            Key.Escape -> { leave(then = onClose); true }
            Key.Backspace -> query.isEmpty() && onErase()
            else -> false
        }
    }
    val content = @Composable {
        val back = rx.raised
        Box(Modifier.fillMaxWidth()) {
            if (shown.empty != null && lines.none { it.entries.isNotEmpty() && it.key != "here" }) Column(Modifier.fillMaxWidth().then(if (tall && !wide) Modifier.fillMaxHeight() else Modifier), if (wide) Arrangement.Top else Arrangement.Bottom) { shown.empty.invoke() }
            else if (lines.isEmpty()) Column(Modifier.fillMaxWidth().then(if (tall && !wide) Modifier.fillMaxHeight() else Modifier), if (wide) Arrangement.Top else Arrangement.Bottom) { NoMatch(query, if (query.isBlank()) emptyList() else shown.rescue(query.trim())) { onField(TextFieldValue()) } }
            else LazyColumn(
                Modifier.fillMaxWidth().then(if (tall && !wide) Modifier.fillMaxHeight() else Modifier).nestedScroll(nested).fades(list, back), list, reverseLayout = !wide,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = if (short) 2.dp else 6.dp),
            ) {
                items(lines, key = { it.key }, contentType = { (it as? PaletteLine.Several)?.look ?: it::class }) { line ->
                    when (line) {
                        is PaletteLine.One -> {
                            val e = line.entry
                            EntryRow(e, line.hit, e === on, caps, opened == e.key, if (e.extras.isEmpty()) null else ({ opened = if (opened == e.key) null else e.key }), { x -> x.run(); if (opened == e.key) opened = null }) { run(e) }
                        }
                        is PaletteLine.Ask -> line.content(line.entry === on)
                        is PaletteLine.Free -> line.content()
                        is PaletteLine.Several -> SeveralRow(line, on, ::run)
                    }
                }
            }
        }
    }
    val bar = @Composable {
        Row(Modifier.fillMaxWidth().then(dragging).padding(horizontal = 12.dp, vertical = if (wide) 10.dp else if (short) 2.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 50.dp).clip(CircleShape).background(if (rx.isDark) rx.well else rx.control).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (back != null) IconTap(Glyphs.ChevronLeft, "Back to the palette", back, Modifier.padding(start = 2.dp), size = 18.dp)
                else SwapIcon(icon, rx.secondary, Modifier.padding(start = 17.dp).size(18.dp))
                BasicTextField(
                    field, onField, singleLine = true, cursorBrush = SolidColor(rx.accent), textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onGo = { on?.let(::run) }),
                    modifier = Modifier.weight(1f).padding(horizontal = 11.dp, vertical = 14.dp).focusRequester(focus).semantics { contentDescription = hint }.then(keys),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Swap(hint, from = 0.98f) { Text(it, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyLarge, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        inner()
                    },
                )
                if (query.isNotEmpty()) IconTap(Glyphs.Close, "Clear", { onField(TextFieldValue()) }, Modifier.popIn(), size = 16.dp)
                else IconTap(if (wide) Glyphs.Close else Glyphs.ChevronDown, "Close", { leave(then = onClose) }, size = 18.dp)
            }
        }
    }

    // ---- Where it all goes ----
    val clear = Modifier.clickable(interactionSource = null, indication = null) {}
    val sheet = Modifier.onSizeChanged { height = it.height }.semantics { paneTitle = title ?: "Command palette" }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.55f * rise.value.coerceIn(0f, 1f) * (1f - pull / height).coerceIn(0f, 1f)) }.clickable(interactionSource = null, indication = null) { leave(then = onClose) }.clearAndSetSemantics {})
    if (wide) Box(Modifier.fillMaxSize().statusBarsPadding().imePadding().navigationBarsPadding().padding(20.dp), contentAlignment = Alignment.TopCenter) {
        Floating(
            Modifier.padding(top = 16.dp).widthIn(max = 640.dp).fillMaxWidth().graphicsLayer { val k = 0.95f + 0.05f * rise.value; scaleX = k; scaleY = k; alpha = rise.value.coerceIn(0f, 1f); transformOrigin = TransformOrigin(0.5f, 0f); translationY = pull }.then(sheet).then(clear),
            RoundedCornerShape(28.dp), elevation = 24.dp,
        ) {
            Column {
                bar()
                if (scopes.isNotEmpty()) ScopeBar(scopes, chosen, caps, onScope)
                shown.strip?.invoke()
                HorizontalDivider(Modifier.padding(top = 8.dp), thickness = 0.75.dp, color = rx.strokeSubtle)
                Box(Modifier.weight(1f, fill = false).heightIn(max = 560.dp)) { content() }
                if (caps) KeyHelp()
            }
        }
    } else Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = if (short) 0.dp else 6.dp), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().graphicsLayer {
                val k = rise.value
                translationY = pull + (1f - k) * 64.dp.toPx()
                alpha = (k * 1.7f).coerceIn(0f, 1f)
                scaleX = 0.94f + 0.06f * k
                scaleY = scaleX
                // It comes from the button at the corner of the key bar.
                transformOrigin = TransformOrigin(0.12f, 1f)
            }.then(sheet).clip(Sheet).background(rx.raised).border(0.75.dp, Brush.verticalGradient(listOf(rx.sheen, Color.Transparent)), Sheet).then(clear).windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
        ) {
            Column(Modifier.fillMaxWidth().then(dragging), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!short) Box(Modifier.padding(top = 9.dp, bottom = 7.dp).size(36.dp, 4.dp).clip(CircleShape).background(rx.stroke))
                if (title != null && !short) Text(title, Modifier.padding(start = 22.dp, end = 22.dp, bottom = 9.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.weight(1f, fill = tall)) { content() }
            if (!short) {
                shown.strip?.invoke()
                if (scopes.isNotEmpty()) ScopeBar(scopes, chosen, caps, onScope)
            }
            bar()
        }
    }
}

/** What fits a search out of everything on the page. Cards of a grid stay a grid, and the rest become rows. */
private fun results(sections: List<PaletteSection>, query: String): List<PaletteLine> {
    val grid = sections.firstNotNullOfOrNull { s -> s.lines.firstOrNull { it is PaletteLine.Several && it.look == PaletteLine.Look.Themes } as? PaletteLine.Several }
    val hits = sections.flatMap { s -> s.lines.filter { it !is PaletteLine.Several || it.look != PaletteLine.Look.Actions }.flatMap { it.entries } }.distinctBy { it.key }.search(query)
    return if (grid == null) hits.take(60).map { PaletteLine.One(it.entry, it) }
    else hits.take(60).chunked(grid.across).map { l -> PaletteLine.Several("grid:${l[0].entry.key}", PaletteLine.Look.Themes, l.map { it.entry }, l, grid.across) }
}

/** Moves no further than it takes to see all of a line. */
private suspend fun LazyListState.reveal(i: Int) {
    val v = layoutInfo.visibleItemsInfo.firstOrNull { it.index == i } ?: return animateScrollToItem(i)
    val start = layoutInfo.viewportStartOffset + layoutInfo.beforeContentPadding
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    val by = if (v.offset < start) v.offset - start else if (v.offset + v.size > end) minOf(v.offset + v.size - end, v.offset - start) else 0
    if (by != 0) animateScrollBy(by.toFloat())
}

private fun Modifier.fades(list: LazyListState, color: Color) = drawWithCache {
    val tall = 22.dp.toPx()
    val top = Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)), 0f, tall)
    val foot = Brush.verticalGradient(listOf(color.copy(alpha = 0f), color), (size.height - tall).coerceAtLeast(0f), size.height)
    onDrawWithContent {
        drawContent()
        if (size.height < tall * 4) return@onDrawWithContent
        val upside = list.layoutInfo.reverseLayout
        if (if (upside) list.canScrollForward else list.canScrollBackward) drawRect(top, size = Size(size.width, tall))
        if (if (upside) list.canScrollBackward else list.canScrollForward) drawRect(foot, Offset(0f, size.height - tall), Size(size.width, tall))
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 7.dp).semantics { heading() }, style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)

@Composable
internal fun PaletteNote(text: String) = Text(text, Modifier.padding(horizontal = 12.dp, vertical = 12.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)

@Composable
private fun SeveralRow(line: PaletteLine.Several, on: PaletteEntry?, run: (PaletteEntry) -> Unit) = when (line.look) {
    PaletteLine.Look.Tabs -> {
        val row = rememberLazyListState()
        val i = line.entries.indexOfFirst { it === on }
        LaunchedEffect(i) { if (i >= 0) row.animateScrollToItem(i) }
        LazyRow(Modifier.fillMaxWidth(), row, horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(line.entries, key = { it.key }) { e -> TabTile(e, e === on) { run(e) } } }
    }
    PaletteLine.Look.Actions -> Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        line.entries.forEach { e -> ActionSquare(e, e === on, Modifier.weight(1f)) { run(e) } }
        repeat(line.across - line.entries.size) { Spacer(Modifier.weight(1f)) }
    }
    PaletteLine.Look.Themes -> Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        line.entries.forEachIndexed { i, e -> ThemeCard(e, line.hits?.getOrNull(i), e === on, Modifier.weight(1f)) { run(e) } }
        repeat(line.across - line.entries.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun NoMatch(query: String, rescue: List<PaletteExtra>, onClear: () -> Unit) = EmptyState(if (query.isBlank()) "Nothing here right now" else "Nothing matches “$query”", if (query.isBlank()) null else "Try fewer letters, or the start of each word.", size = 72.dp) {
    if (query.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        rescue.forEach { BigButton(it.title, it.run, height = 44.dp, icon = it.icon) }
        BigButton("Clear", onClear, height = 44.dp, main = false)
    }
}

/** The scopes side by side. The choice slides from one to the next, and the marks say what to type for them. */
@Composable
private fun ScopeBar(scopes: List<Pair<String, Char?>>, chosen: Int, marks: Boolean, onChoose: (Int) -> Unit) {
    val spans = remember(scopes) { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val scroll = rememberScrollState()
    val feel = LocalFeel.current
    val density = LocalDensity.current
    val to = spans[chosen]
    // The first time it's simply there, since until the places are known there's nowhere to slide from.
    var placed by remember(scopes) { mutableStateOf(false) }
    LaunchedEffect(to != null) { if (to != null) { withFrameNanos { }; placed = true } }
    val left = animateFloatAsState(to?.first ?: 0f, if (placed) moving(spring(0.86f, 640f)) else snap(), label = "scope")
    val right = animateFloatAsState(to?.let { it.first + it.second } ?: 0f, if (placed) moving(spring(0.92f, 460f)) else snap(), label = "scope end")
    LaunchedEffect(chosen, to != null) { if (to != null) scroll.animateScrollTo((to.first - with(density) { 90.dp.toPx() }).toInt().coerceAtLeast(0)) }
    val back = rx.content
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp, vertical = 2.dp).drawBehind {
            if (to != null) drawRoundRect(back, Offset(minOf(left.value, right.value), 0f), Size(kotlin.math.abs(right.value - left.value), size.height), CornerRadius(size.height / 2))
        }.semantics { selectableGroup() },
    ) {
        scopes.forEachIndexed { i, (label, mark) ->
            val source = remember { MutableInteractionSource() }
            val ink by animateColorAsState(if (i == chosen) rx.page else rx.secondary, moving(Motion.tint()), label = "scope ink")
            Row(
                Modifier.onPlaced { spans[i] = it.positionInParent().x to it.size.width.toFloat() }.clip(CircleShape).selectable(i == chosen, source, null, role = Role.Tab) { if (i != chosen) { feel(Feel.Tick); onChoose(i) } }.heightIn(min = 38.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, Modifier.springy(source, 0.92f), style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = ink, maxLines = 1)
                if (marks && mark != null) Text("$mark", Modifier.padding(start = 6.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current), color = ink.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun KeyHelp() = Row(Modifier.fillMaxWidth().background(rx.strokeSubtle.copy(alpha = 0.35f)).padding(horizontal = 18.dp, vertical = 9.dp).clearAndSetSemantics {}, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    listOf(listOf("up", "down") to "Move", listOf("enter") to "Run", listOf("escape") to "Close").forEach { (keys, word) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Keycaps(keys)
            Text(word, Modifier.padding(start = 7.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary)
        }
    }
}

/** Rows that hold the place of what's on its way. */
@Composable
internal fun WaitingRows(rows: Int = 5) = Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp).semantics(mergeDescendants = true) { contentDescription = "Loading" }) {
    repeat(rows) { i ->
        Row(Modifier.heightIn(min = 50.dp).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Skeleton(Modifier.size(34.dp), 11.dp)
            Skeleton(Modifier.padding(start = 12.dp).height(13.dp).fillMaxWidth(floatArrayOf(0.5f, 0.72f, 0.4f, 0.62f, 0.55f)[i % 5]), 6.dp)
        }
    }
}

// ---- The pages ----

@Composable
private fun pageOf(c: Controller, page: PalettePage, scope: Scope, spot: Controller.Place?, query: String, onWrite: (String) -> Unit, close: () -> Unit): PaletteShown = when (page) {
    PalettePage.Commands -> commandsShown(c, scope, spot)
    PalettePage.Anywhere -> {
        val all = places(c)
        PaletteShown(tabSections(c, all, spot))
    }
    PalettePage.Activity -> activityShown(c, spot)
    PalettePage.Sessions -> sessionsShown(c, spot)
    PalettePage.Themes -> themesShown(c, close)
    PalettePage.MoveToTab -> {
        val generated by c.graph.settings.collectAsStateWithLifecycle()
        remember(spot) {
            val p = spot
            PaletteShown(listOf(PaletteSection(null, p?.session?.tabs.orEmpty().filter { it.id != p?.tab?.id }.mapNotNull { t ->
                val r = TabRow(t, p!!.hub.state.value, generated.generatedTitles)
                val anchor = t.primary ?: return@mapNotNull null
                PaletteLine.One(PaletteEntry("tab:${t.id}", r.title, r.detail, note = if (t.panes.size == 1) "1 pane" else "${t.panes.size} panes", program = r.program, others = r.others) { c.attempt { p.hub.moveBlock(p.session.id, p.pane.blockId, anchor.blockId, Side.Right) } })
            })))
        }
    }
    PalettePage.RemoveHost -> {
        val hubs by c.graph.hubs.collectAsStateWithLifecycle()
        remember(hubs) {
            PaletteShown(listOf(PaletteSection(null, hubs.map { h ->
                PaletteLine.One(PaletteEntry("host:${h.host.id}", h.host.name, words = h.host.addresses.joinToString(" "), note = h.host.addresses.firstOrNull(), icon = PaletteSign(h.host.icon.vector()), leads = true) {
                    c.confirm = Confirm("Remove ${h.host.name}?", "Its sessions keep running on the server. Only this phone forgets it.", "Remove") { c.graph.store.removeHost(h.host.id) }
                })
            })))
        }
    }
    PalettePage.BlockActions -> blockShown(c, spot)
    PalettePage.Ports -> portsShown(c, spot, close)
    PalettePage.Forwards -> remember {
        val all = c.graph.forwards()
        val each = all.map { f -> PaletteLine.One(PaletteEntry("forward:${f.key}", "${f.remote}", "on ${f.host}", "${f.local} close", note = "localhost:${f.local} on this phone", icon = PaletteSign(Glyphs.Unplug), extras = listOf(PaletteExtra("Open here", Glyphs.External) { close(); c.visit("http://localhost:${f.local}") }, PaletteExtra("Copy address", Glyphs.Copy) { c.copy("http://localhost:${f.local}") }, PaletteExtra("Close forward", Glyphs.Close, danger = true) { close(); c.graph.closeForward(f.key) })) { c.graph.closeForward(f.key) }) }
        val last = if (all.size > 1) listOf(PaletteLine.One(PaletteEntry("forward:all", "Close all of them", icon = PaletteSign(Glyphs.Close), danger = true) { all.forEach { c.graph.closeForward(it.key) } })) else emptyList()
        PaletteShown(listOf(PaletteSection("Tap one to close it", each), PaletteSection(null, last)))
    }
    is PalettePage.Folder -> if (spot == null) PaletteShown(emptyList()) else folderShown(c, spot, page, query, onWrite)
}

/** Every tab there is. It only changes when something that shows does. */
@Composable
private fun places(c: Controller): List<Place> {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val generated = settings.generatedTitles
    return hubs.flatMap { h ->
        key(h) {
            val cache = remember(generated) { RowCache(generated) }
            val rows by h.watch(cache) { cache.rows(it) }
            remember(rows) { rows.flatMap { (s, tabs) -> tabs.mapNotNull { r -> if (r.pane == null) null else Place(h, s, r) } } }
        }
    }
}

private fun Place.entry(c: Controller, spot: Controller.Place?, many: Boolean, boost: Int = 0): PaletteEntry {
    val where = listOfNotNull(session.label.ifEmpty { null }, hub.host.name.takeIf { many }).joinToString(" · ")
    val status = row.status
    val here = blockId == spot?.pane?.blockId
    return PaletteEntry(
        "tab:${hub.host.id}/${row.tab.id}", row.title, row.detail, "$where ${row.program.name}", where, status?.takeIf { it.state != ActivityState.Idle }?.let { it.message ?: activityLabel(it.state, it.kind) },
        row.program, row.others, state = row.state, progress = status?.progress, chosen = here, boost = boost,
    ) { c.open(hub, session.id, blockId) }
}

private fun Place.ask(c: Controller, spot: Controller.Place?, many: Boolean) = PaletteLine.Ask(entry(c, spot, many)) { on -> Asking(c, this, many, on) }

/** The tabs by the session they're in, the one on screen first. */
private fun tabSections(c: Controller, all: List<Place>, spot: Controller.Place?): List<PaletteSection> {
    val many = all.distinctBy { it.hub }.size > 1
    return all.groupBy { it.hub to it.session.id }.entries.sortedByDescending { it.key.second == spot?.session?.id }
        .map { (_, l) -> PaletteSection(l[0].session.label.ifEmpty { "Session" } + if (many) " on ${l[0].hub.host.name}" else "", l.map { PaletteLine.One(it.entry(c, spot, many)) }) }
}

/** The tabs that someone is likely to go to: those they came from, then those where something happened. */
private fun likely(c: Controller, all: List<Place>, spot: Controller.Place?): List<Place> {
    val been = c.recent.map { it.blockId }
    return all.filter { it.row.tab.panes.none { p -> p.blockId == spot?.pane?.blockId } }.sortedWith(
        compareBy<Place> { p -> p.row.tab.panes.minOf { b -> been.indexOf(b.blockId).let { if (it < 0) Int.MAX_VALUE else it } } }.thenByDescending { it.row.state.priority }.thenByDescending { it.row.unread },
    ).take(12)
}

/** What's worth having at hand on the screen that's showing, with a short name for each. */
private fun fitting(c: Controller, spot: Controller.Place?): List<Pair<String, String>> {
    val undo = "session.undo_close" to "Undo"
    if (spot == null) return listOf(undo, "session.new" to "Session", "client.host.add" to "Add host", "pane.view_activity" to "Activity", "client.theme.change" to "Theme", "client.settings" to "Settings", "session.refresh" to "Reconnect")
    val info = spot.hub.state.value.blocks[spot.pane.blockId]
    val program = Programs.find(info)
    val split = spot.tab.panes.size > 1
    return buildList {
        add(undo)
        if (spot.pane.flavor == BROWSER_FLAVOR || spot.pane.flavor == VIEWER_FLAVOR) add("client.block.shortcuts" to "Shortcuts")
        if (info?.ports?.isNotEmpty() == true) add("client.ports.list" to "Ports")
        if (program.agent) addAll(listOf("client.composer.open" to "Compose", "client.files.browse" to "Files", "pane.insert_photo" to "Photo", "client.tab.new" to "New tab", "client.find.open" to "Find", "pane.split.right" to "Split", "client.pane.details" to "Details", "pane.handoff" to "Hand off"))
        else if (program == Programs.shell) addAll(listOf("client.tab.new" to "New tab", "client.files.browse" to "Files", "pane.split.right" to "Split", "client.find.open" to "Find", "pane.paste" to "Paste", "$TERMINAL.clear" to "Clear", "client.composer.open" to "Compose"))
        else addAll(listOf("client.tab.new" to "New tab", "pane.split.right" to "Split", "client.find.open" to "Find", "client.files.browse" to "Files", "client.composer.open" to "Compose", "client.pane.details" to "Details"))
        if (split) add(if (program.agent) 6 else 3, "pane.zoom" to "Zoom")
        add("client.pane.arrange" to "Arrange")
    }
}

@Composable
private fun commandsShown(c: Controller, scope: Scope, spot: Controller.Place?): PaletteShown {
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val command = commandGlyph
    val all = places(c)
    val many = remember(all) { all.distinctBy { it.hub }.size > 1 }
    val map = remember(spot) { c.keymap() }
    // The one on screen can be answered there.
    val asking = all.filter { it.row.state == ActivityState.Blocked && it.blockId != spot?.pane?.blockId }
    val other = asking.map { it.blockId }
    val actions = remember(settings, map, command, spot) {
        fun of(a: Action, recent: Int = 0): PaletteEntry {
            val setting = a.category == "Settings"
            val found = if (setting) index.firstOrNull { it.title == a.title } else null
            return PaletteEntry(
                "do:${a.name}", a.title.trimEnd('…'), words = a.keywords, section = a.category, icon = iconFor(a.name, a.category, command), keys = map.keyFor[a.name], value = a.now?.invoke(), stay = setting, leads = a.title.endsWith('…'), boost = if (setting) recent - 150 else recent,
                danger = false, extras = if (found != null) listOf(PaletteExtra("Show in Settings", Glyphs.Settings) { c.palette = null; c.openSettings(found.page, found.spot) }) else emptyList(),
            ) {
                c.graph.store.updateSettings { it.copy(recentActions = (listOf(a.name) + (it.recentActions - a.name)).take(6)) }
                c.run(a.name)
            }
        }
        val usable = c.actions.filter { !it.hidden && it.enabled() }
        // What a block offers only works on a block of its kind, and this app has its own names for the terminal's.
        val kind = spot?.pane?.creator?.takeIf { it != TERMINAL }
        val config = map.actions.filter { a -> a.required.isEmpty() && (a.fromConfig || a.title != null && kind != null && a.name.startsWith("$kind.")) }.map { a ->
            PaletteEntry("do:${a.name}", a.title ?: a.name, words = "${a.name} ${a.keywords} ${a.description.orEmpty()}", note = a.description, section = a.category ?: "Actions", icon = PaletteSign(Glyphs.Zap), keys = map.keyFor[a.name]) { c.run(a.name) }
        }
        val known = usable.map { it.title }.toSet()
        val pages = index.filter { it.title !in known }.map { f ->
            PaletteEntry("set:${f.title}", f.title, words = "${f.words} ${f.page}", section = "Settings", icon = PaletteSign(pageIcon(f.page)), leads = true, boost = -300) { c.openSettings(f.page, f.spot) }
        }
        val recent = settings.recentActions.mapNotNull { n -> usable.firstOrNull { it.name == n } }
        val square = fitting(c, spot).mapNotNull { (n, short) -> usable.firstOrNull { it.name == n }?.let { a -> of(a).let { e -> PaletteEntry("fit:$n", e.title, icon = e.icon, short = short, run = e.run) } } }
        Triple(square, recent.mapIndexed { i, a -> of(a, 90 - i * 10) }, Triple(config, usable.filter { it !in recent }.map { of(it) }, pages))
    }
    val (square, recent, rest) = actions
    val (config, others, pages) = rest
    val tabs = remember(all, spot, scope, other) {
        if (scope == Scope.Tabs) emptyList() else likely(c, all.filter { it.blockId !in other }, spot).map { it.entry(c, null, many) }
    }
    // One question at a time has its answers here. When it's answered, the next one takes its place.
    val ask = PaletteSection("Waiting on you", asking.mapIndexed { i, p -> if (i == 0 || scope == Scope.Tabs) p.ask(c, spot, many) else PaletteLine.One(p.entry(c, spot, many)) })
    val categories = (config + others.filter { it.section != "Settings" }).groupBy { it.section }.map { (name, l) -> PaletteSection(name, l.map { PaletteLine.One(it) }) }
    val toggles = PaletteSection("Change here", others.filter { it.section == "Settings" }.map { PaletteLine.One(it) })
    // Recent ones are listed under a key of their own, so that a list can have both.
    return when (scope) {
        Scope.Tabs -> PaletteShown(listOf(ask) + tabSections(c, all, spot))
        Scope.Actions -> PaletteShown(listOf(PaletteSection("Recent", recent.map { PaletteLine.One(it) })) + categories)
        Scope.Settings -> PaletteShown(listOf(PaletteSection("Pages", settingsPages(c)), toggles.let { PaletteSection(it.title, it.lines + recent.filter { r -> r.section == "Settings" }.map { r -> PaletteLine.One(r) }) }, PaletteSection("Settings", pages.map { PaletteLine.One(it) })))
        else -> PaletteShown(
            buildList {
                add(ask)
                if (tabs.isNotEmpty()) add(PaletteSection("Tabs", listOf(PaletteLine.Several("tabs", PaletteLine.Look.Tabs, tabs))))
                add(PaletteSection(if (spot == null) "Start here" else "For this pane", square.take(8).chunked(4).mapIndexed { i, l -> PaletteLine.Several("fit:$i", PaletteLine.Look.Actions, l, across = 4) }))
                add(PaletteSection("Recent", recent.take(5).map { PaletteLine.One(it) }))
                addAll(categories)
                add(toggles)
                add(PaletteSection("Settings", pages.map { PaletteLine.One(it) }))
                // The tabs that the cards leave out can still be found by name.
                add(PaletteSection("All tabs", all.filter { p -> tabs.none { it.key == "tab:${p.hub.host.id}/${p.row.tab.id}" } }.map { PaletteLine.One(it.entry(c, spot, many)) }))
            },
            rescue = { words -> if (spot?.pane?.creator == TERMINAL) listOf(PaletteExtra("Write it to this pane", Glyphs.Compose) { c.palette = null; c.terminal?.openComposer(words) }) else emptyList() },
        )
    }
}

private fun settingsPages(c: Controller): List<PaletteLine> = listOf(
    "general" to "General", "notifications" to "Notifications", "interface" to "Interface", "themes" to "Themes", "terminal" to "Terminal", "keyboard" to "Keyboard", "hosts" to "Remote Hosts", "tailscale" to "Tailscale", "about" to "About",
).map { (page, name) -> PaletteLine.One(PaletteEntry("page:$page", name, section = "Settings", icon = PaletteSign(pageIcon(page)), leads = true) { c.openSettings(page) }) }

private fun Controller.openSettings(page: String, find: String? = null) { if (page == "guide") openSetup(SetupStep.Welcome, tour = true) else push(Screen.Settings(page, find)) }

/** A program that waits, with what it asks and its answers, so that nobody has to go there first. */
@Composable
private fun Asking(c: Controller, p: Place, many: Boolean, on: Boolean) {
    val status = p.row.status
    val q = rememberQuestion(p.hub, p.session.id, p.blockId, status)
    val answering = rememberAnswering(c, p.hub, p.session.id, p.blockId, status)
    val feel = LocalFeel.current
    val source = remember { MutableInteractionSource() }
    fun open() { c.palette = null; c.open(p.hub, p.session.id, p.blockId) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(20.dp)).background(rx.warningSoft).then(if (on) Modifier.border(1.5.dp, rx.warning, RoundedCornerShape(20.dp)) else Modifier).padding(12.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(source, LocalIndication.current, onClickLabel = "Open", role = Role.Button, onClick = ::open), verticalAlignment = Alignment.CenterVertically) {
            ProgramTile(p.row.program, 30.dp, p.row.others, behind = rx.warningSoft)
            Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                Text(p.row.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(q?.ask ?: listOfNotNull(p.session.label.ifEmpty { null }, p.hub.host.name.takeIf { many }).joinToString(" · "), Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = if (q != null) rx.warning else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            StatusMark(ActivityState.Blocked)
        }
        if (q == null) Text(status?.message ?: activityLabel(ActivityState.Blocked, status?.kind), Modifier.padding(start = 2.dp, top = 9.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (q != null) {
            // The search and the keyboard leave little room, so what it's about goes without its heading.
            val reading = rememberReading(q)
            val blind = q.blind(status?.kind)
            QuestionAbout(if (q.about.size > 1) q.copy(about = listOf(q.about.drop(1).joinToString("\n"))) else q, Modifier.padding(top = 10.dp), lines = 3, reading = reading)
            if (blind && answering.given == null) BigButton("Read it in the terminal", ::open, Modifier.fillMaxWidth().padding(top = 10.dp), Glyphs.Terminal, height = 44.dp)
            AnswerButtons(if (blind) q.refusals() else q, answering.given, Modifier.padding(top = 10.dp), quiet = if (rx.isDark) rx.pressed else rx.raised, reading = reading) { answering.give(q, it, feel) { open() } }
        } else BigButton("Open it to answer", ::open, Modifier.fillMaxWidth().padding(top = 10.dp), height = 44.dp)
    }
}

@Composable
private fun activityShown(c: Controller, spot: Controller.Place?): PaletteShown {
    val all = places(c)
    val many = all.distinctBy { it.hub }.size > 1
    val by = all.groupBy { it.row.state }
    val sections = listOf(ActivityState.Blocked, ActivityState.Error, ActivityState.Done, ActivityState.Working).mapNotNull { s ->
        val l = by[s] ?: return@mapNotNull null
        PaletteSection(activityLabel(s), if (s == ActivityState.Blocked) l.map { it.ask(c, spot, many) } else l.map { PaletteLine.One(it.entry(c, spot, many)) })
    }
    return PaletteShown(sections, empty = if (sections.isEmpty()) ({
        EmptyState("Nothing is going on", "Programs that work, finish or need an answer show up here.", mood = Mood.Asleep, size = 84.dp) { BigButton("Go to a tab", { c.palette = PalettePage.Anywhere }, height = 44.dp, main = false) }
    }) else null)
}

@Composable
private fun sessionsShown(c: Controller, spot: Controller.Place?): PaletteShown {
    val all = places(c)
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    return remember(all, hubs, spot) {
        val own = hubs.map { h ->
            val sessions = all.filter { it.hub === h }.groupBy { it.session.id }
            PaletteSection(h.host.name, sessions.map { (id, l) ->
                val s = l[0].session
                val lead = l.maxBy { it.row.state.priority }
                val programs = l.map { it.row.program }.distinct()
                PaletteLine.One(PaletteEntry(
                    "session:${h.host.id}/$id", s.label.ifEmpty { "Session" }, words = l.joinToString(" ") { it.row.title }, section = h.host.name, note = count(l.size, "tab") + programs.map { it.name }.filter { it.isNotEmpty() }.take(3).joinToString(", ").let { if (it.isEmpty()) "" else " · $it" },
                    program = programs.first(), others = programs.drop(1).take(2), state = lead.row.state, progress = lead.row.status?.progress, chosen = id == spot?.session?.id,
                ) { s.currentTab?.primary?.let { c.open(h, s.id, it.blockId) } })
            })
        }
        PaletteShown(listOf(PaletteSection(null, listOf(PaletteLine.One(PaletteEntry("new", "New session", icon = PaletteSign(Glyphs.Plus), leads = true) { c.run("session.new") })))) + own)
    }
}

/** Themes as small terminals. One that's tried shows everywhere at once, and is put back unless it's kept. */
@Composable
private fun themesShown(c: Controller, close: () -> Unit): PaletteShown {
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val dark = c.graph.isDark(settings)
    val was = remember { c.graph.settings.value }
    var tried by remember { mutableStateOf<TermTheme?>(null) }
    val kept = remember { booleanArrayOf(false) }
    fun restore() { c.graph.store.updateSettings { it.copy(darkTheme = was.darkTheme, lightTheme = was.lightTheme, followRex = was.followRex) } }
    DisposableEffect(Unit) { onDispose { if (tried != null && !kept[0]) restore() } }
    val feel = LocalFeel.current
    val customs by c.graph.store.themes.flow.collectAsStateWithLifecycle()
    // The whole collection takes a moment to read the first time.
    val all by produceState<List<TermTheme>?>(null, dark, customs) { value = withContext(Dispatchers.Default) { c.graph.themes().filter { it.isDark == dark } } }
    val now = c.graph.theme(settings).name
    val list = all ?: return PaletteShown(emptyList(), empty = { WaitingRows() })
    fun attempt(t: TermTheme) { tried = t; c.graph.store.updateSettings { it.withTheme(t) } }
    fun keep() { feel(Feel.Confirm); kept[0] = true; close() }
    val across = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600) 3 else 2
    val sections = remember(list, now, tried, across) {
        val own = customs.map { it.name }.toSet()
        val built = Themes.builtIn.map { it.name }.toSet()
        fun part(name: String, of: List<TermTheme>) = PaletteSection(name, of.map { t ->
            PaletteEntry("theme:${t.name}", t.name, theme = t, chosen = t.name == now, stay = true, look = { if (t.name != now) attempt(t) }) { if (tried?.name == t.name) keep() else { feel(Feel.Tick); attempt(t) } }
        }.chunked(across).map { l -> PaletteLine.Several("grid:${l[0].key}", PaletteLine.Look.Themes, l, across = across) })
        val mine = list.filter { it.name in own }
        val rexile = list.filter { it.name in built && it.name !in own }
        val popular = list.filter { it.name in Themes.popular && it.name !in own }
        val rest = list.filter { it.name !in own && it.name !in built && it.name !in Themes.popular }
        listOf(part("Yours", mine), part("Rexile", rexile), part("Popular", popular), part("More", rest))
    }
    val t = tried
    return PaletteShown(sections, strip = {
        RevealOf(t?.takeIf { it.name != c.graph.theme(was).name }) { theme ->
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(theme.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Trying it out", style = MaterialTheme.typography.labelMedium, color = rx.secondary)
                }
                BigButton("Put back", { restore(); tried = null }, main = false, height = 44.dp)
                BigButton("Use it", ::keep, height = 44.dp)
            }
        }
    })
}

@Composable
private fun portsShown(c: Controller, spot: Controller.Place?, close: () -> Unit): PaletteShown {
    val place = spot ?: return PaletteShown(emptyList())
    val state by place.hub.state.collectAsStateWithLifecycle()
    val id = place.pane.blockId
    var asked by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(place, state.link, asked) {
        checking = true
        failed = try {
            place.hub.refreshPorts(place.session.id, id)
            false
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            true
        }
        checking = false
    }
    val ports = state.blocks[id]?.ports.orEmpty()
    val hub = place.hub
    return PaletteShown(
        listOf(PaletteSection(null, ports.map { port ->
            PaletteLine.One(PaletteEntry("port:$port", "localhost:$port", note = "Open in the browser", icon = PaletteSign(Glyphs.Globe), extras = listOf(
                PaletteExtra("Open with HTTPS", Glyphs.Lock) { close(); c.openLink(hub, "https://localhost:$port") },
                PaletteExtra("Keep it forwarded", Glyphs.Plug) { close(); c.forward(hub, port) },
                PaletteExtra("Copy address", Glyphs.Copy) { c.copy("http://localhost:$port") },
            )) { c.openLink(hub, "http://localhost:$port") })
        })),
        empty = if (ports.isNotEmpty()) null else if (checking) ({ WaitingRows(3) }) else ({
            EmptyState(if (failed) "Couldn’t check the ports" else "Nothing is listening here", if (failed) "${hub.host.name} didn’t answer. Check the connection and try again." else "Start a server in this pane, such as a dev server, and it shows up here.", mood = if (failed) Mood.Asleep else Mood.Calm, size = 84.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("Check again", { asked++ }, height = 44.dp, icon = Glyphs.Refresh)
                    BigButton("Enter a port", { close(); c.run("client.host.forward_port") }, height = 44.dp, main = false)
                }
            }
        }),
    )
}

/** The active file, view and selection determine which shortcuts the block offers. */
@Composable
private fun blockShown(c: Controller, p: Controller.Place?): PaletteShown {
    if (p == null) return PaletteShown(emptyList())
    val id = p.pane.blockId
    var actions by remember(p) { mutableStateOf<List<JsonObject>?>(null) }
    var retry by remember(p) { mutableIntStateOf(0) }
    var failure by remember(p) { mutableStateOf<String?>(null) }
    LaunchedEffect(p, retry) {
        failure = null
        try {
            actions = p.hub.terminal(p.session.id, id, "shortcuts").arr("actions").objects()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failure = e.message ?: "The server didn’t answer."
        }
    }
    val why = failure
    val list = actions ?: return PaletteShown(emptyList(), empty = {
        if (why == null) WaitingRows() else EmptyState("Couldn’t read the shortcuts", why, mood = Mood.Asleep, size = 72.dp) { BigButton("Try again", { retry++ }, height = 44.dp, icon = Glyphs.Refresh) }
    })
    return remember(p, list) {
        val entries = list.mapNotNull { a ->
            val name = shortcutMethod(p.pane.creator, a) ?: return@mapNotNull null
            val title = a.str("title")?.let(::plainText) ?: return@mapNotNull null
            val group = plainText(a.str("category") ?: p.pane.displayName.orEmpty())
            val key = (a.arr("keys").firstOrNull() as? JsonPrimitive)?.content?.takeIf { it.length in 1..30 }
            fun invoke(text: String? = null) = c.attempt {
                p.hub.terminal(p.session.id, id, name) {
                    if (text != null) put("text", text)
                    if (name == "show_view") a.obj("args")?.str("view")?.let { put("view", it) }
                }
            }
            PaletteEntry("block:$name:$title", title, section = group, words = "$group $name", chosen = a.bool("checked"), keys = key?.let { listOf(it) }, icon = PaletteSign(blockIcon(name))) {
                if (name == "filter") c.ask = TextAsk("Filter files", "Part of a name", "Filter") { invoke(it) }
                else invoke()
            }
        }.distinctBy { it.key }
        PaletteShown(entries.groupBy { it.section }.map { (g, l) -> PaletteSection(g.ifEmpty { null }, l.map { PaletteLine.One(it) }) })
    }
}

private fun blockIcon(method: String): ImageVector = when (method) {
    "go_parent", "select_previous", "scroll_up", "page_up", "half_page_up" -> Glyphs.ArrowUp
    "go_home" -> Glyphs.FolderOpen
    "open_entry" -> Glyphs.External
    "toggle_hidden" -> Glyphs.Eye
    "copy_path", "copy_folder_path" -> Glyphs.Copy
    "filter" -> Glyphs.Filter
    "clear_filter" -> Glyphs.CircleX
    "select_next", "scroll_down", "page_down", "half_page_down" -> Glyphs.ArrowDown
    "select_first", "scroll_to_top" -> Glyphs.ChevronUp
    "select_last", "scroll_to_bottom" -> Glyphs.ToEnd
    "reload" -> Glyphs.Refresh
    "next_view", "scroll_right" -> Glyphs.ArrowRight
    "previous_view", "scroll_left" -> Glyphs.ArrowLeft
    "show_view" -> Glyphs.Layers
    "toggle_navigator" -> Glyphs.ListTree
    "toggle_inspector" -> Glyphs.Info
    "toggle_hex" -> Glyphs.Code
    "toggle_wrap" -> Glyphs.Return
    else -> Glyphs.SlidersHorizontal
}

/** Only expose navigation and presentation controls, scoped to this block. */
private val shortcutMethods = setOf(
    "go_parent", "go_home", "open_entry", "toggle_hidden", "copy_path", "copy_folder_path", "filter", "clear_filter",
    "select_first", "select_last", "select_next", "select_previous", "reload", "page_down", "page_up", "next_view",
    "previous_view", "show_view", "toggle_header", "toggle_hex", "toggle_inspector", "toggle_line_numbers", "toggle_navigator",
    "toggle_wrap", "half_page_down", "half_page_up", "scroll_down", "scroll_left", "scroll_right", "scroll_up",
    "scroll_to_bottom", "scroll_to_top",
)

internal fun shortcutMethod(creator: String, action: JsonObject): String? {
    if (action.str("disabled_reason") != null) return null
    val name = action.str("method")?.removePrefix("$creator.") ?: return null
    if (name == "show_view" && action.obj("args")?.str("view").isNullOrBlank()) return null
    return name.takeIf { it in shortcutMethods }
}
