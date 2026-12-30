package dev.rexile

import dev.rexile.data.Settings
import dev.rexile.data.decodeSettings
import dev.rexile.data.encodeSettings
import dev.rexile.term.KeptView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A grid of 40 rows, each 10 pixels high, in a view that the keyboard makes shorter. */
class KeptViewTest {
    private val view = KeptView()

    private fun shell(height: Int, filled: Int, cursor: Int = filled - 1, atEnd: Boolean = true) =
        view.run { update(40, 10f, height, false, atEnd, filled, 0, if (atEnd) cursor else -1); hidden }

    private fun program(height: Int, cursor: Int, x: Int = 0) =
        view.run { update(40, 10f, height, true, true, 40, x, cursor); hidden }

    @Test fun aPromptThatFitsStaysWhereItIs() {
        assertEquals(0f, shell(400, 5))
        assertEquals(0f, shell(200, 5))
        assertEquals(0f, shell(200, 20))
    }

    @Test fun aPromptBehindTheKeyboardComesJustAboveIt() {
        assertEquals(10f, shell(200, 21))
        assertEquals(200f, shell(200, 40))
        assertEquals(0f, shell(400, 40))
    }

    @Test fun aMenuUnderThePromptNeverPushesItOut() = assertEquals(50f, shell(200, 40, cursor = 5))

    /** The first scrolled line must move by one line, even when the screen has empty rows at its foot. */
    @Test fun readingHistoryDoesNotMoveThePicture() {
        assertEquals(100f, shell(200, 30))
        assertEquals(100f, shell(200, 31, atEnd = false))
        assertEquals(100f, shell(200, 40, atEnd = false))
    }

    @Test fun aProgramMovesOnlyAsFarAsItsCursorNeeds() {
        assertEquals(0f, program(200, 3))
        assertEquals(0f, program(200, 17))
        assertEquals(10f, program(200, 18))
        assertEquals(200f, program(200, 39))
        // Back up inside of what shows, nothing moves until the cursor nears the edge.
        assertEquals(200f, program(200, 22))
        assertEquals(190f, program(200, 21))
        assertEquals(0f, program(400, 39))
    }

    @Test fun aProgramWithoutACursorShowsItsFoot() {
        assertEquals(100f, program(300, -1))
        assertEquals(200f, program(200, -1))
        // Its cursor shows up in a dialog, and hiding it again to draw moves nothing.
        assertEquals(80f, program(200, 10))
        assertEquals(80f, program(200, -1))
    }

    @Test fun aFingerMovesItAndTypingTakesItBack() {
        program(200, 39)
        assertEquals(0f, view.pan(150f))
        assertEquals(50f, program(200, 39))
        assertEquals(30f, view.pan(80f))
        assertEquals(0f, program(200, 39))
        assertTrue(view.follow())
        assertEquals(200f, program(200, 39))
        assertFalse(view.follow())
        view.pan(150f)
        assertEquals(200f, program(200, 39, x = 1))
    }

    @Test fun nothingToMoveLeavesTheScrollToTheProgram() {
        program(400, 39)
        assertEquals(25f, view.pan(25f))
        assertEquals(-25f, view.pan(-25f))
    }

    @Test fun eachPaneHasItsOwnChoice() {
        val old = decodeSettings("{}")
        assertFalse(old.isSteady("home", "a"))
        val s = decodeSettings(encodeSettings(old.steady("home", "a", true).steady("home", "a", true)))
        assertEquals(listOf("home/a"), s.steadyPanes)
        assertTrue(s.isSteady("home", "a"))
        assertFalse(s.isSteady("home", "b"))
        assertFalse(s.isSteady("work", "a"))
        assertFalse(s.steady("home", "a", false).isSteady("home", "a"))
        assertEquals(200, (0..250).fold(Settings()) { all, i -> all.steady("home", "$i", true) }.steadyPanes.size)
    }
}
