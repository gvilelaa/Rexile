package dev.rexile.ui

import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The one dinosaur of the setup. It isn't a part of any step: a step can have a nest for it, and it goes there. Without
 * one it sits on the line that shows how far along someone is.
 */
@Stable
internal class Guide(private val s: Setup, intro: Boolean) {
    val petting = Petting()
    var look by mutableStateOf(Offset.Zero)

    /** What a step wants it to feel and to look at. Only the one on screen has a say. */
    private val moods = mutableStateMapOf<SetupStep, Pair<Mood, Offset>>()

    /** Where the nests are. One that's gone keeps its place here, because the dinosaur leaves from it. */
    private val nests = mutableStateMapOf<SetupStep, Rect>()
    private val made = mutableStateMapOf<SetupStep, Unit>()
    internal var room: LayoutCoordinates? = null

    /** The line that shows how far along someone is, and the share of it that's done. It sits there when nothing else is asked of it. */
    var line by mutableStateOf(Rect.Zero)
    var along by mutableStateOf({ 0f })
    private val seat get() = if (line == Rect.Zero) line else {
        val side = line.height * SEAT
        Rect(Offset(line.left + line.width * along() - side * 0.44f, line.center.y - side * 1.02f), Size(side, side))
    }

    /** How bright the sky behind it is, from 0 to 1. */
    var sky by mutableFloatStateOf(0f)
    var signal by mutableStateOf<(() -> Float)?>(null)

    val mood get() = moods[s.step]?.first ?: Mood.Calm
    val gaze get() = if (look != Offset.Zero) look else moods[s.step]?.second ?: Offset.Zero

    /** The step whose nest it should be in, and the one it's in or on its way to. */
    val wanted get() = s.step.takeIf { it in made }
    internal var home by mutableStateOf<SetupStep?>(null)

    /** On its way from somewhere to its home. */
    internal val trip = Animatable(if (intro) 0f else 1f)
    internal var from = Rect.Zero
    internal var high = 0f
    internal val rings = Animatable(1f)
    internal val goal get() = home?.let { nests[it] } ?: seat
    val now: Rect get() = trip.value.let { if (it == 1f || from == Rect.Zero) goal else lerp(from, goal, it) }

    fun feel(step: SetupStep, mood: Mood, look: Offset) { moods[step] = mood to look }
    fun nest(step: SetupStep, at: Rect?) { if (at != null) { nests[step] = at; made[step] = Unit } else made.remove(step) }

    /** Two rings go out from its antennae. */
    suspend fun call() { rings.snapTo(0f); rings.animateTo(1f, tween(900, easing = LinearOutSlowInEasing)) }
}

internal val LocalGuide = staticCompositionLocalOf<Guide?> { null }

/** A place for the dinosaur in [step]. */
@Composable
internal fun Modifier.nest(step: SetupStep): Modifier {
    val g = LocalGuide.current ?: return this
    DisposableEffect(g) { onDispose { g.nest(step, null) } }
    return onGloballyPositioned { c ->
        val room = g.room?.takeIf { it.isAttached } ?: return@onGloballyPositioned
        // The companion lives above the page. Send it back to the progress line before
        // its scrolling placeholder can carry it across the title bar or a button.
        val clipped = step != SetupStep.Welcome && c.boundsInWindow().height < c.size.height * 0.92f
        g.nest(step, if (clipped) null else Rect(room.localPositionOf(c, Offset.Zero), c.size.toSize()))
    }
}

@Composable
internal fun Feels(step: SetupStep, mood: Mood, look: Offset = Offset.Zero) {
    val g = LocalGuide.current ?: return
    SideEffect { g.feel(step, mood, look) }
}

/** Draws the dinosaur where it is or on the way there. In a new app it comes from the splash screen, where the system had it. */
@Composable
internal fun Companion(g: Guide, intro: Boolean, room: IntSize, modifier: Modifier = Modifier) {
    val moving = animated()
    val density = androidx.compose.ui.platform.LocalDensity.current
    var landed by remember { mutableStateOf(!intro) }
    val glow = remember { Animatable(0f) }
    val splash = with(density) { SPLASH_ICON.dp.toPx() }
    LaunchedEffect(g.wanted, moving) {
        val to = g.wanted
        g.rings.snapTo(1f)
        if (!moving) {
            g.home = to
            g.trip.snapTo(1f)
            glow.snapTo(0f)
            landed = true
            return@LaunchedEffect
        }
        if (!landed) {
            // Held where the system had it until frames come evenly, and then up to its place in the first step.
            if (to == null) return@LaunchedEffect
            g.home = to
            launch { glow.animateTo(1f, tween(140)) }
            steady()
            g.from = middle(room, splash)
            landed = true
            launch { g.petting.bounce.hop(0.05f) }
            launch { delay(330); g.call() }
            launch { delay(700); glow.animateTo(0f, tween(700)) }
            g.trip.animateTo(1f, spring(0.72f, 190f))
        } else if (to != g.home) {
            val from = g.now
            if (glow.value > 0f) launch { glow.animateTo(0f) }
            // The seat is known a frame later than the first step.
            if (from.width == 0f) { g.home = to; return@LaunchedEffect }
            g.from = from
            g.trip.snapTo(0f)
            g.home = to
            g.high = 30f
            launch { g.petting.bounce.flick(apart = 300f, aside = if (g.goal.left > from.left) -160f else 160f) }
            g.trip.animateTo(1f, spring(0.76f, 210f))
        } else if (g.trip.value != 1f) {
            // Stopped halfway, which happens when the screen is made anew just then.
            g.trip.animateTo(1f, spring(0.76f, 210f))
        }
    }
    val ring = if (rx.isDark) Color.White else rx.accent
    Mascot(
        BASE.dp,
        modifier.clearAndSetSemantics {}.graphicsLayer {
            val r = if (landed) g.now else middle(room, splash)
            alpha = if (r.width == 0f) 0f else 1f
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = r.width / size.width
            scaleY = scaleX
            translationX = r.left
            // It goes in an arc rather than straight, and higher the further it is.
            translationY = r.top - sin(g.trip.value.coerceIn(0f, 1f) * PI.toFloat()) * g.high.dp.toPx()
        }.petted(g.petting).drawBehind {
            val k = g.rings.value
            if (k < 1f) feelerTips.forEach { t -> repeat(2) { i ->
                val v = (k * 1.5f - i * 0.28f).coerceIn(0f, 1f)
                if (v > 0f && v < 1f) drawCircle(ring, size.width * (0.05f + 0.3f * v), Offset(t.x * size.width, t.y * size.width), alpha = 0.5f * (1f - v), style = Stroke(size.width * 0.012f))
            } }
        },
        lively = landed, mood = if (g.petting.happy) Mood.Happy else g.mood, look = g.gaze, bounce = g.petting.bounce,
        zoom = { g.now.width / with(density) { BASE.dp.toPx() } }, signal = { maxOf(glow.value, g.signal?.invoke() ?: 0f) },
    )
}

private const val BASE = 120

/** Its size on the line, which is 8 dp high. */
private const val SEAT = 4.5f

/** Where the system's splash screen has its icon. */
private fun middle(room: IntSize, side: Float) = Rect(Offset((room.width - side) / 2, (room.height - side) / 2), Size(side, side))
