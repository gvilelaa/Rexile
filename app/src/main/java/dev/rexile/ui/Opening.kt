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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
    withTimeoutOrNull(300) {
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
 * Carries on from the system's splash screen, whose icon sits in the same place. That one is a still picture on purpose:
 * Android shows one that moves on a surface of its own, which is gone for a frame or more on the way over to the app. So
 * the first thing that moves is here. The dinosaur's antennae light up while the app gets going, it jumps, and a wave of
 * color runs out from behind it with the app in its wake. Into a [terminal] it goes without the color, which would be a
 * flash there: the dark opens around the dinosaur, with an edge in the terminal's own color. The app underneath is
 * already there, and takes touches from the first frame. It all fits in the time that a change of screens takes, because
 * people see it often.
 */
@Composable
fun Opening(dark: Boolean, terminal: Boolean = false, onDone: () -> Unit) {
    val front = remember { Animatable(0f) }
    val wake = remember { Animatable(0f) }
    val glow = remember { Animatable(0f) }
    val bounce = remember { Bounce() }
    LaunchedEffect(Unit) {
        launch { glow.animateTo(1f, tween(110)) }
        steady()
        val jump = launch { bounce.hop(if (terminal) 0.06f else 0.1f) }
        coroutineScope {
            launch { delay(60); front.animateTo(1f, tween(if (terminal) 320 else 350, easing = away)) }
            launch { delay(if (terminal) 60 else 130); wake.animateTo(1f, tween(if (terminal) 320 else 360, easing = away)) }
        }
        jump.cancel()
        onDone()
    }
    val launch = colorResource(R.color.launch)
    val edge = Color(LocalTermTheme.current.accent)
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
        if (terminal) Canvas(Modifier.fillMaxSize()) {
            val k = front.value
            if (k in 0.001f..0.999f) drawCircle(edge, hypot(size.width, size.height) / 2 * k, alpha = 0.9f * (1f - k), style = Stroke(3.dp.toPx() + 26.dp.toPx() * k))
        } else Aurora(
            dark,
            Modifier.fillMaxSize().drawWithContent {
                // A speck of it from the first frame on, behind the dinosaur, so that its shader is ready when it's needed.
                around(front.value.coerceAtLeast(0.004f), ClipOp.Intersect) { around(wake.value, ClipOp.Difference) { this@drawWithContent.drawContent() } }
            },
        )
        Mascot(
            SPLASH_ICON.dp,
            Modifier.graphicsLayer {
                val s = 1f + (if (terminal) -0.3f else 0.22f) * wake.value
                scaleX = s
                scaleY = s
                alpha = 1f - (wake.value * 2.6f).coerceAtMost(1f)
                // Its antennae reach out of its box as it jumps.
                clip = false
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
            bounce = bounce, signal = { glow.value },
        )
    }
}
