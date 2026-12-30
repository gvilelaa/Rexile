package dev.rexile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the settings remember while someone goes from page to page, since a page is made anew each time. */
internal class SettingsDesk {
    var showing: Screen? = null
    var query by mutableStateOf("")
    var home = ScrollState(0)
    var results = LazyListState()
    var revisit by mutableIntStateOf(0)

    fun resetHome() {
        showing = null
        query = ""
        home = ScrollState(0)
        results = LazyListState()
    }

    private val scrolls = HashMap<String, ScrollState>()

    /** A page that someone goes to starts at its top. One that they come back to is where they left it. */
    fun scroll(page: String, fresh: Boolean): ScrollState = if (fresh) ScrollState(0).also { scrolls[page] = it } else scrolls.getOrPut(page) { ScrollState(0) }

    /** The gallery of themes: how far down it is, what's typed there, and whether it shows the dark ones. */
    var themes = LazyGridState()
    var themeQuery by mutableStateOf("")
    var themeDark by mutableStateOf<Boolean?>(null)

    /** A host that's being edited. It lasts through a visit to the SSH keys and back. */
    var host: HostDraft? = null
}

// ---- A setting that someone looked for ----

internal class Spot(val name: String, val entering: Boolean = false)

internal val LocalSpot = compositionLocalOf<Spot?> { null }

/** Scrolls to the setting called [name] if it's the one that someone looked for, and lights it up for a moment. */
@Composable
internal fun Modifier.spotted(name: String): Modifier {
    val spot = LocalSpot.current?.takeIf { it.name == name } ?: return this
    val bring = remember { BringIntoViewRequester() }
    val light = remember { Animatable(0f) }
    val still = !animated()
    val color = rx.accent
    val room = with(LocalDensity.current) { 32.dp.toPx() }
    val below = with(LocalDensity.current) { 124.dp.toPx() }
    var tall by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(spot) {
        // The page comes in first.
        if (spot.entering) delay(if (still) 60 else 260) else withFrameNanos { }
        // A heading should bring its first control along with it.
        bring.bringIntoView(Rect(0f, -room, 1f, maxOf(tall + room, below)))
        if (still) light.snapTo(1f) else light.animateTo(1f, tween(220))
        delay(if (still) 2_200 else 900)
        if (still) light.snapTo(0f) else light.animateTo(0f, tween(900))
    }
    return onSizeChanged { tall = it.height.toFloat() }.bringIntoViewRequester(bring).drawWithContent {
        drawContent()
        val k = light.value
        if (k <= 0f) return@drawWithContent
        drawRect(color, alpha = 0.12f * k)
        drawRect(color, size = size.copy(width = 3.dp.toPx()), alpha = k)
    }
}

/** Long pages keep a contents menu within reach, even when the heading has scrolled away. */
@Composable
internal fun SectionMenu(page: String, jump: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Box {
        RoundButton(Glyphs.ListTree, "Jump to section", { open = true }, size = 44.dp)
        Menu(open, { open = false }) {
            label("Jump to section")
            fun choose(name: String) { focus.clearFocus(); jump(name) }
            @Composable fun link(name: String, icon: ImageVector, target: String = name) =
                item(name, icon) { choose(target) }
            when (page) {
                "terminal" -> {
                    link("Text size and spacing", Glyphs.Type)
                    link("Font", Glyphs.SlidersHorizontal)
                    link("Cursor", Glyphs.TextCursor)
                    link("Colors", Glyphs.Palette)
                    link("Scrolling and size", Glyphs.Zoom)
                    link("Titles", Glyphs.Terminal)
                }
                "keyboard" -> {
                    link("Key bar", Glyphs.Grid)
                    link("Characters", Glyphs.Type)
                    link("Joystick", Glyphs.Pad)
                    link("On-screen keyboard", Glyphs.Smartphone)
                    link("Hardware keyboard", Glyphs.Keyboard)
                }
                "notifications" -> {
                    link("Test alert", Glyphs.Bell, "Alerts on this device")
                    link("Agents and programs", Glyphs.Code)
                    link("Terminals", Glyphs.Terminal)
                    link("While you’re away", Glyphs.BatteryLow)
                    link("Sounds and pop-ups", Glyphs.BellRing)
                }
                "interface" -> {
                    link("Color Scheme", Glyphs.Contrast)
                    link("Panes on wide screens", Glyphs.Panels)
                    link("Closing Last Tab", Glyphs.Close)
                }
            }
        }
    }
}

/** A search must never silently enable a prerequisite or leave the user looking at an unrelated row. */
@Composable
internal fun SearchHint(enabled: Boolean, prerequisite: String, vararg rows: String) {
    val name = LocalSpot.current?.name ?: return
    if (!enabled && name in rows) Note(Glyphs.Info, "Turn on $prerequisite to change “$name”.", Modifier.spotted(name).padding(vertical = 6.dp))
}

// ---- Pictures to choose from ----

/** Choices that are easier to tell apart by a picture than by a word. With [wide] they scroll sideways, each that wide. */
@Composable
internal fun <T> PictureRow(title: String?, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, height: Dp = 74.dp, wide: Dp? = null, subtitle: String? = null, picture: @Composable BoxScope.(T, Boolean) -> Unit) =
    Column(Modifier.fillMaxWidth().then(if (title != null) Modifier.spotted(title) else Modifier).padding(vertical = 14.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyLarge)
        if (subtitle != null) Text(subtitle, Modifier.padding(horizontal = 16.dp).padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        if (title != null) Spacer(Modifier.height(11.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val preferred = (wide ?: 72.dp) * density.fontScale.coerceAtLeast(1f)
            val fixed = wide != null || maxWidth < 22.dp + (preferred + 10.dp) * options.size
            val scroll = rememberScrollState()
            if (fixed) {
                val step = with(density) { (preferred + 10.dp).roundToPx() }
                val space = with(density) { maxWidth.roundToPx() }
                LaunchedEffect(step, space) {
                    val center = options.indexOfFirst { it.first == selected } * step + step / 2
                    scroll.scrollTo((center - space / 2).coerceAtLeast(0))
                }
            }
            Row(Modifier.fillMaxWidth().then(if (fixed) Modifier.horizontalScroll(scroll) else Modifier).padding(horizontal = 16.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                options.forEach { (v, label) ->
                    Picture(label, v == selected, if (fixed) Modifier.width(preferred) else Modifier.weight(1f), height, { onSelect(v) }) { picture(v, v == selected) }
                }
            }
        }
    }

@Composable
internal fun Picture(label: String, on: Boolean, modifier: Modifier, height: Dp, onSelect: () -> Unit, picture: @Composable BoxScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    val edge by animateColorAsState(if (on) rx.accent else rx.strokeSubtle, moving(Motion.tint()), label = "picture")
    val ink by animateColorAsState(if (on) rx.content else rx.secondary, moving(Motion.tint()), label = "picture ink")
    Column(modifier.springy(source, 0.95f).selectable(on, source, null, role = Role.RadioButton) { if (!on) tap(false); onSelect() }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().height(height).border(if (on) 2.dp else 1.dp, edge, RoundedCornerShape(17.dp)).padding(if (on) 4.dp else 1.dp).clip(RoundedCornerShape(if (on) 13.dp else 16.dp)).background(rx.well),
            contentAlignment = Alignment.Center, content = picture,
        )
        Text(label, Modifier.padding(top = 7.dp).heightIn(min = 18.dp), style = MaterialTheme.typography.labelMedium, color = ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A line that explains, with an icon for what it's about. */
@Composable
internal fun Note(icon: ImageVector, text: String, modifier: Modifier = Modifier, tint: Color = rx.secondary) = Row(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
    Icon(icon, null, Modifier.padding(top = 1.dp).size(16.dp), tint = tint)
    Text(text, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
}

// ---- Things that change places ----

/** Rows of any height that change places by a handle. [row] puts the modifier it's given on that. */
@Composable
internal fun <T> ReorderColumn(items: List<T>, id: (T) -> String, name: (T) -> String, onChange: (List<T>) -> Unit, modifier: Modifier = Modifier, gap: Dp = 0.dp, row: @Composable (item: T, i: Int, handle: Modifier, lifted: Boolean) -> Unit) {
    var order by remember(items) { mutableStateOf(items) }
    val heights = remember { mutableStateMapOf<String, Int>() }
    var held by remember { mutableStateOf<String?>(null) }
    var pull by remember { mutableFloatStateOf(0f) }
    var landing by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val still = !animated()
    val feel = LocalFeel.current
    val space = with(LocalDensity.current) { gap.toPx() }
    val now by rememberUpdatedState(items)
    val change by rememberUpdatedState(onChange)
    // The held row goes the rest of the way by itself, and stays on top until it's there.
    fun letGo() {
        landing = scope.launch {
            if (!still) animate(pull, 0f, animationSpec = spring(0.72f, 600f)) { v, _ -> pull = v }
            pull = 0f
            held = null
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        var top = 0f
        order.forEachIndexed { i, item ->
            val key = id(item)
            val y = top
            top += (heights[key] ?: 0) + space
            key(key) {
                val on = held == key
                val at = animateFloatAsState(y, if (held == null || on) snap() else moving(Motion.settle()), label = "place")
                val lift = animateFloatAsState(if (on) 1f else 0f, moving(spring(0.7f, 600f)), label = "lift")
                val handle = Modifier.semantics {
                    contentDescription = "Reorder ${name(item)}"
                    customActions = listOf(-1 to "Move earlier", 1 to "Move later").filter { i + it.first in now.indices }.map { (by, label) ->
                        CustomAccessibilityAction(label) { change(now.toMutableList().apply { add(i + by, removeAt(i)) }); true }
                    }
                }.pointerInput(key) {
                    detectDragGestures({ landing?.cancel(); held = key; pull = 0f; feel(Feel.Lift) }, { letGo(); feel(Feel.Drop); if (order != now) change(order) }, { letGo(); order = now }) { e, d ->
                        e.consume()
                        pull += d.y
                        val from = order.indexOfFirst { id(it) == key }
                        val to = from + if (pull > 0) 1 else -1
                        val step = (order.getOrNull(to)?.let { heights[id(it)] } ?: return@detectDragGestures) + space
                        if (kotlin.math.abs(pull) > step * 0.55f) {
                            order = order.toMutableList().apply { add(to, removeAt(from)) }
                            pull -= if (to > from) step else -step
                            feel(Feel.Tick)
                        }
                    }
                }
                Box(
                    Modifier.zIndex(if (on) 1f else 0f).onSizeChanged { heights[key] = it.height }.graphicsLayer {
                        translationY = if (on) pull else at.value - y
                        val k = lift.value
                        scaleX = 1f + 0.02f * k
                        scaleY = scaleX
                    },
                ) { row(item, i, handle, on) }
            }
        }
    }
}

/** The mark for a row that can be dragged. */
@Composable
internal fun Grip(handle: Modifier) = Box(handle.size(44.dp), contentAlignment = Alignment.Center) { Icon(Glyphs.GripVertical, null, Modifier.size(18.dp), tint = rx.tertiary) }

/**
 * Keys on a board. One that's held comes loose, and the others make room for it. A tap does [onTap], which a screen
 * reader calls [verb].
 */
@Composable
internal fun <T> KeyBoard(items: List<T>, id: (T) -> String, name: (T) -> String, verb: String, onTap: (T) -> Unit, onChange: ((List<T>) -> Unit)?, modifier: Modifier = Modifier, cell: Dp = 76.dp, tall: Dp = 74.dp, face: @Composable (T, lifted: Boolean) -> Unit) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val columns = (maxWidth / cell).toInt().coerceAtLeast(2)
    val wide = maxWidth / columns
    val w = with(LocalDensity.current) { wide.toPx() }
    val h = with(LocalDensity.current) { tall.toPx() }
    var order by remember(items) { mutableStateOf(items) }
    var held by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var landing by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val still = !animated()
    val feel = LocalFeel.current
    val now by rememberUpdatedState(items)
    val change by rememberUpdatedState(onChange)
    val old = remember { items.map(id).toSet() }
    fun slot(i: Int) = Offset(i % columns * w, i / columns * h)
    fun letGo(to: Int) {
        landing = scope.launch {
            val from = finger
            if (!still) animate(0f, 1f, animationSpec = spring(0.72f, 520f)) { k, _ -> finger = from + (slot(to) - from) * k }
            held = null
        }
    }
    val rows = (order.size + columns - 1) / columns
    Box(Modifier.fillMaxWidth().then(if (still) Modifier else Modifier.animateContentSize(Motion.size())).height(tall * rows)) {
        order.forEachIndexed { i, item ->
            val key = id(item)
            key(key) {
                val on = held == key
                val at = animateOffsetAsState(slot(i), if (on) snap() else moving(spring(0.8f, 480f)), label = "place")
                val lift = animateFloatAsState(if (on) 1f else 0f, moving(spring(0.6f, 700f)), label = "lift")
                val source = remember { MutableInteractionSource() }
                val tapped by rememberUpdatedState { onTap(item) }
                Box(
                    Modifier.zIndex(if (on) 1f else 0f).graphicsLayer {
                        val p = if (on) finger else at.value
                        translationX = p.x
                        translationY = p.y
                        scaleX = 1f + 0.1f * lift.value
                        scaleY = scaleX
                    }.size(wide, tall).semantics {
                        contentDescription = name(item)
                        customActions = if (onChange == null) emptyList() else listOf(-1 to "Move earlier", 1 to "Move later").filter { i + it.first in now.indices }.map { (by, label) ->
                            CustomAccessibilityAction(label) { change?.invoke(now.toMutableList().apply { add(i + by, removeAt(i)) }); true }
                        }
                    }.clickable(source, null, onClickLabel = verb, role = Role.Button) { feel(Feel.Key); tapped() }.then(
                        if (onChange == null) Modifier else Modifier.pointerInput(key, columns, w) {
                            detectDragGesturesAfterLongPress(
                                { landing?.cancel(); finger = slot(order.indexOfFirst { id(it) == key }); held = key; feel(Feel.Lift) },
                                { feel(Feel.Drop); letGo(order.indexOfFirst { id(it) == key }); if (order != now) change?.invoke(order) }, { order = now; letGo(now.indexOfFirst { id(it) == key }) },
                            ) { e, d ->
                                e.consume()
                                finger += d
                                val to = ((finger.y / h).roundToInt().coerceAtLeast(0) * columns + (finger.x / w).roundToInt().coerceIn(0, columns - 1)).coerceIn(0, order.lastIndex)
                                val from = order.indexOfFirst { id(it) == key }
                                if (to != from) {
                                    order = order.toMutableList().apply { add(to, removeAt(from)) }
                                    feel(Feel.Tick)
                                }
                            }
                        },
                    ),
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.popIn(key !in old).springy(source, 0.9f)) { face(item, on) } }
            }
        }
    }
}

// ---- Unsaved changes ----

/** The way back from an editor, which asks first if there's something to lose. */
@Composable
internal fun rememberLeave(c: Controller, dirty: Boolean, title: String, text: String): () -> Unit {
    var going by remember { mutableStateOf<(() -> Unit)?>(null) }
    val beside = LocalBeside.current
    val guard = LocalGuard.current
    DisposableEffect(dirty, beside) {
        if (dirty && beside) guard.ask = { going = it }
        onDispose { if (beside) guard.ask = null }
    }
    BackHandler(dirty) { going = { c.back() } }
    going?.let { go -> RexDialog({ going = null }, title, text, Glyphs.Pencil, "Discard", danger = true, dismiss = "Keep editing", onConfirm = { going = null; go() }) }
    return { if (dirty) going = { c.back() } else c.back() }
}
