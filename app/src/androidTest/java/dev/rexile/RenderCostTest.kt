package dev.rexile

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread

/** Measures what a frame costs the engine. The numbers go to the log as COST. */
@RunWith(AndroidJUnit4::class)
class RenderCostTest {
    private fun lines(n: Int, from: Int = 0) = buildString {
        for (i in from until from + n) {
            append("\u001b[3${i % 8}mline $i \u001b[1mbold words\u001b[22m and \u001b[38;2;${i % 255};120;200mtrue color\u001b[0m then plain text to the end of it é ✓ ")
            append("\r\n")
        }
    }

    private fun open(cols: Int, rows: Int) = NativeTerminal().apply {
        assertTrue(openLocal(cols, rows))
        setTheme(Themes.builtIn[0])
        writeLocal(lines(4_000).encodeToByteArray())
    }

    @Test fun scrollsCheaply() {
        val t = open(110, 60)
        val f = NativeTerminal.Frame()
        t.update(f)
        fun pass(): List<Long> = (0 until 600).map { i ->
            t.scroll(if (i < 300) -1 else 1)
            val at = System.nanoTime()
            t.update(f)
            System.nanoTime() - at
        }
        pass()
        val times = pass().sorted()
        Log.i("COST", "scroll one line, 110x60: median=${times[300] / 1000}us p95=${times[570] / 1000}us")
        t.free()
    }

    /** Scroll a large table of zero-filled bytes with Find open. Check the painted cells too. */
    @Test fun scrollsThroughDenseMatches() {
        val t = NativeTerminal()
        try {
            assertTrue(t.openLocal(200, 80))
            t.setTheme(Themes.builtIn[0])
            val table = buildString {
                repeat(160) { row -> append(" ".repeat(row % 2)).append("00 ".repeat(66)).append("\r\n") }
            }
            t.writeLocal(table.encodeToByteArray())
            val frame = NativeTerminal.Frame()
            t.update(frame)
            val start = System.nanoTime()
            t.find("0")
            val result = IntArray(2)
            while (t.findMore(result)) { /* finish the history */ }
            assertTrue(result[0] == 160 * 132)
            assertTrue(t.findStep(older = true))
            val times = List(40) {
                t.scroll(-1)
                val at = System.nanoTime()
                assertTrue(t.update(frame))
                System.nanoTime() - at
            }
            val total = (System.nanoTime() - start) / 1000
            val warm = times.drop(10).sorted()
            assertTrue(frame.scrollOffset == 41)
            for (y in 0 until frame.rows) for (x in 0 until frame.cols) {
                val highlighted = frame.cells.get(frame.index(x, y) + 2) != 0
                val column = x - (y + frame.scrollOffset) % 2
                assertTrue(highlighted == (column in 0..197 && column % 3 < 2))
            }
            Log.i("COST", "find 0, 200x80: median=${warm[15] / 1000}us p95=${warm[28] / 1000}us search+40 frames=${total}us")
        } finally {
            t.free()
        }
    }

    /** Compare the four words of every visible cell across builds, with short and long histories. */
    @Test fun highlightsStayOnTheSameTextWhileScrolling() {
        // Reference frames from 7394a8c, with the pinned Ghostty build.
        for ((count, expected) in listOf(60 to 2311271827L, 4000 to 276826309L)) {
            val t = NativeTerminal()
            try {
                assertTrue(t.openLocal(110, 24))
                t.setTheme(Themes.builtIn[0])
                t.writeLocal(lines(count).encodeToByteArray())
                val f = NativeTerminal.Frame()
                assertTrue(t.update(f))
                // Ghostty may evict the oldest lines. The final CRLF leaves one empty row.
                val retained = f.scrollTotal - 1
                val checksum = java.util.zip.CRC32()
                for (query in listOf("bold", "color", "line", "")) {
                    t.find(query)
                    val result = IntArray(2)
                    while (t.findMore(result)) { /* finish the history */ }
                    if (query.isNotEmpty()) assertEquals(query, retained, result[0])
                    repeat(32) { step ->
                        t.scroll(if (step < 16) -1 else 1)
                        assertTrue(t.update(f))
                        val bytes = f.cellBytes.duplicate()
                        bytes.position(f.index(0, 0) * 4)
                        bytes.limit(f.index(0, f.rows) * 4)
                        checksum.update(bytes)
                        val n = (0 until f.cols).count { f.cells.get(f.index(it, 0) + 2) != 0 }
                        assertTrue(n == query.length)
                    }
                }
                assertEquals("128 frames, $count lines", expected, checksum.value)
            } finally {
                t.free()
            }
        }
    }

    /** How long the screen has to wait for the engine while output pours in. */
    @Test fun drawsDuringAFlood() {
        val t = open(110, 60)
        t.setNonce(1uL)
        val f = NativeTerminal.Frame()
        t.update(f)
        val chunk = lines(500).encodeToByteArray()
        val began = System.nanoTime()
        val pump = thread { while (t.pump() >= 0) { /* drain */ } }
        val feeder = thread {
            repeat(1_200) { t.feed(chunk) }
            t.closeInput()
        }
        val waits = ArrayList<Long>()
        while (pump.isAlive) {
            val at = System.nanoTime()
            t.update(f)
            waits += System.nanoTime() - at
            Thread.sleep(8)
        }
        feeder.join()
        val total = (System.nanoTime() - began) / 1_000_000
        waits.sort()
        Log.i("COST", "flood of ${chunk.size * 1_200L / 1_000_000}MB in ${total}ms: frames=${waits.size} median=${waits[waits.size / 2] / 1000}us p95=${waits[waits.size * 95 / 100] / 1000}us max=${waits.last() / 1000}us")
        t.free()
    }
}
