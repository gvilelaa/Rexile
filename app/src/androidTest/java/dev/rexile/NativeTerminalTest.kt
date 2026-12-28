package dev.rexile

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.data.Settings
import dev.rexile.term.Fonts
import dev.rexile.term.TerminalView
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

    @Test(timeout = 15_000) fun drainsBurstInOrderAndUnblocksProducerOnClose() {
        val t = open(80, 24)
        t.setNonce(1uL)
        val chunk = ByteArray(64 * 1024) { 0 }
        val producer = kotlin.concurrent.thread {
            repeat(64) { t.feed(chunk) }
            t.feed("finished".encodeToByteArray())
            t.closeInput()
        }
        while (t.pump() >= 0) { /* drain */ }
        producer.join()
        val f = NativeTerminal.Frame()
        assertTrue(t.update(f))
        assertEquals("finished", (0..7).map { f.cells.get(f.index(it, 0)).toChar() }.joinToString(""))
        t.free()

        val paused = open(80, 24)
        repeat(8) { paused.feed(chunk) }
        val waiting = kotlin.concurrent.thread { paused.feed(chunk) }
        paused.closeInput()
        waiting.join()
        paused.free()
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

    /** Scrolling reuses the drawing of a row by its fingerprint, so the same row has to keep it wherever it goes. */
    @Test fun rowsKeepTheirFingerprintsWhenTheyMove() {
        val t = open(20, 5, (1..50).joinToString("\r\n") { "line $it 👩‍💻" })
        val f = NativeTerminal.Frame()
        t.update(f)
        val before = (0..4).map(f::hash)
        assertEquals(5, before.toSet().size)
        t.scroll(-2)
        t.update(f)
        assertEquals(before.take(3), (2..4).map(f::hash))
        t.scrollToBottom()
        t.selectWord(0, 0)
        t.update(f)
        assertNotEquals("A selection changes how a row looks", before[0], f.hash(0))
        t.free()
    }

    @Test fun scrollingHighlightStaysInItsRow() {
        val run = InstrumentationRegistry.getInstrumentation()
        run.runOnMainSync {
            val context = run.targetContext
            val theme = Themes.builtIn.first()
            val t = open(20, 8, "\u001b[?1049h\u001b[2;1H\u001b[7m" + " ".repeat(20) + "\u001b[0m\u001b[8;1H\n")
            try {
                val view = TerminalView(context)
                val settings = Settings()
                view.configure(settings, theme, Fonts.load(context, context.cacheDir, settings.font))
                view.showPreview(t)
                view.layout(0, 0, 480, 500)
                val image = Bitmap.createBitmap(480, 500, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                assertEquals(theme.foreground, image.getPixel(240, 8))
                assertEquals(theme.background, image.getPixel(240, 150))
            } finally {
                t.free()
            }
        }
    }

    @Test fun countsRowsInUse() {
        val t = open(20, 6, "a\r\nb")
        val f = NativeTerminal.Frame()
        t.update(f)
        assertEquals(2, f.used())
        assertEquals(0L, f.hash(4))
        t.writeLocal("\r\n\r\n".encodeToByteArray())
        t.update(f)
        assertEquals("The cursor's row counts", 4, f.used())
        t.free()
    }

    @Test fun findsTextInTheHistory() {
        val t = open(30, 5, (1..400).joinToString("\r\n") { if (it % 100 == 7) "needle $it" else "hay $it" })
        val out = IntArray(2)
        t.find("NEEDLE")
        while (t.findMore(out)) Unit
        assertEquals(4, out[0])
        val f = NativeTerminal.Frame()
        assertTrue(t.findStep(older = true))
        t.findMore(out)
        assertEquals(0, out[1])
        t.update(f)
        assertTrue("needle 307" in Links.screenText(f))
        val y = Links.screenText(f).lines().indexOfFirst { it.startsWith("needle 307") }
        assertNotEquals("The match is painted", 0, f.cells.get(f.index(0, y) + 2))
        assertEquals(0, f.cells.get(f.index(8, y) + 2))
        t.findStep(older = true)
        t.update(f)
        assertTrue("needle 207" in Links.screenText(f))
        t.find("")
        t.update(f)
        assertEquals(0, (0 until f.rows).sumOf { r -> (0 until f.cols).count { f.cells.get(f.index(it, r) + 2) != 0 } })
        t.free()
    }

    @Test fun jumpsBetweenPrompts() {
        fun prompt(i: Int) = "\u001b]133;A\u001b\\$ \u001b]133;B\u001b\\cmd $i\r\n\u001b]133;C\u001b\\" + (1..8).joinToString("") { "out $i.$it\r\n" } + "\u001b]133;D\u001b\\"
        val t = open(30, 5, (1..6).joinToString("", transform = ::prompt))
        t.scrollPrompts(-1)
        val f = NativeTerminal.Frame()
        t.update(f)
        assertTrue(Links.screenText(f), Links.screenText(f).startsWith("$ cmd 6"))
        t.scrollPrompts(-2)
        t.update(f)
        assertTrue(Links.screenText(f), Links.screenText(f).startsWith("$ cmd 4"))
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
