package dev.rexile

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.StickyMods
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Which keys fold the on-screen keyboard, through the whole app and a real server. The keyboard on the device has to open. */
@RunWith(AndroidJUnit4::class)
class HideKeyboardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val server = InstrumentationRegistry.getArguments().getString("rexServer") ?: "http://10.0.2.2:7399"
    private val net = java.net.URI(server).let { BadNetwork(it.host, it.port) }
    private val graph = context.graph
    private val original = graph.settings.value
    private var activity: Activity? = null
    private lateinit var c: Controller
    private lateinit var hub: HostHub
    private lateinit var view: TerminalView
    private var session = ""
    private var block = ""
    private var runs = 0

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    @Before fun open() = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        graph.store.updateSettings { Settings(onboardingComplete = true, opening = false, tipsRead = 100, defaults = 3, hideKeyboardAfterSend = true, barKeys = listOf("enter", "paste", "up", "shift")) }
        val host = Host(name = "bench", addresses = listOf(net.url))
        graph.store.putHost(host)
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
        c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        val made = hub.newSession("keyboard")
        session = made.first
        block = made.second
        withTimeout(8_000) { hub.state.first { it.findBlock(block) != null } }
        ui { c.open(hub, session, block) }
        view = withTimeout(8_000) {
            var v: TerminalView? = null
            while (v == null) {
                delay(50)
                v = ui { terminal(activity!!.window.decorView)?.takeIf { it.session()?.blockId == block } }
            }
            v
        }
        withTimeout(10_000) { view.session()!!.state.first { it == StreamState.Live } }
        sees("$")
    }

    @After fun close() = runBlocking {
        net.up = true
        if (session.isNotEmpty()) runCatching { withTimeout(8_000) { hub.state.first { it.link == LinkState.Online }; hub.closeSession(session) } }
        activity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
        if (activity != null) {
            graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
        net.close()
    }

    private fun terminal(v: View): TerminalView? = v as? TerminalView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { terminal(g.getChildAt(it)) } }

    private suspend fun screen() = hub.previewEnd(session, block, 9_000, "text").orEmpty()
    private suspend fun sees(text: String) {
        if (withTimeoutOrNull(8_000) { while (text !in screen()) delay(50); true } == null) fail("Didn’t find “$text” in:\n${screen()}")
    }

    private suspend fun up() = ui { ViewCompat.getRootWindowInsets(activity!!.window.decorView)!!.isVisible(WindowInsetsCompat.Type.ime()) }
    private suspend fun keyboard() {
        if (up()) return
        ui { view.showKeyboard() }
        if (withTimeoutOrNull(5_000) { while (!up()) delay(50); true } == null) fail("The keyboard of this device doesn’t open")
        delay(500)
    }

    /** What Android's keyboard would type through. It's a new one each time, as after the keyboard opens. */
    private suspend fun ime() = ui { view.onCreateInputConnection(EditorInfo())!! }

    private fun node(n: AccessibilityNodeInfo?, name: String): AccessibilityNodeInfo? = when {
        n == null -> null
        n.isVisibleToUser && n.contentDescription?.toString() == name -> n
        else -> (0 until n.childCount).firstNotNullOfOrNull { node(n.getChild(it), name) }
    }

    private suspend fun tap(name: String) {
        var n = withTimeoutOrNull(5_000) {
            var found: AccessibilityNodeInfo? = null
            while (found == null) {
                delay(100)
                if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
                found = automation.windows.firstNotNullOfOrNull { node(it.root, name) } ?: node(automation.rootInActiveWindow, name)
            }
            found
        } ?: return fail("No “$name” on screen")
        while (!n.isClickable) n = n.parent
        assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    /** [f] leaves the keyboard down for good, or up all along. */
    private suspend fun after(what: String, hides: Boolean, f: suspend () -> Unit) {
        keyboard()
        f()
        if (hides && withTimeoutOrNull(3_000) { while (up()) delay(20); true } == null) fail("$what left the keyboard open")
        repeat(12) {
            delay(75)
            assertEquals(what, !hides, up())
        }
    }

    /** Runs a line that counts itself, so that one that arrived twice shows in the next. */
    private suspend fun sends(what: String, hides: Boolean = true, f: suspend (InputConnection, String) -> Unit) {
        after(what, hides) { f(ime(), "echo run-$((++n))") }
        sees("\nrun-${++runs}\n")
    }

    private suspend fun InputConnection.type(text: String) = ui { commitText(text, 1) }
    private suspend fun InputConnection.press(code: Int, device: Int = KeyCharacterMap.VIRTUAL_KEYBOARD) = ui {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sendKeyEvent(KeyEvent(0, 0, action, code, 0, 0, device, 0))
    }

    @Test fun everySendHidesItOnceAndArrivesOnce() = runBlocking {
        sends("Return on the bar") { i, line -> i.type(line); tap("Return") }
        sends("Return on the bar while composing") { i, line -> ui { i.setComposingText(line, 1) }; tap("Return") }
        sends("The keyboard’s action") { i, line -> i.type(line); ui { i.performEditorAction(EditorInfo.IME_ACTION_DONE) } }
        sends("A key event") { i, line -> i.type(line); i.press(KeyEvent.KEYCODE_ENTER) }
        sends("A key event while composing") { i, line -> ui { i.setComposingText(line, 1) }; i.press(KeyEvent.KEYCODE_ENTER) }
        sends("A typed line break") { i, line -> i.type(line); i.type("\n") }
        sends("A line break after a composed word") { i, line -> ui { i.setComposingText(line, 1) }; i.type("$line\n") }
        sends("Both in one edit") { i, line -> ui { i.setComposingText(line, 1); i.beginBatchEdit(); i.finishComposingText(); i.commitText("\n", 1); i.endBatchEdit() } }
        // Reading further up doesn't keep it from being a send.
        ui { view.session()!!.type("seq 200\n") }
        sees("\n200\n")
        ui { view.jumpToStart() }
        delay(300)
        sends("Return from the history") { i, line -> i.type(line); ui { view.jumpToStart() }; delay(300); ui { i.performEditorAction(EditorInfo.IME_ACTION_DONE) } }
    }

    @Test fun otherKeysLeaveIt() = runBlocking {
        after("Typing", false) { ime().type("echo one") }
        after("Arrows", false) { tap("Up"); ime().press(KeyEvent.KEYCODE_DPAD_DOWN) }
        after("Shift, then Return on the bar", false) { ui { view.mods[StickyMods.SHIFT] = StickyMods.Hold.Once }; tap("Return") }
        after("Shift, then a typed line break", false) { ui { view.mods[StickyMods.SHIFT] = StickyMods.Hold.Once }; ime().type("\n") }
        after("Alt+Enter, as sliding up on Return", false) { ui { view.send(KeyInput.parse("alt+enter")!!) } }
        after("Shift+Enter from the keyboard", false) { val i = ime(); ui { i.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)) } }
        ui { view.send(KeyInput("c", ctrl = true)); context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("lines", "echo two\necho three\n")) }
        after("Paste on the bar", false) { tap("Paste") }
        after("A paste from the keyboard", false) { ime().type("echo four\necho five\n") }
    }

    /** The program has asked for keys with their modifiers, as agents do. */
    @Test fun aLatchedShiftReachesTheProgramEitherWay() = runBlocking {
        ui { view.session()!!.type("clear; stty -icanon -echo; printf '\\033[>1uready\\n'; cat -v\n") }
        sees("ready")
        delay(700)
        val shifted = "^[[13;2u"
        ui { view.mods[StickyMods.SHIFT] = StickyMods.Hold.Once; view.send(KeyInput("enter")) }
        sees(shifted)
        keyboard()
        ui { view.mods[StickyMods.SHIFT] = StickyMods.Hold.Once }
        ime().type("\n")
        sees(shifted + shifted)
    }

    @Test fun answersAndFullScreenProgramsKeepIt() = runBlocking {
        suspend fun run(line: String, sees: String) { ui { view.session()!!.type("clear; $line\n") }; sees(sees); delay(700) }
        run("read -p 'Go on? [y/N] ' a; echo got-\$a", "[y/N]")
        after("An approval", false) { val i = ime(); i.type("y"); i.type("\n") }
        sees("\ngot-y")
        // The app asks whether echo is off even with nothing for the keyboard to learn.
        for (learns in listOf(true, false)) {
            graph.store.updateSettings { it.copy(autocorrect = learns) }
            keyboard()
            run("echo Password:; stty -echo; read p; stty echo; echo long-\${#p}", "Password:")
            withTimeout(6_000) { while (!ui { view.hidden }) delay(50) }
            after("A password", false) { val i = ime(); i.type("hush"); i.type("\n") }
            sees("\nlong-4")
        }
        run("printf '\\033[?1049h'; read a; read b; printf '\\033[?1049l'; echo \"kept-\$a-\$b\"", "")
        withTimeout(5_000) { while (screen().contains("clear")) delay(50) }
        after("A line in a full-screen program", false) { val i = ime(); i.type("one"); i.type("\n"); i.type("two") }
        after("Its next line", false) { ime().type("\n") }
        sees("kept-one-two")
        // An agent can take the whole screen as well.
        run("cp \$(command -v bash) ~/codex; printf '\\033[?1049h'; ~/codex -c 'while read l; do echo \"said-\$l\"; done'", "")
        withTimeout(8_000) { hub.state.first { it.blocks[block]?.program?.agent == true } }
        after("A message to an agent", true) { val i = ime(); i.type("olá"); i.type("\n") }
        sees("said-olá")
    }

    @Test fun aHardwareKeyboardLeavesIt() = runBlocking {
        val device = InputDevice.getDeviceIds().firstOrNull { InputDevice.getDevice(it)?.isVirtual == false }
        assumeTrue("No physical input device", device != null)
        sends("Enter on a hardware keyboard", hides = false) { i, line ->
            i.type(line)
            ui {
                view.onKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, 0, device!!, 0))
                view.onKeyUp(KeyEvent.KEYCODE_ENTER, KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, 0, device, 0))
            }
        }
    }

    @Test fun nothingChangesWhileItIsOff() = runBlocking {
        graph.store.updateSettings { it.copy(hideKeyboardAfterSend = false) }
        delay(300)
        sends("Return on the bar", hides = false) { i, line -> i.type(line); tap("Return") }
        sends("The keyboard’s action", hides = false) { i, line -> i.type(line); ui { i.performEditorAction(EditorInfo.IME_ACTION_DONE) } }
        sends("A typed line break", hides = false) { i, line -> i.type(line); i.type("\n") }
        composes(hides = false)
    }

    @Test fun theComposerSendsToo() = runBlocking { composes(hides = true) }

    private suspend fun composes(hides: Boolean) {
        keyboard()
        ui { c.terminal!!.openComposer("echo composed-$((40 + 2))") }
        delay(900)
        after("The composer", hides) { tap("Send") }
        sees("\ncomposed-42\n")
    }

    /** It may come back as a draft, so there's more to do for whoever typed it. */
    @Test fun typingThatWaitsForTheConnectionKeepsIt() = runBlocking {
        keyboard()
        val i = ime()
        delay(700)
        net.up = false
        net.cut()
        withTimeout(8_000) { hub.state.first { it.link != LinkState.Online } }
        after("Enter during an outage", false) { i.type("echo run-$((++n))"); i.type("\n") }
        net.up = true
        hub.nudge()
        withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
        sees("\nrun-1\n")
        assertTrue("It folded long after the key", up())
        sends("The next one") { next, line -> next.type(line); next.type("\n") }
    }
}
