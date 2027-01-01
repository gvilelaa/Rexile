package dev.rexile

import dev.rexile.term.NativeTerminal
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalBackgroundTest {
    private val theme = 0xff252525.toInt()
    private val message = 0xff484848.toInt()
    private val program = 0xff173456.toInt()
    private val frame = NativeTerminal.Frame().apply {
        meta[0] = 40
        meta[1] = 12
        meta[11] = theme
        meta[16] = 1
    }

    private fun paint(y: Int, color: Int) {
        for (x in 0 until frame.cols) frame.cells.put(frame.index(x, y) + 2, color)
    }

    @Test fun scrollingHighlightedMessagesThroughTheTopKeepsTheTheme() {
        for (top in frame.rows downTo -7) {
            for (y in 0 until frame.rows) paint(y, if (y in top until top + 7) message else 0)
            assertEquals("top=$top", theme, frame.edgeColor(true))
        }
    }

    @Test fun fullScreenBackgroundSurvivesAContrastingToolbarAndPrompt() {
        for (y in 0 until frame.rows) paint(y, program)
        paint(0, message)
        paint(10, 0)
        paint(11, message)
        assertEquals(program, frame.edgeColor(true))
        frame.cells.put(frame.index(frame.cols - 1, 1) + 2, 0)
        assertEquals(theme, frame.edgeColor(true))
    }

    @Test fun matchingRequiresAnAlternateScreenAndTheSetting() {
        for (y in 0 until frame.rows) paint(y, program)
        assertEquals(theme, frame.edgeColor(false))
        frame.meta[16] = 0
        assertEquals(theme, frame.edgeColor(true))
    }
}
