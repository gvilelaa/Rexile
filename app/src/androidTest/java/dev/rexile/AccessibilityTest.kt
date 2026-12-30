package dev.rexile

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.TerminalView
import dev.rexile.ui.Confirm
import dev.rexile.ui.Controller
import dev.rexile.ui.PalettePage
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a screen reader gets of a terminal and of the controls around it, as Android hands it over. TalkBack can stay on.
 * What's read out by itself needs touch exploration: from TalkBack, or on an emulator from this test with `explore=true`.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val context = instrumentation.targetContext
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val graph = context.graph
    private val original = graph.settings.value
    private val manager = context.getSystemService(AccessibilityManager::class.java)

    /** What was read out by itself, and every text in any event. */
    private val said = CopyOnWriteArrayList<String>()
    private val told = CopyOnWriteArrayList<String>()
    private var activity: Activity? = null
    private var net: BadNetwork? = null
    private lateinit var c: Controller
    private lateinit var hub: HostHub
    private var session = ""
    private var block = ""

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    @Before fun open() = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        // This changes how a finger works on the whole device, so never on one that belongs to somebody.
        val explore = arguments.getString("explore") == "true" && Build.HARDWARE in listOf("ranchu", "goldfish")
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or if (explore) AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE else 0
        }
        automation.setOnAccessibilityEventListener { e ->
            if (e.packageName == context.packageName) {
                told += e.text.joinToString(" ") + " " + (e.contentDescription ?: "")
                if (e.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) said += e.text.joinToString(" ")
            }
        }
        graph.store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = 3, manualKeyboard = true, barKeys = listOf("esc", "ctrl", "tab", "joystick")) }
        val at = URI(server)
        net = BadNetwork(at.host, at.port)
        graph.store.putHost(Host(name = "bench", addresses = listOf(net!!.url)))
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
        c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        val made = hub.newSession("read aloud")
        session = made.first
        block = made.second
        withTimeout(8_000) { hub.state.first { it.findBlock(block) != null } }
        ui { c.open(hub, session, block) }
        withTimeout(10_000) { view().session()!!.state.first { it == StreamState.Live } }
        type("PS1='$ '; clear\n")
        delay(1_500)
    }

    @After fun close() = runBlocking {
        automation.setOnAccessibilityEventListener(null)
        net?.up = true
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE.inv() }
        if (session.isNotEmpty()) runCatching { withTimeout(8_000) { hub.closeSession(session) } }
        activity?.let { a ->
            instrumentation.runOnMainSync { a.finish() }
            graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
        net?.close()
        delay(300)
    }

    private suspend fun view(): TerminalView {
        fun all(v: View): TerminalView? = (v as? TerminalView)?.takeIf { it.session()?.blockId == block } ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { all(g.getChildAt(it)) } }
        return withTimeout(8_000) {
            var v: TerminalView? = null
            while (v == null) { v = ui { all(activity!!.window.decorView) }; if (v == null) delay(50) }
            v
        }
    }

    private suspend fun type(text: String) { val v = view(); ui { v.session()!!.type(text) } }

    private fun fresh() { if (Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo }

    private fun nodes(): List<AccessibilityNodeInfo> {
        fresh()
        val all = ArrayList<AccessibilityNodeInfo>()
        fun add(n: AccessibilityNodeInfo?) { if (n != null) { all += n; for (i in 0 until n.childCount) add(n.getChild(i)) } }
        automation.windows.mapNotNull { it.root }.filter { it.packageName == context.packageName }.forEach(::add)
        return all.filter { it.isVisibleToUser }
    }

    private suspend fun find(name: String): AccessibilityNodeInfo = withTimeoutOrNull(6_000) {
        var n: AccessibilityNodeInfo? = null
        while (n == null) { n = nodes().firstOrNull { it.contentDescription?.toString() == name || it.text?.toString() == name }; if (n == null) delay(100) }
        n
    } ?: throw AssertionError("No “$name” in ${nodes().mapNotNull { it.contentDescription ?: it.text }}")

    private suspend fun lines(): List<AccessibilityNodeInfo> = find("Terminal").let { t -> (0 until t.childCount).mapNotNull(t::getChild) }
    private suspend fun awaitLine(text: String) = withTimeoutOrNull(8_000) {
        var n = lines().firstOrNull { it.text.toString() == text }
        while (n == null) { delay(150); n = lines().firstOrNull { it.text.toString() == text } }
        n
    } ?: throw AssertionError("No line “$text” in ${lines().map { it.text }}")

    private fun words(n: AccessibilityNodeInfo?): String = if (n == null) "" else "${n.contentDescription ?: n.text ?: ""}" + (0 until n.childCount).joinToString("") { words(n.getChild(it)) }
    private fun AccessibilityNodeInfo.act(name: String) = performAction((actionList.firstOrNull { it.label == name } ?: throw AssertionError("No “$name” in ${actionList.map { it.label }}")).id)

    /** Before Android 11 the state has no field of its own. */
    private suspend fun state(name: String) = AccessibilityNodeInfoCompat.wrap(find(name)).stateDescription?.toString().orEmpty()

    // ---- The terminal ----

    @Test fun localhostNeedsConsentBeforeListening() = runBlocking {
        ui {
            c.openLink(hub, "https://localhost:8443/docs")
            assertTrue(c.confirm?.text.orEmpty().contains("Any app"))
            assertTrue(graph.forwards().isEmpty())
            c.confirm = null
            c.forward(hub, 8443)
            assertTrue(graph.forwards().isEmpty())
            val question = requireNotNull(c.confirm)
            c.confirm = null
            question.run()
        }
        withTimeout(5_000) { graph.activeForwards.first { it.isNotEmpty() } }
        ui {
            val f = graph.forwards().single()
            assertEquals(8443, f.remote)
            graph.closeForward(f.key)
            assertTrue(graph.forwards().isEmpty())
        }
    }

    @Test fun eachLineIsAnItem() = runBlocking {
        type("clear; printf 'first line\\n\\n│ second   line │\\n╰────────╯\\nsee https://example.com/a now\\n\\033]8;;https://example.com/b\\033\\\\named\\033]8;;\\033\\\\\\n'\n")
        awaitLine("second line")
        awaitLine("named")
        val all = lines()
        assertEquals(listOf("first line", "second line", "see https://example.com/a now", "named", "$"), all.map { it.text.toString() })
        val places = all.map { Rect().also(it::getBoundsInScreen) }
        assertTrue("$places", places.zipWithNext().all { (a, b) -> a.bottom <= b.top + 1 && a.height() > 0 })
        assertTrue(all.all { it.isScreenReaderFocusable })
        assertEquals(listOf(false, false, true, true, false), all.map { n -> n.actionList.any { it.label == "Open link" } })
    }

    @Test fun aLineAndTheScreenCanBeCopied() = runBlocking {
        type("clear; printf 'copy │ me\\nand me\\n'\n")
        val line = awaitLine("copy me")
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        suspend fun copied() = ui { clipboard.primaryClip?.getItemAt(0)?.text?.toString() }
        assertTrue(line.act("Copy line"))
        assertEquals("copy │ me", copied())
        assertTrue(line.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        assertTrue(find("Terminal").act("Copy what’s on screen"))
        assertEquals("copy │ me\nand me\n$", copied())
    }

    @Test fun aLineCanBeSpelled() = runBlocking {
        type("clear; echo cd /usr\n")
        val line = awaitLine("cd /usr")
        val read = CopyOnWriteArrayList<String>()
        automation.setOnAccessibilityEventListener { e -> if (e.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY) read += e.text.single().substring(e.fromIndex, e.toIndex) }
        fun move(by: Int, forward: Boolean) = line.performAction(
            if (forward) AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY else AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY,
            Bundle().apply { putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, by) },
        )
        line.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
        delay(500)
        assertTrue(move(AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD, true))
        assertTrue(move(AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD, true))
        assertFalse(move(AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD, true))
        assertTrue(move(AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER, false))
        delay(500)
        assertEquals(listOf("cd", "usr", "/"), read.toList())
    }

    @Test fun historyIsReadPageByPage() = runBlocking {
        type("clear; seq 1000 1200\n")
        awaitLine("1200")
        delay(500)
        val first = lines().first().text.toString().toInt()
        assertTrue(find("Terminal").act("Show earlier output"))
        delay(800)
        val earlier = lines().map { it.text.toString() }
        assertTrue("$earlier", earlier.first().toInt() < first && "$first" in earlier)
        assertTrue(find("Terminal").performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        awaitLine("1200")
        Unit
    }

    // ---- What's read out by itself ----

    private suspend fun readsOutput() {
        assumeTrue("Needs TalkBack, or explore=true on an emulator", manager.isTouchExplorationEnabled)
        graph.store.updateSettings { it.copy(speakOutput = true) }
        // What's on screen once it's quiet is what everything after it is new to.
        delay(1_500)
    }

    @Test fun shortOutputIsReadOnceItPauses() = runBlocking {
        readsOutput()
        said.clear()
        type("echo one")
        delay(1_500)
        assertEquals("What someone types", emptyList<String>(), said.toList())
        type("; echo two\n")
        delay(4_500)
        assertEquals(listOf("one\ntwo"), said.toList())
    }

    @Test fun aFloodIsOnlyCounted() = runBlocking {
        readsOutput()
        said.clear()
        type("for i in $(seq 60); do seq 200; sleep 0.1; done; echo finished\n")
        delay(5_000)
        assertEquals("While it goes on", emptyList<String>(), said.toList())
        awaitLine("finished")
        delay(4_000)
        assertEquals(1, said.size)
        assertTrue("$said", Regex("\\d+ new lines\\. finished").matches(said.single()))
    }

    @Test fun nothingIsReadUnlessItsTurnedOn() = runBlocking {
        said.clear()
        type("echo quiet please\n")
        awaitLine("quiet please")
        delay(4_000)
        assertEquals(emptyList<String>(), said.toList())
    }

    @Test fun aSecretIsNeverTold() = runBlocking {
        graph.store.updateSettings { it.copy(speakOutput = true) }
        type("clear; read -rsp 'Password: ' p; echo; echo \"\${#p} letters\"\n")
        awaitLine("Password:")
        delay(1_000)
        told.clear()
        said.clear()
        type("hunter2-secret")
        delay(1_500)
        assertFalse(nodes().any { "hunter2" in "${it.text} ${it.contentDescription}" })
        type("\n")
        awaitLine("14 letters")
        delay(3_500)
        assertFalse("$told", told.any { "hunter2" in it })
    }

    // ---- Keys ----

    /** Every key is one item with a name in words, a role and at least 44 dp, and the marks on it aren't items. */
    @Test fun keysAreSingleNamedButtons() = runBlocking {
        val v = view()
        ui { v.showKeyboard() }
        for (name in listOf("Command Palette", "Composer", "Escape", "Control", "Ctrl+C", "Up, Enter, again")) {
            val n = find(name)
            assertEquals(name, "android.widget.Button", n.className)
            assertTrue(name, n.isClickable && n.isScreenReaderFocusable)
            assertEquals(name, name, words(n))
        }
        assertTrue(find("Escape").actionList.any { it.label == "Send Ctrl+C" })
        assertTrue(find("Tab").actionList.any { it.label == "Send Shift+Tab" })
        assertTrue(find("Arrow joystick. Drag to move the cursor.").actionList.map { it.label }.containsAll(listOf("Arrow up", "Arrow down", "Arrow left", "Arrow right")))
    }

    @Test fun aLatchSaysThatItsOn() = runBlocking {
        assertTrue(state("Control").isEmpty())
        assertTrue(find("Control").performAction(AccessibilityNodeInfo.ACTION_CLICK))
        delay(400)
        assertEquals("On for the next key", state("Control"))
        type("clear; cat -v\n")
        delay(500)
        assertTrue(find("Escape").act("Send Ctrl+C"))
        Unit
    }

    @Test fun everyControlHasANameAndRoom() = runBlocking {
        val density = activity!!.resources.displayMetrics.density
        val wrong = ArrayList<String>()
        fun look(where: String) = nodes().filter { it.isClickable && it.packageName == context.packageName }.forEach { n ->
            val r = Rect().also(n::getBoundsInScreen)
            // Keys at the edge of a row that scrolls are cut off.
            val cut = generateSequence(n.parent) { it.parent }.any { it.isScrollable }
            if (words(n).isBlank()) wrong += "$where: no name at $r"
            if (!cut && (r.width() < 44 * density - 1 || r.height() < 44 * density - 1)) wrong += "$where: ${words(n)} is ${(r.width() / density).toInt()} by ${(r.height() / density).toInt()} dp"
        }
        look("terminal")
        ui { c.terminal!!.openComposer() }
        delay(1_200)
        look("composer")
        assertTrue(find("Close composer and keep draft").performAction(AccessibilityNodeInfo.ACTION_CLICK))
        delay(800)
        ui { c.arranging = true }
        delay(1_200)
        look("arrange")
        ui { c.arranging = false }
        assertEquals(emptyList<String>(), wrong)
    }

    /** What's behind a dialog takes taps to close it, but isn't a button without a name. */
    @Test fun dialogsHaveNoItemsWithoutAName() = runBlocking {
        fun nameless() = nodes().filter { it.isClickable && it.contentDescription == null && it.text == null && (0 until it.childCount).none { i -> words(it.getChild(i)).isNotBlank() } || it.isClickable && Rect().also(it::getBoundsInScreen).height() > 500 * activity!!.resources.displayMetrics.density }
            .map { Rect().also(it::getBoundsInScreen).toShortString() }
        ui { c.confirm = Confirm("Close it?", "Something still runs in there.", "Close") {} }
        find("Close it?")
        delay(800)
        val dialog = nameless()
        ui { c.confirm = null }
        delay(800)
        ui { c.palette = PalettePage.Commands }
        delay(1_500)
        val palette = nameless()
        ui { c.palette = null }
        assertEquals(emptyList<String>() to emptyList<String>(), dialog to palette)
    }

    /** A finger still closes them from outside, and does nothing on their own background. */
    @Test fun aTapOutsideClosesADialog() = runBlocking {
        fun tap(x: Float, y: Float) {
            val since = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(since, SystemClock.uptimeMillis(), action, x, y, 0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                automation.injectInputEvent(e, true)
                e.recycle()
            }
        }
        val (w, h) = activity!!.resources.displayMetrics.run { widthPixels.toFloat() to heightPixels.toFloat() }
        ui { c.confirm = Confirm("Close it?", "Something still runs in there.", "Close") {} }
        val title = Rect().also(find("Close it?")::getBoundsInScreen)
        delay(800)
        tap(title.exactCenterX(), title.exactCenterY())
        delay(600)
        assertNotNull(ui { c.confirm })
        tap(w / 2, h * 0.12f)
        withTimeout(3_000) { while (ui { c.confirm } != null) delay(50) }
        ui { c.palette = PalettePage.Commands }
        delay(2_000)
        // Between the panel and the keyboard.
        val field = Rect().also(nodes().first { it.isEditable }::getBoundsInScreen)
        tap(field.exactCenterX(), field.exactCenterY())
        delay(600)
        assertNotNull(ui { c.palette })
        tap(w / 2, h * 0.57f)
        withTimeout(3_000) { while (ui { c.palette } != null) delay(50) }
    }

    // ---- Other ways than gestures ----

    @Test fun theComposerGrowsWithoutDragging() = runBlocking {
        ui { c.terminal!!.openComposer() }
        delay(1_200)
        val v = view()
        ui { v.hideKeyboard() }
        delay(1_200)
        assertEquals("Small", state("Composer size"))
        assertTrue(find("Composer size").performAction(AccessibilityNodeInfo.ACTION_CLICK))
        delay(800)
        assertEquals("Tall", state("Composer size"))
    }

    /** The lines stay readable, and what the header says about it is read out by itself. */
    @Test fun aLostConnectionIsTold() = runBlocking {
        type("clear; echo still here\n")
        awaitLine("still here")
        net!!.up = false
        net!!.cut()
        val news = withTimeoutOrNull(20_000) {
            var n: AccessibilityNodeInfo? = null
            while (n == null) { delay(200); n = nodes().firstOrNull { it.liveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE && "Reconnecting" in words(it) } }
            words(n)
        }
        assertEquals("${hub.state.value.link}: ${nodes().filter { it.text != null || it.liveRegion != 0 }.map { "${it.liveRegion} ${it.text}" }}", "Reconnecting to bench…", news)
        awaitLine("still here")
        net!!.up = true
        withTimeout(40_000) { hub.state.first { it.link == LinkState.Online } }
        type("echo back again\n")
        awaitLine("back again")
        Unit
    }

    @Test fun anAnswerIsConfirmed() = runBlocking {
        type("clear; printf ' Bash command\\n\\n   npm test\\n\\n Do you want to proceed?\\n ❯ 1. Yes\\n   2. No\\n\\033]7501;state=blocked:app=claude:kind=permission\\033\\\\'; read -rsn1 k; sleep 2; printf '\\033]7501;state=idle:app=claude\\033\\\\'; echo GOT \$k\n")
        withTimeout(8_000) { hub.state.first { it.blocks[block]?.status?.state == ActivityState.Blocked } }
        val yes = find("Yes")
        val button = generateSequence(yes) { it.parent }.first { it.isClickable }
        assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        assertNotNull(find("Answered Yes"))
        awaitLine("GOT 1")
        Unit
    }
}
