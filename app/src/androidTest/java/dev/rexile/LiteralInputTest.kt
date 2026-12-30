package dev.rexile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.text.InputType
import android.view.View
import android.view.ViewGroup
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
import dev.rexile.data.TextInput
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import dev.rexile.ui.Screen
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
import java.io.File

/** What a terminal asks of the keyboard in each mode, and what the server gets, through the whole app. The device's keyboard has to open. */
@RunWith(AndroidJUnit4::class)
class LiteralInputTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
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

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    @Before fun open() = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        graph.store.updateSettings { Settings(onboardingComplete = true, opening = false, tipsRead = 100, defaults = 3) }
        graph.store.putHost(Host(name = "bench", addresses = listOf(net.url)))
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
        c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        val made = hub.newSession("literal")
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
        keyboard()
        delay(500)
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

    private suspend fun up() = ui { ViewCompat.getRootWindowInsets(activity!!.window.decorView)!!.isVisible(WindowInsetsCompat.Type.ime()) }
    private suspend fun keyboard() {
        if (withTimeoutOrNull(8_000) { while (!up()) { ui { view.showKeyboard() }; delay(700) }; true } == null) fail("The keyboard of this device doesn’t open")
    }

    private suspend fun screen() = hub.previewEnd(session, block, 9_000, "text").orEmpty()
    private suspend fun sees(text: String) {
        if (withTimeoutOrNull(8_000) { while (text !in screen()) delay(50); true } == null) fail("Didn’t find “$text” in:\n${screen()}")
    }

    /** The settings reach the view with the next frame, which then restarts the keyboard. */
    private suspend fun choose(t: TextInput, incognito: Boolean = false) {
        graph.store.updateSettings { it.withTextInput(t).copy(incognito = incognito) }
        delay(400)
    }

    /** What Android's keyboard would type through, and what it's told. It's a new one each time, as after a restart. */
    private suspend fun connect(info: EditorInfo = EditorInfo()): Pair<InputConnection, EditorInfo> = ui { view.onCreateInputConnection(info)!! to info }

    private suspend fun show(sessionId: String, blockId: String) {
        ui { c.open(hub, sessionId, blockId) }
        view = withTimeout(8_000) {
            var v: TerminalView? = null
            while (v?.session()?.blockId != blockId) { delay(50); v = ui { terminal(activity!!.window.decorView) } }
            v!!
        }
    }

    private val EditorInfo.masks get() = inputType and InputType.TYPE_MASK_VARIATION in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
    private val EditorInfo.teaches get() = imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0

    @Test fun eachModeAsksForWhatItSays() = runBlocking {
        val text = InputType.TYPE_CLASS_TEXT
        val wanted = mapOf(
            TextInput.Autocorrect to (text or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE),
            TextInput.NoSuggestions to (text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
            TextInput.Literal to (text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
        )
        for (incognito in listOf(false, true)) for ((mode, type) in wanted) {
            choose(mode, incognito)
            val (_, info) = connect()
            assertEquals("$mode", type, info.inputType)
            assertEquals("$mode, incognito $incognito", !incognito, info.teaches)
        }
        // A field for a visible password is still no password to Android.
        ui {
            assertEquals(View.AUTOFILL_TYPE_NONE, view.autofillType)
            assertEquals(null, view.autofillHints)
            assertEquals(0, activity!!.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)
            assertFalse(view.createAccessibilityNodeInfo().isPassword)
        }
    }

    @Test fun aWordOutlivesEveryChangeOfMode() = runBlocking {
        var n = 0
        for (from in TextInput.entries) for (to in TextInput.entries) if (from != to) {
            val what = "$from to $to"
            choose(from)
            val (before) = connect()
            val word = "echo run${++n}"
            ui { before.setComposingText(word, 1) }
            delay(300)
            // Only literal input doesn't wait for the end of the word.
            assertEquals(what, from == TextInput.Literal, word in screen())
            choose(to)
            assertEquals("$what sent it early", from == TextInput.Literal, word in screen())
            val (after) = connect()
            ui { before.closeConnection(); after.finishComposingText(); after.setComposingText("-end", 1); after.commitText("-end", 1); after.commitText("\n", 1) }
            sees("\nrun$n-end\n")
            assertEquals(what, 1, Regex(word).findAll(screen()).count())
        }
    }

    /** What's being composed belongs to the pane where it was, as far as it was written. */
    @Test fun aCompositionStaysInItsPane() = runBlocking {
        val (otherSession, otherBlock) = hub.newSession("other")
        try {
            withTimeout(8_000) { hub.state.first { it.findBlock(otherBlock) != null } }
            for ((mode, word) in listOf(TextInput.Autocorrect to "nihao", TextInput.NoSuggestions to "ohayou")) {
                choose(mode)
                keyboard()
                delay(700)
                connect().let { (i) -> ui { i.setComposingText(word, 1) } }
                delay(300)
                assertFalse("$mode sent it early", word in screen())
                show(otherSession, otherBlock)
                sees(word)
                // The keyboard has moved on to the other one.
                keyboard()
                delay(700)
                connect().let { (i) -> ui { i.setComposingText("你", 1); i.commitText("你", 1) } }
                withTimeout(8_000) { while ("你" !in hub.previewEnd(otherSession, otherBlock, 9_000, "text").orEmpty()) delay(50) }
                show(session, block)
                delay(700)
                assertEquals("$mode", 1, Regex(word).findAll(screen()).count())
                assertFalse("你" in screen())
                assertFalse(word in hub.previewEnd(otherSession, otherBlock, 9_000, "text").orEmpty())
            }
        } finally {
            hub.closeSession(otherSession)
        }
    }

    @Test fun aCompositionOutlivesALostConnection() = runBlocking {
        for ((mode, word) in listOf(TextInput.Autocorrect to "你好", TextInput.NoSuggestions to "감사")) {
            choose(mode)
            delay(700)
            val (i) = connect()
            ui { i.commitText("echo ", 1); i.setComposingText("ni", 1) }
            sees("echo")
            delay(700)
            net.up = false
            net.cut()
            withTimeout(8_000) { hub.state.first { it.link != LinkState.Online } }
            ui { i.setComposingText("ni hao", 1) }
            delay(300)
            net.up = true
            hub.nudge()
            withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
            ui { i.commitText(word, 1); i.commitText("\n", 1) }
            sees("\n$word\n")
            assertFalse("$mode", "ni" in screen())
            // Accepted while there's no connection, it waits like other typing.
            ui { i.commitText("echo ", 1); i.setComposingText("ni", 1) }
            withTimeout(8_000) { while (!screen().trimEnd().endsWith("echo")) delay(50) }
            delay(700)
            net.up = false
            net.cut()
            withTimeout(8_000) { hub.state.first { it.link != LinkState.Online } }
            ui { i.setComposingText("ni hao", 1); i.commitText("2$word", 1); i.commitText("\n", 1) }
            net.up = true
            hub.nudge()
            withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
            sees("\n2$word\n")
            assertEquals("$mode", 2, Regex("2$word").findAll(screen()).count())
            assertFalse("$mode", "ni" in screen())
        }
    }

    @Test fun literalKeysArriveAsPressed() = runBlocking {
        choose(TextInput.Literal)
        ui { view.session()!!.type("stty -icanon -echo; echo 'rea''dy'; cat -v\n") }
        sees("ready")
        delay(500)
        val (i) = connect()
        for (c in "ls  ~/a.b, \"c\" 'd'") ui { i.commitText(c.toString(), 1) }
        sees("ready\nls  ~/a.b, \"c\" 'd'")
        assertEquals("", ui { i.getTextBeforeCursor(100, 0) }.toString())
        // A keyboard that composes even so, up to a key from the bar.
        ui { i.setComposingText("xy", 1) }
        sees("'d'xy")
        ui { view.send(KeyInput("tab")) }
        ui { i.setComposingText("z", 1) }
        delay(400)
        assertEquals(1, Regex("xy").findAll(screen()).count())
    }

    /** With captureLiteral, the keyboard and the setting in each mode, in light and dark. */
    @Test fun looksLikeThis() = runBlocking {
        assumeTrue("Only with captureLiteral", InstrumentationRegistry.getArguments().getString("captureLiteral") == "true")
        val dir = File(context.cacheDir, "literal").apply { mkdirs() }
        fun shot(name: String) { instrumentation.uiAutomation.takeScreenshot()?.let { b -> File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
        for (scheme in listOf(ColorSchemePref.Light, ColorSchemePref.Dark)) for (mode in TextInput.entries) {
            graph.store.updateSettings { it.withTextInput(mode).copy(colorScheme = scheme) }
            keyboard()
            delay(1_500)
            shot("keys-$mode-$scheme")
            ui { c.push(Screen.Settings("keyboard", find = "Autocorrect")) }
            // The mark on a setting that was looked for fades first.
            delay(4_000)
            shot("setting-$mode-$scheme")
            ui { c.back() }
            delay(900)
            // The page took the place of the terminal, which comes back with another view.
            view = ui { terminal(activity!!.window.decorView)!! }
        }
    }

    @Test fun passwordPromptsStayProtectedInEveryMode() = runBlocking {
        for (mode in TextInput.entries) {
            choose(mode)
            ui { view.session()!!.type("echo 'Pass''word' $mode; stty -echo; read -r p; stty echo; echo \"$mode-\${#p}\"\n") }
            sees("Password $mode")
            withTimeout(6_000) { while (!ui { view.hidden }) delay(50) }
            val (i, info) = connect()
            assertFalse("$mode", info.teaches)
            assertFalse("$mode", info.masks)
            assertTrue("$mode", info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
            ui { i.commitText("hush", 1) }
            assertEquals("$mode", "", ui { i.getTextBeforeCursor(100, 0) }.toString())
            ui { i.commitText("\n", 1) }
            sees("\n$mode-4")
            assertFalse("hush" in screen())
            withTimeout(6_000) { while (ui { view.hidden }) delay(50) }
        }
    }
}
