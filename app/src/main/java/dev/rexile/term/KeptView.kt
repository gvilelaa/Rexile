package dev.rexile.term

import kotlin.math.max
import kotlin.math.min

/**
 * The part of a terminal to show while the keyboard leaves room for fewer rows than it has. The terminal keeps its size,
 * so the picture moves instead, and only as far as it takes to see where typing goes.
 */
internal class KeptView {
    /** Height of the rows above the view, in its own pixels. */
    var hidden = 0f
        private set
    private var most = 0f

    /** Someone moved the picture by hand. It stays there until they type or the cursor moves. */
    private var held = false

    /** Whether a full-screen program has shown its cursor since the keyboard came. */
    private var placed = false
    private var alt = false
    private var cursor = -1 to -1

    // As they last were at the end of the output. Reading history must not move the picture by itself.
    private var used = -1
    private var prompt = -1

    fun reset() {
        hidden = 0f
        most = 0f
        held = false
        placed = false
    }

    /** Goes back to where typing shows. True if that wasn't in view for certain. */
    fun follow(): Boolean = held.also { held = false }

    /**
     * Takes in a frame of [rows] rows, each [cell] pixels high, of which [height] pixels fit. [filled] counts the rows
     * down to the last one with something on it. A cursor that's hidden or out of sight has row -1.
     */
    fun update(rows: Int, cell: Float, height: Int, fullScreen: Boolean, atEnd: Boolean, filled: Int, cursorX: Int, cursorY: Int) {
        if (!fullScreen && (atEnd || used < 0)) {
            used = filled
            prompt = cursorY
        }
        val over = rows * cell - height
        if (over <= 0f || fullScreen != alt) reset()
        alt = fullScreen
        most = max(0f, over)
        if (most == 0f) return
        val at = cursorX to cursorY
        if (cursorY >= 0 && at != cursor) {
            cursor = at
            held = false
        }
        if (!held) {
            if (!fullScreen) {
                hidden = used * cell - height
                if (prompt >= 0) hidden = min(hidden, prompt * cell)
            } else if (cursorY >= 0) {
                placed = true
                // An input often has a border and a line of hints under it.
                val near = if (height >= 8 * cell) 2 else 0
                hidden = hidden.coerceIn(min((cursorY + 1 + near) * cell - height, cursorY * cell), max(0, cursorY - near) * cell)
            } else if (!placed) {
                // Without a cursor to go by, the foot is where programs ask and say which keys they take.
                hidden = most
            }
        }
        hidden = hidden.coerceIn(0f, most)
    }

    /** Moves the picture by [dy] pixels, down when positive. Returns what's left of that at either end. */
    fun pan(dy: Float): Float {
        val to = (hidden - dy).coerceIn(0f, most)
        val went = hidden - to
        if (went != 0f) held = true
        hidden = to
        return dy - went
    }
}
