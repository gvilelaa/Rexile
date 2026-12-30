package dev.rexile

import android.app.Activity
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.int
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.StickyMods
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import java.io.File
import java.io.FileOutputStream
import java.net.URI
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The key bar next to a hardware keyboard: when it hides, what it leaves reachable, and the resizes that reach the
 * server. The keyboard is a configuration handed to the window, so no device needs one. Its keys come from any physical
 * input device. With realKeyboard it's a device that Android's uinput command makes, on an emulator without a keyboard
 * of its own.
 */
@RunWith(AndroidJUnit4::class)
class HiddenKeyBarTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val graph = context.graph
    private val original = graph.settings.value
    private var activity: Activity? = null
    private var net: BadNetwork? = null
    private lateinit var c: Controller
    private lateinit var hub: HostHub
    private var session = ""
    private var block = ""

    private val resizes get() = net!!.sent.entries.filter { it.key.endsWith(".resize") }.sumOf { it.value.get() }

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    @Before fun open() = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        graph.store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = 3, hideKeyBar = true) }
        val at = URI(server)
        net = BadNetwork(at.host, at.port)
        graph.store.putHost(Host(name = "bench", addresses = listOf(net!!.url)))
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
        c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        val made = hub.newSession("key bar")
        session = made.first
        block = made.second
        withTimeout(8_000) { hub.state.first { it.findBlock(block) != null } }
        if (!real) ui { context.applicationContext.registerComponentCallbacks(firm) }
        plug(false)
        ui { c.open(hub, session, block) }
        withTimeout(10_000) { view().session()!!.state.first { it == StreamState.Live } }
        sees("$")
        delay(1_500)
        // The device's own keyboard may have been announced meanwhile, and counts for a moment after it goes.
        assertNotNull("The bar without a keyboard", withTimeoutOrNull(8_000) { while (!bar()) delay(100); true })
        settle()
        net!!.reset()
    }

    @After fun close() = runBlocking {
        context.applicationContext.unregisterComponentCallbacks(firm)
        if (session.isNotEmpty()) runCatching { withTimeout(8_000) { hub.closeSession(session) } }
        activity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
        if (activity != null) {
            graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
        wire?.close()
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

    /** What Android tells a window when a keyboard comes or goes, or [folds] behind the screen. */
    private suspend fun plug(on: Boolean, folds: Boolean = false) {
        if (real) return cable(on)
        ui { configure(on, folds) }
    }

    /** The real configuration can still arrive after a window opens, and says what it knows. An emulator has a keyboard. */
    private val firm = object : ComponentCallbacks {
        override fun onConfigurationChanged(c: Configuration) { activity?.window?.decorView?.post { told?.let { (on, folds) -> configure(on, folds) } } }
        @Deprecated("Deprecated in Java") override fun onLowMemory() {}
    }
    private var told: Pair<Boolean, Boolean>? = null

    private fun configure(on: Boolean, folds: Boolean) {
        told = on to folds
        val resources = activity!!.resources
        val made = Configuration(resources.configuration).apply {
            keyboard = if (on || folds) Configuration.KEYBOARD_QWERTY else Configuration.KEYBOARD_NOKEYS
            hardKeyboardHidden = if (on) Configuration.HARDKEYBOARDHIDDEN_NO else Configuration.HARDKEYBOARDHIDDEN_YES
        }
        // Older versions tell the window again after a layout, with what the resources say.
        @Suppress("DEPRECATION") resources.updateConfiguration(made, resources.displayMetrics)
        activity!!.window.decorView.dispatchConfigurationChanged(made)
    }

    private val real = arguments.getString("realKeyboard") == "true"
    private var wire: ParcelFileDescriptor? = null
    private fun tell(json: String) = FileOutputStream(wire!!.fileDescriptor).write("$json\n".toByteArray())

    /** The device lasts as long as its command, which ends with its input. */
    private suspend fun cable(on: Boolean) {
        if (on == (wire != null)) return
        if (on) {
            wire = automation.executeShellCommandRw("uinput -")[1]
            tell("""{"id":1,"command":"register","name":"Test keyboard","vid":1,"pid":1,"bus":"bluetooth","configuration":[{"type":100,"data":[1]},{"type":101,"data":[${(1..88).joinToString(",")}]}]}""")
        } else {
            wire!!.close()
            wire = null
        }
        val changed = withTimeoutOrNull(10_000) { while ((activity!!.resources.configuration.keyboard == Configuration.KEYBOARD_QWERTY) != on) delay(20); true }
        assertNotNull("Android’s configuration didn’t follow the keyboard", changed)
    }

    private suspend fun settle() = delay(2_000)
    private suspend fun size(of: String = block) = hub.terminal(session, of, "size").run { int("columns")!! to int("rows")!! }
    /** When a real keyboard goes, Android may open its own. */
    private suspend fun sameSize(before: Pair<Int, Int>) { if (!real || ime() == 0) assertEquals(before, size()) }
    private suspend fun screen() = hub.previewEnd(session, block, 9_000, "text").orEmpty()
    private suspend fun sees(text: String) {
        if (withTimeoutOrNull(8_000) { while (text !in screen()) delay(50); true } == null) fail("Didn’t find “$text” in:\n${screen()}")
    }

    private suspend fun press(code: Int) {
        if (real) {
            val key = mapOf(KeyEvent.KEYCODE_O to 24, KeyEvent.KEYCODE_K to 37, KeyEvent.KEYCODE_ENTER to 28).getValue(code)
            return tell("""{"id":1,"command":"inject","events":[1,$key,1,0,0,0,1,$key,0,0,0,0]}""")
        }
        val id = InputDevice.getDeviceIds().firstOrNull { InputDevice.getDevice(it)?.isVirtual == false } ?: 0
        val focused = ui { activity!!.window.decorView.findFocus() }
        ui {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) activity!!.dispatchKeyEvent(KeyEvent(0, 0, action, code, 0, 0, id, 0))
        }
        assertTrue("$focused has the focus", focused is TerminalView)
    }

    private suspend fun ime() = ui { ViewCompat.getRootWindowInsets(activity!!.window.decorView)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom }
    private suspend fun keyboard(open: Boolean) {
        val v = view()
        ui { if (open) v.showKeyboard() else v.hideKeyboard() }
        val moved = withTimeoutOrNull(6_000) { while ((ime() > 0) != open) delay(50); true } != null
        // Gboard shows a button instead, which takes no height.
        assumeTrue("The keyboard on the screen stays closed next to a real one", moved || !real || !open)
        if (!moved) fail("The keyboard of this device doesn’t ${if (open) "open" else "close"}")
        settle()
    }

    private fun node(n: AccessibilityNodeInfo?, name: String): AccessibilityNodeInfo? = when {
        n == null -> null
        n.isVisibleToUser && (n.contentDescription?.toString() == name || n.text?.toString() == name) -> n
        else -> (0 until n.childCount).firstNotNullOfOrNull { node(n.getChild(it), name) }
    }

    private fun find(name: String): AccessibilityNodeInfo? {
        // Setting the service info is what empties the cache on older versions.
        if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
        return automation.windows.firstNotNullOfOrNull { node(it.root, name) } ?: node(automation.rootInActiveWindow, name)
    }

    private suspend fun swipe(up: Boolean) {
        val (w, h) = activity!!.resources.displayMetrics.run { widthPixels to heightPixels }
        val (from, to) = (h * 3 / 4 to h / 4).let { if (up) it else it.second to it.first }
        automation.executeShellCommand("input swipe ${w * 3 / 4} $from ${w * 3 / 4} $to 300").close()
        delay(1_500)
    }

    private suspend fun tap(name: String) {
        var n = withTimeoutOrNull(5_000) { var f = find(name); while (f == null) { delay(100); f = find(name) }; f } ?: return fail("No “$name” on screen")
        while (!n.isClickable) n = n.parent
        assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    /** A key that every bar has. */
    private fun bar() = find("Command Palette") != null

    private suspend fun report(what: String) = Log.i("KEYS", "$what: bar ${bar()}, grid ${size()}, resizes $resizes, keyboard ${ime()} px")

    @Test fun aKeyboardThatComesAndGoesKeepsEverythingElse() = runBlocking {
        val v = view()
        val before = size()
        ui { v.session()!!.type("seq 1 300; echo done\n") }
        sees("done")
        // Half a line at the prompt, and a latch that the next key would use up.
        ui { v.session()!!.type("echo half-") }
        ui { v.mods[StickyMods.CTRL] = StickyMods.Hold.Locked }
        net!!.reset()
        plug(true)
        settle()
        report("connected")
        assertFalse("The bar next to a keyboard", bar())
        assertNotNull(find("Show key bar"))
        assertFalse("Ctrl is still down", ui { v.mods.any })
        assertEquals("Resizes", 1, resizes)
        val tall = size()
        assertTrue("$tall has more rows than $before", tall.second > before.second && tall.first == before.first)
        press(KeyEvent.KEYCODE_O)
        press(KeyEvent.KEYCODE_K)
        press(KeyEvent.KEYCODE_ENTER)
        sees("\nhalf-ok")
        // Folded behind the screen is as good as gone.
        plug(false, folds = true)
        settle()
        report("folded")
        assertTrue("The bar after folding the keyboard", bar())
        assertEquals("Resizes", 2, resizes)
        sameSize(before)
        plug(true)
        settle()
        assertFalse(bar())
        assertEquals(tall, size())
        // Someone reading the history stays in it.
        ui { v.scrollPages(-3f) }
        delay(500)
        assertFalse(ui { v.atEnd })
        plug(false)
        settle()
        report("disconnected")
        assertTrue(bar())
        assertFalse("The history jumped to the end", ui { v.atEnd })
        assertEquals("Resizes", 4, resizes)
        sameSize(before)
        assertTrue("The terminal lost the focus", ui { v.isFocused })
    }

    @Test fun theBarComesBackUntilTheKeyboardGoes() = runBlocking {
        val v = view()
        plug(true)
        settle()
        val tall = size()
        capture("hidden")
        tap("Show key bar")
        settle()
        assertTrue(bar())
        assertTrue("The terminal lost the focus", ui { v.isFocused })
        capture("back")
        tap("Control")
        delay(300)
        assertTrue("Ctrl is latched", ui { v.mods.ctrl })
        tap("Hide key bar")
        settle()
        assertFalse(bar())
        assertFalse("Ctrl is still down", ui { v.mods.any })
        assertEquals("Resizes", 3, resizes)
        assertEquals(tall, size())
        // The palette, key bindings and the server have the same two actions.
        ui { c.run("client.key_bar.show") }
        settle()
        assertTrue(bar())
        plug(false)
        settle()
        assertTrue(bar())
        assertNull(find("Hide key bar"))
        assertFalse("Nothing to bring back", ui { c.actions.first { it.name == "client.key_bar.show" }.enabled() })
        plug(true)
        settle()
        assertFalse("A keyboard that comes back hides the bar again", bar())
        graph.store.updateSettings { it.copy(hideKeyBar = false) }
        settle()
        assertTrue("The bar with the option off", bar())
        assertNull(find("Hide key bar"))
    }

    @Test fun whatTheBarHadIsInTheMenu() = runBlocking {
        plug(true)
        settle()
        tap("More actions")
        delay(1_200)
        capture("menu")
        for (name in listOf("Show key bar", "Paste", "Insert photo…", "Insert file…", "Compose")) assertNotNull("No “$name” in the menu", find(name))
        // A short window has to scroll that far.
        val far = find("Command palette…") == null
        if (far) swipe(up = true)
        assertNotNull("No palette in the menu", find("Command palette…"))
        if (far) swipe(up = false)
        tap("Show key bar")
        settle()
        assertTrue(bar())
        if (arguments.getString("captureKeys") != "true") return@runBlocking
        ui { c.push(dev.rexile.ui.Screen.Settings("keyboard", find = "Hide Key Bar")) }
        delay(2_500)
        capture("settings")
    }

    @Test fun aKeyboardThatFlickersIsOneConnection() = runBlocking {
        val before = size()
        assumeFalse("A real one takes longer than this to come and go", real)
        repeat(6) { i -> plug(i % 2 == 0); delay(120) }
        settle()
        report("flickered")
        assertTrue(bar())
        assertEquals("Resizes", 2, resizes)
        assertEquals(before, size())
        net!!.reset()
        // Slower than that, it's two connections and as many changes, but never more.
        repeat(2) { plug(true); delay(750); plug(false); delay(750) }
        settle()
        report("connected twice")
        assertTrue("$resizes resizes", resizes <= 4)
        assertEquals(before, size())
        assertTrue(bar())
    }

    @Test fun theBarComesWithTheKeyboardOnTheScreen() = runBlocking {
        plug(true)
        settle()
        val tall = size()
        net!!.reset()
        keyboard(true)
        report("both keyboards")
        assertTrue(bar())
        capture("both")
        assertEquals("Resizes", 1, resizes)
        keyboard(false)
        report("closed")
        assertFalse(bar())
        assertEquals("Resizes", 2, resizes)
        assertEquals(tall, size())
        // A pane that keeps its size minds neither, and still gains the row of keys.
        ui { c.keepSize(hub, block, true) }
        settle()
        assertEquals("Resizes", 2, resizes)
        keyboard(true)
        assertTrue(bar())
        report("steady, both")
        keyboard(false)
        assertEquals("Resizes", 2, resizes)
        assertEquals(tall, size())
        plug(false)
        settle()
        val short = size()
        assertEquals("Resizes", 3, resizes)
        assertTrue(short.second < tall.second)
        keyboard(true)
        assertEquals("Resizes", 3, resizes)
        // Connecting with the keyboard open changes the size that it'll have without it.
        plug(true)
        settle()
        report("steady, connected while open")
        assertTrue(bar())
        keyboard(false)
        assertFalse(bar())
        assertEquals("Resizes", 4, resizes)
        assertEquals(tall, size())
    }

    /** The dot of an unfinished draft goes away with the bar, so the button that brings the bar back tells of it. */
    @Test fun theButtonTellsOfADraft() = runBlocking {
        ui { c.terminal!!.openComposer("half a thought") }
        tap("Close composer and keep draft")
        settle()
        keyboard(false)
        plug(true)
        settle()
        assertFalse(bar())
        assertNotNull(find("Show key bar, unfinished draft"))
    }

    /** Some keyboards leave a row of tools on the screen while a hardware one types. */
    @Test fun aStripOfToolsIsNoKeyboard() = runBlocking {
        plug(true)
        settle()
        val root = ui { activity!!.window.decorView }
        suspend fun strip(dp: Int) = ui {
            val now = ViewCompat.getRootWindowInsets(root)!!
            val ime = Insets.of(0, 0, 0, (dp * activity!!.resources.displayMetrics.density).toInt())
            val made = WindowInsetsCompat.Builder(now).setInsets(WindowInsetsCompat.Type.ime(), ime).setVisible(WindowInsetsCompat.Type.ime(), dp > 0).build()
            // What reaches the views is Android's own object. Before Android 11 it has no place for a keyboard.
            val told = WindowInsetsCompat.toWindowInsetsCompat(made.toWindowInsets()!!, root).getInsets(WindowInsetsCompat.Type.ime())
            Log.i("KEYS", "a keyboard of ${ime.bottom} px arrives with ${told.bottom}")
            assumeTrue("Android can't be told of a keyboard here", told == ime)
            ViewCompat.dispatchApplyWindowInsets(root, made)
        }
        strip(80)
        settle()
        assertFalse("The bar over a strip", bar())
        assertNotNull(find("Show key bar"))
        strip(300)
        settle()
        assertTrue("The bar over a keyboard", bar())
        strip(0)
        settle()
        assertFalse(bar())
    }

    @Test fun theComposerKeepsItsDraft() = runBlocking {
        ui { c.terminal!!.openComposer("half a message") }
        settle()
        net!!.reset()
        val field = ui { activity!!.window.decorView.findFocus() }
        plug(true)
        settle()
        capture("composer")
        assertEquals("half a message", ui { c.drafts.values.single().text })
        assertEquals(field, ui { activity!!.window.decorView.findFocus() })
        plug(false)
        settle()
        assertEquals("half a message", ui { c.drafts.values.single().text })
        assertEquals(field, ui { activity!!.window.decorView.findFocus() })
        report("composer")
        assertTrue("$resizes resizes", resizes <= 2)
    }

    @Test fun panesOfASplitResizeOnceEach() = runBlocking {
        assumeTrue("Needs a wide window", ui { activity!!.resources.configuration.screenWidthDp } >= 600)
        val below = hub.split(session, block, horizontal = false)
        settle()
        val before = size() to size(below)
        net!!.reset()
        plug(true)
        settle()
        report("split")
        capture("split")
        assertEquals("Resizes", 2, resizes)
        assertTrue(size().second + size(below).second > before.first.second + before.second.second)
        keyboard(true)
        keyboard(false)
        report("split, keyboard opened and closed")
        assertEquals("Resizes", 6, resizes)
        plug(false)
        settle()
        assertEquals("Resizes", 8, resizes)
        assertEquals(before, size() to size(below))
    }

    /** With captureKeys, saves the screen in light and dark. */
    private suspend fun capture(name: String) {
        if (arguments.getString("captureKeys") != "true") return
        val dir = File(context.getExternalFilesDir(null), "keybar").apply { mkdirs() }
        for (scheme in listOf(ColorSchemePref.Light, ColorSchemePref.Dark)) {
            graph.store.updateSettings { it.copy(colorScheme = scheme) }
            delay(1_200)
            automation.takeScreenshot()?.let { b -> File(dir, "$name-$scheme.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
    }
}
