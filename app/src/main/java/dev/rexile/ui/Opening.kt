package dev.rexile.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.rexile.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot

/** Leaves at speed and settles gently. */
internal val swift = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Gathers speed, for what leaves the screen. */
private val away = CubicBezierEasing(0.45f, 0f, 0.7f, 0.6f)

/**
 * Waits for the frames of a starting app to come smoothly, and no longer than a moment. An animation that began during
 * the first ones would be over by the time that they're on screen.
 */
internal suspend fun steady() {
    withTimeoutOrNull(450) {
        var last = withFrameNanos { it }
        var good = 0
        while (good < 2) {
            val now = withFrameNanos { it }
            good = if (now - last < 34_000_000) good + 1 else 0
            last = now
        }
    }
}

/** The mascot's size on the system's splash screen: 288 dp less the insets in splash_icon.xml. */
internal const val SPLASH_ICON = 161

/**
 * Carries on from the system's splash screen, whose icon sits in the same place. The dinosaur jumps, and a wave of
 * color runs out from behind it with the app in its wake. The app underneath is already there, and takes touches from
 * the first frame. It all fits in the time that a change of screens takes, because people see it often.
 */
@Composable
fun Opening(dark: Boolean, onDone: () -> Unit) {
    val crouch = remember { Animatable(0f) }
    val front = remember { Animatable(0f) }
    val wake = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        steady()
        coroutineScope {
            launch {
                crouch.animateTo(1f, tween(110, easing = swift))
                crouch.animateTo(-1f, tween(260, easing = swift))
            }
            launch { delay(90); front.animateTo(1f, tween(400, easing = away)) }
            launch { delay(190); wake.animateTo(1f, tween(430, easing = away)) }
        }
        onDone()
    }
    val launch = colorResource(R.color.launch)
    val circle = remember { Path() }
    fun ContentDrawScope.around(share: Float, op: ClipOp, draw: () -> Unit) {
        val r = hypot(size.width, size.height) / 2 * share
        circle.reset()
        circle.addOval(Rect(center, r))
        clipPath(circle, op) { draw() }
    }
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        // Outside the front there's the splash screen, between it and the wake there's color, and then comes the app.
        Canvas(Modifier.fillMaxSize().drawWithContent { around(front.value, ClipOp.Difference) { this@drawWithContent.drawContent() } }) { drawRect(launch, size = Size(size.width, size.height)) }
        Aurora(
            dark,
            Modifier.fillMaxSize().drawWithContent {
                // A speck of it from the first frame on, behind the dinosaur, so that its shader is ready when it's needed.
                around(front.value.coerceAtLeast(0.004f), ClipOp.Intersect) { around(wake.value, ClipOp.Difference) { this@drawWithContent.drawContent() } }
            },
        )
        Mascot(
            SPLASH_ICON.dp,
            Modifier.graphicsLayer {
                val s = 1f - 0.07f * crouch.value + 0.22f * wake.value
                scaleX = s
                scaleY = s
                alpha = 1f - (wake.value * 2.6f).coerceAtMost(1f)
            },
        )
    }
}
