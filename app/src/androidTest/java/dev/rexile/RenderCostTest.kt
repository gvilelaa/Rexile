package dev.rexile

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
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
