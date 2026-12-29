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
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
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
internal class PaletteShown(val sections: List<PaletteSection>, val empty: (@Composable () -> Unit)? = null, val own: Boolean = false, val autoSelect: Boolean = true, val strip: (@Composable () -> Unit)? = null, val rescue: (String) -> List<PaletteExtra> = { emptyList() })

/** One tab of a host, as the palette shows it. */
private data class Place(val hub: HostHub, val session: SessionView, val row: TabRow) {
    val blockId get() = row.pane!!.blockId
}

@Composable
fun CommandPalette(c: Controller, page: PalettePage) {
    var visit by remember(c.current) { mutableStateOf(PaletteInput(page)) }
    if (visit.page != page) visit = visit.previous?.takeIf { it.page == page } ?: PaletteInput(page, visit)
    val input = visit
    val scope = input.scope
    val spot = remember(c.current) { c.place() }
    val shell = spot?.pane?.creator == TERMINAL
    val scopes = remember(page, shell) {
        if (page == PalettePage.Commands) PaletteScope.entries.filter { it != PaletteScope.Files || shell } else emptyList()
    }
    val at = when {
        page != PalettePage.Commands -> page
        scope == PaletteScope.Files -> remember { PalettePage.Folder(insert = true, browse = true) }
        scope == PaletteScope.Themes -> PalettePage.Themes
        else -> page
    }
    fun close() { c.palette = null }
    val out = remember { PaletteOut() }
    fun dismiss() = out.go(::close)

    Dialog(::dismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) }
        PaletteFrame(
            out, ::close, input, scopes, back = input.previous?.let { to -> { c.palette = to.page } },
            title = title(at.takeIf { page != PalettePage.Commands }, spot), icon = pageSign(at, commandGlyph),
            hint = hint(at, scope), tall = page == PalettePage.Commands || at is PalettePage.Folder || at == PalettePage.Themes || at == PalettePage.Anywhere,
        ) { width -> pageOf(c, at, scope, spot, width, input.field.text, input::write, ::close) }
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

private fun hint(page: PalettePage, scope: PaletteScope) = when (page) {
    PalettePage.BlockActions -> "Find a block shortcut"
    PalettePage.Commands -> when (scope) {
        PaletteScope.Tabs -> "Go to a tab"
        PaletteScope.Actions -> "Find an action or shortcut"
        PaletteScope.Settings -> "Find a setting"
        else -> "Search commands and tabs"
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
    out: PaletteOut, onClose: () -> Unit, input: PaletteInput, scopes: List<PaletteScope>, back: (() -> Unit)?,
    title: String?, icon: ImageVector, hint: String, tall: Boolean, show: @Composable (Int) -> PaletteShown,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= 600.dp && maxHeight >= 480.dp
    val density = LocalDensity.current
    val available = with(density) {
        val insets = WindowInsets.systemBars.union(WindowInsets.imeAnimationTarget)
        maxHeight - (insets.getTop(this) + insets.getBottom(this)).toDp()
    }
    val short = available < (if (wide) 360.dp else 280.dp) * density.fontScale.coerceIn(1f, 1.4f)
    // Budget in dp at normal text size, after the panel margins and list padding.
    val panel = minOf(620.dp, maxWidth - if (wide) 40.dp else 0.dp)
    val width = ((panel - 20.dp).value / density.fontScale.coerceAtLeast(1f)).toInt()
    val shown = show(width)
    val field = input.field
    val chosen = scopes.indexOf(input.scope)
    val fresh = input.page to input.scope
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
        else if (still) pull = 0f
        else if (pull > 0f) scope.launch { animate(pull, 0f, speed, spring(0.72f, 480f)) { v, _ -> if (!leaving) pull = v } }
    }
    fun drag(d: Float) {
        val was = pull
        pull = (pull + d).coerceAtLeast(0f)
        if (was <= far && pull > far) feel(Feel.Tick)
    }
    val nested = remember(list, wide, still, far) {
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
    val empty = shown.empty != null && lines.none { it.entries.isNotEmpty() && it.key != "here" }
    val nav = remember(lines, empty) { PaletteNavigation(if (empty) emptyList() else lines) }
    var picked by remember(fresh, query) { mutableStateOf<String?>(null) }
    var opened by remember(fresh, query) { mutableStateOf<String?>(null) }
    val selected = nav.selection(picked, query.isNotBlank() && shown.autoSelect)
    val on = selected?.entry
    LaunchedEffect(query, fresh) { list.scrollToItem(0) }
    fun run(e: PaletteEntry) {
        if (leaving) return
        if (!e.stay) onClose()
        e.run()
    }
    fun pick(spot: PaletteNavigation.Spot?) {
        picked = spot?.entry?.key
        opened = null
    }
    fun choose(i: Int) {
        if (i != chosen) {
            feel(Feel.Tick)
            input.choose(scopes[i])
        }
    }
    LaunchedEffect(picked, selected?.line, wide) {
        if (picked != null && selected != null) list.reveal(selected.line, still)
    }
    LaunchedEffect(picked, on?.key) {
        if (picked != null && on?.look != null) { delay(150); on.look.invoke() }
    }
    // Next to a keyboard on the screen, nobody presses Ctrl.
    val ime = WindowInsets.imeAnimationTarget.getBottom(density) > 0
    val keyboard = LocalSoftwareKeyboardController.current
    val showStrip = !short || !ime || available >= 240.dp * density.fontScale.coerceAtLeast(1f)
    var caps by remember { mutableStateOf(false) }
    val real = hasKeyboard()
    LaunchedEffect(ime, real) { if (ime || !real) caps = false else { delay(350); caps = true } }

    val keys = Modifier.onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val row = picked != null && selected != null && lines[selected.line].entries.size > 1
        val modified = it.isCtrlPressed || it.isMetaPressed || it.isAltPressed
        when {
            it.key == Key.Tab && it.isCtrlPressed && !it.isAltPressed && !it.isMetaPressed && chosen >= 0 -> {
                if (it.nativeKeyEvent.repeatCount == 0) choose((chosen + if (it.isShiftPressed) scopes.lastIndex else 1) % scopes.size)
                true
            }
            modified -> false
            it.key == Key.Tab -> { pick(nav.next(selected, it.isShiftPressed)); true }
            it.key == Key.Escape -> {
                when {
                    opened != null -> opened = null
                    back != null -> back()
                    else -> leave(then = onClose)
                }
                true
            }
            it.isShiftPressed -> false
            it.key == Key.DirectionDown -> { pick(nav.arrow(selected, vertical = if (wide) 1 else -1)); true }
            it.key == Key.DirectionUp -> { pick(nav.arrow(selected, vertical = if (wide) -1 else 1)); true }
            row && it.key == Key.DirectionRight -> { pick(nav.arrow(selected, horizontal = 1)); true }
            row && it.key == Key.DirectionLeft -> { pick(nav.arrow(selected, horizontal = -1)); true }
            it.key == Key.Enter || it.key == Key.NumPadEnter -> {
                if (it.nativeKeyEvent.repeatCount == 0) on?.let(::run)
                true
            }
            it.key == Key.Backspace && query.isEmpty() && chosen > 0 -> { choose(0); true }
            else -> false
        }
    }
    val content = @Composable {
        val back = rx.raised
        val area = Modifier.fillMaxWidth().then(if (tall && !wide) Modifier.fillMaxHeight() else Modifier)
        Box(Modifier.fillMaxWidth()) {
            if (empty || lines.isEmpty()) {
                Column(area.verticalScroll(rememberScrollState(), reverseScrolling = !wide), if (wide) Arrangement.Top else Arrangement.Bottom) {
                    if (empty) shown.empty.invoke()
                    else NoMatch(query, if (query.isBlank()) emptyList() else shown.rescue(query.trim()), short || available < 380.dp,
                        onAll = if (chosen > 0 && input.scope != PaletteScope.Files) ({ choose(0) }) else null,
                        onClear = { input.write("") })
                }
            } else LazyColumn(
                area.nestedScroll(nested).fades(list, back), list, reverseLayout = !wide,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = if (short) 2.dp else 6.dp),
            ) {
                items(lines, key = { it.key }, contentType = { (it as? PaletteLine.Several)?.look ?: it::class }) { line ->
                    when (line) {
                        is PaletteLine.One -> {
                            val e = line.entry
                            EntryRow(
                                e, line.hit, e === on, caps, roomy = width >= 440, opened = opened == e.key,
                                onOpen = if (e.extras.isEmpty()) null else ({ opened = if (opened == e.key) null else e.key }),
                                onExtra = { x -> x.run(); if (opened == e.key) opened = null },
                            ) { run(e) }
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
        Row(Modifier.fillMaxWidth().then(dragging).padding(horizontal = 12.dp, vertical = if (short) 2.dp else if (wide) 10.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 50.dp).clip(CircleShape).background(if (rx.isDark) rx.well else rx.control).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (back != null) IconTap(Glyphs.ChevronLeft, "Back to the palette", back, Modifier.padding(start = 2.dp), size = 18.dp)
                else if (short && chosen >= 0) ScopeMenu(scopes, chosen, ::choose)
                else SwapIcon(icon, rx.secondary, Modifier.padding(start = 17.dp).size(18.dp))
                BasicTextField(
                    field, { input.edit(it, scopes) }, singleLine = true, cursorBrush = SolidColor(rx.accent), textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onGo = { on?.let(::run) }),
                    modifier = Modifier.weight(1f).padding(horizontal = 11.dp, vertical = 14.dp).focusRequester(focus).semantics {
                        contentDescription = hint
                        if (filter.isNotBlank() && shown.empty == null) stateDescription = listOfNotNull(count(nav.spots.size, "result"), on?.title).joinToString(", ")
                        else if (picked != null && on != null) stateDescription = on.title
                    }.then(keys),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Swap(hint, from = 0.98f) { Text(it, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyLarge, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        inner()
                    },
                )
                if (short && ime) IconTap(Glyphs.KeyboardHide, "Hide keyboard", { keyboard?.hide() }, size = 18.dp)
                else if (filter.isNotBlank() && width >= 320 && nav.spots.size > 1 && selected != null) {
                    Text("${nav.spots.indexOf(selected) + 1} / ${nav.spots.size}", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1)
                }
                if (query.isNotEmpty()) IconTap(Glyphs.Close, "Clear", { input.write("") }, Modifier.popIn(), size = 16.dp)
                else IconTap(if (wide) Glyphs.Close else Glyphs.ChevronDown, "Close", { leave(then = onClose) }, size = 18.dp)
            }
        }
    }

    // ---- Where it all goes ----
    val clear = Modifier.clickable(interactionSource = null, indication = null) {}
    val sheet = Modifier.onSizeChanged { height = it.height }.semantics { paneTitle = title ?: "Command palette" }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.55f * rise.value.coerceIn(0f, 1f) * (1f - pull / height).coerceIn(0f, 1f)) }.clickable(interactionSource = null, indication = null) { leave(then = onClose) }.clearAndSetSemantics {})
    if (wide) Box(Modifier.fillMaxSize().statusBarsPadding().imePadding().navigationBarsPadding().padding(horizontal = 20.dp, vertical = if (short) 4.dp else 20.dp), contentAlignment = Alignment.TopCenter) {
        Floating(
            Modifier.padding(top = if (short) 0.dp else 16.dp).widthIn(max = 620.dp).fillMaxWidth().graphicsLayer { val k = 0.95f + 0.05f * rise.value; scaleX = k; scaleY = k; alpha = rise.value.coerceIn(0f, 1f); transformOrigin = TransformOrigin(0.5f, 0f); translationY = pull }.then(sheet).then(clear),
            RoundedCornerShape(28.dp), elevation = 24.dp,
        ) {
            Column {
                if (title != null && !short) Text(title, Modifier.padding(start = 22.dp, top = 16.dp, end = 22.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                bar()
                if (!short && scopes.isNotEmpty()) ScopeBar(scopes, chosen, caps || width >= 500, ::choose)
                if (showStrip) shown.strip?.invoke()
                HorizontalDivider(Modifier.padding(top = if (short) 0.dp else 8.dp), thickness = 0.75.dp, color = rx.strokeSubtle)
                Box(Modifier.weight(1f, fill = false).heightIn(max = 560.dp)) { content() }
                if (caps && !short) KeyHelp(scopes.isNotEmpty(), back != null)
            }
        }
    } else Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = if (short) 0.dp else 6.dp), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.widthIn(max = 620.dp).fillMaxWidth().graphicsLayer {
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
            if (showStrip) shown.strip?.invoke()
            if (!short && scopes.isNotEmpty()) ScopeBar(scopes, chosen, caps, ::choose)
            bar()
        }
    }
}

/** What fits a search out of everything on the page. Cards of a grid stay a grid, and the rest become rows. */
private fun results(sections: List<PaletteSection>, query: String): List<PaletteLine> {
    val grid = sections.firstNotNullOfOrNull { s -> s.lines.firstOrNull { it is PaletteLine.Several && it.look == PaletteLine.Look.Themes } as? PaletteLine.Several }
    val hits = sections.flatMap { s -> s.lines.filter { it !is PaletteLine.Several || it.look != PaletteLine.Look.Actions }.flatMap { it.entries } }.distinctBy { it.key }.search(query)
    return if (grid == null) hits.map { PaletteLine.One(it.entry, it) }
    else hits.chunked(grid.across).map { l -> PaletteLine.Several("grid:${l[0].entry.key}", PaletteLine.Look.Themes, l.map { it.entry }, l, grid.across) }
}

/** Moves no further than it takes to see all of a line. */
internal suspend fun LazyListState.reveal(i: Int, still: Boolean) {
    val v = layoutInfo.visibleItemsInfo.firstOrNull { it.index == i } ?: return if (still) scrollToItem(i) else animateScrollToItem(i)
    val start = layoutInfo.viewportStartOffset + layoutInfo.beforeContentPadding
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    val by = if (v.offset < start) v.offset - start else if (v.offset + v.size > end) minOf(v.offset + v.size - end, v.offset - start) else 0
    if (by != 0) { if (still) scrollBy(by.toFloat()) else animateScrollBy(by.toFloat()) }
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
        val still = !animated()
        LaunchedEffect(i) { if (i >= 0) row.reveal(i, still) }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoMatch(query: String, rescue: List<PaletteExtra>, short: Boolean, onAll: (() -> Unit)?, onClear: () -> Unit) {
    val title = if (query.isBlank()) "Nothing here right now" else "No matches"
    val actions = @Composable {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onAll != null) BigButton("Search all", onAll, height = 44.dp, icon = Glyphs.Search)
            rescue.forEach { BigButton(it.title, it.run, height = 44.dp, icon = it.icon) }
            if (query.isNotBlank()) BigButton("Clear", onClear, height = 44.dp, main = false)
        }
    }
    if (short) {
        Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, Modifier.padding(bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            actions()
        }
    } else EmptyState(title, if (query.isBlank()) null else "Try fewer letters or the start of each word.", size = 64.dp) { actions() }
}

/** Keep filters reachable even when the keyboard only leaves room for the search and a result. */
@Composable
private fun ScopeMenu(scopes: List<PaletteScope>, chosen: Int, onChoose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconTap(Glyphs.Filter, "Search filters, ${scopes[chosen].label} selected", { open = true }, Modifier.padding(start = 2.dp), tint = if (chosen == 0) rx.secondary else rx.accent)
        Menu(open, { open = false }) {
            scopes.forEachIndexed { i, scope ->
                item(scope.label, if (chosen == i) Glyphs.Check else null, keys = scope.mark?.let { listOf(it.toString()) }) { onChoose(i) }
            }
        }
    }
}

/** The scopes side by side. The choice slides from one to the next, and the marks say what to type for them. */
@Composable
private fun ScopeBar(scopes: List<PaletteScope>, chosen: Int, marks: Boolean, onChoose: (Int) -> Unit) {
    val spans = remember(scopes) { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val scroll = rememberScrollState()
    val still = !animated()
    val to = spans[chosen]
    // The first time it's simply there, since until the places are known there's nowhere to slide from.
    var placed by remember(scopes) { mutableStateOf(false) }
    LaunchedEffect(to != null) { if (to != null) { withFrameNanos { }; placed = true } }
    val left = animateFloatAsState(to?.first ?: 0f, if (placed) moving(spring(0.86f, 640f)) else snap(), label = "scope")
    val right = animateFloatAsState(to?.let { it.first + it.second } ?: 0f, if (placed) moving(spring(0.92f, 460f)) else snap(), label = "scope end")
    LaunchedEffect(to, scroll.viewportSize) {
        if (to == null || scroll.viewportSize == 0) return@LaunchedEffect
        val target = (to.first + (to.second - scroll.viewportSize) / 2).toInt().coerceIn(0, scroll.maxValue)
        if (still) scroll.scrollTo(target) else scroll.animateScrollTo(target)
    }
    val back = rx.content
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp, vertical = 2.dp).drawBehind {
            if (to != null) drawRoundRect(back, Offset(minOf(left.value, right.value), 0f), Size(kotlin.math.abs(right.value - left.value), size.height), CornerRadius(size.height / 2))
        }.semantics { selectableGroup() },
    ) {
        scopes.forEachIndexed { i, scope ->
            val mark = scope.mark
            val source = remember { MutableInteractionSource() }
            val ink by animateColorAsState(if (i == chosen) rx.page else rx.secondary, moving(Motion.tint()), label = "scope ink")
            Row(
                Modifier.onPlaced { spans[i] = it.positionInParent().x to it.size.width.toFloat() }.clip(CircleShape).selectable(i == chosen, source, null, role = Role.Tab) { onChoose(i) }.heightIn(min = 44.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(scope.label, Modifier.springy(source, 0.92f), style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = ink, maxLines = 1)
                if (marks && mark != null) Text("$mark", Modifier.padding(start = 6.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current), color = ink.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun KeyHelp(filters: Boolean, back: Boolean) = Row(Modifier.fillMaxWidth().background(rx.strokeSubtle.copy(alpha = 0.35f)).horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 9.dp).clearAndSetSemantics {}, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    listOfNotNull(
        listOf("tab") to "Next", listOf("enter") to "Run", listOf("escape") to if (back) "Back" else "Close",
        if (filters) listOf("ctrl+tab") to "Filter" else null,
    ).forEach { (keys, word) ->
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
private fun pageOf(c: Controller, page: PalettePage, scope: PaletteScope, spot: Controller.Place?, width: Int, query: String, onWrite: (String) -> Unit, close: () -> Unit): PaletteShown = when (page) {
    PalettePage.Commands -> commandsShown(c, scope, spot, width)
    PalettePage.Anywhere -> {
        val all = places(c)
        PaletteShown(tabSections(c, all, spot))
    }
    PalettePage.Activity -> activityShown(c, spot)
    PalettePage.Sessions -> sessionsShown(c, spot)
    PalettePage.Themes -> themesShown(c, width, close)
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
    val here = hub === spot?.hub && blockId == spot.pane.blockId
    val find = listOfNotNull(hub.host.name, row.program.name, status?.message, status?.title, row.info?.title, row.pane?.label) + row.others.map { it.name }
    return PaletteEntry(
        "tab:${hub.host.id}/${row.tab.id}", row.title, row.detail, find.distinct().joinToString(" "), where, status?.takeIf { it.state != ActivityState.Idle }?.let { it.message ?: activityLabel(it.state, it.kind) },
        row.program, row.others, state = row.state, progress = status?.progress, chosen = here, boost = boost,
    ) { c.open(hub, session.id, blockId) }
}

private fun Place.ask(c: Controller, spot: Controller.Place?, many: Boolean) = PaletteLine.Ask(entry(c, spot, many)) { on -> Asking(c, this, many, on) }

/** The tabs by the session they're in, the one on screen first. */
private fun tabSections(c: Controller, all: List<Place>, spot: Controller.Place?, many: Boolean = all.distinctBy { it.hub }.size > 1): List<PaletteSection> {
    return all.groupBy { it.hub to it.session.id }.entries.sortedByDescending { it.key.first === spot?.hub && it.key.second == spot.session.id }
        .map { (_, l) -> PaletteSection(l[0].session.label.ifEmpty { "Session" } + if (many) " on ${l[0].hub.host.name}" else "", l.map { PaletteLine.One(it.entry(c, spot, many)) }) }
}

/** The tabs that someone is likely to go to: those they came from, then those where something happened. */
private fun likely(c: Controller, all: List<Place>, spot: Controller.Place?): List<Place> {
    val been = c.recent.mapIndexed { i, p -> (p.hostId to p.blockId) to i }.toMap()
    return all.filterNot { it.hub === spot?.hub && it.row.tab.id == spot.tab.id }.sortedWith(
        compareBy<Place> { p -> p.row.tab.panes.minOf { b -> been[p.hub.host.id to b.blockId] ?: Int.MAX_VALUE } }.thenByDescending { it.row.state.priority }.thenByDescending { it.row.unread },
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
private fun commandsShown(c: Controller, scope: PaletteScope, spot: Controller.Place?, width: Int): PaletteShown {
    val all = if (scope == PaletteScope.All || scope == PaletteScope.Tabs) places(c) else emptyList()
    val many = all.distinctBy { it.hub }.size > 1
    // A tab waiting for an answer has its own section. Don't offer a second copy among recent tabs.
    val (asking, rest) = remember(all, spot) {
        all.partition { it.row.state == ActivityState.Blocked && !(it.hub === spot?.hub && it.blockId == spot.pane.blockId) }
    }
    val ask = remember(asking, spot, many, scope) {
        PaletteSection("Waiting on you", asking.mapIndexed { i, p ->
            if (i == 0 || scope == PaletteScope.Tabs) p.ask(c, spot, many) else PaletteLine.One(p.entry(c, spot, many))
        })
    }
    if (scope == PaletteScope.Tabs) return remember(ask, rest, spot, many) {
        PaletteShown(listOf(ask) + tabSections(c, rest, spot, many))
    }

    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val command = commandGlyph
    val map = spot?.hub?.keymap?.collectAsStateWithLifecycle()?.value?.on(LocalServerOs.current) ?: c.keymap()
    val across = (width / 82).coerceIn(2, 4)
    val actions = remember(settings, map, command, spot, c.undoable, scope, across) {
        // A binding with arguments or a mode can mean something different from the bare action.
        val bindings = map.bindings.filter { it.mode == null && it.args.isNullOrEmpty() }.groupBy({ it.action }, { it.keys })
        val destinations = (settingsPages.values + index).associateBy { it.title }
        fun of(a: Action, recent: Int = 0): PaletteEntry {
            val setting = a.category == "Settings"
            val title = a.title.trimEnd('…')
            val found = destinations[title]
            val terms = listOfNotNull(a.keywords, a.name, found?.words, found?.breadcrumb()).joinToString(" ")
            return PaletteEntry(
                "do:${a.name}", title, words = terms, section = a.category, icon = iconFor(a.name, a.category, command),
                keys = map.keyFor[a.name], bindings = bindings[a.name].orEmpty(), value = a.now?.invoke(), stay = setting,
                leads = a.title.endsWith('…'), boost = if (setting) recent - 150 else recent,
                extras = if (setting && found != null) listOf(PaletteExtra("Show in Settings", Glyphs.Settings) { c.palette = null; c.openSettings(found.page, found.spot) }) else emptyList(),
            ) {
                c.graph.store.updateSettings { it.copy(recentActions = (listOf(a.name) + (it.recentActions - a.name)).take(6)) }
                c.run(a.name)
            }
        }
        val usable = c.actions.filter { !it.hidden && it.enabled() }.associateBy { it.name }
        val recent = settings.recentActions.distinct().mapNotNull(usable::get).filter { scope != PaletteScope.Actions || it.category != "Settings" }
        val others = usable.values.filter { it !in recent }
        buildList {
            if (scope == PaletteScope.All) {
                val tiles = fitting(c, spot).mapNotNull { (n, short) ->
                    val e = usable[n]?.let { of(it) } ?: return@mapNotNull null
                    PaletteEntry("fit:$n", e.title, icon = e.icon, short = short, run = e.run)
                }
                add(PaletteSection(if (spot == null) "Start here" else "For this pane", tiles.take(8).chunked(across).mapIndexed { i, l ->
                    PaletteLine.Several("fit:$i", PaletteLine.Look.Actions, l, across = across)
                }))
            }
            if (scope != PaletteScope.Settings) {
                val shortcuts = if (scope == PaletteScope.Actions) usable["client.settings.shortcuts"] else null
                if (shortcuts != null && shortcuts !in recent) add(PaletteSection(null, listOf(PaletteLine.One(of(shortcuts)))))
                add(PaletteSection("Recent", recent.mapIndexed { i, a -> PaletteLine.One(of(a, 90 - i * 10)) }))
                // Only the active block's actions and config commands that need no arguments can run here.
                val kind = spot?.pane?.creator?.takeIf { it != TERMINAL }
                val config = map.actions.filter { a -> a.required.isEmpty() && (a.fromConfig || a.title != null && kind != null && a.name.startsWith("$kind.")) }.map { a ->
                    PaletteEntry("do:${a.name}", a.title ?: a.name, words = "${a.name} ${a.keywords} ${a.description.orEmpty()}", note = a.description,
                        section = a.category ?: "Actions", icon = PaletteSign(Glyphs.Zap), keys = map.keyFor[a.name], bindings = bindings[a.name].orEmpty()) { c.run(a.name) }
                }
                val commands = config + others.filter { it.category != "Settings" && it != shortcuts }.map { of(it) }
                commands.groupBy { it.section }.forEach { (name, entries) -> add(PaletteSection(name, entries.map { PaletteLine.One(it) })) }
            }
            if (scope != PaletteScope.Actions) {
                if (scope == PaletteScope.Settings) add(PaletteSection("Pages", settingsPages.values.map { it.destination(c) }))
                val toggles = if (scope == PaletteScope.Settings) usable.values else others
                add(PaletteSection("Change here", toggles.filter { it.category == "Settings" }.map { PaletteLine.One(of(it)) }))
                val known = usable.values.filter { scope == PaletteScope.All || it.category == "Settings" }.map { it.title.trimEnd('…') }.toSet()
                val links = if (scope == PaletteScope.Settings) index else destinations.values
                add(PaletteSection("Settings", links.filter { it.title !in known }.map { it.destination(c) }))
            }
        }
    }
    return remember(ask, rest, many, spot, actions, scope) {
        if (scope != PaletteScope.All) return@remember PaletteShown(actions)
        val cards = likely(c, rest, spot)
        PaletteShown(
            buildList {
                add(ask)
                if (cards.isNotEmpty()) add(PaletteSection("Tabs", listOf(PaletteLine.Several("tabs", PaletteLine.Look.Tabs, cards.map { it.entry(c, null, many) }))))
                addAll(actions)
                add(PaletteSection("All tabs", rest.filter { it !in cards }.map { PaletteLine.One(it.entry(c, spot, many)) }))
            },
            rescue = { words -> if (spot?.pane?.creator == TERMINAL) listOf(PaletteExtra("Open in composer", Glyphs.Compose) { c.palette = null; c.terminal?.openComposer(words) }) else emptyList() },
        )
    }
}

private fun Found.destination(c: Controller) = PaletteLine.One(PaletteEntry(
    "set:$title", title, words = "$words $page settings", section = breadcrumb().ifEmpty { "Settings" },
    icon = PaletteSign(pageIcon(page)), leads = true, boost = if (spot == null) -100 else -300,
) { c.openSettings(page, spot) })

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
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(source, LocalIndication.current, onClickLabel = "Open", role = Role.Button, onClick = ::open).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            ProgramTile(p.row.program, 30.dp, p.row.others, behind = rx.warningSoft)
            Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                Text(p.row.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(q?.ask ?: listOfNotNull(p.session.label.ifEmpty { null }, p.hub.host.name.takeIf { many }).joinToString(" · "), Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = if (q != null) rx.warning else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            StatusMark(ActivityState.Blocked)
        }
        if (q == null) Text(status?.message ?: activityLabel(ActivityState.Blocked, status?.kind), Modifier.padding(start = 2.dp, top = 9.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (q != null) {
            // Check the whole command for overflow, including the environment and any reason given.
            val reading = rememberReading(q)
            val blind = q.blind(status?.kind)
            QuestionAbout(q, Modifier.padding(top = 10.dp), lines = 3, reading = reading)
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
                val programs = l.flatMap { listOf(it.row.program) + it.row.others }.distinct()
                PaletteLine.One(PaletteEntry(
                    "session:${h.host.id}/$id", s.label.ifEmpty { "Session" }, words = (l.map { it.row.title } + programs.map { it.name }).joinToString(" "),
                    section = h.host.name, note = count(l.size, "tab") + programs.map { it.name }.filter { it.isNotEmpty() }.take(3).joinToString(", ").let { if (it.isEmpty()) "" else " · $it" },
                    program = programs.first(), others = programs.drop(1).take(2), state = lead.row.state, progress = lead.row.status?.progress, chosen = h === spot?.hub && id == spot.session.id,
                ) { s.currentTab?.primary?.let { c.open(h, s.id, it.blockId) } })
            })
        }
        PaletteShown(listOf(PaletteSection(null, listOf(PaletteLine.One(PaletteEntry("new", "New session", icon = PaletteSign(Glyphs.Plus), leads = true) { c.run("session.new") })))) + own)
    }
}

/** Themes as small terminals. One that's tried shows everywhere at once, and is put back unless it's kept. */
@Composable
private fun themesShown(c: Controller, width: Int, close: () -> Unit): PaletteShown {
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
    val across = (width / 150).coerceIn(1, 3)
    val sections = remember(list, now, tried, across) {
        val own = customs.map { it.name }.toSet()
        val built = Themes.builtIn.map { it.name }.toSet()
        fun part(name: String, of: List<TermTheme>) = PaletteSection(name, of.map { t ->
            PaletteEntry("theme:${t.name}", t.name, theme = t, chosen = t.name == now, stay = true, look = { if (t.name != now) attempt(t) }) { if (tried?.name == t.name) keep() else { feel(Feel.Tick); attempt(t) } }
        }.chunked(across).map { l -> PaletteLine.Several("grid:${l[0].key}", PaletteLine.Look.Themes, l, across = across) })
        val mine = list.filter { it.name in own }
        val rexile = list.filter { it.name in built && it.name !in own }
        val popular = list.filter { it.name in Themes.popular && it.name !in own && it.name !in built }
        val rest = list.filter { it.name !in own && it.name !in built && it.name !in Themes.popular }
        listOf(part("Yours", mine), part("Rexile", rexile), part("Popular", popular), part("More", rest))
    }
    val t = tried
    return PaletteShown(sections, strip = {
        RevealOf(t?.takeIf { it.name != c.graph.theme(was).name }) { theme ->
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (width >= 320) Column(Modifier.weight(1f)) {
                    Text(theme.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Trying it out", style = MaterialTheme.typography.labelMedium, color = rx.secondary)
                }
                val button = if (width < 320) Modifier.weight(1f) else Modifier
                BigButton("Undo", { restore(); tried = null }, button, main = false, height = 44.dp)
                BigButton("Use it", ::keep, button, height = 44.dp)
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
