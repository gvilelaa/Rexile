package dev.rexile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.Programs
import dev.rexile.core.StreamState
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.StickyMods
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import dev.rexile.ui.Screen
import java.io.File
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How many interrupts reach a program when a finger is on the keys that send Ctrl+C. The fingers are injected touches, and
 * the programs count for themselves: a shell and a script with a trap, and stand-ins for agents that read raw keys.
 */
@RunWith(AndroidJUnit4::class)
class HoldToInterruptTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val graph = context.graph
    private val original = graph.settings.value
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
        automation.setOnAccessibilityEventListener { e -> if (e.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) told += e.text.joinToString(" ") }
        graph.store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = 3, holdToInterrupt = true, manualKeyboard = true, barKeys = listOf("esc", "ctrl", "shortcuts", "joystick")) }
        val at = URI(server)
        net = BadNetwork(at.host, at.port)
        graph.store.putHost(Host(name = "bench", addresses = listOf(net!!.url)))
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
        c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        val made = hub.newSession("interrupts")
        session = made.first
        block = made.second
        withTimeout(8_000) { hub.state.first { it.findBlock(block) != null } }
        ui { c.open(hub, session, block) }
        ready(block)
    }

    @After fun close() = runBlocking {
        automation.setOnAccessibilityEventListener(null)
        net?.up = true
        if (session.isNotEmpty()) runCatching { withTimeout(8_000) { hub.closeSession(session) } }
        activity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
        if (activity != null) {
            graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
        net?.close()
        delay(300)
    }

    private suspend fun view(of: String = block): TerminalView {
        fun all(v: View): TerminalView? = (v as? TerminalView)?.takeIf { it.session()?.blockId == of } ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { all(g.getChildAt(it)) } }
        return withTimeout(8_000) {
            var v: TerminalView? = null
            while (v == null) { v = ui { all(activity!!.window.decorView) }; if (v == null) delay(50) }
            v
        }
    }

    private suspend fun screen(of: String = block) = hub.previewEnd(session, of, 9_000, "text").orEmpty()
    private suspend fun sees(text: String, of: String = block) {
        if (withTimeoutOrNull(8_000) { while (text !in screen(of)) delay(50); true } == null) fail("Didn’t find “$text” in:\n${screen(of)}")
    }

    private suspend fun type(text: String, of: String = block) { val v = view(of); ui { v.session()!!.type(text) } }

    /** A shell that counts the interrupts that reach its prompt. */
    private suspend fun ready(of: String) {
        val v = view(of)
        withTimeout(10_000) { v.session()!!.state.first { it == StreamState.Live } }
        sees("$", of)
        // A pane of a split has no room for a long prompt.
        type("PS1='$ '; n=0; trap 'n=$((n+1)); echo \"got <$((n))>\"' INT; clear\n", of)
        delay(700)
    }

    /** How many a program says it got. It says so once for each. */
    private suspend fun count(of: String = block) = Regex("got <\\d+>").findAll(screen(of)).count()
    private suspend fun arrives(expected: Int, of: String = block) {
        withTimeoutOrNull(5_000) { while (count(of) < expected) delay(50) }
        // Long enough for one too many.
        delay(700)
        assertEquals("Interrupts in\n${screen(of)}", expected, count(of))
    }

    private suspend fun writes(text: String, of: String = block) {
        type(text, of)
        sees(text, of)
    }

    private suspend fun script() {
        type("cat > ~/busy.sh <<'END'\nn=0; trap 'n=$((n+1)); echo \"got <\$n>\"' INT; echo ready; while :; do sleep 0.05; done\nEND\nclear; bash ~/busy.sh\n")
        sees("ready")
        val v = view()
        if (withTimeoutOrNull(8_000) { while (ui { v.lineReader } == null) delay(50); true } == null) fail("${hub.state.value.blocks[block]}")
        delay(500)
    }

    /** Reads raw keys as an agent does, and reports [state] once. */
    private suspend fun agent(name: String, state: String) {
        val read = """stty raw -echo; n=0; printf '\033]7501;state=$state:app=$name\007ready\r\n'; while :; do k=${"$"}(dd bs=1 count=1 2>/dev/null; echo x); if [ "${"$"}k" = ${"$"}'\003x' ]; then n=${"$"}((n+1)); printf 'got <%s>\r\n' ${"$"}n; else printf 'other key\r\n'; fi; done"""
        type("cat > ~/agent.sh <<'END'\n$read\nEND\ncp \$(command -v bash) ~/$name; clear; LC_ALL=C ~/$name ~/agent.sh\n")
        sees("ready")
        withTimeout(8_000) { hub.state.first { it.blocks[block]?.let { b -> Programs.find(b).agent && b.statuses.isNotEmpty() } == true } }
        delay(500)
    }

    // ---- On the glass ----

    private fun node(n: AccessibilityNodeInfo?, name: String): AccessibilityNodeInfo? = when {
        n == null -> null
        n.isVisibleToUser && n.contentDescription?.toString() == name -> n
        else -> (0 until n.childCount).firstNotNullOfOrNull { node(n.getChild(it), name) }
    }

    private suspend fun find(name: String): AccessibilityNodeInfo = withTimeoutOrNull(5_000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            delay(100)
            // Setting the service info is what empties the cache on older versions.
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
            found = automation.windows.firstNotNullOfOrNull { node(it.root, name) } ?: node(automation.rootInActiveWindow, name)
        }
        found
    } ?: throw AssertionError("No “$name” on screen")

    private inner class Finger(private val x: Float, private val y: Float) {
        private val since = SystemClock.uptimeMillis()
        private val dp = activity!!.resources.displayMetrics.density
        private var dx = 0f
        private var dy = 0f

        init { send(MotionEvent.ACTION_DOWN) }

        private fun send(action: Int) {
            val e = MotionEvent.obtain(since, SystemClock.uptimeMillis(), action, x + dx * dp, y + dy * dp, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            automation.injectInputEvent(e, true)
            e.recycle()
        }

        /** Goes there in a few steps, in dp from where it came down. */
        suspend fun to(x: Float, y: Float) {
            val (fromX, fromY) = dx to dy
            for (i in 1..4) {
                dx = fromX + (x - fromX) * i / 4
                dy = fromY + (y - fromY) * i / 4
                send(MotionEvent.ACTION_MOVE)
                delay(12)
            }
        }

        fun lift() = send(MotionEvent.ACTION_UP)
    }

    private suspend fun touch(name: String): Finger {
        val r = Rect()
        find(name).getBoundsInScreen(r)
        return Finger(r.exactCenterX(), r.exactCenterY())
    }

    /** On Escape, slid up to its Ctrl+C. */
    private suspend fun slide() = touch("Escape").also { it.to(0f, -40f) }

    private suspend fun tap(name: String) { touch(name).let { delay(60); it.lift() } }

    private suspend fun tells(text: String) {
        if (withTimeoutOrNull(3_000) { while (told.none { text in it }) delay(50); true } == null) fail("Nothing said “$text”, only $told")
        told.clear()
    }

    private suspend fun keyboard(open: Boolean) {
        val v = view()
        suspend fun up() = ui { ViewCompat.getRootWindowInsets(activity!!.window.decorView)!!.isVisible(WindowInsetsCompat.Type.ime()) }
        ui { if (open) v.showKeyboard() else v.hideKeyboard() }
        if (withTimeoutOrNull(6_000) { while (up() != open) delay(50); true } == null) fail("The keyboard of this device doesn’t ${if (open) "open" else "close"}")
        delay(900)
    }

    // ---- A prompt ----

    @Test fun aWrittenPromptNeedsAWholeHold() = runBlocking {
        writes("echo half a line")
        // Too short. On a busy machine each of these takes several times as long, so they stay well below the limit.
        slide().let { delay(50); it.lift() }
        tells("Slide up and hold")
        // Back onto the key. That isn't a tap on Escape either.
        slide().let { delay(50); it.to(0f, 0f); delay(900); it.lift() }
        // Off to the side, and far up.
        slide().let { delay(50); it.to(90f, -40f); delay(900); it.lift() }
        slide().let { delay(50); it.to(0f, -200f); delay(900); it.to(0f, -40f); delay(900); it.lift() }
        arrives(0)
        assertTrue(screen().trimEnd().endsWith("echo half a line"))
        // Whole, it goes out under the finger, once, however long that stays.
        val finger = slide()
        delay(2_500)
        assertEquals(1, count())
        finger.lift()
        arrives(1)
        // The next one counts from its own start.
        slide().let { delay(50); it.lift() }
        arrives(1)
        slide().let { delay(1_000); it.lift() }
        arrives(2)
    }

    @Test fun suggestedAndOwnKeysAreHeldToo() = runBlocking {
        writes("echo half a line")
        keyboard(true)
        tap("Ctrl+C")
        tells("Hold the key")
        touch("Ctrl+C").let { delay(200); it.to(0f, -80f); delay(900); it.lift() }
        arrives(0)
        touch("Ctrl+C").let { delay(2_000); it.lift() }
        arrives(1)
        keyboard(false)
        // The same key in a group of shortcuts.
        tap("Shortcut groups")
        delay(700)
        tap("Ctrl+C")
        tells("Hold the key")
        arrives(1)
        touch("Ctrl+C").let { delay(2_000); it.lift() }
        arrives(2)
        // Its neighbours are as quick as ever.
        type("cat\n")
        delay(500)
        tap("Ctrl+D")
        sees("$")
    }

    @Test fun aShellInsideTheShellIsAPrompt() = runBlocking {
        type("PS1='in> ' bash --norc\n")
        sees("in> ")
        type("n=0; trap 'n=$((n+1)); echo \"got <$((n))>\"' INT; clear\n")
        delay(1_500)
        writes("echo half a line")
        slide().lift()
        tells("Slide up and hold")
        arrives(0)
        slide().let { delay(1_200); it.lift() }
        arrives(1)
    }

    // ---- What runs ----

    @Test fun aRunningProcessStopsAtOnce() = runBlocking {
        script()
        slide().lift()
        arrives(1)
        // Staying there doesn't repeat it, and it goes out when the finger leaves, as ever.
        slide().let { delay(1_500); assertEquals(1, count()); it.lift() }
        arrives(2)
        tap("Shortcut groups")
        delay(700)
        tap("Ctrl+C")
        arrives(3)
        assertTrue("$told", told.isEmpty())
    }

    @Test fun anAgentIsHeldAtRestAndNotAtWork() = runBlocking {
        agent("codex", "idle")
        slide().lift()
        tells("Slide up and hold")
        arrives(0)
        slide().let { delay(1_200); it.lift() }
        arrives(1)
        assertFalse("other key" in screen())
        Unit
    }

    @Test fun aWorkingAgentStopsAtOnce() = runBlocking {
        // Its own key for stopping is Ctrl+C.
        agent("grok", "working")
        withTimeout(8_000) { hub.state.first { it.blocks[block]?.status?.state == ActivityState.Working } }
        slide().lift()
        arrives(1)
        // Stop in the dock, and next to the suggested keys.
        tap("Stop Grok")
        arrives(2)
        keyboard(true)
        tap("Stop, Ctrl+C")
        arrives(3)
        assertTrue("$told", told.isEmpty())
    }

    // ---- What ends a hold ----

    @Test fun anotherPaneGetsNothing() = runBlocking {
        val first = block
        val second = hub.split(session, block, horizontal = true)
        withTimeout(8_000) { hub.state.first { it.findBlock(second) != null } }
        ui { c.switchTo(second) }
        ready(second)
        ui { c.switchTo(first) }
        delay(1_200)
        writes("echo first", first)
        val finger = slide()
        delay(200)
        ui { c.switchTo(second) }
        delay(1_500)
        finger.lift()
        arrives(0, first)
        arrives(0, second)
        // And the other way around, with a key that's pressed rather than slid.
        tap("Shortcut groups")
        delay(700)
        val other = touch("Ctrl+C")
        delay(200)
        ui { c.switchTo(first) }
        delay(1_500)
        other.lift()
        arrives(0, first)
        arrives(0, second)
    }

    @Test fun aLostConnectionKeepsNothingForLater() = runBlocking {
        writes("echo half a line")
        val finger = slide()
        delay(200)
        net!!.up = false
        net!!.cut()
        delay(1_500)
        finger.lift()
        // Without a connection from the start, held and not.
        withTimeout(8_000) { hub.state.first { it.link != LinkState.Online } }
        delay(300)
        told.clear()
        slide().let { delay(1_500); it.lift() }
        tells("Nothing was sent")
        net!!.up = true
        withTimeout(20_000) { hub.state.first { it.link == LinkState.Online } }
        delay(1_500)
        arrives(0)
        assertTrue(screen().trimEnd().endsWith("echo half a line"))
        // One that comes back in the middle isn't the one that the press began on.
        val quick = slide()
        delay(100)
        net!!.cut()
        delay(1_500)
        quick.lift()
        withTimeout(20_000) { hub.state.first { it.link == LinkState.Online } }
        delay(1_500)
        arrives(0)
        slide().let { delay(1_200); it.lift() }
        arrives(1)
    }

    @Test fun aRunningProcessGetsNoLateInterrupt() = runBlocking {
        script()
        net!!.up = false
        net!!.cut()
        withTimeout(8_000) { hub.state.first { it.link != LinkState.Online } }
        told.clear()
        slide().lift()
        tells("Nothing was sent")
        net!!.up = true
        withTimeout(20_000) { hub.state.first { it.link == LinkState.Online } }
        delay(1_500)
        arrives(0)
    }

    @Test fun aBarThatHidesLetsGo() = runBlocking {
        graph.store.updateSettings { it.copy(hideKeyBar = true) }
        fun plug(on: Boolean) {
            val resources = activity!!.resources
            val told = Configuration(resources.configuration).apply {
                keyboard = if (on) Configuration.KEYBOARD_QWERTY else Configuration.KEYBOARD_NOKEYS
                hardKeyboardHidden = if (on) Configuration.HARDKEYBOARDHIDDEN_NO else Configuration.HARDKEYBOARDHIDDEN_YES
            }
            // Older versions tell the window again after a layout, with what the resources say.
            @Suppress("DEPRECATION") resources.updateConfiguration(told, resources.displayMetrics)
            activity!!.window.decorView.dispatchConfigurationChanged(told)
        }
        ui { plug(false) }
        delay(1_500)
        writes("echo half a line")
        val finger = slide()
        delay(200)
        ui { plug(true) }
        delay(1_500)
        finger.lift()
        assertTrue("The bar is still there", withTimeoutOrNull(1_000) { find("Escape") } == null)
        arrives(0)
    }

    // ---- Without holding ----

    @Test fun aLabelledActionNeedsNoTiming() = runBlocking {
        writes("echo half a line")
        suspend fun act(name: String) {
            val n = find(name)
            assertTrue(n.performAction(n.actionList.first { it.label == "Send Ctrl+C" }.id))
        }
        act("Escape")
        arrives(1)
        tap("Shortcut groups")
        delay(700)
        // Activating the key is a tap, which doesn't clear a prompt.
        assertTrue(find("Ctrl+C").performAction(AccessibilityNodeInfo.ACTION_CLICK))
        tells("Send Ctrl+C")
        arrives(1)
        act("Ctrl+C")
        arrives(2)
    }

    @Test fun otherWaysStayAsTheyWere() = runBlocking {
        writes("echo half a line")
        // Ctrl and C on a hardware keyboard.
        val id = InputDevice.getDeviceIds().firstOrNull { InputDevice.getDevice(it)?.isVirtual == false } ?: 0
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val v = view()
        ui {
            v.requestFocus()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) activity!!.dispatchKeyEvent(KeyEvent(0, 0, action, KeyEvent.KEYCODE_C, 0, ctrl, id, 0))
        }
        arrives(1)
        // Ctrl on the bar and C on the keyboard are two taps already.
        tap("Control")
        delay(300)
        assertTrue(ui { v.mods[StickyMods.CTRL] } != StickyMods.Hold.Off)
        ui { v.onCreateInputConnection(EditorInfo())!!.commitText("c", 1) }
        arrives(2)
        assertTrue("$told", told.isEmpty())
    }

    @Test fun withTheOptionOffNothingIsHeld() = runBlocking {
        graph.store.updateSettings { it.copy(holdToInterrupt = false) }
        delay(500)
        writes("echo half a line")
        slide().lift()
        arrives(1)
        // It goes out when the finger leaves, wherever it waited.
        slide().let { delay(1_500); assertEquals(1, count()); it.lift() }
        arrives(2)
        slide().let { it.to(0f, -200f); it.lift() }
        arrives(3)
        tap("Shortcut groups")
        delay(700)
        tap("Ctrl+C")
        arrives(4)
        assertTrue(find("Escape").actionList.any { it.label == "Send Ctrl+C" })
        assertTrue("$told", told.isEmpty())
    }

    /** With captureHold, the setting, the keys at rest, and a hold halfway and done, in light and dark. */
    @Test fun looksLikeThis() = runBlocking {
        assumeTrue("Only with captureHold", arguments.getString("captureHold") == "true")
        type("PS1='~ $ '; clear\n")
        delay(700)
        writes("git commit -m \"Say why")
        val dir = File(context.getExternalFilesDir(null), "hold").apply { mkdirs() }
        fun shot(name: String) { automation.takeScreenshot()?.let { b -> File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
        for (scheme in listOf(ColorSchemePref.Light, ColorSchemePref.Dark)) {
            graph.store.updateSettings { it.copy(colorScheme = scheme, holdToInterrupt = true) }
            keyboard(true)
            delay(1_200)
            shot("rest-$scheme")
            slide().let { delay(250); shot("half-esc-$scheme"); it.to(0f, 0f); it.lift() }
            touch("Ctrl+C").let { delay(300); shot("half-key-$scheme"); it.to(0f, -90f); it.lift() }
            slide().let { delay(1_000); shot("sent-$scheme"); it.lift() }
            writes("git commit -m \"Say why")
            tap("Ctrl+C")
            delay(600)
            shot("told-$scheme")
            keyboard(false)
            ui { c.push(Screen.Settings("keyboard", find = "Hold to Send Ctrl+C")) }
            delay(2_500)
            shot("setting-$scheme")
            ui { c.back() }
            delay(1_000)
        }
    }
}
