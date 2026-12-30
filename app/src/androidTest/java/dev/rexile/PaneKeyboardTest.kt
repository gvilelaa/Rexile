package dev.rexile

import android.content.ComponentCallbacks
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.HostHub
import dev.rexile.core.int
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.CellMetrics
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import java.io.File
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the soft keyboard does to a terminal: the resizes that reach the server, and which rows are left in view. */
@RunWith(AndroidJUnit4::class)
class PaneKeyboardTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = context.graph.store
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"

    /** The rows of the grid that are in view, the cursor's row, how many there are, and where they're drawn. */
    private data class Seen(val rows: IntRange, val cursor: Int, val all: Int, val top: Float, val cell: Float, val text: String) {
        fun middle(row: Int) = top + (row + 0.5f) * cell
    }

    private inner class Desk(val activity: MainActivity, val c: Controller, val hub: HostHub, val net: BadNetwork, val sid: String, val bid: String) {
        val resizes get() = count(".resize")
        val claims get() = count(".own_block")
        private fun count(method: String) = net.sent.entries.filter { it.key.endsWith(method) }.sumOf { it.value.get() }

        fun view(block: String = bid): TerminalView = main {
            fun all(v: View): List<TerminalView> = if (v is TerminalView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty()
            all(activity.window.decorView).first { it.session()?.blockId == block && it.isAttachedToWindow }
        }

        suspend fun size(block: String = bid) = hub.terminal(sid, block, "size").run { int("columns")!! to int("rows")!! }

        suspend fun run(line: String, block: String = bid) {
            hub.terminal(sid, block, "write") { put("data", kotlinx.serialization.json.JsonPrimitive("$line\r")) }
            delay(700)
        }

        fun keyboardHeight() = main { ViewCompat.getRootWindowInsets(activity.window.decorView)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom }

        /** Opens or closes the keyboard and waits until everything that follows from it is over. */
        suspend fun keyboard(open: Boolean, block: String = bid) {
            val v = view(block)
            main { if (open) v.showKeyboard() else v.hideKeyboard() }
            withTimeout(8_000) { while ((keyboardHeight() > 0) != open) delay(50) }
            settle()
        }

        suspend fun settle() = delay(1_500)
        fun steady(on: Boolean, block: String = bid) = main { c.keepSize(hub, block, on) }

        fun seen(block: String = bid): Seen = view(block).let { v ->
            main {
                fun <T> field(name: String): T {
                    @Suppress("UNCHECKED_CAST")
                    return TerminalView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(v) as T
                }
                val f = field<NativeTerminal.Frame>("frame")
                val cell = field<CellMetrics>("metrics").cellH * field<Float>("scale")
                // A screen without history above it comes down by its own offset.
                val top = field<Float>("gridTop") + field<Float>("shift") * field<Float>("scale")
                val first = kotlin.math.ceil((-top / cell).toDouble() - 0.01).toInt().coerceAtLeast(0)
                val last = kotlin.math.floor((v.height - top) / cell + 0.01).toInt().coerceAtMost(f.rows) - 1
                Seen(first..last, f.cursorY, f.rows, top, cell, Links.screenText(f, field<NativeTerminal?>("painterFor")))
            }
        }

        fun report(what: String, block: String = bid) {
            val (rows, cursor, all) = seen(block)
            Log.i("KEYS", "$what: rows $rows of $all in view, cursor on $cursor, keyboard ${keyboardHeight()} px, resizes $resizes, claims $claims")
        }

        fun assertCursorInView(what: String, block: String = bid) {
            report(what, block)
            val (rows, cursor) = seen(block)
            assertTrue("$what: the cursor on row $cursor is out of $rows", cursor in rows)
        }

        fun capture(name: String) {
            if (arguments.getString("captureKeyboard") != "true") return
            for (dark in listOf(false, true)) {
                store.updateSettings { it.copy(colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) }
                SystemClock.sleep(1_200)
                val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                File(context.cacheDir, "keyboard-$name-${if (dark) "dark" else "light"}.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
            }
        }
    }

    private fun <T> main(f: () -> T): T {
        var out: Result<T>? = null
        instrumentation.runOnMainSync { out = runCatching(f) }
        return out!!.getOrThrow()
    }

    /** One shell in the app on a clean install, behind a proxy that names what the app sends. */
    private fun desk(settings: Settings = Settings(), test: suspend Desk.() -> Unit) = runBlocking {
        assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
        val before = store.settings.value
        val at = URI(server)
        val net = BadNetwork(at.host, at.port)
        store.updateSettings { settings.copy(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = before.defaults) }
        val host = Host(name = "Keyboard", addresses = listOf(net.url))
        store.putHost(host)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            withTimeout(120_000) {
                val c = context.graph.activeWindow.first { it != null }!!
                val hub = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
                val (sid, bid) = hub.newSession("Keyboard test")
                try {
                    hub.state.first { it.findBlock(bid) != null }
                    main { c.open(hub, sid, bid) }
                    delay(2_500)
                    Desk(activity, c, hub, net, sid, bid).apply { run("PS1='$ '; clear") }.test()
                } finally {
                    hub.closeSession(sid)
                }
            }
        } finally {
            main { activity.finish() }
            store.removeHost(host.id)
            store.updateSettings { before }
            net.close()
            delay(400)
        }
    }

    private val fullScreen = "printf '\\033[?1049h\\033[2J'; for i in $(seq 1 \$((\$(stty size | cut -d' ' -f1) - 1))); do echo \"line \$i\"; done; printf 'foot\\033[%s;5H'"

    @Test fun aSteadyPaneSendsNoResizeAndShowsThePrompt() = desk {
        steady(true)
        val size = size()
        net.reset()
        keyboard(true)
        // A prompt near the top has nothing to move for.
        assertEquals(0, seen().rows.first)
        assertCursorInView("short output")
        run("seq 1 200")
        assertCursorInView("full screen of output")
        assertTrue("Part of the grid is behind the keyboard", seen().rows.first > 0)
        capture("steady")
        // A full-screen program with its cursor at the top, and then at the foot.
        run(fullScreen.format("2") + "; sleep 3")
        assertEquals(0, seen().rows.first)
        assertCursorInView("program, cursor at the top")
        delay(3_000)
        run(fullScreen.format("999") + "; sleep 3")
        assertCursorInView("program, cursor at the foot")
        assertTrue(seen().rows.first > 0)
        delay(3_000)
        run("printf '\\033[?1049l'")
        keyboard(false)
        assertEquals("Everything fits again", seen().all, seen().rows.count())
        assertEquals("Resizes sent", 0, resizes)
        assertEquals(size, size())
    }

    @Test fun aPaneThatResizesDoesItOnceAndAgreesWithTheServer() = desk {
        val before = size()
        run("seq 1 200")
        net.reset()
        keyboard(true)
        assertCursorInView("resized")
        capture("resizing")
        assertEquals("Resizes sent", 1, resizes)
        val (rows, _, all) = seen()
        assertEquals("The whole grid is in view", all, rows.count())
        assertEquals(before.first to all, size())
        assertTrue(all < before.second)
        keyboard(false)
        assertEquals(2, resizes)
        assertEquals(before, size())
    }

    @Test fun theChoiceBelongsToOnePane() = desk {
        val (other, block) = hub.newSession("Keyboard test 2")
        try {
            steady(true)
            hub.state.first { it.findBlock(block) != null }
            main { c.open(hub, other, block) }
            delay(2_500)
            net.reset()
            keyboard(true, block)
            assertEquals("The other pane still resizes", 1, resizes)
        } finally {
            hub.closeSession(other)
        }
    }

    /** With the choice changed while the keyboard is open, the pane takes its new size once. */
    @Test fun changingTheChoiceResizesOnce() = desk {
        val before = size()
        keyboard(true)
        net.reset()
        steady(true)
        settle()
        assertEquals(1, resizes)
        assertEquals(before, size())
        steady(false)
        settle()
        assertEquals(2, resizes)
        assertEquals(seen().all, size().second)
    }

    @Test fun aPaneSizedElsewhereClaimsNothing() = desk(Settings(resizeOnOpen = false)) {
        val size = size()
        net.reset()
        steady(true)
        settle()
        keyboard(true)
        run("seq 1 200")
        assertCursorInView("sized elsewhere")
        capture("elsewhere")
        steady(false)
        settle()
        steady(true)
        keyboard(false)
        assertEquals("Resizes sent", 0, resizes)
        assertEquals("Claims sent", 0, claims)
        assertEquals(size, size())
    }

    /**
     * Turning the device with the keyboard open sizes the grid for the screen without one, so closing it changes
     * nothing. On its side a phone also hides the header while the keyboard is open.
     */
    @Test fun turningWithTheKeyboardOpenLeavesRoomForAllRows() = desk {
        steady(true)
        keyboard(true)
        try {
            fun upright() = main { activity.resources.configuration.run { screenHeightDp > screenWidthDp } }
            val was = upright()
            main { activity.requestedOrientation = if (was) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            delay(3_000)
            assumeTrue("Android keeps large screens as they are", upright() != was)
            assertTrue("Nothing is left for the terminal", view().height > 1)
            report("turned")
            val turned = size()
            assertCursorInView("turned")
            net.reset()
            if (keyboardHeight() > 0) keyboard(false)
            report("turned, keyboard closed")
            assertEquals("Resizes sent", 0, resizes)
            assertEquals(turned, size())
            keyboard(true)
            report("turned, keyboard open again")
            assertEquals("Resizes sent", 0, resizes)
            capture("turned")
        } finally {
            main { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            delay(2_000)
        }
    }

    /**
     * Before Android 13 the app hears of a turn a moment before the activity does. Compose reads the window's size at the
     * first layout after that and not again, so a layout in between left it with the old height: the header and the
     * suggested keys stayed, and took all of a low window. The keyboard's own animation can cause that layout.
     */
    @Test fun aLayoutInTheMiddleOfATurnLeavesRoomForTheTerminal() = desk {
        fun window() = main { activity.window.decorView.run { width to height } }
        fun turn(to: Int) = main { activity.requestedOrientation = to }
        val between = object : ComponentCallbacks {
            override fun onConfigurationChanged(c: Configuration) = activity.window.decorView.viewTreeObserver.dispatchOnGlobalLayout()
            @Deprecated("Deprecated in Java") override fun onLowMemory() {}
        }
        keyboard(true)
        val (width, height) = window()
        assumeTrue("Needs an upright phone", width < height)
        try {
            turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
            delay(3_000)
            assumeTrue("Android keeps large screens as they are", window().first > window().second)
            if (keyboardHeight() == 0) keyboard(true)
            val expected = view().height
            assertTrue("Nothing is left for the terminal", expected > 1)
            turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
            delay(3_000)
            // After Compose's own callback, which was there first.
            main { context.applicationContext.registerComponentCallbacks(between) }
            turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
            delay(3_000)
            if (keyboardHeight() == 0) keyboard(true)
            report("turned with a layout in between")
            assertEquals("Height of the terminal", expected, view().height)
        } finally {
            main { context.applicationContext.unregisterComponentCallbacks(between) }
            turn(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            delay(2_000)
        }
    }

    /** A tap reaches the row under the finger, and neither it nor the composer changes the grid. */
    @Test fun tapsAndTheComposerWorkWhileThePictureIsMoved() = desk {
        steady(true)
        run("seq 1 200")
        net.reset()
        keyboard(true)
        run("printf '\\033[?1000h\\033[?1006h'; cat -v")
        val seen = seen()
        assertTrue(seen.rows.first > 0)
        val v = view()
        val row = seen.rows.first + 3
        main {
            val at = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(at, at + 40, action, 200f, seen.middle(row), 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
        delay(1_000)
        val text = seen().text
        val hit = Regex("\\^\\[\\[<0;\\d+;(\\d+)M").find(text)?.groupValues?.get(1)?.toInt()
        Log.i("KEYS", "tapped row ${row + 1}, the program heard $hit")
        assertEquals("The program's row", row + 1, hit)
        run("\u0003printf '\\033[?1000l\\033[?1006l'")
        main { c.run("client.composer.open") }
        settle()
        assertCursorInView("composer")
        capture("composer")
        assertEquals("Resizes sent", 0, resizes)
    }

    /** The match and the prompt that the engine calls visible can be behind the keyboard. */
    @Test fun searchAndPromptsLandInView() = desk {
        steady(true)
        run("PS1='\\[\\033]133;A\\007\\]$ \\[\\033]133;B\\007\\]'")
        // Two blocks of output that just fit the screen, whatever its size.
        val lines = (size().second - 6) / 2
        run("echo needle; seq 1 $lines")
        run("seq 1 $lines")
        keyboard(true)
        val v = view()
        main { v.find("needle") }
        val out = IntArray(2)
        withTimeout(5_000) { while (main { v.findMore(out) }) delay(5) }
        main { v.findStep(older = true) }
        delay(500)
        val row = main { v.session()!!.terminal.value!!.findRow() }
        report("found on row $row")
        assertTrue("The match on row $row is out of ${seen().rows}", row in seen().rows)
        main { v.find(""); v.jumpToEnd() }
        delay(400)
        main { v.scrollPrompts(-1) }
        delay(500)
        val at = seen().rows.first
        report("previous prompt")
        assertEquals("The prompt is the first row in view", at, main { v.session()!!.terminal.value!!.promptRow(at, 1) })
    }

    /** Two panes side by side in a wide window lose the same height, and only one of them minds. */
    @Test fun panesOfASplitChooseForThemselves() = desk {
        assumeTrue("Needs a wide window", main { activity.resources.configuration.screenWidthDp } >= 600)
        val below = hub.split(sid, bid, horizontal = false)
        delay(2_500)
        steady(true)
        val kept = size()
        val other = size(below)
        net.reset()
        keyboard(true)
        assertCursorInView("steady pane")
        assertCursorInView("resizing pane", below)
        capture("split")
        assertEquals(kept, size())
        assertTrue(size(below).second < other.second)
        assertEquals("Resizes sent", 1, resizes)
        keyboard(false)
        assertEquals("Resizes sent", 2, resizes)
        assertEquals(kept, size())
        assertEquals(other, size(below))
    }
}
