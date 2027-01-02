package dev.rexile.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.*
import dev.rexile.term.Themes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Lets whoever closes the panel show it out first. */
internal class PaletteOut {
    var play: ((() -> Unit) -> Unit)? = null
    fun go(then: () -> Unit) = play?.invoke(then) ?: then()
}

/**
 * Keep the search anchored while results change and the keyboard animates in.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaletteFrame(
    out: PaletteOut, onClose: () -> Unit, input: PaletteInput, scopes: List<PaletteScope>, back: (() -> Unit)?,
    title: String?, icon: ImageVector, hint: String, show: @Composable (Int) -> PaletteShown,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= 600.dp && maxHeight >= 480.dp
    val density = LocalDensity.current
    val available = with(density) {
        val insets = WindowInsets.systemBars.union(WindowInsets.imeAnimationTarget)
        maxHeight - (insets.getTop(this) + insets.getBottom(this)).toDp()
    }
    val short = available < (if (wide) 360.dp else 280.dp) * density.fontScale.coerceIn(1f, 1.4f)
    // Budget in dp at normal text size, after the panel margins and list padding.
    val margin = if (wide) 20.dp else if (maxWidth < 360.dp) 6.dp else 10.dp
    val panel = minOf(620.dp, maxWidth - margin * 2)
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

    fun leave(then: () -> Unit) {
        if (still) return then()
        if (leaving) return
        leaving = true
        scope.launch {
            rise.animateTo(0f, tween(110))
            then()
        }
    }
    out.play = { leave(then = it) }
    fun settle(speed: Float) {
        if (leaving) return
        if (pull > far && speed > -400f || speed > 1_800f && pull > 0f) { feel(Feel.Drop); leave(onClose) }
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
    val lines = remember(shown.sections, filter) {
        val flat = if (filter.isBlank()) shown.sections else listOf(PaletteSection(null, results(shown.sections, filter)))
        flat.filter { it.lines.isNotEmpty() }.flatMapIndexed { i, s ->
            val head = s.title?.let { t -> listOf<PaletteLine>(PaletteLine.Free("head:$i") { Heading(t) }) }.orEmpty()
            head + s.lines
        }.distinctBy { it.key }
    }
    val empty = shown.empty != null && lines.none { it.entries.isNotEmpty() && it.key != "here" }
    val nav = remember(lines, empty) { PaletteNavigation(if (empty) emptyList() else lines) }
    var picked by remember(fresh, query) { mutableStateOf<String?>(null) }
    var opened by remember(fresh, query) { mutableStateOf<String?>(null) }
    // Consecutive arrows and Enter can arrive before Compose draws the next frame.
    fun currentSelection() = nav.selection(picked, query.isNotBlank() && shown.autoSelect)
    val selected = currentSelection()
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
    // Next to a keyboard on the screen, nobody presses Ctrl.
    val ime = WindowInsets.imeAnimationTarget.getBottom(density) > 0
    val keyboard = LocalSoftwareKeyboardController.current
    val showStrip = !short || !ime || available >= 240.dp * density.fontScale.coerceAtLeast(1f)
    var caps by remember { mutableStateOf(false) }
    val real = hasKeyboard()
    LaunchedEffect(ime, real) { if (ime || !real) caps = false else { delay(350); caps = true } }

    val keys = Modifier.onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val cursor = currentSelection()
        val row = picked != null && cursor != null && lines[cursor.line].entries.size > 1
        val modified = it.isCtrlPressed || it.isMetaPressed || it.isAltPressed
        when {
            it.key == Key.Tab && it.isCtrlPressed && !it.isAltPressed && !it.isMetaPressed && chosen >= 0 -> {
                if (it.nativeKeyEvent.repeatCount == 0) choose((chosen + if (it.isShiftPressed) scopes.lastIndex else 1) % scopes.size)
                true
            }
            modified -> false
            it.key == Key.Tab -> { pick(nav.next(cursor, it.isShiftPressed)); true }
            it.key == Key.Escape -> {
                when {
                    opened != null -> opened = null
                    back != null -> back()
                    else -> leave(then = onClose)
                }
                true
            }
            it.isShiftPressed -> false
            it.key == Key.DirectionDown -> { pick(nav.arrow(cursor, vertical = 1)); true }
            it.key == Key.DirectionUp -> { pick(nav.arrow(cursor, vertical = -1)); true }
            row && it.key == Key.DirectionRight -> { pick(nav.arrow(cursor, horizontal = 1)); true }
            row && it.key == Key.DirectionLeft -> { pick(nav.arrow(cursor, horizontal = -1)); true }
            it.key == Key.Enter || it.key == Key.NumPadEnter -> {
                if (it.nativeKeyEvent.repeatCount == 0) cursor?.entry?.let(::run)
                true
            }
            it.key == Key.Backspace && query.isEmpty() && chosen > 0 -> { choose(0); true }
            else -> false
        }
    }
    val content = @Composable {
        val back = rx.raised
        val area = Modifier.fillMaxWidth()
        Box(Modifier.fillMaxWidth()) {
            if (empty || lines.isEmpty()) {
                Column(area.verticalScroll(rememberScrollState())) {
                    if (empty) shown.empty.invoke()
                    else NoMatch(query, if (query.isBlank()) emptyList() else shown.rescue(query.trim()), short || available < 380.dp,
                        onAll = if (chosen > 0 && input.scope != PaletteScope.Files) ({ choose(0) }) else null,
                        onClear = { input.write("") })
                }
            } else LazyColumn(
                area.nestedScroll(nested).fades(list, back), list,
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
                else SwapIcon(if (chosen >= 0) Glyphs.Search else icon, rx.secondary, Modifier.padding(start = 17.dp).size(18.dp))
                BasicTextField(
                    field, { input.edit(it, scopes) }, singleLine = true, cursorBrush = SolidColor(rx.accent), textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onGo = { currentSelection()?.entry?.let(::run) }),
                    modifier = Modifier.weight(1f).padding(horizontal = 11.dp, vertical = 14.dp).focusRequester(focus).semantics {
                        contentDescription = hint
                        if (filter.isNotBlank() && shown.empty == null) stateDescription = listOfNotNull(count(nav.spots.size, "result"), on?.title).joinToString(", ")
                        else if (picked != null && on != null) stateDescription = on.title
                    }.then(keys),
                    decorationBox = { inner ->
                        val prompt = if (chosen == 0 && width < 365) {
                            if (width < 275) "Search" else "Search commands"
                        } else hint
                        if (query.isEmpty()) Swap(prompt, from = 0.98f) { Text(it, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyLarge, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        inner()
                    },
                )
                if (short && ime) IconTap(Glyphs.KeyboardHide, "Hide keyboard", { keyboard?.hide() }, size = 18.dp)
                else if (filter.isNotBlank() && width >= 320 && nav.spots.size > 1 && selected != null) {
                    Text("${nav.spots.indexOf(selected) + 1} / ${nav.spots.size}", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1)
                }
                if (query.isNotEmpty()) IconTap(Glyphs.Close, "Clear", { input.write("") }, Modifier.popIn(), size = 16.dp)
                else IconTap(Glyphs.Close, "Close", { leave(then = onClose) }, size = 18.dp)
            }
        }
    }

    // ---- Where it all goes ----
    val sheet = Modifier.onSizeChanged { height = it.height }.semantics { paneTitle = title ?: "Command palette" }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.55f * rise.value.coerceIn(0f, 1f) * (1f - pull / height).coerceIn(0f, 1f)) }.taps { leave(then = onClose) })
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(horizontal = margin, vertical = if (short) 4.dp else if (wide) 20.dp else 10.dp), contentAlignment = Alignment.TopCenter) {
        Floating(
            Modifier.padding(top = if (!wide || short) 0.dp else 16.dp).widthIn(max = 620.dp).fillMaxWidth().graphicsLayer { val k = 0.95f + 0.05f * rise.value; scaleX = k; scaleY = k; alpha = rise.value.coerceIn(0f, 1f); transformOrigin = TransformOrigin(0.5f, 0f); translationY = pull }.then(sheet).taps(),
            RoundedCornerShape(28.dp), elevation = 24.dp,
        ) {
            Column {
                if (title != null && !short) Text(title, Modifier.padding(start = 22.dp, top = 16.dp, end = 22.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                bar()
                if (!short && scopes.isNotEmpty()) ScopeBar(scopes, chosen, width >= 480, ::choose)
                if (showStrip) shown.strip?.invoke()
                HorizontalDivider(Modifier.padding(top = if (short) 0.dp else 8.dp), thickness = 0.75.dp, color = rx.strokeSubtle)
                Box(Modifier.weight(1f, fill = false).heightIn(max = 560.dp)) { content() }
                if (caps && wide && !short) KeyHelp(scopes.isNotEmpty(), back != null)
            }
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
        if (list.canScrollBackward) drawRect(top, size = Size(size.width, tall))
        if (list.canScrollForward) drawRect(foot, Offset(0f, size.height - tall), Size(size.width, tall))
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
    val back = rx.accentSoft
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp, vertical = 2.dp).drawBehind {
            if (to != null) drawRoundRect(back, Offset(minOf(left.value, right.value), 0f), Size(kotlin.math.abs(right.value - left.value), size.height), CornerRadius(size.height / 2))
        }.semantics { selectableGroup() },
    ) {
        scopes.forEachIndexed { i, scope ->
            val mark = scope.mark
            val source = remember { MutableInteractionSource() }
            val ink by animateColorAsState(if (i == chosen) rx.accent else rx.secondary, moving(Motion.tint()), label = "scope ink")
            Row(
                Modifier.onPlaced { spans[i] = it.positionInParent().x to it.size.width.toFloat() }.clip(CircleShape).selectable(i == chosen, source, null, role = Role.Tab) { onChoose(i) }.heightIn(min = 44.dp).padding(horizontal = 9.dp),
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
