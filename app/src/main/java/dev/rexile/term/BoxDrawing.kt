package dev.rexile.term

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws lines, blocks and shades straight onto the cell, so that they join
 * across cells whatever the font or line height.
 */
object BoxDrawing {
    // Weights of the arms going up, right, down and left: 0 none, 1 light, 2 heavy, x left to the font.
    private const val ARMS =
        "0101 0202 1010 2020 0101 0202 1010 2020 0101 0202 1010 2020 0110 0210 0120 0220 " +
            "0011 0012 0021 0022 1100 1200 2100 2200 1001 1002 2001 2002 1110 1210 2110 1120 " +
            "2120 2210 1220 2220 1011 1012 2011 1021 2021 2012 1022 2022 0111 0112 0211 0212 " +
            "0121 0122 0221 0222 1101 1102 1201 1202 2101 2102 2201 2202 1111 1112 1211 1212 " +
            "2111 1121 2121 2112 2211 1122 1221 2212 1222 2122 2221 2222 0101 0202 1010 2020 " +
            "xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx " +
            "xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx xxxx arc0 arc1 arc2 " +
            "arc3 dia0 dia1 dia2 0001 1000 0100 0010 0002 2000 0200 0020 0201 1020 0102 2010"
    private val arms = ARMS.split(' ')

    private fun dashes(cp: Int) = when (cp) {
        in 0x2504..0x2507 -> 3
        in 0x2508..0x250B -> 4
        in 0x254C..0x254F -> 2
        else -> 0
    }

    private val path = Path()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** Play, stop and record signs, which agents print and few phone fonts have. */
    private fun sign(cp: Int) = cp in 0x23F4..0x23F7 || cp in 0x23F8..0x23FA

    fun handles(cp: Int): Boolean = cp in 0x2580..0x259F || sign(cp) || (cp in 0x2500..0x257F && arms[cp - 0x2500][0] != 'x')

    fun draw(c: Canvas, cp: Int, x: Float, y: Float, w: Float, h: Float, p: Paint, stroke: Float) {
        if (cp >= 0x2580) return block(c, cp, x, y, w, h, p)
        if (sign(cp)) return signs(c, cp, x + w / 2, y + h / 2, minOf(w, h * 0.6f) * 0.5f, p)
        val a = arms[cp - 0x2500]
        val cx = x + ((w - stroke) / 2f).roundToInt() + stroke / 2f
        val cy = y + ((h - stroke) / 2f).roundToInt() + stroke / 2f
        if (a[0] == 'a' || a[0] == 'd') {
            line.color = p.color
            line.strokeWidth = stroke
            when (a) {
                "dia0" -> c.drawLine(x, y + h, x + w, y, line)
                "dia1" -> c.drawLine(x, y, x + w, y + h, line)
                "dia2" -> {
                    c.drawLine(x, y + h, x + w, y, line)
                    c.drawLine(x, y, x + w, y + h, line)
                }
                else -> {
                    val right = a == "arc0" || a == "arc3"
                    val down = a == "arc0" || a == "arc1"
                    val r = minOf(w, h) / 2f
                    val ex = if (right) x + w else x
                    val ey = if (down) y + h else y
                    val sx = if (right) 1 else -1
                    val sy = if (down) 1 else -1
                    path.rewind()
                    path.moveTo(cx, ey)
                    path.lineTo(cx, cy + sy * r)
                    path.quadTo(cx, cy, cx + sx * r, cy)
                    path.lineTo(ex, cy)
                    c.drawPath(path, line)
                }
            }
            return
        }
        val heavy = max(stroke + 1, stroke * 2)
        fun t(ch: Char) = if (ch == '2') heavy else stroke
        val n = dashes(cp)
        if (n > 0) {
            val horizontal = a[1] != '0'
            val th = t(if (horizontal) a[1] else a[0])
            val len = (if (horizontal) w else h) / n
            for (i in 0 until n) {
                val s = i * len + len * 0.15f
                val e = i * len + len * 0.85f
                if (horizontal) c.drawRect(x + s, cy - th / 2, x + e, cy + th / 2, p) else c.drawRect(cx - th / 2, y + s, cx + th / 2, y + e, p)
            }
            return
        }
        // Each arm runs past the center by half the crossing stroke, which closes the corners.
        val across = maxOf(if (a[1] != '0') t(a[1]) else 0f, if (a[3] != '0') t(a[3]) else 0f) / 2
        val along = maxOf(if (a[0] != '0') t(a[0]) else 0f, if (a[2] != '0') t(a[2]) else 0f) / 2
        if (a[0] != '0') t(a[0]).let { c.drawRect(cx - it / 2, y, cx + it / 2, cy + across, p) }
        if (a[2] != '0') t(a[2]).let { c.drawRect(cx - it / 2, cy - across, cx + it / 2, y + h, p) }
        if (a[1] != '0') t(a[1]).let { c.drawRect(cx - along, cy - it / 2, x + w, cy + it / 2, p) }
        if (a[3] != '0') t(a[3]).let { c.drawRect(x, cy - it / 2, cx + along, cy + it / 2, p) }
    }

    private fun signs(c: Canvas, cp: Int, cx: Float, cy: Float, r: Float, p: Paint) {
        val smooth = p.isAntiAlias
        p.isAntiAlias = true
        when (cp) {
            0x23F8 -> {
                c.drawRect(cx - r * 0.75f, cy - r, cx - r * 0.2f, cy + r, p)
                c.drawRect(cx + r * 0.2f, cy - r, cx + r * 0.75f, cy + r, p)
            }
            0x23F9 -> c.drawRect(cx - r * 0.9f, cy - r * 0.9f, cx + r * 0.9f, cy + r * 0.9f, p)
            0x23FA -> c.drawCircle(cx, cy, r, p)
            else -> {
                // Left, right, up, down.
                val (dx, dy) = listOf(-1f to 0f, 1f to 0f, 0f to -1f, 0f to 1f)[cp - 0x23F4]
                path.rewind()
                path.moveTo(cx + dx * r, cy + dy * r)
                path.lineTo(cx - dx * r * 0.8f + dy * r, cy - dy * r * 0.8f + dx * r)
                path.lineTo(cx - dx * r * 0.8f - dy * r, cy - dy * r * 0.8f - dx * r)
                path.close()
                c.drawPath(path, p)
            }
        }
        p.isAntiAlias = smooth
    }

    private fun block(c: Canvas, cp: Int, x: Float, y: Float, w: Float, h: Float, p: Paint) {
        fun r(l: Float, t: Float, rr: Float, b: Float) =
            c.drawRect(x + (w * l).roundToInt(), y + (h * t).roundToInt(), x + (w * rr).roundToInt(), y + (h * b).roundToInt(), p)
        when (cp) {
            0x2580 -> r(0f, 0f, 1f, 0.5f)
            in 0x2581..0x2588 -> r(0f, 1 - (cp - 0x2580) / 8f, 1f, 1f)
            in 0x2589..0x258F -> r(0f, 0f, (0x2590 - cp) / 8f, 1f)
            0x2590 -> r(0.5f, 0f, 1f, 1f)
            in 0x2591..0x2593 -> {
                val old = p.alpha
                p.alpha = old * (cp - 0x2590) / 4
                r(0f, 0f, 1f, 1f)
                p.alpha = old
            }
            0x2594 -> r(0f, 0f, 1f, 1 / 8f)
            0x2595 -> r(7 / 8f, 0f, 1f, 1f)
            else -> {
                // Quadrants: 1 upper left, 2 upper right, 4 lower left, 8 lower right.
                val q = intArrayOf(4, 8, 1, 13, 9, 7, 11, 2, 6, 14)[cp - 0x2596]
                if (q and 1 != 0) r(0f, 0f, 0.5f, 0.5f)
                if (q and 2 != 0) r(0.5f, 0f, 1f, 0.5f)
                if (q and 4 != 0) r(0f, 0.5f, 0.5f, 1f)
                if (q and 8 != 0) r(0.5f, 0.5f, 1f, 1f)
            }
        }
    }
}
