package dev.rexile.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.rexile.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

private val swift = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * Carries on from the system's splash screen, whose icon sits in the same place. Color blooms out from behind
 * the dinosaur, the name rises, and it all lifts off the app that has been loading underneath.
 */
@Composable
fun Opening(dark: Boolean, onDone: () -> Unit) {
    val bloom = remember { Animatable(0f) }
    val hop = remember { Animatable(0f) }
    val words = remember { Animatable(0f) }
    val leave = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    suspend fun finish() {
        leave.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
        onDone()
    }
    LaunchedEffect(Unit) {
        launch { bloom.animateTo(1f, tween(720, easing = swift)) }
        launch { hop.animateTo(1f, spring(0.52f, Spring.StiffnessMediumLow)) }
        launch { delay(170); words.animateTo(1f, tween(460, easing = swift)) }
        delay(1_080)
        finish()
    }
    Box(
        Modifier.fillMaxSize().clearAndSetSemantics {}.graphicsLayer {
            alpha = 1f - leave.value
            scaleX = 1f + leave.value * 0.08f
            scaleY = scaleX
        }.background(colorResource(R.color.launch)).pointerInput(Unit) { detectTapGestures { if (!leave.isRunning) scope.launch { finish() } } },
        contentAlignment = Alignment.Center,
    ) {
        val hole = remember { Path() }
        Aurora(
            dark,
            Modifier.fillMaxSize().drawWithContent {
                val r = hypot(size.width, size.height) / 2 * bloom.value
                hole.reset()
                hole.addOval(Rect(Offset(size.width / 2, size.height / 2), r))
                clipPath(hole) { this@drawWithContent.drawContent() }
            },
        )
        Image(
            painterResource(R.drawable.mascot), null,
            Modifier.size(SPLASH_ICON.dp).graphicsLayer {
                translationY = -46.dp.toPx() * hop.value
                val s = 1f + 0.1f * hop.value
                scaleX = s
                scaleY = s
                rotationZ = -5f * (1f - hop.value) * bloom.value
            },
        )
        Column(
            Modifier.offset(y = 104.dp).graphicsLayer {
                alpha = words.value
                translationY = (1f - words.value) * 22.dp.toPx()
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Rexile", style = MaterialTheme.typography.displayLarge, color = Color.White)
            Text("Your terminals, still running.", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.82f))
        }
    }
}

/** The mascot's size on the system's splash screen: 288 dp less the insets in splash_icon.xml. */
private const val SPLASH_ICON = 161
