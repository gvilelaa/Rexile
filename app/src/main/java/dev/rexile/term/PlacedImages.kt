package dev.rexile.term

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF

/** The images that a program shows in a [TerminalView]. Pictures stay in memory only while they are on screen. */
internal class PlacedImages(private val view: TerminalView) {
    private val rect = RectF()
    var placements: List<NativeTerminal.Placement> = emptyList()
        private set
    private val pictures = HashMap<Pair<Long, Long>, Bitmap>()
    private var seen = -1
    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val tick = Runnable { view.refresh() }

    fun sync(t: NativeTerminal, f: NativeTerminal.Frame, m: CellMetrics) {
        if (f.restoring) return
        if (f.imageChanges != seen) {
            seen = f.imageChanges
            placements = t.placements(m.cellW, m.cellH)
            val wanted = placements.mapTo(HashSet()) { it.id to it.generation }
            pictures.keys.retainAll(wanted)
            for (key in wanted) if (key !in pictures) t.image(key.first, key.second)?.let { pictures[key] = it }
        }
        if (f.nextImageFrame > 0) {
            view.removeCallbacks(tick)
            view.postDelayed(tick, f.nextImageFrame.toLong())
        }
    }

    fun draw(c: Canvas, m: CellMetrics, layer: Int) {
        for (p in placements) {
            if (p.layer != layer) continue
            val b = pictures[p.id to p.generation] ?: continue
            val x = p.col * m.cellW + p.dx
            val y = p.row * m.cellH + p.dy + view.slide
            source.set(p.left, p.top, p.right, p.bottom)
            rect.set(x, y, x + p.width, y + p.height)
            c.drawBitmap(b, source, rect, picturePaint)
        }
    }

    /** Reads the placements again with the next frame. */
    fun expire() { seen = -1 }
    fun clear() {
        placements = emptyList()
        pictures.clear()
        seen = -1
    }
    fun stop() { view.removeCallbacks(tick) }

    companion object {
        // The engine's layers for images.
        const val BELOW_BACKGROUND = 0
        const val BELOW_TEXT = 1
        const val ABOVE_TEXT = 2
    }
}
