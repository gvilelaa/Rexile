package dev.rexile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.data.BlinkPref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.ui.Feel
import dev.rexile.ui.feel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What must not come between a key and its echo. How long that takes is for [JourneyCostTest.typing], on a real device. */
@RunWith(AndroidJUnit4::class)
class TypingDelayTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val server = InstrumentationRegistry.getArguments().getString("rexServer") ?: "http://10.0.2.2:7399"
    private val graph = context.graph
    private val original = graph.settings.value
    private var activity: Activity? = null
    private lateinit var hub: HostHub
    private var made: Pair<String, String>? = null

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    @Before fun open() = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        // A cursor that moves by itself draws the terminal too.
        graph.store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = 3, cursorBlink = BlinkPref.Off, cursorSmooth = false) }
        graph.store.putHost(Host(name = "bench", addresses = listOf(server)))
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
    }

    @After fun close() = runBlocking {
        made?.let { runCatching { withTimeout(8_000) { hub.closeSession(it.first) } } }
        activity?.let { a ->
            instrumentation.runOnMainSync { a.finish() }
            graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
        Unit
    }

    @Test fun anEchoDoesNotWaitItsTurnBehindOutput() = runBlocking {
        val c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        val (session, block) = hub.newSession("echo").also { made = it }
        withTimeout(8_000) { hub.state.first { it.findBlock(block) != null } }
        ui { c.open(hub, session, block) }
        fun find(v: View): TerminalView? = (v as? TerminalView)?.takeIf { it.session()?.blockId == block } ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val view = withTimeout(8_000) { var v = ui { find(activity!!.window.decorView) }; while (v == null) { delay(50); v = ui { find(activity!!.window.decorView) } }; v }
        withTimeout(10_000) { view.session()!!.state.first { it == StreamState.Live } }
        fun field(name: String) = TerminalView::class.java.getDeclaredField(name).apply { isAccessible = true }
        val frame = field("frame").get(view) as NativeTerminal.Frame
        withTimeout(8_000) { while (ui { frame.cols == 0 || frame.cursorX <= 0 }) delay(50) }
        delay(2_000)
        val x = ui {
            // As after a frame that took very long to draw, only longer.
            field("nextOutput").setLong(view, SystemClock.uptimeMillis() + 6_000)
            view.send(KeyInput.text("x"))
            frame.cursorX
        }
        assertTrue("The echo waited", withTimeoutOrNull(3_000) { while (ui { frame.cursorX } == x) delay(20); true } == true)
    }

    @Test fun aKeyGoesOutBeforeThePhoneBuzzes() = runBlocking {
        var felt = false
        val view = object : View(activity) {
            override fun performHapticFeedback(constant: Int): Boolean { felt = true; return true }
        }
        ui {
            activity!!.addContentView(view, ViewGroup.LayoutParams(1, 1))
            view.feel { true }(Feel.Key)
            assertFalse("What comes next in the same tap waits for it", felt)
        }
        withTimeout(3_000) { while (!ui { felt }) delay(20) }
    }
}
