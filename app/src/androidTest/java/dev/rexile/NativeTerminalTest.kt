package dev.rexile

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the native engine without a server. */
@RunWith(AndroidJUnit4::class)
class NativeTerminalTest {
    private fun open(cols: Int, rows: Int, text: String = "") = NativeTerminal().apply {
        assertTrue(openLocal(cols, rows))
        setTheme(Themes.builtIn[0])
        writeLocal(text.encodeToByteArray())
    }

    /** The frame's first buffer is small. A big grid has to grow it, never write past it. */
    @Test fun growsTheFrameForBigGrids() {
        for ((cols, rows) in listOf(80 to 24, 81 to 40, 300 to 120, 500 to 200)) {
            val t = open(cols, rows, "\u001b[${rows};${cols}HX")
            val f = NativeTerminal.Frame()
            assertTrue(t.update(f))
            assertEquals(cols, f.cols)
            assertTrue(f.cells.capacity() >= cols * (rows + 2) * 4)
            assertEquals('X'.code, f.cells.get(f.index(cols - 1, rows - 1)))
            t.free()
        }
    }

    @Test fun onlyMarksChangedRowsDirty() {
        val t = open(40, 10, "a\r\nb\r\nc")
        val f = NativeTerminal.Frame()
        t.update(f)
        t.update(f)
        assertEquals(0, (0..11).sumOf { f.dirty.get(it).toInt() })
        t.writeLocal("d".encodeToByteArray())
        t.update(f)
        assertEquals(1, f.dirty.get(3).toInt())
        assertEquals(0, f.dirty.get(6).toInt())
        t.free()
    }

    @Test fun joinsWrappedLinks() {
        val url = "https://example.com/a/rather/long/path?with=query"
        val t = open(20, 8, "see $url.")
        val f = NativeTerminal.Frame()
        t.update(f)
        assertEquals(url, Links.at(f, 6, 0))
        assertEquals(url, Links.at(f, 3, 1))
        assertEquals(null, Links.at(f, 1, 0))
        t.free()
    }

    @Test fun findsHyperlinks() {
        val t = open(40, 4, "\u001b]8;;https://rex.example/x\u001b\\here\u001b]8;;\u001b\\ not")
        assertEquals("https://rex.example/x", t.hyperlink(2, 0))
        assertEquals(null, t.hyperlink(6, 0))
        t.free()
    }

    @Test fun ignoresCallsAfterFree() {
        val t = open(10, 4)
        t.free()
        t.writeLocal("x".encodeToByteArray())
        t.free()
        assertEquals(false, t.update(NativeTerminal.Frame()))
        assertEquals(NativeTerminal.EV_CLOSED, t.pump())
    }
}
