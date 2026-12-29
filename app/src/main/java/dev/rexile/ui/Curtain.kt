package dev.rexile.ui

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import dev.rexile.term.TermTheme
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** All that decides the app's colors. */
@Immutable
data class Look(val theme: TermTheme, val dark: Boolean, val tint: Boolean)

/**
 * Changes the app's colors behind a picture of the old ones, which then opens from under the finger. Everything is
 * recomposed for the new colors once, where fading each of them would do so in every frame.
 */
@Stable
internal class Curtain(private val activity: Activity?) {
    private var picture by mutableStateOf<ImageBitmap?>(null)
    private val open = Animatable(0f)
    private var origin by mutableStateOf<Offset?>(null)
    private val circle = Path()

    /** The last place that was touched, and when. Written for each touch, and read here only. */
    var touched = Offset.Zero
    var touchedAt = 0L

    suspend fun change(allowed: Boolean, apply: () -> Unit) {
        val old = if (allowed) capture() else null
        if (old == null) return apply()
        try {
            open.snapTo(0f)
            // A change from the system, or from another computer, has no finger behind it. It fades.
            origin = touched.takeIf { SystemClock.uptimeMillis() - touchedAt < 900 }
            picture = old
            apply()
            // The first frame with other colors is a long one. The curtain waits for it.
            repeat(2) { withFrameNanos { } }
            open.animateTo(1f, tween(if (origin != null) 380 else 200, easing = swift))
        } finally {
            picture = null
        }
    }

    private suspend fun capture(): ImageBitmap? {
        val window = activity?.window ?: return null
        val view = window.peekDecorView()?.takeIf { it.isAttachedToWindow && it.width > 0 && it.height > 0 } ?: return null
        return runCatching {
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val ok = withTimeoutOrNull(200) {
                suspendCancellableCoroutine { k -> PixelCopy.request(window, image, { if (k.isActive) k.resume(it == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper())) }
            }
            if (ok == true) image.asImageBitmap() else null
        }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; null }
    }

    @Composable
    fun Draw() {
        val old = picture ?: return
        Canvas(Modifier.fillMaxSize()) {
            val at = origin
            if (at == null) return@Canvas drawImage(old, alpha = 1f - open.value)
            val far = maxOf(hypot(at.x, at.y), hypot(size.width - at.x, at.y), hypot(at.x, size.height - at.y), hypot(size.width - at.x, size.height - at.y))
            circle.reset()
            circle.addOval(Rect(at, far * open.value))
            clipPath(circle, ClipOp.Difference) { drawImage(old) }
        }
    }
}
