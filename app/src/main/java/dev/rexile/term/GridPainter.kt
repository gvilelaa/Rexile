package dev.rexile.term

import android.graphics.Canvas
import android.graphics.Paint
import androidx.collection.MutableIntFloatMap

/** Turns the cells of a frame into drawing calls, one row at a time. */
class GridPainter(private val term: NativeTerminal, private val m: CellMetrics, private val theme: TermTheme) {
    private val selection = theme.selectionFill
    private val selectionText = theme.selectionText?.let { legible(it, 3.0, selection) }
    private var plainFg = 0
    private var litFg = 0

    private val fill = Paint()
    private var chars = CharArray(256)
    private val fit = MutableIntFloatMap()

    private var cells = IntArray(0)
    private val one = CharArray(2)

    private fun load(f: NativeTerminal.Frame, y: Int) {
        if (cells.size < f.cols * 4) cells = IntArray(f.cols * 4)
        f.row(y, cells)
        if (f.hasSelection) for (i in 0 until f.cols * 4 step 4) {
            if (cells[i + 3] and NativeTerminal.SELECTED != 0) cells[i + 1] = selectionText ?: lit(cells[i + 1])
        }
    }

    /** Text that keeps its color in a selection, made readable there. Neighbours mostly share one. */
    private fun lit(fg: Int): Int {
        if (fg != plainFg) {
            plainFg = fg
            litFg = legible(fg, 3.0, selection)
        }
        return litFg
    }

    fun row(c: Canvas, f: NativeTerminal.Frame, y: Int) {
        load(f, y)
        // Backgrounds first, so that glyphs may overhang the next cell.
        fills(c, f.cols)
        text(c, f.cols)
    }

    fun backgrounds(c: Canvas, f: NativeTerminal.Frame, y: Int) {
        load(f, y)
        fills(c, f.cols)
    }

    fun letters(c: Canvas, f: NativeTerminal.Frame, y: Int) {
        load(f, y)
        text(c, f.cols)
    }

    private fun fills(c: Canvas, cols: Int) {
        val cells = cells
        val w = m.cellW
        val h = m.cellH.toFloat()
        var x = 0
        while (x < cols) {
            val i = x * 4
            val sel = cells[i + 3] and NativeTerminal.SELECTED != 0
            val bg = if (sel) selection else cells[i + 2]
            var end = x + 1
            while (end < cols) {
                val j = end * 4
                val s = cells[j + 3] and NativeTerminal.SELECTED != 0
                if ((if (s) selection else cells[j + 2]) != bg) break
                end++
            }
            if (bg != 0) {
                fill.color = bg
                c.drawRect((x * w).toFloat(), 0f, (end * w).toFloat(), h, fill)
            }
            x = end
        }
    }

    private fun text(c: Canvas, cols: Int) {
        val cells = cells
        val w = m.cellW
        val h = m.cellH.toFloat()
        var x = 0
        while (x < cols) {
            val i = x * 4
            val cp = cells[i]
            val fg = cells[i + 1]
            val flags = cells[i + 3]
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
                    val j = end * 4
                    val c2 = cells[j]
                    if (!plain(c2, cells[j + 3]) || cells[j + 1] != fg || (cells[j + 3] xor flags) and STYLE_BITS != 0) break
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
                term.grapheme(cp).let { glyph(c, it.toCharArray(), it.length, x, span, p, 0) }
            } else if (BoxDrawing.handles(cp)) {
                fill.color = fg
                BoxDrawing.draw(c, cp, (x * w).toFloat(), 0f, w.toFloat(), h, fill, m.stroke)
            } else {
                glyph(c, one, Character.toChars(cp, one, 0), x, span, p, cp)
            }
            decorate(c, x, span, fg, flags)
            x += span
        }
    }

    private fun plain(cp: Int, flags: Int) = cp in 0x20..0x7E && flags and (NativeTerminal.GRAPHEME or NativeTerminal.WIDE or NativeTerminal.SPACER) == 0

    /** Draws one cluster and squeezes it when a fallback font is wider than its cells. */
    private fun glyph(c: Canvas, s: CharArray, n: Int, x: Int, span: Int, p: Paint, cp: Int) {
        val room = (span * m.cellW).toFloat()
        val key = cp * 4 + (span - 1) * 2 + (if (p === m.paint(1)) 1 else 0)
        val spacing = p.letterSpacing
        p.letterSpacing = 0f
        val width = if (cp == 0) p.measureText(s, 0, n) else fit.getOrElse(key) {
            // A long multilingual history may contain many thousands of distinct characters.
            if (fit.size >= 4096) fit.clear()
            p.measureText(s, 0, n).also { fit[key] = it }
        }
        val left = x * m.cellW.toFloat()
        if (width > room + 0.5f) {
            val old = p.textScaleX
            p.textScaleX = old * room / width
            c.drawText(s, 0, n, left, m.baseline, p)
            p.textScaleX = old
        } else {
            c.drawText(s, 0, n, left + (if (span == 2) (room - width) / 2 else 0f), m.baseline, p)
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
