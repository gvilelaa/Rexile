package dev.rexile.term

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * A Ghostty terminal that follows one Rex stream.
 *
 * A dedicated thread calls [pump] until it returns a negative value. Every
 * other method is safe from any thread, and does nothing after [free].
 */
class NativeTerminal {
    private var h: Long = nCreate().also { check(it != 0L) { "Couldn’t create a terminal." } }
    private val life = ReentrantReadWriteLock()

    private inline fun <R> alive(default: R, f: (Long) -> R): R = life.read { if (h == 0L) default else f(h) }

    fun openLocal(cols: Int, rows: Int) = alive(false) { nOpenLocal(it, cols, rows) }
    /** A disposable, independently reflowed screen. The caller owns it. */
    fun reflow(cols: Int, rows: Int): NativeTerminal? {
        val copy = NativeTerminal()
        if (alive(false) { nReflow(it, copy.h, cols, rows) }) return copy
        copy.free()
        return null
    }

    fun writeLocal(data: ByteArray) = alive(Unit) { nWriteLocal(it, data) }
    fun setNonce(nonce: ULong) = alive(Unit) { nSetNonce(it, nonce.toString()) }
    // ByteString.write exposes each segment for the duration of write(). JNI copies just that
    // range into the bounded native queue before returning. Never hold a pinned array while waiting.
    internal val input = object : java.io.OutputStream() {
        override fun write(b: Int) = feed(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) {
            require(off >= 0 && len >= 0 && len <= b.size - off)
            alive(Unit) { nFeed(it, b, off, len) }
        }
    }

    fun feed(data: ByteArray) { input.write(data) }
    fun closeInput() = alive(Unit) { nCloseInput(it) }

    /** Blocks until there's input, then applies it. Returns EV_ bits, or a negative value at the end. */
    fun pump(): Int = alive(EV_CLOSED) { nPump(it) }

    fun update(frame: Frame): Boolean = alive(false) {
        val need = nUpdate(it, frame.cellBytes, frame.dirty, frame.hashBytes, frame.meta)
        if (need > 0) {
            frame.grow(need, frame.meta[1] + 2)
            nUpdate(it, frame.cellBytes, frame.dirty, frame.hashBytes, frame.meta) == 0
        } else {
            need == 0
        }
    }

    fun grapheme(i: Int): String = alive(null) { nGrapheme(it, i) }?.decodeToString().orEmpty()
    fun setTheme(t: TermTheme) = alive(Unit) { nSetTheme(it, t.foreground, t.background, t.cursor, t.palette()) }
    fun setTextOptions(boldBright: Boolean, forcePalette: Boolean, contrast: Double) =
        alive(Unit) { nSetTextOptions(it, boldBright, forcePalette, contrast) }

    fun scroll(delta: Int) = alive(Unit) { nScroll(it, 0, delta) }
    fun scrollToBottom() = alive(Unit) { nScroll(it, 1, 0) }
    fun scrollToTop() = alive(Unit) { nScroll(it, 2, 0) }

    /** Puts a row of the history at the top, counted from its start. */
    fun scrollToRow(row: Int) = alive(Unit) { nScroll(it, 3, row) }

    /** Moves by shell prompts, up when negative. Needs a shell that marks its prompts. */
    fun scrollPrompts(delta: Int) = alive(Unit) { nScroll(it, 4, delta) }

    /** Starts to look for [text] in the screen and its history. Empty text stops the search. */
    fun find(text: String) = alive(Unit) { nFind(it, text.encodeToByteArray()) }

    /** Searches a little further. [out] gets the matches so far, then the chosen one, or -1. True while there's more. */
    fun findMore(out: IntArray): Boolean = alive(false) { nFindMore(it, out) }
    fun findStep(older: Boolean): Boolean = alive(false) { nFindStep(it, older) }

    /** The chosen match's row, counted from the top of the screen, or -1. */
    fun findRow(): Int = alive(-1) { nFindRow(it) }

    /** The nearest row with a shell prompt on screen, from [row] on, looking up when [step] is negative. -1 if there's none. */
    fun promptRow(row: Int, step: Int): Int = alive(-1) { nPromptRow(it, row, step) }
    fun invalidate() = alive(Unit) { nInvalidate(it) }

    fun selectWord(x: Int, y: Int) = alive(false) { nSelect(it, 0, x, y) }
    fun selectLine(x: Int, y: Int) = alive(false) { nSelect(it, 1, x, y) }
    fun selectAll() = alive(false) { nSelect(it, 2, 0, 0) }
    fun clearSelection() = alive(false) { nSelect(it, 3, 0, 0) }
    fun dragSelection(end: Boolean, x: Int, y: Int) = alive(Unit) { nSelectDrag(it, if (end) 1 else 0, x, y) }

    /** Starts a selection at one cell, for a mouse to stretch with [stretchSelection]. */
    fun startSelection(x: Int, y: Int, rectangle: Boolean) = alive(false) { nSelect(it, if (rectangle) 5 else 4, x, y) }
    fun stretchSelection(x: Int, y: Int) = alive(Unit) { nSelectDrag(it, 2, x, y) }
    fun selectionBounds(out: IntArray) = alive(false) { nSelectionBounds(it, out) }
    fun selectionText(): String = alive(null) { nSelectionText(it) }?.decodeToString().orEmpty()
    fun hyperlink(x: Int, y: Int): String? = alive(null) { nHyperlink(it, x, y) }?.decodeToString()

    fun encodeMouse(action: Int, button: Int, px: Float, py: Float, cellW: Int, cellH: Int, w: Int, h: Int): ByteArray? =
        alive(null) { nEncodeMouse(it, action, button, px, py, cellW, cellH, w, h) }

    /** One image on screen, or a part of one, in the order to draw them. */
    class Placement(
        val id: Long, val generation: Long, val layer: Int, val z: Int, val col: Int, val row: Int, val dx: Float, val dy: Float, val width: Float, val height: Float,
        val left: Int, val top: Int, val right: Int, val bottom: Int,
    )

    /** The images that the last frame shows. Their sizes are for cells of [cellW] by [cellH] pixels, whatever size the sender's were. */
    fun placements(cellW: Int, cellH: Int): List<Placement> {
        val v = alive(null) { nPlacements(it) } ?: return emptyList()
        val sx = if (v[0] > 0) cellW / v[0].toFloat() else 1f
        val sy = if (v[1] > 0) cellH / v[1].toFloat() else 1f
        return (2 until v.size step PLACEMENT).map { i ->
            Placement(
                v[i], v[i + 1], v[i + 2].toInt(), v[i + 3].toInt(), v[i + 4].toInt(), v[i + 5].toInt(), v[i + 6] * sx, v[i + 7] * sy, v[i + 8] * sx, v[i + 9] * sy,
                v[i + 10].toInt(), v[i + 11].toInt(), (v[i + 10] + v[i + 12]).toInt(), (v[i + 11] + v[i + 13]).toInt(),
            )
        }.sortedWith(compareBy({ it.layer }, { it.z }))
    }

    /** An image's pixels, or null if they've changed since [generation] or there isn't the memory for them. */
    fun image(id: Long, generation: Long): Bitmap? = alive(null) { h ->
        val size = IntArray(2)
        if (!nImageSize(h, id, generation, size) || size[0].toLong() * size[1] > MAX_PIXELS) return@alive null
        val b = try {
            Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return@alive null
        }
        if (nImagePixels(h, id, generation, b)) b else null
    }

    /** Frees the native side. Close the input first, so that [pump] has returned. */
    fun free() {
        closeInput()
        life.write {
            if (h != 0L) nFree(h)
            h = 0
        }
    }

    /** The visible cells, four ints each, with one overscan row above and one below. */
    class Frame {
        var cellBytes: ByteBuffer = alloc(80 * 26 * 4)
            private set
        var cells: IntBuffer = cellBytes.asIntBuffer()
            private set
        var dirty: ByteBuffer = ByteBuffer.allocateDirect(256)
            private set
        var hashBytes: ByteBuffer = longs(256)
            private set
        private var hashes: LongBuffer = hashBytes.asLongBuffer()
        val meta = IntArray(24)

        // Cell capacity scales with area. Dirty flags and fingerprints scale only with height.
        internal fun grow(ints: Int, rows: Int) {
            if (cellBytes.capacity() / 4 < ints) {
                cellBytes = alloc((ints + ints / 4).coerceAtMost(Int.MAX_VALUE / 4))
                cells = cellBytes.asIntBuffer()
            }
            if (dirty.capacity() < rows) {
                val capacity = rows + rows / 4
                dirty = ByteBuffer.allocateDirect(capacity)
                hashBytes = longs(capacity)
                hashes = hashBytes.asLongBuffer()
            }
        }

        private fun longs(n: Int) = ByteBuffer.allocateDirect(n * 8).order(ByteOrder.nativeOrder())

        private fun alloc(ints: Int) = ByteBuffer.allocateDirect(ints * 4).order(ByteOrder.nativeOrder())

        val cols get() = meta[0]
        val rows get() = meta[1]
        val overscanAbove get() = meta[3]
        val overscanBelow get() = meta[4]
        val cursorX get() = meta[5]
        val cursorY get() = meta[6]
        val cursorStyle get() = meta[7]
        val cursorVisible get() = meta[8] != 0
        val cursorBlinking get() = meta[9] != 0
        val cursorColor get() = meta[10]
        val background get() = meta[11]
        val foreground get() = meta[12]
        val scrollTotal get() = meta[13]
        val scrollOffset get() = meta[14]
        val scrollLen get() = meta[15]
        val altScreen get() = meta[16] != 0
        val mouseTracking get() = meta[17] != 0
        val altScroll get() = meta[18] != 0
        val hasSelection get() = meta[19] != 0
        val restoring get() = meta[20] != 0
        val passwordInput get() = meta[21] != 0

        /** Changes whenever the images on screen may have. */
        val imageChanges get() = meta[22]

        /** How long until an animation shows its next frame, or 0. */
        val nextImageFrame get() = meta[23]
        val atBottom get() = scrollOffset + scrollLen >= scrollTotal

        /** A highlighted message can scroll through both top corners without changing the program's theme. */
        internal fun edgeColor(matchProgramBackground: Boolean): Int {
            if (!matchProgramBackground || !altScreen || cols == 0 || rows < 2) return background

            fun rowColor(y: Int): Int {
                val left = cells.get(index(0, y) + 2)
                return if (left != 0 && left == cells.get(index(cols - 1, y) + 2)) left else background
            }

            // Find the majority candidate without allocating a histogram on each draw.
            var candidate = background
            var votes = 0
            for (y in 0 until rows) {
                val color = rowColor(y)
                if (votes == 0) candidate = color
                votes += if (color == candidate) 1 else -1
            }
            if (candidate == background || votes == 0) return background
            // Allow toolbars and prompts, but require matching edges on at least three quarters of the grid.
            var exceptions = rows / 4
            for (y in 0 until rows) {
                if (rowColor(y) != candidate && --exceptions < 0) return background
            }
            return candidate
        }

        internal fun visibleHash(y: Int) = if (y < 0 && overscanAbove == 0) 0L else hash(y)

        /** Compare the screen to the recorded rows, ignoring only dirty flags and the hidden scrollbar. */
        internal inline fun matchesHistory(previous: IntArray, shownHash: (Int) -> Long): Boolean {
            if (atBottom) return false
            for (i in meta.indices) if (i != 2 && i !in 13..15 && previous[i] != meta[i]) return false
            for (y in -1 until rows) if (visibleHash(y) != shownHash(y)) return false
            return true
        }

        /** Identifies what a row looks like, wherever it is. Zero for a row with nothing on it. */
        fun hash(y: Int): Long = hashes.get(y + 1)

        /** How many rows from the top hold something, counting the cursor's. */
        fun used(): Int {
            var y = rows - 1
            while (y > 0 && hash(y) == 0L && !(cursorVisible && cursorY == y)) y--
            return y + 1
        }

        /** Copies a row out at once, which is much quicker than asking the buffer for each value. */
        fun row(y: Int, into: IntArray) {
            cells.position(index(0, y))
            cells.get(into, 0, cols * 4)
        }

        /** Index of the first int of a cell. [y] may be -1 or [rows] for overscan. */
        fun index(x: Int, y: Int) = ((y + 1) * cols + x) * 4
    }

    private external fun nPlacements(h: Long): LongArray
    private external fun nImageSize(h: Long, id: Long, generation: Long, out: IntArray): Boolean
    private external fun nImagePixels(h: Long, id: Long, generation: Long, bitmap: Bitmap): Boolean
    private external fun nCreate(): Long
    private external fun nOpenLocal(h: Long, cols: Int, rows: Int): Boolean
    private external fun nReflow(h: Long, dest: Long, cols: Int, rows: Int): Boolean
    private external fun nWriteLocal(h: Long, data: ByteArray)
    private external fun nFree(h: Long)
    private external fun nSetNonce(h: Long, nonce: String)
    private external fun nFeed(h: Long, data: ByteArray, offset: Int, count: Int)
    private external fun nCloseInput(h: Long)
    private external fun nPump(h: Long): Int
    private external fun nUpdate(h: Long, cells: ByteBuffer, dirty: ByteBuffer, hashes: ByteBuffer, meta: IntArray): Int
    private external fun nGrapheme(h: Long, i: Int): ByteArray?
    private external fun nSetTheme(h: Long, fg: Int, bg: Int, cursor: Int, palette: IntArray)
    private external fun nSetTextOptions(h: Long, boldBright: Boolean, forcePalette: Boolean, contrast: Double)
    private external fun nScroll(h: Long, kind: Int, value: Int)
    private external fun nFind(h: Long, needle: ByteArray)
    private external fun nFindMore(h: Long, out: IntArray): Boolean
    private external fun nFindStep(h: Long, older: Boolean): Boolean
    private external fun nFindRow(h: Long): Int
    private external fun nPromptRow(h: Long, row: Int, step: Int): Int
    private external fun nInvalidate(h: Long)
    private external fun nSelect(h: Long, kind: Int, x: Int, y: Int): Boolean
    private external fun nSelectDrag(h: Long, which: Int, x: Int, y: Int)
    private external fun nSelectionBounds(h: Long, out: IntArray): Boolean
    private external fun nSelectionText(h: Long): ByteArray?
    private external fun nHyperlink(h: Long, x: Int, y: Int): ByteArray?
    private external fun nEncodeMouse(h: Long, action: Int, button: Int, px: Float, py: Float, cw: Int, ch: Int, w: Int, hh: Int): ByteArray?

    companion object {
        init {
            System.loadLibrary("rexterm")
        }

        private const val PLACEMENT = 14
        private const val MAX_PIXELS = 16_000_000L

        /** JNI copies straight from this temporary bitmap into Ghostty's unpremultiplied RGBA storage. */
        @JvmStatic
        @Suppress("unused")
        fun decodePng(data: ByteArray): Bitmap? = try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, o)
            if (o.outMimeType != "image/png" || o.outWidth <= 0 || o.outHeight <= 0 || o.outWidth.toLong() * o.outHeight > MAX_PIXELS) null
            else BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
                inPremultiplied = false
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
            })
        } catch (_: OutOfMemoryError) {
            null
        }

        const val EV_CLOSED = -1
        const val EV_FAILED = -2
        const val EV_OUTPUT = 1
        const val EV_READY = 2
        const val EV_RESIZED = 4
        const val EV_EXITED = 8
        const val EV_BELL = 16

        const val BOLD = 1
        const val ITALIC = 1 shl 1
        const val STRIKE = 1 shl 6
        const val OVERLINE = 1 shl 7
        const val WIDE = 1 shl 12
        const val SPACER = 1 shl 13
        const val SELECTED = 1 shl 14
        const val LINK = 1 shl 15
        const val GRAPHEME = 1 shl 16
        fun underline(flags: Int) = (flags shr 8) and 7
    }
}
