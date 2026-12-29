package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How the app moves. Things answer a finger at once and settle on a spring, what appears comes from where it was asked
 * for, and nothing goes on moving without a reason. All of it stops with Android's "Remove animations" and in Battery
 * Saver, through [animated].
 *
 * Whatever moves here changes a layer or a drawing and never the layout, and it has a layer only while it moves. A
 * screen at rest costs what it would without any of this.
 */
internal object Motion {
    /** From one place to another. */
    fun <T> settle() = spring<T>(0.86f, 420f)

    /** Something small that appears, with a little too much energy. */
    fun <T> pop() = spring<T>(0.68f, 680f)

    /** For what changes size. A bounce there would shake everything below it. */
    fun <T> size() = spring<T>(1f, 480f)

    /** A color or an opacity. */
    fun <T> tint() = tween<T>(180, easing = swift)
}

/** [spec], or no movement at all for someone who turned it off. */
@Composable
internal fun <T> moving(spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = if (animated()) spec else snap()

/** A light tap under the finger, if Haptic Feedback is on. A strong one marks a moment. */
internal val LocalTap = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

// ---- Layers that are only there while something moves ----

private abstract class MotionNode(var draw: GraphicsLayerScope.(Float) -> Unit) : Modifier.Node(), LayoutModifierNode {
    protected val at = Animatable(0f)
    protected var resting by mutableStateOf(true)
    private val layer: GraphicsLayerScope.() -> Unit = { draw(at.value) }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val p = measurable.measure(constraints)
        return layout(p.width, p.height) { if (resting) p.place(0, 0) else p.placeWithLayer(0, 0, layerBlock = layer) }
    }
}

private class PressNode(var source: InteractionSource, var on: Boolean, draw: GraphicsLayerScope.(Float) -> Unit) : MotionNode(draw) {
    private var watching: Job? = null

    override fun onAttach() = watch()

    fun watch() {
        watching?.cancel()
        resting = true
        if (!on || !isAttached) return
        watching = coroutineScope.launch {
            at.snapTo(0f)
            var down: Job? = null
            var up: Job? = null
            source.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> if (on) {
                        up?.cancel()
                        resting = false
                        down = launch { at.animateTo(1f, spring(0.9f, 1_400f)) }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> if (!resting) {
                        val going = down
                        up = launch {
                            // A quick tap is over before it shows, so it gets the time to be seen.
                            withTimeoutOrNull(58) { going?.join() }
                            at.animateTo(0f, spring(0.72f, 680f))
                            resting = true
                        }
                    }
                }
            }
        }
    }

    override fun onDetach() { resting = true }
}

private class PressElement(val source: InteractionSource, val on: Boolean, val key: Any?, val draw: GraphicsLayerScope.(Float) -> Unit) : ModifierNodeElement<PressNode>() {
    override fun create() = PressNode(source, on, draw)
    override fun update(node: PressNode) {
        node.draw = draw
        if (node.source !== source || node.on != on) {
            node.on = on
            node.source = source
            node.watch()
        }
    }
    // [key] says what the drawing depends on, since a lambda is a new one each time.
    override fun equals(other: Any?) = other is PressElement && other.source === source && other.on == on && other.key == key
    override fun hashCode() = source.hashCode() * 31 + key.hashCode()
    override fun InspectorInfo.inspectableProperties() { name = "pressed" }
}

/** Draws with how far something is pressed, from 0 to 1 and a little beyond as it springs back. [key] tells one drawing from another. */
@Composable
internal fun Modifier.pressed(source: InteractionSource, key: Any?, draw: GraphicsLayerScope.(Float) -> Unit): Modifier =
    this then PressElement(source, animated(), key, draw)

/** Gives way a little under a finger, and springs back. */
@Composable
fun Modifier.springy(source: InteractionSource, to: Float = 0.93f): Modifier = pressed(source, to) { k ->
    scaleX = 1f - (1f - to) * k
    scaleY = scaleX
}

/** Leans toward where a row leads while the row is pressed. */
@Composable
internal fun Modifier.leaning(source: InteractionSource): Modifier {
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    return pressed(source, rtl) { k -> translationX = 4.dp.toPx() * k * if (rtl) -1f else 1f }
}

private class PlayNode(var key: Any?, var spec: AnimationSpec<Float>, val first: Boolean, val after: Long, draw: GraphicsLayerScope.(Float) -> Unit) : MotionNode(draw) {
    private var playing: Job? = null

    override fun onAttach() { if (first) play() }

    fun play() {
        playing?.cancel()
        resting = false
        playing = coroutineScope.launch {
            at.snapTo(0f)
            if (after > 0) delay(after)
            at.animateTo(1f, spec)
            resting = true
        }
    }

    fun finish() {
        playing?.cancel()
        resting = true
    }

    override fun onDetach() = finish()
}

private class PlayElement(
    val key: Any?, val on: Boolean, val first: Boolean, val after: Long, val spec: AnimationSpec<Float>, val draw: GraphicsLayerScope.(Float) -> Unit,
) : ModifierNodeElement<PlayNode>() {
    override fun create() = PlayNode(key, spec, first && on, after, draw)
    override fun update(node: PlayNode) {
        node.draw = draw
        node.spec = spec
        if (!on) node.finish()
        if (node.key != key) { node.key = key; if (on && node.isAttached) node.play() }
    }
    override fun equals(other: Any?) = other is PlayElement && other.key == key && other.on == on
    override fun hashCode() = key.hashCode()
    override fun InspectorInfo.inspectableProperties() { name = "play" }
}

/**
 * Plays [draw] from 0 to 1 once each time [key] changes, unless [on] is false. It doesn't play when it first appears, so
 * that a list doesn't flicker as it scrolls. With [first] that's when it plays, [after] so many milliseconds.
 */
@Composable
internal fun Modifier.play(key: Any?, spec: AnimationSpec<Float>, on: Boolean = true, first: Boolean = false, after: Long = 0, draw: GraphicsLayerScope.(Float) -> Unit): Modifier =
    this then PlayElement(key, on && animated(), first, after, spec, draw)

private val popping: GraphicsLayerScope.(Float) -> Unit = { k -> scaleX = 0.6f + 0.4f * k; scaleY = scaleX; alpha = (k * 2.5f).coerceIn(0f, 1f) }

/** Something new in a place that was there before, such as another status. */
@Composable
internal fun Modifier.pop(key: Any?, on: Boolean = true): Modifier = play(key, Motion.pop(), on, draw = popping)

/** Something small that wasn't there before. */
@Composable
internal fun Modifier.popIn(on: Boolean = true): Modifier = play(Unit, Motion.pop(), on, first = true, draw = popping)

/** A no. */
@Composable
internal fun Modifier.shake(key: Any?, on: Boolean = key != null): Modifier = play(key, tween(380, easing = LinearEasing), on) { k -> translationX = 7.dp.toPx() * swing(k, 3f) }

/** Rings like a bell that someone touched. */
@Composable
internal fun Modifier.ring(key: Any?, on: Boolean = true, first: Boolean = false): Modifier = play(key, tween(720, easing = LinearEasing), on, first) { k -> rotationZ = 17f * swing(k, 3f) }

/** Shuts for a moment, as an eye does. */
@Composable
internal fun Modifier.blink(key: Any?): Modifier = play(key, tween(260, easing = FastOutSlowInEasing)) { k -> scaleY = 0.12f + 0.88f * abs(1f - 2f * k) }

private fun swing(k: Float, times: Float) = sin(k * times * 2 * PI.toFloat()) * (1f - k) * (1f - k)

/** Comes up into place a little after the one above it. */
@Composable
internal fun Modifier.arrive(i: Int): Modifier = if (i !in 0..9) this else play(Unit, tween(240, easing = swift), first = true, after = minOf(i, 5) * 18L) { k ->
    alpha = k
    translationY = (1f - k) * 12.dp.toPx()
}

/** Counts the parts of a page as they first appear. What comes later, such as after a tap, doesn't join in. */
internal class Cascade {
    private var since = 0L
    private var next = 0

    fun take(): Int {
        val now = android.os.SystemClock.uptimeMillis()
        if (since == 0L) since = now
        return if (now - since < 150) next++ else -1
    }
}

/** Set on a page that someone goes forward to. On the way back it's a page they know, and it's simply there. */
internal val LocalCascade = compositionLocalOf<Cascade?> { null }

@Composable
internal fun Modifier.cascade(): Modifier {
    val c = LocalCascade.current ?: return this
    return arrive(remember(c) { c.take() })
}

// ---- One thing in place of another ----

/** Gives way to the next [value] in the same place. Only one of them is ever there, so it suits what changes often. */
@Composable
internal fun <T> Swap(value: T, modifier: Modifier = Modifier, from: Float = 0.8f, turn: Float = 0f, content: @Composable (T) -> Unit) {
    var shown by remember { mutableStateOf(value) }
    val k = remember { Animatable(1f) }
    val moving = animated()
    LaunchedEffect(value, moving) {
        if (value != shown && moving) k.animateTo(0f, tween(45))
        shown = value
        if (moving) k.animateTo(1f, spring(0.6f, 700f)) else k.snapTo(1f)
    }
    androidx.compose.foundation.layout.Box(
        modifier.graphicsLayer {
            val v = k.value
            scaleX = from + (1f - from) * v
            scaleY = scaleX
            rotationZ = turn * (v - 1f)
            alpha = v.coerceIn(0f, 1f)
        }, propagateMinConstraints = true,
    ) { content(shown) }
}

@Composable
internal fun SwapIcon(icon: ImageVector, tint: Color, modifier: Modifier = Modifier) = Swap(icon, modifier, 0.4f, 45f) { Icon(it, null, tint = tint) }

/** A count that rolls the way it changes. */
@Composable
internal fun Rolling(text: String, order: Int, modifier: Modifier = Modifier, content: @Composable (String) -> Unit) {
    val moving = animated()
    AnimatedContent(
        text to order, modifier, contentAlignment = Alignment.CenterEnd, label = "count",
        // A total that grows while a search goes on just changes.
        contentKey = { it.second },
        transitionSpec = {
            val d = if (targetState.second >= initialState.second) 1 else -1
            if (!moving) EnterTransition.None togetherWith ExitTransition.None
            else (slideInVertically(tween(200, easing = swift)) { it * d / 2 } + fadeIn(tween(160))) togetherWith (slideOutVertically(tween(160)) { -it * d / 2 } + fadeOut(tween(90))) using SizeTransform(clip = false) { _, _ -> snap() }
        },
    ) { content(it.first) }
}

/** Rows that depend on the one above them. */
@Composable
internal fun Reveal(on: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val moving = animated()
    AnimatedVisibility(
        on, modifier, label = "reveal",
        enter = if (moving) expandVertically(Motion.size(), Alignment.Top) + fadeIn(tween(200, 50)) else EnterTransition.None,
        exit = if (moving) shrinkVertically(Motion.size(), Alignment.Top) + fadeOut(tween(110)) else ExitTransition.None,
    ) { Column(content = content) }
}

/** Reveals something that's there or not, and keeps it readable while it leaves. */
@Composable
internal fun <T : Any> RevealOf(value: T?, modifier: Modifier = Modifier, content: @Composable ColumnScope.(T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    Reveal(value != null, modifier) { last?.let { content(it) } }
}

/** A check mark that writes itself. */
@Composable
internal fun Tick(on: Boolean, size: Dp = 19.dp, color: Color = rx.accent, modifier: Modifier = Modifier) {
    val k = animateFloatAsState(if (on) 1f else 0f, moving(tween(if (on) 260 else 90, easing = swift)), label = "tick")
    Canvas(modifier.size(size).then(if (on) Modifier.semantics { contentDescription = "Selected" } else Modifier)) {
        val v = k.value
        if (v <= 0f) return@Canvas
        val u = this.size.width / 24f
        val stroke = 1.9f * u
        val start = Offset(4f * u, 12f * u)
        val turn = Offset(9f * u, 17f * u)
        val end = Offset(20f * u, 6f * u)
        // The short stroke is about a third of the way.
        val down = (v / 0.32f).coerceAtMost(1f)
        val up = ((v - 0.32f) / 0.68f).coerceAtLeast(0f)
        drawLine(color, start, start + (turn - start) * down, stroke, StrokeCap.Round)
        if (up > 0f) drawLine(color, turn, turn + (end - turn) * up, stroke, StrokeCap.Round)
    }
}

/**
 * Two edges that go to the same place, one ahead of the other, so that what's between them stretches on the way.
 * They're read while drawing.
 */
internal class Slide(private val fast: State<Float>, private val slow: State<Float>) {
    val start get() = minOf(fast.value, slow.value)
    val end get() = maxOf(fast.value, slow.value)
}

@Composable
internal fun rememberSlide(to: Float): Slide {
    val fast = animateFloatAsState(to, moving(spring(0.88f, 900f)), label = "ahead")
    val slow = animateFloatAsState(to, moving(spring(0.95f, 420f)), label = "behind")
    return remember { Slide(fast, slow) }
}
