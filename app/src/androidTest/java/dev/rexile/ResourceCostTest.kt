package dev.rexile

import android.graphics.Bitmap
import android.graphics.RenderNode
import android.os.Build
import android.os.Debug
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.*
import dev.rexile.data.Settings
import dev.rexile.ui.RowCache
import dev.rexile.ui.TabRow
import dev.rexile.term.Fonts
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.term.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

private fun measure(label: String, count: Int, warmup: Int = 4, work: (Int) -> Unit) {
    repeat(warmup, work)
    fun bytes() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
    fun collections() = Debug.getRuntimeStat("art.gc.gc-count").toLong()
    val samples = LongArray(count)
    val gc = collections()
    val before = bytes()
    val cpu = Debug.threadCpuTimeNanos()
    val start = System.nanoTime()
    var last = start
    repeat(count) { i ->
        work(i)
        val now = System.nanoTime()
        samples[i] = now - last
        last = now
    }
    val spent = Debug.threadCpuTimeNanos() - cpu
    val allocated = bytes() - before
    val collected = collections() - gc
    // On the Android 10 low-RAM image even a positive delta can undercount after a collection.
    val perOp = if (allocated < 0 || (Build.VERSION.SDK_INT == 29 && collected != 0L)) "n/a" else "${allocated / count}B"
    samples.sort()
    val median = (samples[(count - 1) / 2] + samples[count / 2]) / 2
    Log.i("COST", "$label: ${(last - start) / count / 1000}us $perOp allocated/op " +
        "median=${median / 1000}us p95=${samples[(95 * count - 1) / 100] / 1000}us thread=${spent / count / 1000}us/op gc=$collected")
}

@RunWith(AndroidJUnit4::class)
class SessionCostTest {
    /** Compare with the previous rebuild-then-compare algorithm on the same immutable snapshots. */
    @Test fun busySessionList() {
        val views = List(32) { i ->
            val tabs = List(16) { j ->
                val id = "$i-$j"
                Tab(id, "", id, null, listOf(Pane(id, "", TERMINAL, null, Rect4.Full, "layer", false, false)))
            }
            SessionView("$i", "project $i", 1, null, tabs)
        }
        val initial = HostState(
            order = views.map { it.id }, views = views.associateBy { it.id },
            blocks = views.flatMap { it.tabs }.associate { it.id to BlockInfo(title = "Title ${it.id}", pwd = "/home/dev/project") },
        )
        val updates = List(64) { i ->
            val id = "${i % 32}-${i % 16}"
            initial.copy(blocks = initial.blocks + (id to initial.blocks.getValue(id).copy(title = "New $i")))
        }
        val last = HashMap<String, List<TabRow>>()
        val cache = RowCache(true)
        fun rebuild(s: HostState) = s.sessions.map { v ->
            val rows = v.tabs.map { TabRow(it, s, true) }
            v to (last[v.id]?.takeIf { it == rows } ?: rows.also { last[v.id] = it })
        }
        updates.forEach { assertEquals(rebuild(it), cache.rows(it)) }
        measure("rebuild 512 tabs", 128) { rebuild(updates[it % updates.size]) }
        measure("reuse 512 tabs", 128) { cache.rows(updates[it % updates.size]) }
    }

    @Test fun segmentedInputAndOversizedBurst() {
        val t = NativeTerminal()
        try {
            assertTrue(t.openLocal(80, 24))
            t.setNonce(123u)
            val part = okio.Buffer().apply {
                write(ByteArray(123))
                writeUtf8("\rready")
                write(ByteArray(1024 * 1024))
                skip(123)
            }.snapshot()
            val pump = kotlin.concurrent.thread { while (t.pump() >= 0) { /* drain */ } }
            try {
                measure("1 MiB flattened input", 24) { t.feed(part.toByteArray()) }
                measure("1 MiB segmented input", 24) { part.write(t.input) }
                t.input.write("...FINISH!".encodeToByteArray(), 3, 6)
            } finally {
                t.closeInput()
                pump.join(5_000)
            }
            assertTrue(!pump.isAlive)
            val f = NativeTerminal.Frame()
            assertTrue(t.update(f))
            assertEquals("readyFINISH", (0 until 11).map { f.cells.get(f.index(it, 0)).toChar() }.joinToString(""))
        } finally {
            t.free()
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ResourceCostTest {
    @Test fun largePng() {
        val data = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(1536, 1024, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0x8000ff00.toInt())
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, data)
        bitmap.recycle()
        val encoded = Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP).chunked(4096)
        val message = buildString {
            encoded.forEachIndexed { i, s ->
                append("\u001b_G")
                if (i == 0) append("a=T,f=100,c=10,r=4,C=1,")
                append("m=${if (i == encoded.lastIndex) 0 else 1};$s\u001b\\")
            }
        }.encodeToByteArray()
        val t = NativeTerminal()
        try {
            assertTrue(t.openLocal(80, 24))
            val f = NativeTerminal.Frame()
            val clear = "\u001b_Ga=d,d=A\u001b\\".encodeToByteArray()
            measure("PNG 1536x1024", 10) {
                t.writeLocal(clear)
                t.writeLocal(message)
                assertTrue(t.update(f))
            }
            val p = t.placements(10, 20).single()
            assertEquals(0x8000ff00.toInt(), t.image(p.id, p.generation)!!.getPixel(1535, 1023))
        } finally {
            t.free()
        }
    }

    @Test fun updateSingleRow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val t = NativeTerminal()
        try {
            assertTrue(t.openLocal(110, 60))
            t.setTheme(Themes.builtIn.first())
            t.writeLocal(List(60) { "a different line $it" }.joinToString("\r\n").encodeToByteArray())
            val f = NativeTerminal.Frame()
            assertTrue(t.update(f))
            Log.i("COST", "110x60 buffers=${f.cellBytes.capacity() + f.dirty.capacity() + f.hashBytes.capacity()}B")
            val settings = Settings()
            val faces = Fonts.load(context, context.cacheDir, settings.font)
            instrumentation.runOnMainSync {
                val view = TerminalView(context)
                view.configure(settings, Themes.builtIn.first(), faces)
                view.showPreview(t)
                view.layout(0, 0, 1080, 1800)
                val node = RenderNode("benchmark")
                node.setPosition(0, 0, 1080, 1800)
                fun draw(text: String) {
                    t.writeLocal(text.encodeToByteArray())
                    view.scrollLines(0)
                    view.draw(node.beginRecording())
                    node.endRecording()
                }
                // Let ART compile the draw path before timing repeated updates. Moving every
                // drawing up one row also exercises reuse at a new position.
                measure("one row 110x60", 1_000, warmup = 256) { draw("\rstep $it ") }
                measure("new line 110x60", 1_000, warmup = 256) { draw("\r\nline $it ") }
            }
        } finally {
            t.free()
        }
    }
}
