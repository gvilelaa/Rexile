package dev.rexile.ui

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import dev.rexile.R
import java.lang.ref.SoftReference
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** [Curious] is for something that's going on, and [Worried] for something that went wrong. */
enum class Mood { Calm, Happy, Asleep, Curious, Worried }

// Where things are on the picture, which is 639 by 640.
private const val ART = 640f
private val whole = IntSize(639, 640)
private val lidsAt = Offset(285f, 150f)
private val eyes = listOf(Offset(323.8f, 224f) to Size(35.6f, 78f), Offset(415f, 206f) to Size(34f, 76f))
private val white = listOf(Color(0xFFFFFCE0), Color(0xFFFCE6C6))
private val gray = listOf(Color(0xFFF2F2F2), Color(0xFFDDDDDD))
private val colorless = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/** An antenna turns around [root], and has its light at [tip]. Its picture goes on a little under the head. */
private class Feeler(val at: Offset, val root: Offset, val tip: Offset, val side: Float)

internal val feelerTips = listOf(Offset(200f, 33f) / ART, Offset(444.5f, 31.5f) / ART)
private val feelers = listOf(Feeler(Offset(162f, 0f), Offset(250f, 118f), Offset(200f, 33f), -1f), Feeler(Offset(382f, 0f), Offset(405f, 110f), Offset(444.5f, 31.5f), 1f))

/** What's above the head's outline where the antennae stand. The picture is drawn without it while they move by themselves. */
private val above = Path().apply {
    fun shape(vararg p: Float) { moveTo(p[0], p[1]); for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1]); close() }
    shape(150f, 0f, 285f, 0f, 270f, 99.3f, 263f, 102.4f, 246f, 110.6f, 230f, 119.4f, 222f, 124f, 205f, 95f, 150f, 80f)
    shape(375f, 0f, 490f, 0f, 490f, 75f, 432f, 112.5f, 424f, 110.2f, 408f, 103.6f, 391f, 98.2f, 383f, 96f, 375f, 80f)
}

private class Art(private val r: Resources) {
    private fun read(id: Int) = BitmapFactory.decodeResource(r, id, BitmapFactory.Options().apply { inScaled = false })
    private val picture: Bitmap = read(R.drawable.mascot)
    val large = picture.asImageBitmap()

    /** For places much smaller than the picture, where every few pixels of it would be skipped. */
    val small by lazy { Bitmap.createScaledBitmap(picture, 320, 320, true).apply { setHasMipMap(true) }.asImageBitmap() }
    val lids = read(R.drawable.mascot_lids).asImageBitmap()
    val feelers = listOf(R.drawable.mascot_left, R.drawable.mascot_right).map { read(it).asImageBitmap() }

    companion object {
        private var kept = SoftReference<Art>(null)
        fun of(r: Resources) = kept.get() ?: Art(r).also { kept = SoftReference(it) }
    }
}

/** What the dinosaur's body does: it jumps, gives way as it lands, and its antennae follow a moment later. */
@Stable
class Bounce {
    /** How far up it is, in its own heights. */
    internal val lift = Animatable(0f)

    /** Pressed flat above 0, and drawn out below. */
    internal val squash = Animatable(0f)

    /** Degrees that both antennae lean to the right. */
    internal val sway = Animatable(0f)

    /** Degrees that they lean away from each other. */
    internal val spread = Animatable(0f)

    suspend fun hop(high: Float = 0.12f) = coroutineScope {
        launch {
            squash.animateTo(0.07f, tween(70, easing = swift))
            squash.animateTo(-0.05f, tween(110, easing = swift))
            delay(70)
            squash.animateTo(0.08f, tween(90, easing = LinearEasing))
            squash.animateTo(0f, spring(0.42f, 480f))
        }
        launch {
            delay(60)
            lift.animateTo(high, tween(160, easing = LinearOutSlowInEasing))
            lift.animateTo(0f, tween(150, easing = FastOutLinearInEasing))
            flick(-260f)
        }
        flick(330f)
    }

    /** Sets the antennae swinging. They stop by themselves. */
    suspend fun flick(apart: Float = 0f, aside: Float = 0f) = coroutineScope {
        if (apart != 0f) launch { spread.animateTo(0f, spring(0.2f, 260f), apart) }
        if (aside != 0f) launch { sway.animateTo(0f, spring(0.2f, 260f), aside) }
    }
}

/**
 * Rexile's dinosaur. Its eyes and antennae are drawn apart from the picture, so that it can blink, look at something,
 * smile and jump. [lively] makes it blink now and then. It never sways by itself, because slow movement without end makes
 * some people unwell, and asleep it takes a few breaths and lies still. [look] is where it looks, from -1 to 1 each way.
 * [zoom] is how much larger a layer around it draws it, and [signal] lights up the ends of its antennae, from 0
 * to 1.
 */
@Composable
fun Mascot(size: Dp, modifier: Modifier = Modifier, lively: Boolean = false, mood: Mood = Mood.Calm, look: Offset = Offset.Zero, bounce: Bounce = remember { Bounce() }, zoom: () -> Float = { 1f }, signal: (() -> Float)? = null) {
    val resources = LocalResources.current
    val art = remember { Art.of(resources) }
    val moving = animated()
    val shut = remember { Animatable(0f) }
    val glance = remember { Animatable(0f) }
    val gaze by animateOffsetAsState(look, moving(spring(0.7f, Spring.StiffnessMediumLow)), label = "gaze")
    @Composable fun part(on: Boolean, label: String) = animateFloatAsState(if (on) 1f else 0f, moving(tween(220, easing = FastOutSlowInEasing)), label = label)
    val smile = part(mood == Mood.Happy, "smile")
    val wonder = part(mood == Mood.Curious, "wonder")
    val worry = part(mood == Mood.Worried, "worry")
    val asleep = mood == Mood.Asleep
    // How the antennae stand in each mood: up when it's curious, and hanging when it's worried or asleep.
    val rest = animateFloatAsState(when (mood) { Mood.Asleep -> 24f; Mood.Worried -> 17f; Mood.Curious -> -7f; else -> 0f }, moving(spring(0.3f, 240f)), label = "rest")
    if (lively && moving && !asleep && mood != Mood.Happy) VisibleEffect(Unit) {
        shut.snapTo(0f)
        while (true) {
            delay(Random.nextLong(2_400, 5_200))
            if (Random.nextInt(4) == 0) {
                val to = if (Random.nextBoolean()) 0.8f else -0.8f
                launch { bounce.flick(aside = to * 130f) }
                glance.animateTo(to, tween(160, easing = FastOutSlowInEasing))
                delay(Random.nextLong(500, 1_000))
                glance.animateTo(0f, tween(200, easing = FastOutSlowInEasing))
            } else repeat(if (Random.nextInt(5) == 0) 2 else 1) { shut.blink() }
        }
    }
    val breath = remember { Animatable(0f) }
    if (asleep && moving) VisibleEffect(Unit) {
        breath.snapTo(0f)
        repeat(4) {
            breath.animateTo(1f, tween(1_300, easing = FastOutSlowInEasing))
            breath.animateTo(0f, tween(1_500, easing = FastOutSlowInEasing))
        }
    }
    var glad by remember { mutableStateOf(mood) }
    LaunchedEffect(mood) { if (moving && mood != glad && (mood == Mood.Happy || mood == Mood.Curious)) bounce.flick(apart = 260f); glad = mood }
    val path = remember { Path() }
    Canvas(modifier.size(size).then(if (asleep) Modifier.graphicsLayer { alpha = 0.6f } else Modifier)) {
        val filter = if (asleep) colorless else null
        val picture = if (this.size.width * zoom() < 340f) art.small else art.large
        val flat = bounce.squash.value - 0.025f * breath.value
        withTransform({
            translate(top = -bounce.lift.value * this@Canvas.size.height)
            scale(this@Canvas.size.width / ART, this@Canvas.size.height / ART, Offset.Zero)
            if (flat != 0f) scale(1f + flat * 0.7f, 1f - flat, Offset(ART / 2, ART))
        }) {
            val apart = rest.value + bounce.spread.value + 3f * breath.value
            val still = abs(apart) < 0.05f && abs(bounce.sway.value) < 0.05f
            val glow = signal?.invoke() ?: 0f
            // At rest it's the picture as it is, which is also the one on the system's splash screen.
            if (still) drawImage(picture, dstSize = whole, colorFilter = filter)
            feelers.forEachIndexed { i, f ->
                rotate(if (still) 0f else (bounce.sway.value + f.side * apart).coerceIn(-34f, 34f), f.root) {
                    if (!still) drawImage(art.feelers[i], f.at, colorFilter = filter)
                    if (glow > 0f) shine(f.tip, glow)
                }
            }
            if (!still) clipPath(above, ClipOp.Difference) { drawImage(picture, dstSize = whole, colorFilter = filter) }
            val dx = gaze.x + glance.value
            if (mood == Mood.Calm && shut.value == 0f && smile.value == 0f && wonder.value == 0f && worry.value == 0f && abs(dx) < 0.01f && abs(gaze.y) < 0.01f) return@withTransform
            drawImage(art.lids, lidsAt, colorFilter = filter)
            eyes.forEachIndexed { i, (at, eye) ->
                rotate((if (i == 0) 15f else -15f) * worry.value, at) {
                    eye(at + Offset(dx * 11f, gaze.y * 9f), eye * (1f + 0.1f * wonder.value - 0.12f * worry.value), if (asleep) 1f else shut.value, smile.value, if (asleep) gray else white, path)
                }
            }
            if (breath.value > 0f) snore(breath.value, path)
        }
    }
}

/** The dinosaur where there's room for it to be petted. It likes that, and it looks at the finger that does it. */
@Composable
internal fun Pet(size: Dp, modifier: Modifier = Modifier) {
    val petting = rememberPetting()
    Mascot(size, modifier.petted(petting), lively = true, mood = if (petting.happy) Mood.Happy else Mood.Calm, look = petting.look, bounce = petting.bounce)
}

@Stable
internal class Petting {
    val bounce = Bounce()
    var happy by mutableStateOf(false)
    var look by mutableStateOf(Offset.Zero)
}

@Composable
internal fun rememberPetting() = remember { Petting() }

@Composable
internal fun Modifier.petted(p: Petting): Modifier {
    val scope = rememberCoroutineScope()
    val tap = LocalTap.current
    val moving = animated()
    return pointerInput(moving) {
        awaitEachGesture {
            awaitFirstDown()
            if (waitForUpOrCancellation() == null) return@awaitEachGesture
            tap(false)
            scope.launch {
                p.happy = true
                if (moving) p.bounce.hop()
                delay(900)
                p.happy = false
            }
        }
    }
}

/** Follows a finger or a pointer anywhere on this, and takes nothing from what's under it. [from] is where the eyes are. */
internal fun Modifier.watched(on: Boolean, from: () -> Offset, reach: Dp, onLook: (Offset) -> Unit): Modifier = if (!on) this else pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val at = e.changes.firstOrNull()?.takeIf { it.pressed || e.type == PointerEventType.Move || e.type == PointerEventType.Enter }
            if (at == null || e.type == PointerEventType.Exit) { onLook(Offset.Zero); continue }
            val d = at.position - from()
            val k = 1f / d.getDistance().coerceAtLeast(reach.toPx())
            onLook(Offset(d.x * k, d.y * k))
        }
    }
}

internal suspend fun Animatable<Float, *>.blink() {
    animateTo(1f, tween(70))
    animateTo(0f, tween(130))
}

/** The light at the end of an antenna. */
private fun DrawScope.shine(at: Offset, k: Float) {
    val r = 58f + 26f * k
    drawCircle(Brush.radialGradient(0f to Color(0xFFFFFBE0).copy(alpha = 0.78f * k), 0.5f to Color(0xFFFFD94A).copy(alpha = 0.4f * k), 1f to Color(0x00FFC93D), center = at, radius = r), r, at)
}

/** One z for each breath, that rises and goes. */
private fun DrawScope.snore(k: Float, path: Path) {
    val s = 26f + 14f * k
    val at = Offset(505f + 26f * k, 92f - 60f * k)
    path.reset()
    path.moveTo(at.x, at.y)
    path.lineTo(at.x + s, at.y)
    path.lineTo(at.x, at.y + s)
    path.lineTo(at.x + s, at.y + s)
    drawPath(path, Color.Gray, alpha = 1f - abs(2f * k - 1f), style = Stroke(9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.eye(at: Offset, eye: Size, shut: Float, smile: Float, colors: List<Color>, path: Path) {
    if (smile > 0.5f) {
        // Closed upward, as when someone laughs.
        val w = eye.width * 0.78f
        val h = 26f * (smile - 0.5f) * 2
        path.reset()
        path.moveTo(at.x - w, at.y + h / 2)
        path.quadraticTo(at.x, at.y - h * 1.5f, at.x + w, at.y + h / 2)
        return drawPath(path, colors[0], style = Stroke(15f, cap = StrokeCap.Round))
    }
    val h = eye.height * (1f - maxOf(shut, smile * 2) * 0.88f)
    val wide = eye.width * (1f + 0.14f * shut)
    val top = at.y - h / 2
    drawRoundRect(Brush.verticalGradient(colors, top, top + h), Offset(at.x - wide / 2, top), Size(wide, h), CornerRadius(minOf(wide, h) / 2))
}
