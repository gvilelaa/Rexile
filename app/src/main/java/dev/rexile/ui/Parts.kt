package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.rexile.core.ActivityState
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---- Sheets and dialogs ----

/** Slides the sheet around it away, and then runs what was chosen on it. */
internal val LocalSheet = compositionLocalOf<(() -> Unit) -> Unit> { { it() } }

/**
 * A sheet from the foot of the screen. It has one kind of head everywhere: what it is, a line on what for, and on the
 * other side a way out. On a tablet it stays as wide as a thumb's reach.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RexSheet(
    onClose: () -> Unit, title: String? = null, subtitle: String? = null, lead: @Composable (() -> Unit)? = null, container: Color = rx.raised, scroll: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val hide: (() -> Unit) -> Unit = { then -> scope.launch { state.hide() }.invokeOnCompletion { stopped -> if (stopped == null) { onClose(); then() } } }
    ModalBottomSheet(
        onClose, sheetState = state, sheetMaxWidth = 620.dp, shape = Sheet, containerColor = container, contentColor = rx.content, tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = if (rx.isDark) 0.55f else 0.32f), dragHandle = null,
    ) { CompositionLocalProvider(LocalSheet provides hide) { Column(Modifier.fillMaxWidth()) {
        Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 9.dp, bottom = if (title == null) 4.dp else 9.dp).size(36.dp, 4.dp).clip(CircleShape).background(rx.stroke))
        if (title != null) Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (lead != null) Box(Modifier.padding(end = 14.dp)) { lead() }
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) Text(subtitle, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
            }
            actions()
            IconTap(Glyphs.Close, "Close", { hide {} }, tint = rx.secondary, size = 18.dp)
        }
        Column(Modifier.fillMaxWidth().then(if (scroll) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = 18.dp).padding(bottom = 14.dp).navigationBarsPadding(), content = content)
    } } }
}

/** Takes taps where there's nothing to press. Unlike something clickable, it isn't a button without a name to a screen reader. */
@Composable
internal fun Modifier.taps(onTap: () -> Unit = {}): Modifier {
    val act by rememberUpdatedState(onTap)
    return pointerInput(Unit) { detectTapGestures { act() } }
}

/** A question in the middle of the screen. The main answer is a solid button, and a dangerous one is red. */
@Composable
internal fun RexDialog(
    onClose: () -> Unit, title: String, text: String? = null, icon: ImageVector? = null, confirm: String? = null, danger: Boolean = false, enabled: Boolean = true, dismiss: String? = "Cancel",
    onDismiss: () -> Unit = onClose, onConfirm: () -> Unit = {}, content: @Composable (ColumnScope.() -> Unit)? = null,
) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    // Keep actions reachable even when the keyboard leaves only a strip of the window.
    val scroll = rememberScrollState()
    BoxWithConstraints(
        Modifier.fillMaxSize().taps(onClose).safeDrawingPadding().imePadding().padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val tight = maxHeight < 360.dp * LocalDensity.current.fontScale
        val stack = minOf(maxWidth, 420.dp) < 310.dp * LocalDensity.current.fontScale ||
            maxOf(confirm.orEmpty().length, dismiss.orEmpty().length) > 15
        Floating(
            Modifier.play(Unit, spring(0.84f, 600f), first = true) { k -> scaleX = 0.94f + 0.06f * k; scaleY = scaleX; alpha = (k * 1.8f).coerceIn(0f, 1f) }
                .widthIn(max = 420.dp).fillMaxWidth().taps(),
            RoundedCornerShape(30.dp), elevation = 24.dp,
        ) {
            Column(Modifier.then(if (tight) Modifier.verticalScroll(scroll) else Modifier)
                .padding(horizontal = 20.dp).padding(top = if (tight) 14.dp else 24.dp, bottom = 18.dp)) {
                if (icon != null && !tight) Box(Modifier.padding(bottom = 14.dp).size(46.dp).clip(CircleShape).background(if (danger) rx.dangerSoft else rx.accentSoft), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.popIn().size(21.dp), tint = if (danger) rx.danger else rx.accent)
                }
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Column(if (tight) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    if (text != null) Text(text, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                    if (content != null) { Spacer(Modifier.height(if (tight) 10.dp else 16.dp)); content() }
                }
                if (confirm != null || dismiss != null) {
                    val actions = Modifier.fillMaxWidth().padding(top = if (tight) 12.dp else 22.dp)
                    if (stack) Column(actions, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (confirm != null) BigButton(confirm, onConfirm, Modifier.fillMaxWidth(), danger = danger, enabled = enabled, height = 48.dp)
                        if (dismiss != null) BigButton(dismiss, onDismiss, Modifier.fillMaxWidth(), main = false, height = 48.dp)
                    } else Row(actions, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (dismiss != null) BigButton(dismiss, onDismiss, Modifier.weight(1f), main = false, height = 48.dp)
                        if (confirm != null) BigButton(confirm, onConfirm, Modifier.weight(1f), danger = danger, enabled = enabled, height = 48.dp)
                    }
                }
            }
        }
    }
}

// ---- Fields ----

/** A line to type on. Its name moves out of the way of what's typed, and an error shakes it once and says why under it. */
@Composable
internal fun RexField(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "", error: String? = null, secret: Boolean = false, lines: Int = 1, mono: Boolean = false, icon: ImageVector? = null,
    keyboard: KeyboardType = KeyboardType.Text, action: ImeAction = ImeAction.Default, onAction: () -> Unit = {}, focus: FocusRequester? = null, capitals: KeyboardCapitalization = KeyboardCapitalization.None,
    container: Color = rx.card, whole: Boolean = false, trailing: @Composable (() -> Unit)? = null,
) {
    // The cursor starts after what's there. With [whole] all of it is marked, to be typed over.
    var typed by remember { mutableStateOf(TextFieldValue(value, if (whole) TextRange(0, value.length) else TextRange(value.length))) }
    val shownText = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    var shown by remember { mutableStateOf(false) }
    val up = animateFloatAsState(if (focused || value.isNotEmpty() || hint.isNotEmpty() && lines > 1) 1f else 0f, moving(spring(0.86f, 620f)), label = "label")
    val edge by animateColorAsState(if (error != null) rx.danger else if (focused) rx.accent else rx.strokeSubtle, moving(Motion.tint()), label = "edge")
    val thick by animateFloatAsState(if (focused || error != null) 1.6f else 1f, moving(Motion.tint()), label = "edge width")
    val shape = RoundedCornerShape(18.dp)
    val ink = if (error != null) rx.danger else if (focused) rx.accent else rx.secondary
    val labelStyle = MaterialTheme.typography.labelMedium
    val labelHeight = with(LocalDensity.current) { labelStyle.lineHeight.toDp() }
    val labelScale = if (LocalDensity.current.fontScale > 1.2f) 1.12f else 1.28f
    Column(modifier.fillMaxWidth().shake(error)) {
        BasicTextField(
            shownText, { typed = it; if (it.text != value) onChange(it.text) }, Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier).semantics { contentDescription = label; if (error != null) error(error) },
            singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 8, interactionSource = source, cursorBrush = SolidColor(rx.accent),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content, fontFamily = if (mono) LocalMono.current else MaterialTheme.typography.bodyLarge.fontFamily),
            visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(capitals, autoCorrectEnabled = false, keyboardType = if (secret) KeyboardType.Password else keyboard, imeAction = action),
            keyboardActions = KeyboardActions { onAction(); if (action == ImeAction.Default || action == ImeAction.Done) defaultKeyboardAction(ImeAction.Done) },
            decorationBox = { inner ->
                Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).clip(shape).background(container).border(thick.dp, edge, shape).padding(start = 16.dp, end = if (secret || trailing != null) 4.dp else 16.dp), verticalAlignment = if (lines == 1) Alignment.CenterVertically else Alignment.Top) {
                    if (icon != null) Icon(icon, null, Modifier.padding(end = 13.dp).then(if (lines > 1) Modifier.padding(top = 19.dp) else Modifier).size(19.dp), tint = ink)
                    Box(Modifier.weight(1f).padding(top = 9.dp + labelHeight, bottom = 9.dp)) {
                        // It has the size of the small label, and is drawn larger while it stands in for the text.
                        Text(
                            label, Modifier.graphicsLayer {
                                val k = up.value
                                transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                                scaleX = 1f + (labelScale - 1f) * (1f - k)
                                scaleY = scaleX
                                translationY = -labelHeight.toPx() * (0.36f + 0.64f * k)
                            }.clearAndSetSemantics {}, style = labelStyle, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (value.isEmpty() && hint.isNotEmpty()) Text(hint, Modifier.graphicsLayer { alpha = (up.value * 2 - 1).coerceIn(0f, 1f) }.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyLarge, color = rx.tertiary, maxLines = lines, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                    if (secret) IconTap(if (shown) Glyphs.EyeOff else Glyphs.Eye, if (shown) "Hide what’s typed" else "Show what’s typed", { shown = !shown }, size = 18.dp)
                    trailing?.invoke()
                }
            },
        )
        RevealOf(error) { Text(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall, color = rx.danger) }
    }
}

/** Where someone types to find something. It has the cross only once there's something to clear. */
@Composable
internal fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, focus: FocusRequester? = null, container: Color = rx.card, onAction: () -> Unit = {}) = BasicTextField(
    value, onChange, modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier).semantics { contentDescription = hint }, singleLine = true, cursorBrush = SolidColor(rx.accent),
    textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), keyboardActions = KeyboardActions { onAction(); defaultKeyboardAction(ImeAction.Done) },
    decorationBox = { inner ->
        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(CircleShape).background(container).padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Search, null, Modifier.size(18.dp), tint = rx.secondary)
            Box(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, Modifier.clearAndSetSemantics {}, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
            if (value.isNotEmpty()) IconTap(Glyphs.Close, "Clear", { onChange("") }, Modifier.popIn(), size = 16.dp, reach = 42.dp)
        }
    },
)

// ---- Sliders and progress ----

/**
 * A thick track that fills under the thumb. It takes a tap anywhere, each stop can be felt, and the fill squeezes a
 * little at either end when someone pulls past it.
 */
@Composable
internal fun RexSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, steps: Int = 0, label: String = "", say: (Float) -> String = { "$it" }, onDone: () -> Unit = {}) {
    val feel = LocalFeel.current
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val now by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    var held by remember { mutableStateOf(false) }
    val span = range.endInclusive - range.start
    fun share(v: Float) = ((v - range.start) / span).coerceIn(0f, 1f)
    fun at(k: Float): Float {
        val s = if (steps > 0) (k * (steps + 1)).roundToInt() / (steps + 1f) else k
        return range.start + span * s.coerceIn(0f, 1f)
    }
    val fill = animateFloatAsState(share(value), if (held && steps == 0) snap() else moving(spring(0.9f, 1_400f)), label = "slider")
    val press = animateFloatAsState(if (held) 1f else 0f, moving(spring(0.7f, 700f)), label = "held")
    val track = rx.pressed
    val on = rx.accent
    val grip = rx.onAccent
    val dots = rx.tertiary
    Canvas(
        modifier.fillMaxWidth().height(44.dp).semantics(mergeDescendants = true) {
            contentDescription = label
            stateDescription = say(value)
            progressBarRangeInfo = ProgressBarRangeInfo(value, range, steps)
            setProgress { v -> change(at(share(v))); done(); true }
        }.pointerInput(range, steps, rtl) {
            val inset = 14.dp.toPx()
            fun to(x: Float) {
                val k = ((if (rtl) size.width - x else x) - inset) / (size.width - inset * 2)
                val v = at(k)
                if (v == now) return
                // A slider without stops, or with too many to tell apart, stays quiet.
                if (steps in 1..60 || k <= 0f || k >= 1f) feel(Feel.Tick)
                change(v)
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume() }
                if (drag == null) {
                    // Lifted in place, and not taken by the page to scroll.
                    if (currentEvent.changes.all { !it.pressed && !it.isConsumed }) { to(down.position.x); done() }
                    return@awaitEachGesture
                }
                held = true
                try {
                    to(drag.position.x)
                    horizontalDrag(drag.id) { if (it.positionChange() != Offset.Zero) it.consume(); to(it.position.x) }
                } finally {
                    held = false
                    done()
                }
            }
        },
    ) {
        val tall = (16 + 8 * press.value).dp.toPx()
        val top = (size.height - tall) / 2
        val round = CornerRadius(tall / 2)
        val inset = 14.dp.toPx()
        val x = inset + (size.width - inset * 2) * fill.value
        drawRoundRect(track, Offset(0f, top), Size(size.width, tall), round)
        if (steps in 1..14) repeat(steps + 2) { i ->
            val dot = inset + (size.width - inset * 2) * i / (steps + 1f)
            if (dot > x + tall) drawCircle(dots, 1.5.dp.toPx(), Offset(if (rtl) size.width - dot else dot, center.y), alpha = 0.7f)
        }
        val wide = x + inset
        drawRoundRect(on, Offset(if (rtl) size.width - wide else 0f, top), Size(wide, tall), round)
        drawCircle(grip, (4.5f + 3f * press.value).dp.toPx(), Offset(if (rtl) size.width - x else x, center.y))
    }
}

/** How far something is. [at] may arrive in lumps, and the line goes evenly. Null means that nobody knows. */
@Composable
internal fun ProgressLine(at: Float?, modifier: Modifier = Modifier, color: Color = rx.accent, track: Color = rx.pressed, height: Dp = 5.dp) {
    val k = animateFloatAsState(at ?: 0f, if (at == 0f) snap() else moving(tween(320, easing = LinearOutSlowInEasing)), label = "progress")
    var time by remember { mutableLongStateOf(0L) }
    if (at == null && animated()) Ticks(32) { time = it }
    Canvas(modifier.fillMaxWidth().height(height).semantics { progressBarRangeInfo = if (at == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(at, 0f..1f) }) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = round)
        if (at != null) { if (k.value > 0f) drawRoundRect(color, size = Size((size.width * k.value).coerceAtLeast(size.height), size.height), cornerRadius = round) }
        else {
            val run = (time % 1_400L) / 1_400f
            val from = (run * 1.35f - 0.35f).coerceAtLeast(0f) * size.width
            val to = (run * 1.35f).coerceAtMost(1f) * size.width
            drawRoundRect(color, Offset(from, 0f), Size((to - from).coerceAtLeast(size.height), size.height), round)
        }
    }
}

// ---- States ----

/** What a program is doing, as a small mark. It moves only for as long as the program works. */
@Composable
internal fun StatusMark(state: ActivityState, modifier: Modifier = Modifier, progress: Int? = null, size: Dp = 20.dp) {
    val tone = when (state) {
        ActivityState.Blocked -> rx.warning
        ActivityState.Error -> rx.danger
        ActivityState.Working -> rx.accent
        ActivityState.Done -> rx.success
        ActivityState.Idle -> rx.tertiary
    }
    val word = when (state) {
        ActivityState.Blocked -> "Needs you"
        ActivityState.Error -> "Failed"
        ActivityState.Working -> if (progress != null) "Working, $progress%" else "Working"
        ActivityState.Done -> "Done"
        ActivityState.Idle -> "Idle"
    }
    Box(modifier.size(size).semantics { contentDescription = word }, contentAlignment = Alignment.Center) {
        when (state) {
            ActivityState.Working -> {
                if (progress != null) {
                    val k = animateFloatAsState(progress / 100f, moving(tween(320)), label = "progress")
                    val rest = rx.pressed
                    Canvas(Modifier.fillMaxSize().padding(1.5.dp)) {
                        val w = 2.4.dp.toPx()
                        drawCircle(rest, (this.size.minDimension - w) / 2, style = Stroke(w))
                        drawArc(tone, -90f, 360f * k.value, false, Offset(w / 2, w / 2), Size(this.size.width - w, this.size.height - w), style = Stroke(w, cap = StrokeCap.Round))
                    }
                } else Orbit(tone, Modifier.fillMaxSize().padding(1.dp))
            }
            ActivityState.Idle -> Box(Modifier.size(size * 0.3f).clip(CircleShape).background(tone))
            else -> Box(Modifier.pop(state).fillMaxSize().clip(CircleShape).background(tone.copy(alpha = if (rx.isDark) 0.2f else 0.15f)), contentAlignment = Alignment.Center) {
                Icon(if (state == ActivityState.Done) Glyphs.Check else if (state == ActivityState.Error) Glyphs.Close else Glyphs.Hand, null, Modifier.size(size * 0.62f), tint = tone)
            }
        }
    }
}

/** Dots that light up one after another around a circle. An agent can work for hours, so they go in small steps. */
@Composable
private fun Orbit(color: Color, modifier: Modifier) {
    var time by remember { mutableLongStateOf(0L) }
    val moving = animated()
    if (moving) Ticks(80) { time = it }
    Canvas(modifier) {
        val n = 8
        val r = size.minDimension / 2
        repeat(n) { i ->
            val a = i * 2 * Math.PI.toFloat() / n
            val behind = if (moving) (((time % 960L) / 960f * n - i).mod(n.toFloat())) / n else 0.4f
            drawCircle(color, r * 0.17f, center + Offset(kotlin.math.sin(a), -kotlin.math.cos(a)) * (r * 0.8f), alpha = 1f - 0.82f * behind)
        }
    }
}

/** Holds the place of something that's still on its way, with a light that passes over it. */
@Composable
internal fun Skeleton(modifier: Modifier = Modifier, corner: Dp = 8.dp) {
    var time by remember { mutableLongStateOf(0L) }
    if (animated()) Ticks(48) { time = it }
    val base = rx.control
    val light = rx.pressed
    Box(modifier.clip(RoundedCornerShape(corner)).drawBehind {
        drawRect(base)
        val wide = size.width.coerceAtLeast(120.dp.toPx())
        val x = ((time % 1_600L) / 1_600f * 2.4f - 0.7f) * wide
        drawRect(Brush.linearGradient(listOf(base, light, base), Offset(x - wide * 0.35f, 0f), Offset(x + wide * 0.35f, size.height)))
    })
}

/** What a place says while there's nothing in it, and what to do about that. */
@Composable
internal fun EmptyState(title: String, text: String? = null, modifier: Modifier = Modifier, mood: Mood = Mood.Calm, size: Dp = 108.dp, action: @Composable (ColumnScope.() -> Unit)? = null) = Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    if (mood == Mood.Asleep) Mascot(size, Modifier.arrive(0), mood = mood) else Pet(size, Modifier.arrive(0))
    Text(title, Modifier.arrive(1).padding(top = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (text != null) Text(text, Modifier.arrive(2).padding(top = 5.dp).widthIn(max = 320.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, textAlign = TextAlign.Center)
    if (action != null) Column(Modifier.arrive(3).padding(top = 18.dp), horizontalAlignment = Alignment.CenterHorizontally, content = action)
}

/** An icon in a round patch of its own color, for the head of a sheet or a card. */
@Composable
internal fun Badge(icon: ImageVector, tint: Color = rx.accent, back: Color = rx.accentSoft, size: Dp = 40.dp) =
    Box(Modifier.size(size).clip(CircleShape).background(back), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(size * 0.46f), tint = tint) }

/** Whether someone has keys to press. Without them, the shortcuts next to the names of commands say nothing. */
@Composable
internal fun hasKeyboard(): Boolean = LocalConfiguration.current.run { keyboard == android.content.res.Configuration.KEYBOARD_QWERTY && hardKeyboardHidden != android.content.res.Configuration.HARDKEYBOARDHIDDEN_YES }

/**
 * [hasKeyboard], and for a moment after it goes. A wireless one can come and go a few times while it connects. It counts
 * at once when it comes, because Android closes the keyboard on the screen then, and both make one change.
 */
@Composable
internal fun hasSettledKeyboard(): Boolean {
    val now = hasKeyboard()
    var lasting by remember { mutableStateOf(now) }
    LaunchedEffect(now) {
        if (!now) delay(500)
        lasting = now
    }
    return now || lasting
}

/** A soft light that breathes twice around something that has just come to need an answer, and then rests. */
@Composable
internal fun Modifier.glow(key: Any?, color: Color, corner: Dp): Modifier {
    val k = remember { Animatable(0f) }
    if (animated() && key != null) LaunchedEffect(key) { repeat(2) { k.snapTo(0f); k.animateTo(1f, tween(1_300, easing = LinearOutSlowInEasing)) }; k.snapTo(0f) }
    return drawWithCache {
        onDrawBehind {
            val v = k.value
            if (v <= 0f || v >= 1f) return@onDrawBehind
            val out = 9.dp.toPx() * v
            drawRoundRect(color.copy(alpha = 0.5f * (1f - v)), Offset(-out, -out), Size(size.width + out * 2, size.height + out * 2), CornerRadius(corner.toPx() + out), Stroke(2.dp.toPx()))
        }
    }
}
