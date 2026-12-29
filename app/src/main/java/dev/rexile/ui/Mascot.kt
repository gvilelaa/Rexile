package dev.rexile.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.Dp
import dev.rexile.R
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.launch

enum class Mood { Calm, Happy, Asleep }

// Where things are on the picture, which is 639 by 640.
private const val ART = 640f
private val lidsAt = Offset(285f, 150f)
private val eyes = listOf(Offset(323.8f, 224f) to Size(35.6f, 78f), Offset(415f, 206f) to Size(34f, 76f))
private val white = listOf(Color(0xFFFFFCE0), Color(0xFFFCE6C6))
private val gray = listOf(Color(0xFFF2F2F2), Color(0xFFDDDDDD))
private val colorless = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/**
 * Rexile's dinosaur. Its eyes are drawn apart from the picture, so that it can blink, look at something and smile.
 * [lively] makes it blink now and then. It never sways, because slow movement without end makes some people unwell.
 * [look] is where it looks, from -1 to 1 each way.
 */
@Composable
fun Mascot(size: Dp, modifier: Modifier = Modifier, lively: Boolean = false, mood: Mood = Mood.Calm, look: Offset = Offset.Zero) {
    val art = ImageBitmap.imageResource(R.drawable.mascot)
    val lids = ImageBitmap.imageResource(R.drawable.mascot_lids)
    val moving = animated()
    val shut = remember { Animatable(0f) }
    val glance = remember { Animatable(0f) }
    val gaze by animateOffsetAsState(look, if (moving) spring(0.7f, Spring.StiffnessMediumLow) else snap(), label = "gaze")
    val smile = animateFloatAsState(if (mood == Mood.Happy) 1f else 0f, if (moving) tween(220, easing = FastOutSlowInEasing) else snap(), label = "smile")
    if (lively && moving && mood == Mood.Calm) VisibleEffect(Unit) {
        shut.snapTo(0f)
        while (true) {
            delay(Random.nextLong(2_400, 5_200))
            if (Random.nextInt(4) == 0) {
                glance.animateTo(if (Random.nextBoolean()) 0.8f else -0.8f, tween(160, easing = FastOutSlowInEasing))
                delay(Random.nextLong(500, 1_000))
                glance.animateTo(0f, tween(200, easing = FastOutSlowInEasing))
            } else repeat(if (Random.nextInt(5) == 0) 2 else 1) { shut.blink() }
        }
    }
    val path = remember { Path() }
    Canvas(modifier.size(size).graphicsLayer { alpha = if (mood == Mood.Asleep) 0.6f else 1f }) {
        val filter = if (mood == Mood.Asleep) colorless else null
        scale(this.size.width / ART, this.size.height / ART, Offset.Zero) {
            drawImage(art, colorFilter = filter)
            val dx = gaze.x + glance.value
            // At rest the picture has its own eyes, so it's the same as the one on the system's splash screen.
            if (mood == Mood.Calm && shut.value == 0f && smile.value == 0f && abs(dx) < 0.01f && abs(gaze.y) < 0.01f) return@scale
            drawImage(lids, lidsAt, colorFilter = filter)
            for ((at, eye) in eyes) eye(at + Offset(dx * 11f, gaze.y * 9f), eye, if (mood == Mood.Asleep) 1f else shut.value, smile.value, if (mood == Mood.Asleep) gray else white, path)
        }
    }
}

/** The dinosaur where there's room for it to be petted. It likes that. */
@Composable
internal fun Pet(size: Dp, modifier: Modifier = Modifier) {
    val hop = remember { Animatable(0f) }
    var happy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val tap = LocalTap.current
    val moving = animated()
    Mascot(
        size,
        modifier.graphicsLayer { translationY = -size.toPx() * 0.12f * hop.value }.pointerInput(moving) {
            detectTapGestures {
                tap(false)
                scope.launch {
                    happy = true
                    if (moving) {
                        hop.animateTo(1f, tween(150, easing = swift))
                        hop.animateTo(0f, spring(0.42f, 420f))
                    }
                    delay(900)
                    happy = false
                }
            }
        },
        lively = true, mood = if (happy) Mood.Happy else Mood.Calm,
    )
}

internal suspend fun Animatable<Float, *>.blink() {
    animateTo(1f, tween(70))
    animateTo(0f, tween(130))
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
