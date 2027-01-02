package dev.rexile.term

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import dev.rexile.data.*
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Draws the cursor of a [TerminalView], with its glide, its trail and its blinking. */
internal class CursorPainter(private val view: TerminalView) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    /** The page moved, so the cursor goes along with it instead of gliding there. */
    var moved = false
    var gliding = false
        private set
    private var curX = -1f
    private var curY = -1f
    private var tailX = -1f
    private var tailY = -1f
    private var lastFrameTime = 0L
    private var blinkStart = SystemClock.uptimeMillis()
    private val blinkTick = Runnable { view.invalidate() }

    /** Starts over where the cursor is next, without a glide. */
    fun reset() { curX = -1f }

    /** Someone typed or came back, so the cursor blinks for a while. */
    fun wake() { blinkStart = SystemClock.uptimeMillis() }
    fun stopBlinking() { view.removeCallbacks(blinkTick) }

    fun draw(c: Canvas, m: CellMetrics) {
        val f = view.frame
        if (!f.cursorVisible || f.cursorX < 0 || f.cursorY < 0) {
            curX = -1f
            gliding = false
            return
        }
        val tx = (f.cursorX * m.cellW).toFloat()
        val ty = f.cursorY * m.cellH + view.slide
        // The time of the frame, not of this call, which varies and would make the motion uneven on a fast screen.
        val now = view.drawingTime
        val dt = (now - lastFrameTime).coerceIn(0, 50).toFloat()
        lastFrameTime = now
        // The cursor glides when a program moves it. When the page moves, it goes along.
        if (!view.cursorMotion || curX < 0 || abs(ty - curY) > view.height || moved) {
            moved = false
            curX = tx; curY = ty; tailX = tx; tailY = ty
        }
        val moving = hypot(tx - curX, ty - curY) > 0.5f
        if (moving) blinkStart = now
        if (view.settings.cursorSmooth) {
            val k = 1 - exp(-dt / 28f)
            curX += (tx - curX) * k
            curY += (ty - curY) * k
        } else {
            curX = tx; curY = ty
        }
        if (hypot(tx - curX, ty - curY) <= 0.5f) {
            curX = tx; curY = ty
        }
        val tailK = 1 - exp(-dt / 90f)
        tailX += (curX - tailX) * tailK
        tailY += (curY - tailY) * tailK
        val trailing = hypot(curX - tailX, curY - tailY) > 1f
        if (view.settings.cursorTrail != CursorTrail.Off && trailing) trail(c, m, f.cursorColor)
        gliding = moving || view.settings.cursorTrail != CursorTrail.Off && trailing
        if (gliding) view.postInvalidateOnAnimation()

        val blink = view.settings.cursorBlink
        val focused = view.isFocused && view.hasWindowFocus()
        // Programs choose whether it blinks, such as Neovim, which keeps it still outside of insert mode. A shell that
        // never chose looks the same as one that asked for a steady block, so there the setting decides.
        val may = f.cursorBlinking || !f.altScreen && f.cursorStyle == 1
        // After a while without typing it stays on, so that a terminal left open lets the screen and the phone rest.
        if (view.cursorMotion && focused && may && blink != BlinkPref.Off && !moving && now - blinkStart < BLINK_FOR) {
            val phase = (now - blinkStart) / blink.periodMs
            view.removeCallbacks(blinkTick)
            view.postDelayed(blinkTick, blink.periodMs - (now - blinkStart) % blink.periodMs)
            if (phase % 2 == 1L) return
        }
        val style = when {
            view.settings.cursorForce || f.cursorStyle == 1 -> when (view.settings.cursor) {
                CursorPref.Block -> 1
                CursorPref.Bar -> 0
                CursorPref.Underline -> 2
            }
            else -> f.cursorStyle
        }
        val wide = f.cells.get(f.index(f.cursorX, f.cursorY) + 3) and NativeTerminal.WIDE != 0
        val w = m.cellW * if (wide) 2 else 1
        val h = m.cellH.toFloat()
        val th = max(1f, view.settings.cursorThickness * view.density)
        val r = if (view.settings.cursorRounded) min(w, m.cellH) * 0.25f else 0f
        fill.color = f.cursorColor
        fill.style = Paint.Style.FILL
        when {
            style == 0 -> rect.set(curX, curY, curX + th, curY + h)
            style == 2 -> rect.set(curX, curY + h - th, curX + w, curY + h)
            !focused || style == 3 -> {
                rect.set(curX + th / 2, curY + th / 2, curX + w - th / 2, curY + h - th / 2)
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = th
                c.drawRoundRect(rect, r, r, fill)
                fill.style = Paint.Style.FILL
                return
            }
            else -> rect.set(curX, curY, curX + w, curY + h)
        }
        c.drawRoundRect(rect, r, r, fill)
        // Redraw the letter under a block cursor so that it stays readable.
        if (style == 1 && !moving) {
            val i = f.index(f.cursorX, f.cursorY)
            val cp = f.cells.get(i)
            val flags = f.cells.get(i + 3)
            val s = when {
                flags and NativeTerminal.GRAPHEME != 0 -> view.term?.grapheme(cp).orEmpty()
                cp > 0x20 -> String(Character.toChars(cp))
                else -> return
            }
            val p = m.paint(flags)
            // The theme's own, unless a program changed the cursor's color or it can't be read.
            p.color = view.theme.cursorText?.takeIf { f.cursorColor == view.theme.cursor && contrast(it, f.cursorColor) >= 2 }
                ?: if (contrast(Color.BLACK, f.cursorColor) > contrast(Color.WHITE, f.cursorColor)) Color.BLACK else Color.WHITE
            c.drawText(s, curX, curY + m.baseline, p)
        }
    }

    private fun faded(color: Int, alpha: Int) = color and 0xFFFFFF or (alpha shl 24)

    /** What the cursor leaves behind as it moves, from the cursor to where it came from. */
    private fun trail(c: Canvas, m: CellMetrics, color: Int) {
        val kind = view.settings.cursorTrail
        val w = m.cellW.toFloat()
        val h = m.cellH.toFloat()
        val dx = curX - tailX
        val dy = curY - tailY
        val len = hypot(dx, dy)
        val nx = -dy / len
        val ny = dx / len
        val half = (abs(nx) * w + abs(ny) * h) / 2
        val hx = curX + w / 2
        val hy = curY + h / 2
        val ex = tailX + w / 2
        val ey = tailY + h / 2
        // The width at the far end, as a share of the cursor's.
        val thin = when (kind) {
            CursorTrail.Warp, CursorTrail.Gradient -> 0.85f
            CursorTrail.Comet -> 0.1f
            CursorTrail.Sweep, CursorTrail.BlazeTapered -> 0.02f
            else -> 0.45f
        }
        val stops = when (kind) {
            CursorTrail.Blaze, CursorTrail.BlazeTapered, CursorTrail.BlazeNoTrail -> intArrayOf(faded(color, 0xB0), 0x90FF8A3D.toInt(), 0x00FF3D2E)
            CursorTrail.Rainbow -> intArrayOf(0xC0FF5E5E.toInt(), 0xB0FFC24B.toInt(), 0xA05FE08A.toInt(), 0x8052B6FF.toInt(), 0x60B07CFF, 0x00B07CFF)
            CursorTrail.Gradient -> intArrayOf(faded(color, 0xC0), faded(view.theme.ansi[5], 0x90), faded(view.theme.ansi[6], 0x50), faded(view.theme.ansi[6], 0))
            CursorTrail.Frozen -> intArrayOf(0xC0E8FBFF.toInt(), 0x908FD8FF.toInt(), 0x003F8FE0)
            CursorTrail.Sweep -> intArrayOf(faded(color, 0x90), faded(color, 0x30), faded(color, 0))
            else -> intArrayOf(faded(color, 0xB0), faded(color, 0x50), faded(color, 0))
        }
        val bright = kind == CursorTrail.Blaze || kind == CursorTrail.BlazeTapered || kind == CursorTrail.BlazeNoTrail || kind == CursorTrail.Frozen
        // A shader is drawn through the paint's own alpha.
        fill.color = Color.BLACK
        fill.style = Paint.Style.FILL
        if (bright) fill.blendMode = BlendMode.PLUS
        if (kind != CursorTrail.BlazeNoTrail) {
            path.rewind()
            path.moveTo(hx + nx * half, hy + ny * half)
            path.lineTo(ex + nx * half * thin, ey + ny * half * thin)
            path.lineTo(ex - nx * half * thin, ey - ny * half * thin)
            path.lineTo(hx - nx * half, hy - ny * half)
            path.close()
            fill.shader = LinearGradient(hx, hy, ex, ey, stops, null, Shader.TileMode.CLAMP)
            c.drawPath(path, fill)
        }
        // A glow all the way around, which fades out as the cursor comes to rest.
        if (kind == CursorTrail.Comet || kind == CursorTrail.BlazeNoTrail || kind == CursorTrail.Frozen) {
            val strength = (len / (h * 2)).coerceIn(0f, 1f)
            val glow = if (kind == CursorTrail.Comet) color else stops[1]
            fill.shader = RadialGradient(hx, hy, h * 1.1f, faded(glow, (0x70 * strength).toInt()), faded(glow, 0), Shader.TileMode.CLAMP)
            c.drawCircle(hx, hy, h * 1.1f, fill)
        }
        fill.shader = null
        fill.blendMode = null
    }

    private companion object {
        /** How long it goes on blinking after the last key. */
        const val BLINK_FOR = 20_000L
    }
}
