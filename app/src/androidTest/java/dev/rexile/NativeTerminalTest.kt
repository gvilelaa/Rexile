package dev.rexile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.data.Settings
import dev.rexile.term.Fonts
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.term.Themes
import java.io.ByteArrayOutputStream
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

    @Test fun previewWrapsWithoutChangingTheStream() {
        val t = open(32, 5, "abcdefghijk")
        val f = NativeTerminal.Frame()
        try {
            val copy = checkNotNull(t.reflow(8, 6))
            try {
                assertTrue(copy.update(f))
                assertEquals(8, f.cols)
                assertEquals('i', f.cells.get(f.index(0, 1)).toChar())
            } finally {
                copy.free()
            }
            t.writeLocal("l".encodeToByteArray())
            assertTrue(t.update(f))
            assertEquals(32, f.cols)
            assertEquals('l', f.cells.get(f.index(11, 0)).toChar())
        } finally {
            t.free()
        }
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

    @Test fun improvesContrastWithoutChangingSidesOrShapes() {
        fun colors(theme: dev.rexile.term.TermTheme, text: String): List<Int> {
            val t = NativeTerminal()
            assertTrue(t.openLocal(20, 3))
            t.setTheme(theme)
            t.setTextOptions(false, false, 4.5)
            t.writeLocal(text.encodeToByteArray())
            val f = NativeTerminal.Frame()
            assertTrue(t.update(f))
            return (0..3).map { f.cells.get(f.index(it, 0) + 1) }.also { t.free() }
        }
        val white = 0xFFFFFFFF.toInt()
        // Even white falls short on this red, and black would do better. It's still the theme's white.
        assertEquals(white, colors(Themes.find("Hot Dog Stand")!!, "a")[0])
        val dark = Themes.builtIn[0].copy(extended = mapOf(200 to 0xFFABCDEF.toInt()))
        val (letter, box, own, plain) = colors(dark, "\u001b[38;2;20;30;40ma\u2502\u001b[38;5;200mb\u001b[0mc")
        assertTrue(dev.rexile.term.contrast(letter, dark.background) >= 4.4)
        assertEquals(0xFF141E28.toInt(), box)
        assertEquals(0xFFABCDEF.toInt(), own)
        assertEquals(dark.foreground, plain)
    }

    /** The frame's first buffer is small. A big grid has to grow it, never write past it. */
    @Test fun growsTheFrameForBigGrids() {
        for ((cols, rows) in listOf(80 to 24, 81 to 40, 300 to 120, 500 to 200, 2 to 600)) {
            val t = open(cols, rows, "\u001b[${rows};${cols}HX")
            val f = NativeTerminal.Frame()
            assertTrue(t.update(f))
            assertEquals(cols, f.cols)
            assertTrue(f.cells.capacity() >= cols * (rows + 2) * 4)
            assertTrue(f.dirty.capacity() in (rows + 2)..maxOf(256, (rows + 2) * 2))
            assertEquals(f.dirty.capacity() * 8, f.hashBytes.capacity())
            assertEquals('X'.code, f.cells.get(f.index(cols - 1, rows - 1)))
            t.free()
        }
    }

    @Test fun splitControlRecordsAndUnterminatedInput() {
        val t = NativeTerminal()
        try {
            assertTrue(t.openLocal(80, 24))
            t.setNonce(123u)
            val prefix = "\u001b_rex1;123;"
            val resize = prefix + """{"type":"resize","cols":90,"rows":36}""" + "\u001b\\"
            for (byte in resize.encodeToByteArray()) {
                t.feed(byteArrayOf(byte))
                assertTrue(t.pump() >= 0)
            }
            val frame = NativeTerminal.Frame()
            assertTrue(t.update(frame))
            assertEquals(90, frame.cols)
            assertEquals(36, frame.rows)
            // Never allow a damaged control record to retain unbounded future output.
            t.feed(prefix.encodeToByteArray())
            assertTrue(t.pump() >= 0)
            val part = ByteArray(64 * 1024)
            repeat(16) { t.feed(part); assertTrue(t.pump() >= 0) }
            t.feed(part)
            assertEquals(NativeTerminal.EV_FAILED, t.pump())
        } finally {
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

    @Test fun onlyUnchangedHistoryCanSkipDrawing() {
        val t = open(28, 5, (1..180).joinToString("\r\n") { "history $it" })
        val f = NativeTerminal.Frame()
        try {
            t.scroll(-80)
            assertTrue(t.update(f) && !f.atBottom)
            val prior = f.meta.copyOf()
            val rows = LongArray(f.rows + 1) { f.visibleHash(it - 1) }
            fun matches(meta: IntArray = prior) = f.matchesHistory(meta) { y -> rows[y + 1] }
            repeat(10) {
                t.writeLocal("\r\nnew line $it".encodeToByteArray())
                assertTrue(t.update(f) && matches())
            }
            // Include geometry, cursor and password state, selection, colors and image generation.
            for (i in prior.indices) if (i != 2 && i !in 13..15) {
                assertTrue("Ignored metadata field $i", !matches(prior.copyOf().apply { this[i]++ }))
            }
            t.selectWord(0, 0)
            assertTrue(t.update(f) && f.hasSelection && !matches())
            t.clearSelection()
            t.scroll(-1)
            assertTrue(t.update(f) && !matches())
            t.scrollToBottom()
            assertTrue(t.update(f) && f.atBottom)
            assertTrue(!f.matchesHistory(f.meta) { y -> f.visibleHash(y) })
        } finally {
            t.free()
        }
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
        assertEquals(y, t.findRow())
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

    @Test fun wrappedHighlightsFollowTheSelectionAndNewOutput() {
        val t = open(10, 4, "abcdefghNEEDLE\r\nNEEDLE")
        try {
            val f = NativeTerminal.Frame()
            fun find(text: String): Int {
                t.find(text)
                val counts = IntArray(2)
                while (t.findMore(counts)) { /* finish the history */ }
                assertTrue(t.update(f))
                return counts[0]
            }
            fun bg(x: Int, y: Int) = f.cells.get(f.index(x, y) + 2)
            assertEquals(2, find("NEEDLE"))
            val normal = bg(8, 0)
            assertNotEquals(0, normal)
            assertEquals(normal, bg(3, 1))
            assertEquals(0, bg(4, 1))
            assertTrue(t.findStep(true))
            t.update(f)
            val chosen = bg(0, 2)
            assertNotEquals(normal, chosen)
            assertNotEquals(0, chosen)
            assertTrue(t.findStep(true))
            t.update(f)
            assertEquals(chosen, bg(8, 0))
            assertEquals(chosen, bg(3, 1))
            assertEquals(normal, bg(0, 2))
            t.writeLocal("\r\nNEEDLE".encodeToByteArray())
            t.update(f)
            assertEquals(normal, bg(0, 3))
            assertEquals(1, find("abc"))
            assertEquals(0, bg(0, 3))
            assertNotEquals(0, bg(0, 0))
            assertEquals(0, find("absent"))
            assertEquals(0, bg(0, 0))
        } finally {
            t.free()
        }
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
        assertEquals(0, t.promptRow(4, -1))
        assertEquals(-1, t.promptRow(-1, -1))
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

    private fun kitty(control: String, data: ByteArray) = "\u001b_G$control;${android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)}\u001b\\"

    @Test fun showsImagesInTheirCells() {
        val red = ByteArray(4 * 4 * 3) { if (it % 3 == 0) 0xFF.toByte() else 0 }
        val t = open(20, 8, "ab" + kitty("a=T,f=24,s=4,v=4,c=4,r=2,C=1", red) + "\r\n\r\nafter")
        val f = NativeTerminal.Frame()
        t.update(f)
        assertTrue(f.imageChanges > 0)
        val p = t.placements(30, 60).single()
        assertEquals(2, p.col)
        assertEquals(0, p.row)
        // Four cells by two, in this screen's cells and not the sender's.
        assertEquals(120f, p.width)
        assertEquals(120f, p.height)
        val b = t.image(p.id, p.generation)!!
        assertEquals(4, b.width)
        assertEquals(0xFFFF0000.toInt(), b.getPixel(3, 3))
        assertEquals("An image that was replaced is gone", null, t.image(p.id, p.generation + 1))
        val before = f.imageChanges
        t.update(f)
        assertEquals(before, f.imageChanges)
        t.writeLocal("\u001b_Ga=d\u001b\\".encodeToByteArray())
        t.update(f)
        assertNotEquals(before, f.imageChanges)
        assertTrue(t.placements(30, 60).isEmpty())
        t.free()
    }

    /** A program can print images without end. The app keeps the newest 48 MiB and lets go of everything on close. */
    @Test fun imagesStayWithinTheirLimitAndLeaveWithTheTerminal() {
        val watch = MemoryWatch()
        val t = open(80, 40)
        t.setNonce(1uL)
        val pixels = ByteArray(1024 * 1024 * 3)
        val producer = kotlin.concurrent.thread {
            val random = java.util.Random(1)
            repeat(40) { i ->
                random.nextBytes(pixels)
                val data = Base64.encode(pixels, Base64.NO_WRAP)
                val out = ByteArrayOutputStream(data.size + 65_536)
                for (at in data.indices step 4096) {
                    val more = if (at + 4096 < data.size) 1 else 0
                    out.write((if (at == 0) "\u001b_Ga=T,q=2,f=24,s=1024,v=1024,c=8,r=4,i=${i + 1},m=$more;" else "\u001b_Gm=$more;").encodeToByteArray())
                    out.write(data, at, minOf(4096, data.size - at))
                    out.write("\u001b\\".encodeToByteArray())
                }
                out.write("\r\n".encodeToByteArray())
                t.feed(out.toByteArray())
            }
            t.closeInput()
        }
        while (t.pump() >= 0) { /* drain */ }
        producer.join()
        val peak = watch.stop() - watch.before
        val f = NativeTerminal.Frame()
        assertTrue(t.update(f))
        // Four rows each and the cursor's below, so the screen has the last ten. The scrollback has the rest.
        val shown = t.placements(10, 20).map { it.id }.toSet()
        assertTrue("$shown", shown.containsAll((32L..40L).toList()))
        // The test's own buffers are in the Java heap.
        assertTrue("$peak", peak.mallocKb < 64 * 1024)
        t.free()
        val left = MemoryWatch.settled() - watch.before
        android.util.Log.i("COST", "120 MiB of live images peak[$peak] left[$left]")
        assertTrue("$left", left.gone())
    }

    @Test fun decodesPngsAndDrawsThem() {
        val png = ByteArrayOutputStream().also { o -> Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00FF00.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, o) }.toByteArray()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            for (z in listOf(0, -1)) {
                val t = open(20, 8, kitty("a=T,f=100,c=10,r=4,C=1,z=$z", png))
                val view = TerminalView(context)
                val settings = Settings()
                view.configure(settings, Themes.builtIn.first(), Fonts.load(context, context.cacheDir, settings.font))
                view.showPreview(t)
                view.layout(0, 0, 480, 500)
                val image = Bitmap.createBitmap(480, 500, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                assertEquals("z=$z", 0xFF00FF00.toInt(), image.getPixel(120, 20))
                assertEquals(Themes.builtIn.first().background, image.getPixel(400, 20))
                t.free()
                val red = ByteArray(4 * 4 * 3) { if (it % 3 == 0) 0xff.toByte() else 0 }
                val next = open(20, 8, kitty("a=T,f=24,s=4,v=4,c=10,r=4,C=1,z=$z", red))
                try {
                    view.showPreview(next)
                    view.draw(Canvas(image))
                    assertEquals("IDs can repeat across snapshots", 0xffff0000.toInt(), image.getPixel(120, 20))
                } finally {
                    next.free()
                }
            }
        }
        assertEquals(null, NativeTerminal.decodePng("not a png".encodeToByteArray()))
    }

    /** Programs draw images through cells that hold a private character, which must never show as text. */
    @Test fun placeholdersAreNotText() {
        val t = open(20, 4, "x\uDBFB\uDEEE\u0305\u0305y")
        val f = NativeTerminal.Frame()
        t.update(f)
        assertEquals('x'.code, f.cells.get(f.index(0, 0)))
        assertEquals(0, f.cells.get(f.index(1, 0)))
        assertEquals('y'.code, f.cells.get(f.index(2, 0)))
        t.free()
    }

    @Test fun mouseSelectionKeepsItsAnchor() {
        val t = open(20, 4, "abcdef\r\nghijkl\r\nmnopqr")
        val f = NativeTerminal.Frame()
        t.update(f)
        t.startSelection(3, 1, rectangle = false)
        t.stretchSelection(5, 1)
        assertEquals("jkl", t.selectionText())
        t.stretchSelection(2, 0)
        t.stretchSelection(4, 0)
        assertEquals("ef\nghij", t.selectionText())
        t.startSelection(1, 0, rectangle = true)
        t.stretchSelection(2, 2)
        assertEquals("bc\nhi\nno", t.selectionText())
        t.free()
    }

    @Test fun cursorBlinksOnlyWhenAsked() {
        val t = open(20, 4)
        val f = NativeTerminal.Frame()
        for ((code, blinks) in listOf("5" to true, "2" to false, "1" to true, "6" to false)) {
            t.writeLocal("\u001b[$code q".encodeToByteArray())
            t.update(f)
            assertEquals("DECSCUSR $code", blinks, f.cursorBlinking)
        }
        t.free()
    }
}
