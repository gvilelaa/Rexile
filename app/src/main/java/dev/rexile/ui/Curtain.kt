package dev.rexile.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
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
            open.animateTo(1f, tween(if (origin != null) 355 else 180, easing = swift))
        } finally {
            picture = null
        }
    }

    private suspend fun capture(): ImageBitmap? {
        val window = activity?.window ?: return null
        val view = window.peekDecorView()?.takeIf { it.isAttachedToWindow && it.width > 0 && it.height > 0 } ?: return null
        return runCatching {
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val ok = withTimeoutOrNull(110) {
                suspendCancellableCoroutine { k -> PixelCopy.request(window, image, { if (k.isActive) k.resume(it == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper())) }
            }
            if (ok == true) image.asImageBitmap() else null
        }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; null }
    }

    @Composable
    fun Draw() {
        val old = picture ?: return
        Canvas(Modifier.fillMaxSize()) {
            // A captured portrait frame no longer covers a window rotated during the reveal.
            if (size.width.toInt() != old.width || size.height.toInt() != old.height) return@Canvas
            val at = origin
            if (at == null) return@Canvas drawImage(old, alpha = 1f - open.value)
            val far = maxOf(hypot(at.x, at.y), hypot(size.width - at.x, at.y), hypot(at.x, size.height - at.y), hypot(size.width - at.x, size.height - at.y))
            // The picture has a hole with a soft edge, which is a gradient in its transparency.
            val soft = 56.dp.toPx()
            val r = (far + soft) * open.value
            if (r < 1f) return@Canvas drawImage(old)
            val inside = ((r - soft) / r).coerceIn(0f, 1f)
            val hole = RadialGradient(at.x, at.y, r, intArrayOf(0, 0, 0xFF000000.toInt()), floatArrayOf(0f, inside, 1f), Shader.TileMode.CLAMP)
            drawRect(ShaderBrush(ComposeShader(BitmapShader(old.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP), hole, PorterDuff.Mode.DST_IN)))
            // A light runs along with it.
            val lit = 1f - open.value
            drawCircle(Brush.radialGradient(0f to Color.Transparent, inside to Color.Transparent, (inside + 1f) / 2 to Color.White.copy(alpha = 0.16f * lit), 1f to Color.Transparent, center = at, radius = r), r, at)
        }
    }
}
