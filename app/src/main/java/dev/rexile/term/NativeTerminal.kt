package dev.rexile.term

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
    private var h: Long = nCreate().also { check(it != 0L) { "Couldn't create a terminal." } }
    private val life = ReentrantReadWriteLock()

    private inline fun <R> alive(default: R, f: (Long) -> R): R = life.read { if (h == 0L) default else f(h) }

    fun openLocal(cols: Int, rows: Int) = alive(false) { nOpenLocal(it, cols, rows) }
    fun writeLocal(data: ByteArray) = alive(Unit) { nWriteLocal(it, data) }
    fun setNonce(nonce: ULong) = alive(Unit) { nSetNonce(it, nonce.toString()) }
    fun feed(data: ByteArray) = alive(Unit) { nFeed(it, data) }
    fun closeInput() = alive(Unit) { nCloseInput(it) }

    /** Blocks until there's input, then applies it. Returns EV_ bits, or a negative value at the end. */
    fun pump(): Int = alive(EV_CLOSED) { nPump(it) }

    fun update(frame: Frame): Boolean = alive(false) {
        val need = nUpdate(it, frame.cellBytes, frame.dirty, frame.hashBytes, frame.meta)
        if (need > 0) {
            frame.grow(need)
            nUpdate(it, frame.cellBytes, frame.dirty, frame.hashBytes, frame.meta) == 0
        } else {
            need == 0
        }
    }

    fun grapheme(i: Int): String = alive(null) { nGrapheme(it, i) }?.decodeToString().orEmpty()
    fun setTheme(t: TermTheme) = alive(Unit) { nSetTheme(it, t.foreground, t.background, t.cursor, t.ansi.toIntArray()) }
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
    fun invalidate() = alive(Unit) { nInvalidate(it) }

    fun selectWord(x: Int, y: Int) = alive(false) { nSelect(it, 0, x, y) }
    fun selectLine(x: Int, y: Int) = alive(false) { nSelect(it, 1, x, y) }
    fun selectAll() = alive(false) { nSelect(it, 2, 0, 0) }
    fun clearSelection() = alive(false) { nSelect(it, 3, 0, 0) }
    fun dragSelection(end: Boolean, x: Int, y: Int) = alive(Unit) { nSelectDrag(it, if (end) 1 else 0, x, y) }
    fun selectionBounds(out: IntArray) = alive(false) { nSelectionBounds(it, out) }
    fun selectionText(): String = alive(null) { nSelectionText(it) }?.decodeToString().orEmpty()
    fun hyperlink(x: Int, y: Int): String? = alive(null) { nHyperlink(it, x, y) }?.decodeToString()

    fun encodeMouse(action: Int, button: Int, px: Float, py: Float, cellW: Int, cellH: Int, w: Int, h: Int): ByteArray? =
        alive(null) { nEncodeMouse(it, action, button, px, py, cellW, cellH, w, h) }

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

        fun grow(ints: Int) {
            cellBytes = alloc(ints + ints / 4)
            cells = cellBytes.asIntBuffer()
            val rows = maxOf(256, ints / 4 + 2).coerceAtMost(70_000)
            dirty = ByteBuffer.allocateDirect(rows)
            hashBytes = longs(rows)
            hashes = hashBytes.asLongBuffer()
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
        val atBottom get() = scrollOffset + scrollLen >= scrollTotal

        /** Identifies what a row looks like, wherever it is. Zero for a row with nothing on it. */
        fun hash(y: Int): Long = hashes.get(y + 1)

        /** How many rows from the top hold something, counting the cursor's. */
        fun used(): Int {
            var y = rows - 1
            while (y > 0 && hash(y) == 0L && !(cursorVisible && cursorY == y)) y--
            return y + 1
        }

        /** Index of the first int of a cell. [y] may be -1 or [rows] for overscan. */
        fun index(x: Int, y: Int) = ((y + 1) * cols + x) * 4
    }

    private external fun nCreate(): Long
    private external fun nOpenLocal(h: Long, cols: Int, rows: Int): Boolean
    private external fun nWriteLocal(h: Long, data: ByteArray)
    private external fun nFree(h: Long)
    private external fun nSetNonce(h: Long, nonce: String)
    private external fun nFeed(h: Long, data: ByteArray)
    private external fun nCloseInput(h: Long)
    private external fun nPump(h: Long): Int
    private external fun nUpdate(h: Long, cells: ByteBuffer, dirty: ByteBuffer, hashes: ByteBuffer, meta: IntArray): Int
    private external fun nGrapheme(h: Long, i: Int): ByteArray?
    private external fun nSetTheme(h: Long, fg: Int, bg: Int, cursor: Int, ansi: IntArray)
    private external fun nSetTextOptions(h: Long, boldBright: Boolean, forcePalette: Boolean, contrast: Double)
    private external fun nScroll(h: Long, kind: Int, value: Int)
    private external fun nFind(h: Long, needle: ByteArray)
    private external fun nFindMore(h: Long, out: IntArray): Boolean
    private external fun nFindStep(h: Long, older: Boolean): Boolean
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
