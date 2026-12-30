package dev.rexile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.data.ShortcutItem
import dev.rexile.term.StickyMods
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import java.io.File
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
 * What Return does in an agent, through the whole app and a real server. The agents are stand-ins that read keys as the
 * real ones do, unless [agents] is a command on the server's computer that starts the one it's given the name of. That one
 * needs a model that answers REPLIED.
 */
@RunWith(AndroidJUnit4::class)
class ReturnKeyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val agents = arguments.getString("agents")
    private val graph = context.graph
    private val original = graph.settings.value
    private var activity: Activity? = null
    private lateinit var c: Controller
    private lateinit var hub: HostHub
    private lateinit var view: TerminalView
    private var session = ""
    private var block = ""

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    @Before fun open() = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        graph.store.updateSettings {
            Settings(
                onboardingComplete = true, opening = false, tipsRead = 100, defaults = 3, hideKeyboardAfterSend = true, returnStartsLine = true,
                barKeys = listOf("enter", "esc", "tab", "joystick"), ownKeys = mapOf("codex" to listOf(ShortcutItem("Go on", "go on", text = true, enter = true))),
            )
        }
        graph.store.putHost(Host(name = "bench", addresses = listOf(server)))
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
        c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        start()
    }

    /** Leaves the last terminal for a new one. */
    private suspend fun start() {
        val last = session
        val made = hub.newSession("return")
        session = made.first
        block = made.second
        withTimeout(8_000) { hub.state.first { it.findBlock(block) != null } }
        ui { c.open(hub, session, block) }
        look()
        withTimeout(10_000) { view.session()!!.state.first { it == StreamState.Live } }
        sees("$")
        if (last.isNotEmpty()) hub.closeSession(last)
    }

    /** Another screen in between leaves a new view behind. */
    private suspend fun look() {
        view = withTimeout(8_000) {
            var v: TerminalView? = null
            while (v == null) {
                delay(50)
                v = ui { terminal(activity!!.window.decorView) }
            }
            v
        }
    }

    @After fun close() = runBlocking {
        if (session.isNotEmpty()) runCatching { withTimeout(8_000) { hub.closeSession(session) } }
        activity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
        if (activity != null) {
            graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
    }

    private fun terminal(v: View): TerminalView? = (v as? TerminalView)?.takeIf { it.session()?.blockId == block } ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { terminal(g.getChildAt(it)) } }

    private suspend fun screen() = hub.previewEnd(session, block, 9_000, "text").orEmpty()
    private suspend fun sees(text: String, within: Long = 8_000) {
        if (withTimeoutOrNull(within) { while (text !in screen()) delay(50); true } == null) fail("Didn’t find “$text” in:\n${screen()}")
    }

    private suspend fun run(line: String) = ui { view.session()!!.type("clear; $line\n") }

    private suspend fun replies() = Regex("REPLIED").findAll(screen()).count()

    /** Starts an agent, which keeps the lines of a message until a carriage return and then says how many there were. */
    private suspend fun agent(name: String) {
        if (agents != null) run("$agents $name")
        else {
            // Bash's own read turns a carriage return into a line feed.
            val script = """stty raw -echo; m=; n=1; printf 'ready\r\n'; while :; do k=${"$"}(dd bs=1 count=1 2>/dev/null; echo x); case ${"$"}k in """ +
                """${"$"}'\nx') m+=/; n=${"$"}((n+1)); printf '\r\n';; ${"$"}'\rx') printf '\r\nREPLIED %s <%s>\r\n' ${"$"}n "${"$"}m"; m=; n=1;; ${"$"}'\033x') ;; *) m+=${"$"}{k%x}; printf %s "${"$"}{k%x}";; esac; done"""
            run("cat > ~/agent.sh <<'END'\n$script\nEND\ncp \$(command -v bash) ~/$name; clear; LC_ALL=C ~/$name ~/agent.sh")
            sees("ready")
        }
        withTimeout(20_000) { hub.state.first { it.blocks[block]?.program?.let { p -> p.agent && p.logo == name } == true } }
        delay(if (agents != null) 9_000 else 700)
    }

    private suspend fun up() = ui { ViewCompat.getRootWindowInsets(activity!!.window.decorView)!!.isVisible(WindowInsetsCompat.Type.ime()) }
    private suspend fun keyboard() {
        if (up()) return
        ui { view.showKeyboard() }
        if (withTimeoutOrNull(5_000) { while (!up()) delay(50); true } == null) fail("The keyboard of this device doesn’t open")
        delay(500)
    }

    private suspend fun ime() = ui { view.onCreateInputConnection(EditorInfo())!! }
    private suspend fun InputConnection.type(text: String) = ui { commitText(text, 1) }
    private suspend fun InputConnection.press(code: Int) = ui {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sendKeyEvent(KeyEvent(0, 0, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
    }

    private fun node(n: AccessibilityNodeInfo?, name: String): AccessibilityNodeInfo? = when {
        n == null -> null
        n.isVisibleToUser && n.contentDescription?.toString() == name -> n
        else -> (0 until n.childCount).firstNotNullOfOrNull { node(n.getChild(it), name) }
    }

    private suspend fun find(name: String, within: Long = 5_000) = withTimeoutOrNull(within) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            delay(100)
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            found = automation.windows.firstNotNullOfOrNull { node(it.root, name) } ?: node(automation.rootInActiveWindow, name)
        }
        found
    }

    private suspend fun tap(name: String) {
        var n = find(name) ?: return fail("No “$name” on screen")
        while (!n.isClickable) n = n.parent
        assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private suspend fun slideUp(name: String) {
        val n = find(name) ?: return fail("No “$name” on screen")
        assertTrue(n.performAction(n.actionList.first { it.label?.startsWith("Slide up") == true }.id))
    }

    private suspend fun folds(what: String) {
        if (withTimeoutOrNull(4_000) { while (up()) delay(20); true } == null) fail("$what left the keyboard open")
    }

    private val returns = listOf<Pair<String, suspend (InputConnection) -> Unit>>(
        "Return on the bar" to { tap("Return, new line") },
        "The keyboard’s action" to { i -> ui { i.performEditorAction(EditorInfo.IME_ACTION_DONE) } },
        "A key event" to { i -> i.press(KeyEvent.KEYCODE_ENTER) },
        "A typed line break" to { i -> i.type("\n") },
    )

    @Test fun twoLinesArriveTogetherInEachAgent() = runBlocking {
        for (name in listOf("codex", "claude", "opencode", "pi")) {
            agent(name)
            for ((i, way) in returns.withIndex()) {
                val (what, press) = way
                keyboard()
                val ime = ime()
                val replies = replies()
                ime.type("olá ação $i")
                press(ime)
                delay(900)
                assertTrue("$name: $what folded the keyboard", up())
                // Earlier replies can scroll away.
                assertTrue("$name: $what sent the first line", replies() <= replies)
                ime().type("é a segunda $i")
                sees("é a segunda $i")
                capture("$name-$i")
                if (i % 2 == 0) tap("Send") else slideUp("Return, new line")
                folds("$name: sending")
                if (agents == null) sees("REPLIED 2 <olá ação $i/é a segunda $i>")
                else {
                    // Its screen may have no room for the earlier replies. The model's log has what it was sent.
                    sees("REPLIED", 12_000)
                    delay(2_500)
                }
            }
            start()
        }
    }

    /** Each of these asks for a real Enter, whatever Return does. */
    @Test fun whatIsntReturnKeepsSending() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("codex")
        keyboard()
        tap("Go on")
        sees("REPLIED 1 <go on>")
        ui { c.terminal!!.openComposer("one\ntwo") }
        delay(900)
        tap("Send")
        sees("two>")
        // On a hardware keyboard.
        val device = InputDevice.getDeviceIds().firstOrNull { InputDevice.getDevice(it)?.isVirtual == false } ?: return@runBlocking
        ui {
            view.session()!!.type("by hand")
            view.onKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, 0, device, 0))
            view.onKeyUp(KeyEvent.KEYCODE_ENTER, KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, 0, device, 0))
        }
        sees("REPLIED 1 <by hand>")
    }

    @Test fun answersPasswordsAndOtherProgramsGetEnter() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        // A shell has no key that sends, because Return does.
        assertEquals(null, find("Send", 1_000))
        ime().let { it.type("echo a-$((1 + 1))"); it.type("\n") }
        sees("\na-2")
        // Questions that an agent asks: a numbered one, a yes or no, and a password. A carriage return ends their lines as well
        // as a line feed does, and they tell which it was.
        run(
            """cat > ~/ask.sh <<'END'
stty -icrnl eol '^M'; got() { a=${"$"}(dd bs=99 count=1 2>/dev/null | od -An -tx1); clear; echo "${"$"}1<${"$"}a>"; }
printf 'Allow this?\n\n› 1. Yes\n  2. No\n'; got one
read -rt 2 <> <(:); printf 'Go on? [y/N] '; got two
read -rt 2 <> <(:); echo Password:; stty -echo; got three; stty sane
END
cp ${"$"}(command -v bash) ~/codex; clear; ~/codex ~/ask.sh""",
        )
        sees("2. No")
        delay(700)
        ime().type("\n")
        sees("one< 0d>")
        sees("[y/N]")
        delay(500)
        ime().let { it.type("y"); it.type("\n") }
        sees("two< 79 0d>")
        sees("Password:")
        keyboard()
        withTimeout(6_000) { while (!ui { view.hidden }) delay(50) }
        ime().let { it.type("hush"); it.type("\n") }
        sees("three< 68 75 73 68 0d>")
    }

    @Test fun modifiersAndTheSettingDecide() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("codex")
        // A latched key is someone's own choice of chord. In the old encoding Alt+Enter is an escape and a carriage return.
        keyboard()
        ui { view.mods[StickyMods.ALT] = StickyMods.Hold.Once }
        ime().let { it.type("\n") }
        sees("REPLIED 1")
        delay(400)
        assertTrue("A chord folded the keyboard", up())
        graph.store.updateSettings { it.copy(returnStartsLine = false) }
        delay(400)
        assertEquals(null, find("Send", 1_000))
        assertEquals(null, find("Return, new line", 500))
        ime().let { it.type("olá"); it.type("\n") }
        sees("REPLIED 1 <olá>")
        folds("Return")
        assertFalse(up())
    }

    /** With captureKeys, saves the screen in light and dark with the option on and off, and the settings page. */
    @Test fun capturesTheBar() = runBlocking {
        assumeTrue("Only on request", arguments.getString("captureKeys") == "true")
        agent("codex")
        for (scheme in listOf(ColorSchemePref.Light, ColorSchemePref.Dark)) for (on in listOf(false, true)) {
            graph.store.updateSettings { it.copy(colorScheme = scheme, returnStartsLine = on, barKeys = listOf("enter", "esc", "tab", "joystick")) }
            keyboard()
            if (on && scheme == ColorSchemePref.Light) ime().let { it.type("olá ação"); it.type("\n"); it.type("é a segunda") }
            delay(1_500)
            capture("bar-$scheme-${if (on) "on" else "off"}")
            if (!on) continue
            ui { view.hideKeyboard() }
            delay(1_000)
            capture("closed-$scheme")
            ui { c.push(dev.rexile.ui.Screen.Settings("keyboard", find = "Return Starts a New Line")) }
            delay(2_500)
            capture("settings-$scheme")
            ui { c.back() }
            delay(1_000)
            look()
        }
    }

    private fun capture(name: String) {
        if (arguments.getString("captureKeys") != "true") return
        val dir = File(context.getExternalFilesDir(null), "return").apply { mkdirs() }
        automation.takeScreenshot()?.let { b -> File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
}
