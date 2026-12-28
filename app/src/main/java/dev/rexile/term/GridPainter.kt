package dev.rexile.term

import android.graphics.Canvas
import android.graphics.Paint
import android.util.SparseArray

/** Turns the cells of a frame into drawing calls, one row at a time. */
class GridPainter(private val term: NativeTerminal, private val m: CellMetrics, private val selection: Int) {
    private val fill = Paint()
    private var chars = CharArray(256)
    private val fit = SparseArray<Float>()

    fun row(c: Canvas, f: NativeTerminal.Frame, y: Int) {
        // Backgrounds first, so that glyphs may overhang the next cell.
        backgrounds(c, f, y)
        letters(c, f, y)
    }

    fun backgrounds(c: Canvas, f: NativeTerminal.Frame, y: Int) {
        val cells = f.cells
        val cols = f.cols
        val w = m.cellW
        val h = m.cellH.toFloat()
        var x = 0
        while (x < cols) {
            val i = f.index(x, y)
            val sel = cells.get(i + 3) and NativeTerminal.SELECTED != 0
            val bg = if (sel) selection else cells.get(i + 2)
            var end = x + 1
            while (end < cols) {
                val j = f.index(end, y)
                val s = cells.get(j + 3) and NativeTerminal.SELECTED != 0
                if ((if (s) selection else cells.get(j + 2)) != bg) break
                end++
            }
            if (bg != 0) {
                fill.color = bg
                c.drawRect((x * w).toFloat(), 0f, (end * w).toFloat(), h, fill)
            }
            x = end
        }
    }

    fun letters(c: Canvas, f: NativeTerminal.Frame, y: Int) {
        val cells = f.cells
        val cols = f.cols
        val w = m.cellW
        val h = m.cellH.toFloat()
        var x = 0
        while (x < cols) {
            val i = f.index(x, y)
            val cp = cells.get(i)
            val fg = cells.get(i + 1)
            val flags = cells.get(i + 3)
            if (cp == 0 && flags and NativeTerminal.GRAPHEME == 0 || flags and NativeTerminal.SPACER != 0) {
                decorate(c, x, 1, fg, flags)
                x++
                continue
            }
            val p = m.paint(flags)
            p.color = fg
            if (plain(cp, flags)) {
                var end = x
                while (end < cols) {
                    val j = f.index(end, y)
                    val c2 = cells.get(j)
                    if (!plain(c2, cells.get(j + 3)) || cells.get(j + 1) != fg || (cells.get(j + 3) xor flags) and STYLE_BITS != 0) break
                    if (end - x >= chars.size) break
                    chars[end - x] = c2.toChar()
                    end++
                }
                c.drawText(chars, 0, end - x, (x * w).toFloat(), m.baseline, p)
                decorate(c, x, end - x, fg, flags)
                x = end
                continue
            }
            val span = if (flags and NativeTerminal.WIDE != 0) 2 else 1
            if (flags and NativeTerminal.GRAPHEME != 0) {
                glyph(c, term.grapheme(cp), x, span, p, 0)
            } else if (BoxDrawing.handles(cp)) {
                fill.color = fg
                BoxDrawing.draw(c, cp, (x * w).toFloat(), 0f, w.toFloat(), h, fill, m.stroke)
            } else {
                glyph(c, String(Character.toChars(cp)), x, span, p, cp)
            }
            decorate(c, x, span, fg, flags)
            x += span
        }
    }

    private fun plain(cp: Int, flags: Int) = cp in 0x20..0x7E && flags and (NativeTerminal.GRAPHEME or NativeTerminal.WIDE or NativeTerminal.SPACER) == 0

    /** Draws one cluster and squeezes it when a fallback font is wider than its cells. */
    private fun glyph(c: Canvas, s: String, x: Int, span: Int, p: Paint, cp: Int) {
        val room = (span * m.cellW).toFloat()
        val key = cp * 4 + (span - 1) * 2 + (if (p === m.paint(1)) 1 else 0)
        val spacing = p.letterSpacing
        p.letterSpacing = 0f
        val width = if (cp != 0) fit.get(key) ?: p.measureText(s).also { fit.put(key, it) } else p.measureText(s)
        val left = x * m.cellW.toFloat()
        if (width > room + 0.5f) {
            val old = p.textScaleX
            p.textScaleX = old * room / width
            c.drawText(s, left, m.baseline, p)
            p.textScaleX = old
        } else {
            c.drawText(s, left + (if (span == 2) (room - width) / 2 else 0f), m.baseline, p)
        }
        p.letterSpacing = spacing
    }

    private fun decorate(c: Canvas, x: Int, span: Int, fg: Int, flags: Int) {
        val u = NativeTerminal.underline(flags)
        if (u == 0 && flags and (NativeTerminal.STRIKE or NativeTerminal.OVERLINE or NativeTerminal.LINK) == 0) return
        val l = (x * m.cellW).toFloat()
        val r = ((x + span) * m.cellW).toFloat()
        val s = m.stroke
        val y = m.underlineY
        fill.color = fg
        when (u) {
            0 -> if (flags and NativeTerminal.LINK != 0) dotted(c, l, r, y, s, s * 2)
            2 -> {
                c.drawRect(l, y - s, r, y, fill)
                c.drawRect(l, y + s, r, y + 2 * s, fill)
            }
            3 -> {
                var px = l
                var up = false
                while (px < r) {
                    val e = minOf(px + s * 2, r)
                    c.drawRect(px, if (up) y - s else y, e, if (up) y else y + s, fill)
                    up = !up
                    px = e
                }
            }
            4 -> dotted(c, l, r, y, s, s)
            5 -> dotted(c, l, r, y, s, s * 3)
            else -> c.drawRect(l, y, r, y + s, fill)
        }
        if (flags and NativeTerminal.STRIKE != 0) c.drawRect(l, m.strikeY, r, m.strikeY + s, fill)
        if (flags and NativeTerminal.OVERLINE != 0) c.drawRect(l, 0f, r, s, fill)
    }

    private fun dotted(c: Canvas, l: Float, r: Float, y: Float, s: Float, len: Float) {
        var px = l
        while (px < r) {
            c.drawRect(px, y, minOf(px + len, r), y + s, fill)
            px += len * 2
        }
    }

    private companion object {
        const val STYLE_BITS = 0x7C3 or NativeTerminal.LINK
    }
}
