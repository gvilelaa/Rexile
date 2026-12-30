package dev.rexile

import dev.rexile.core.KeySpec
import dev.rexile.core.ServerOs
import dev.rexile.term.ScreenReader
import dev.rexile.term.ScreenReader.Page
import dev.rexile.ui.key
import dev.rexile.ui.line
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenReaderTest {
    /** A screen of [rows] rows with the cursor in the last of [lines]. */
    private fun page(vararg lines: String, rows: Int = 12, total: Int = lines.size) = Page(lines.toList() + List(rows - lines.size) { "" }, lines.lastIndex, total)

    @Test fun readsWhatACommandPrinted() =
        assertEquals("one\ntwo", ScreenReader.news(page("$ ls"), page("$ ls", "one", "two", "$")))

    @Test fun readsAQuestionOnTheLineOfTheCursor() =
        assertEquals("Overwrite? [y/N]", ScreenReader.news(page("$ cp a b"), page("$ cp a b", "Overwrite? [y/N]")))

    @Test fun leavesTypingToTheKeyboard() {
        assertNull(ScreenReader.news(page("$"), page("$ git st")))
        assertNull(ScreenReader.news(page("$ a", "x", "$"), page("$ a", "x", "$ export TOKEN=abc")))
    }

    @Test fun neverReadsAPastedCommandBack() =
        assertEquals("done", ScreenReader.news(page("a", "$"), page("a", "$ export TOKEN=abc", "done", "$")))

    @Test fun saysNothingWhenNothingChanged() = assertNull(ScreenReader.news(page("a", "$"), page("a", "$")))

    @Test fun findsNewLinesAfterTheScreenScrolled() {
        val was = page("a", "b", "c", "$ x", rows = 4)
        assertEquals("d", ScreenReader.news(was, Page(listOf("c", "$ x", "d", "$"), 3, 6)))
    }

    @Test fun onlyCountsLongOutput() {
        val was = page("$ seq 300")
        val now = (290..300).map { "$it" } + "$"
        assertEquals("300 new lines. 300", ScreenReader.news(was, Page(now, 11, 302)))
        // A full history doesn't grow any more.
        assertEquals("Many new lines. 300", ScreenReader.news(Page(was.lines, 0, 9_000), Page(now, 11, 9_000)))
        val some = List(9) { "line $it" }
        assertEquals("9 new lines. line 8", ScreenReader.news(page("$ x"), page("$ x", *some.toTypedArray(), "$")))
    }

    @Test fun aResizeIsNotOutput() {
        val before = page("c", "d", "$", rows = 3, total = 5)
        assertNull(ScreenReader.news(before, page("a", "b", "c", "d", "$", rows = 5, total = 5)))
        assertNull(ScreenReader.news(before, Page(listOf("cc", "dd", "$"), 2, 9, 40)))
    }

    @Test fun readsOnlyThePartThatAProgramRedrew() =
        assertEquals("Status: failed", ScreenReader.news(page("Title", "Status: ok", "Help", "End", rows = 4), page("Title", "Status: failed", "Help", "End", rows = 4)))

    @Test fun leavesOutFramesAndSpinners() {
        assertEquals("Do you want to proceed?", ScreenReader.spoken("│ Do you want to proceed?   │"))
        assertEquals("", ScreenReader.spoken("╭────────╮"))
        assertEquals("Building 3/8", ScreenReader.spoken("⠹ Building   3/8 ████░░░"))
        assertNull(ScreenReader.news(page("$ x", "● 12", "$"), page("$ x", "● ...", "$")))
    }

    @Test fun aLineCanBeSpelled() {
        fun walk(text: String, words: Boolean, forward: Boolean) = generateSequence(ScreenReader.next(text, null, words, forward)) { ScreenReader.next(text, it, words, forward) }.map { text.substring(it) }.toList()
        assertEquals(listOf("a", "/", "é", "👍"), walk("a/é👍", words = false, forward = true))
        assertEquals(listOf("cd", "usr", "lib64"), walk("cd /usr/lib64;", words = true, forward = true))
        assertEquals(listOf("lib64", "usr", "cd"), walk("cd /usr/lib64;", words = true, forward = false))
        // The line got shorter meanwhile.
        assertEquals(0..1, ScreenReader.next("ab", 7..9, words = true, forward = false))
        assertNull(ScreenReader.next("", null, words = false, forward = true))
    }

    @Test fun keysHaveWordsForTheirSymbols() {
        assertEquals("Ctrl+C", key("^C", "ctrl+c").spoken(ServerOs.Linux))
        assertEquals("Up, Enter", key("↑↵", "up", "enter").spoken(ServerOs.Linux))
        assertEquals("Shift+Tab", KeySpec.spoken("shift+tab"))
        assertEquals("Page Up", KeySpec.spoken("page_up"))
        assertEquals("/model", line("/model").spoken(ServerOs.Linux))
    }
}
