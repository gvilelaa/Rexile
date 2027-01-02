package dev.rexile.term

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.TypedValue
import kotlin.math.max

/** The scroll bar of a [TerminalView], which shows while the history moves and can be dragged. */
internal class ScrollBar(private val view: TerminalView) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var until = 0L
    private val fade = Runnable { view.invalidate() }
    private var grab = -1f
    val held get() = grab >= 0
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, view.resources.displayMetrics)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun show() {
        until = SystemClock.uptimeMillis() + 900
        view.removeCallbacks(fade)
        view.postDelayed(fade, 900)
    }

    fun alpha(): Float {
        if (grab >= 0) return 1f
        val left = until - SystemClock.uptimeMillis()
        return if (left > 0) 1f else if (view.cursorMotion) (1f + left / 250f).coerceAtLeast(0f) else 0f
    }

    /** Puts the scroll bar's thumb in [rect]. False when there's no history to scroll. */
    private fun thumb(): Boolean {
        val f = view.frame
        if (view.preview != null || f.altScreen || f.scrollTotal <= f.scrollLen || f.scrollTotal == 0) return false
        val size = max(36 * view.density, view.height.toFloat() * f.scrollLen / f.scrollTotal).coerceAtMost(view.height.toFloat())
        val y = (view.height - size) * f.scrollOffset / max(1, f.scrollTotal - f.scrollLen)
        val wide = if (grab >= 0) 6f else 3f
        rect.set(view.width - (wide + 2.5f) * view.density, y, view.width - 2.5f * view.density, y + size)
        return true
    }

    fun draw(c: Canvas) {
        val alpha = alpha()
        if (alpha <= 0f || !thumb()) return
        fill.color = view.frame.foreground
        fill.alpha = ((if (grab >= 0) 170 else 100) * alpha).toInt()
        c.drawRoundRect(rect, 3 * view.density, 3 * view.density, fill)
        fill.alpha = 255
        if (grab >= 0) drawPosition(c)
        if (grab < 0 && SystemClock.uptimeMillis() >= until) view.postInvalidateOnAnimation()
    }

    /** An exact position for long histories, clear of the thumb. Only needed during a drag. */
    private fun drawPosition(c: Canvas) {
        val f = view.frame
        val label = when {
            f.atBottom -> "Latest"
            f.scrollOffset == 0 -> "Oldest"
            else -> "${f.scrollOffset + 1} / ${f.scrollTotal}"
        }
        val radius = text.textSize * 0.7f + 6f * view.density
        val right = view.width - 46f * view.density
        val left = right - text.measureText(label) - 24f * view.density
        if (left < 4f * view.density || view.height < 2 * radius) return
        val y = rect.centerY().coerceIn(radius, view.height - radius)
        fill.color = view.frame.foreground
        text.color = view.frame.background
        c.drawRoundRect(left, y - radius, right, y + radius, radius, radius, fill)
        c.drawText(label, (left + right) / 2, y - (text.ascent() + text.descent()) / 2, text)
    }

    /** Takes hold of the thumb if [x] and [y] are on it. The hit area extends beyond both ends. */
    fun grab(x: Float, y: Float): Boolean {
        if (!(x > view.width - 30 * view.density && alpha() > 0.2f && thumb() && y in rect.top - 20 * view.density..rect.bottom + 20 * view.density)) return false
        // A press just above it must still grab the bar.
        grab = (y - rect.top).coerceIn(0f, rect.height())
        return true
    }

    fun letGo() {
        grab = -1f
        show()
    }

    /** The row of the history that a finger at [y] has dragged the thumb to. */
    fun rowAt(y: Float): Int? {
        val f = view.frame
        if (!thumb()) return null
        val room = view.height - rect.height()
        if (room <= 0) return null
        return ((y - grab) / room * (f.scrollTotal - f.scrollLen)).toInt().coerceIn(0, max(0, f.scrollTotal - f.scrollLen))
    }

    fun stop() { view.removeCallbacks(fade) }
}
