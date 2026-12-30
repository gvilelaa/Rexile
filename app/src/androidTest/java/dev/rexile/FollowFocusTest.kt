package dev.rexile

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.int
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import dev.rexile.ui.Screen
import java.io.File
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A phone that follows the focus of another client, and leaves that client's focus, sizes and terminals alone. Use a
 * server for one device at a time: with sessions included, the phone also follows what another device's test does there.
 */
@RunWith(AndroidJUnit4::class)
class FollowFocusTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = context.graph.store
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"

    /** Session one has a tab with [a] beside [b] and a tab with [c]. Session two has [d] beside [e]. */
    private inner class Desk(
        val activity: MainActivity, val phone: Controller, val hub: HostHub, val net: BadNetwork, val mac: HostHub,
        val one: String, val two: String, val a: String, val b: String, val c: String, val d: String, val e: String,
    ) {
        val shown get() = main { (phone.current as? Screen.Terminal)?.blockId }
        val following get() = phone.following
        private fun sent(method: String) = net.sent.entries.filter { it.key.endsWith(method) }.sumOf { it.value.get() }
        val meddling get() = listOf("session.focus_block", "session.own_block", "session.disown_block", ".resize", ".set_theme", "session.zoom_block").associateWith(::sent).filterValues { it > 0 }

        suspend fun macFocuses(block: String, by: HostHub = mac) { by.focusBlock(if (block == d || block == e) two else one, block) }

        suspend fun arrivesAt(block: String, within: Long = 6_000) {
            val end = SystemClock.uptimeMillis() + within
            while (shown != block && SystemClock.uptimeMillis() < end) delay(20)
            Log.i("FOLLOW", "waited ${SystemClock.uptimeMillis() - end + within} ms")
            if (shown != block) Log.i("FOLLOW", "stuck on ${main { phone.current }}, next ${following.next}, paused ${following.paused}, keyboard ${keyboardUp()}")
            assertEquals("On screen", block, shown)
        }

        suspend fun staysAt(block: String, ms: Long = 1_800) {
            val end = SystemClock.uptimeMillis() + ms
            while (SystemClock.uptimeMillis() < end) {
                if (shown != block) Log.i("FOLLOW", "left for ${main { phone.current }}, paused ${following.paused}")
                assertEquals("On screen", block, shown)
                delay(40)
            }
        }

        fun focusOf(session: String) = mac.state.value.views.getValue(session).currentTab?.focusedBlock
        fun ownerOf(block: String) = mac.state.value.findBlock(block)?.third?.owner
        suspend fun size(block: String) = mac.terminal(if (block == d || block == e) two else one, block, "size").run { int("columns")!! to int("rows")!! }

        suspend fun assertUntouched(vararg blocks: String = arrayOf(a, b, c, d, e)) {
            delay(400)
            for (x in blocks) {
                assertEquals("Owner", mac.clientId, ownerOf(x))
                assertEquals("Size", 120 to 40, size(x))
            }
            assertEquals("What the phone asked for", emptyMap<String, Int>(), meddling)
        }

        /** The screen's state changes a frame or two before its views do. */
        suspend fun view(block: String): TerminalView {
            val end = SystemClock.uptimeMillis() + 5_000
            while (true) {
                main { found(block) }?.let { return it }
                check(SystemClock.uptimeMillis() < end) { "No view of the pane" }
                delay(50)
            }
        }

        private fun found(block: String): TerminalView? {
            fun all(v: View): List<TerminalView> = if (v is TerminalView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty()
            return all(activity.window.decorView).firstOrNull { it.session()?.blockId == block && it.isAttachedToWindow }
        }

        fun keyboardUp() = main { ViewCompat.getRootWindowInsets(activity.window.decorView)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom > 0 }

        suspend fun keyboard(open: Boolean, block: String) {
            val v = view(block)
            // Android ignores the request while it's still connecting the view to the keyboard.
            withTimeout(12_000) {
                var n = 0
                while (keyboardUp() != open) {
                    if (n++ % 40 == 0) main { if (open) v.showKeyboard() else v.hideKeyboard() }
                    delay(50)
                }
            }
        }

        suspend fun capture(name: String) {
            if (arguments.getString("captureFollowing") != "true") return
            for (dark in listOf(false, true)) {
                store.updateSettings { it.copy(colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) }
                delay(1_200)
                // New colors show with the next output, on a terminal that another client owns.
                (main { phone.current } as? Screen.Terminal)?.blockId?.let { x -> mac.terminal(if (x == d || x == e) two else one, x, "write") { put("data", "\r") } }
                delay(400)
                val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                File(context.cacheDir, "follow-$name-${if (dark) "dark" else "light"}.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
            }
        }
    }

    private fun <T> main(f: () -> T): T {
        if (android.os.Looper.getMainLooper().isCurrentThread) return f()
        var out: Result<T>? = null
        instrumentation.runOnMainSync { out = runCatching(f) }
        return out!!.getOrThrow()
    }

    private fun client(name: String, scope: CoroutineScope, url: String = server) =
        HostHub(Host(name = name, addresses = listOf(url)), Router(store, Tailscale(context), SshPrompts()), { ClientInfo("Rex.app", "test", name) }, scope).also { it.start() }

    private suspend fun HostHub.takes(session: String, vararg blocks: String) {
        ensureAttached(session)
        call("session.own_block") { put("session_id", session); putJsonArray("block_ids") { blocks.forEach { add(it) } }; put("mode", "take") }
        for (b in blocks) terminal(session, b, "resize") { put("columns", 120); put("rows", 40); put("cell_width_px", 9); put("cell_height_px", 18) }
    }

    /** The computer has the focus on [a][Desk.a] and owns everything. The phone has that pane open. */
    private fun desk(settings: Settings = Settings(followFocus = true), test: suspend Desk.() -> Unit) = runBlocking {
        assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
        val before = store.settings.value
        val at = URI(server)
        val net = BadNetwork(at.host, at.port)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val mac = client("Desk", scope)
        store.updateSettings { settings.copy(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = before.defaults) }
        val host = Host(name = "studio", addresses = listOf(net.url))
        val sessions = ArrayList<String>()
        var activity: MainActivity? = null
        try {
            withTimeout(170_000) {
                val (one, a) = mac.newSession("website").also { sessions += it.first }
                val b = mac.split(one, a, horizontal = true)
                val c = mac.newTab(one)
                val (two, d) = mac.newSession("backend").also { sessions += it.first }
                val e = mac.split(two, d, horizontal = true)
                mac.state.first { s -> listOf(a, b, c, d, e).all { s.findBlock(it) != null } }
                mac.takes(one, a, b, c)
                mac.takes(two, d, e)
                for (x in listOf(a, b, c)) mac.terminal(one, x, "write") { put("data", "PS1='$ '; clear; echo Pane ${"abc"[listOf(a, b, c).indexOf(x)]}; seq 1 12\r") }
                mac.focusBlock(two, d)
                mac.focusBlock(one, a)
                store.putHost(host)
                activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                // The window of the test before can take a moment to go.
                val phone = context.graph.activeWindow.first { it?.context === activity }!!
                val hub = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
                hub.state.first { s -> s.link == LinkState.Online && listOf(a, b, c, d, e).all { s.findBlock(it) != null } && s.views.getValue(one).currentTab?.focusedBlock == a }
                net.reset()
                main { phone.open(hub, one, a) }
                // Following into other sessions starts once their layouts have settled.
                delay(4_000)
                Desk(activity!!, phone, hub, net, mac, one, two, a, b, c, d, e).apply { if (keyboardUp()) keyboard(false, a) }.test()
            }
        } finally {
            main { activity?.finish() }
            for (s in sessions) runCatching { mac.closeSession(s) }
            mac.stop(clean = true)
            scope.cancel()
            store.removeHost(host.id)
            store.updateSettings { before }
            net.close()
            delay(400)
        }
    }

    @Test fun followsWithinTheTabAndChangesNothing() = desk {
        assertUntouched()
        val at = SystemClock.uptimeMillis()
        macFocuses(b)
        arrivesAt(b)
        Log.i("FOLLOW", "arrived after ${SystemClock.uptimeMillis() - at} ms")
        capture("tab")
        // Another tab and another session need the other setting.
        macFocuses(c)
        staysAt(b)
        macFocuses(e)
        staysAt(b)
        macFocuses(a)
        arrivesAt(a)
        assertEquals(a, focusOf(one))
        assertUntouched()
        if (arguments.getString("captureFollowing") == "true") {
            main { phone.push(Screen.Settings("terminal", "Follow the Computer’s Focus")) }
            capture("settings")
        }
    }

    @Test fun followsTabsAndSessionsWithPermission() = desk(Settings(followFocus = true, followTabs = true)) {
        macFocuses(c)
        arrivesAt(c)
        macFocuses(e)
        arrivesAt(e)
        assertEquals(two, main { (phone.current as Screen.Terminal).sessionId })
        capture("session")
        macFocuses(b)
        arrivesAt(b)
        // A pane that closes elsewhere moves the focus there, but nobody went there.
        mac.closePane(two, e)
        staysAt(b, 2_500)
        assertUntouched(a, b, c, d)
    }

    @Test fun nothingMovesUntilItIsTurnedOn() = desk(Settings()) {
        assertEquals("The phone takes the size, as before", hub.clientId, ownerOf(a))
        macFocuses(b)
        staysAt(a, 2_500)
        // Turning it on goes to the focus, and gives back what this screen had taken.
        store.updateSettings { it.copy(followFocus = true) }
        arrivesAt(b, 14_000)
        withTimeout(5_000) { while (ownerOf(a) != mac.clientId || size(a) != 120 to 40) delay(100) }
        net.reset()
        macFocuses(a)
        arrivesAt(a)
        assertUntouched()
    }

    @Test fun aRunOfMovesEndsOnTheLast() = desk {
        repeat(6) { macFocuses(b); delay(60); macFocuses(a); delay(60) }
        macFocuses(b)
        arrivesAt(b)
        repeat(4) { macFocuses(a); delay(350); macFocuses(b); delay(350) }
        arrivesAt(b)
        staysAt(b)
        assertEquals(b, focusOf(one))
        assertUntouched()
    }

    @Test fun waitsForTheKeyboardAndTyping() = desk {
        keyboard(true, a)
        macFocuses(b)
        staysAt(a, 2_500)
        assertEquals(b, main { following.next?.blockId })
        capture("waiting")
        keyboard(false, a)
        val closed = SystemClock.uptimeMillis()
        arrivesAt(b, 14_000)
        val waited = SystemClock.uptimeMillis() - closed
        Log.i("FOLLOW", "went $waited ms after the keyboard closed")
        assertTrue("Went $waited ms after the keyboard closed", waited > 9_000)
        // Typed without a keyboard that shows, as with one that floats.
        view(b).let { main { it.session()!!.type("x") } }
        macFocuses(a)
        staysAt(b, 8_000)
        arrivesAt(a, 5_000)
        assertUntouched()
    }

    @Test fun waitsForTheComposerAndKeepsTheDraft() = desk {
        main { phone.terminal!!.openComposer("half a thought") }
        delay(800)
        macFocuses(b)
        staysAt(a, 12_000)
        assertEquals("half a thought", main { phone.drafts.values.single().field.text.toString() })
        // Going there on purpose doesn't wait, and the draft stays with its pane.
        main { phone.goAlong(phone.current as Screen.Terminal, following.next!!) }
        arrivesAt(b)
        // Some keyboards stay open on the way.
        if (keyboardUp()) keyboard(false, b)
        macFocuses(a)
        arrivesAt(a, 14_000)
        assertEquals("half a thought", main { phone.drafts.getValue(hub.host.id to a).field.text.toString() })
        assertUntouched()
    }

    @Test fun waitsForASelectionAndAMenu() = desk {
        view(a).let { main { it.selectAll() } }
        withTimeout(3_000) { while (!main { phone.terminal!!.hasSelection }) delay(50) }
        macFocuses(b)
        staysAt(a, 12_000)
        capture("selection")
        view(a).let { main { it.copySelection() } }
        assertFalse(main { phone.terminal!!.hasSelection })
        main { phone.palette = dev.rexile.ui.PalettePage.Commands }
        staysAt(a, 11_500)
        main { phone.palette = null }
        delay(600)
        if (keyboardUp()) keyboard(false, a)
        arrivesAt(b, 14_000)
        assertUntouched()
    }

    @Test fun anotherPaneByHandPausesUntilResumed() = desk {
        main { phone.switchTo(c) }
        delay(300)
        // It is the focus of its own tab, so there's nothing to pause for.
        assertFalse(following.paused)
        macFocuses(a)
        main { phone.switchTo(b) }
        assertTrue(following.paused)
        macFocuses(b)
        macFocuses(a)
        staysAt(b, 2_500)
        capture("paused")
        main { phone.resumeFollowing() }
        arrivesAt(a, 14_000)
        assertUntouched()
    }

    @Test fun fittingTakesTheSizeAndResumingGivesItBack() = desk {
        // What's drawn is Compose, so press what a screen reader would.
        delay(1_000)
        capture("folded")
        assertTrue(press("Following this tab"))
        assertTrue(press("Fit here"))
        withTimeout(8_000) { while (ownerOf(a) != hub.clientId || size(a) == 120 to 40) delay(100) }
        assertTrue(following.paused)
        assertEquals(1, meddling["session.own_block"])
        // An alert for this very pane, for one, is no reason to give the size back.
        main { phone.open(hub, one, a) }
        assertTrue(following.paused)
        capture("fitted")
        macFocuses(b)
        staysAt(a, 2_000)
        assertTrue(press("Following paused"))
        assertTrue(press("Resume"))
        arrivesAt(b, 14_000)
        withTimeout(8_000) { while (ownerOf(a) != mac.clientId) delay(100) }
        assertEquals("Nothing was claimed again", 1, meddling["session.own_block"])
        assertNull(meddling["session.focus_block"])
        assertEquals(120 to 40, size(b))
        if (!press("Stop following", 500)) assertTrue(press("Following this tab") && press("Stop following"))
        delay(400)
        assertFalse(store.settings.value.followFocus)
        macFocuses(a)
        staysAt(b)
        assertEquals("Stopping claims nothing", 1, meddling["session.own_block"])
    }

    private fun press(label: String, within: Long = 6_000): Boolean {
        val automation = instrumentation.uiAutomation
        fun find(n: AccessibilityNodeInfo): AccessibilityNodeInfo? = if (n.text?.toString() == label || n.contentDescription?.toString() == label) n
            else (0 until n.childCount).firstNotNullOfOrNull { n.getChild(it)?.let(::find) }
        val end = SystemClock.uptimeMillis() + within
        while (SystemClock.uptimeMillis() < end) {
            // Setting the service info is what empties the cache on older versions.
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
            var node = automation.rootInActiveWindow?.let(::find)
            while (node != null && !node.isClickable) node = node.parent
            if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
            SystemClock.sleep(150)
        }
        return false
    }

    @Test fun aChangeMissedOfflineIsCaughtUp() = desk {
        net.up = false
        net.cut()
        hub.state.first { it.link != LinkState.Online }
        macFocuses(b)
        staysAt(a)
        net.up = true
        hub.nudge()
        arrivesAt(b, 25_000)
        assertUntouched()
    }

    @Test fun aSessionThatMovedOfflineIsNoReasonToGoThere() = desk(Settings(followFocus = true, followTabs = true)) {
        net.up = false
        net.cut()
        hub.state.first { it.link != LinkState.Online }
        macFocuses(e)
        net.up = true
        hub.nudge()
        hub.state.first { it.link == LinkState.Online && it.views[two]?.currentTab?.focusedBlock == e }
        staysAt(a, 4_000)
        macFocuses(d)
        arrivesAt(d)
        assertUntouched()
    }

    @Test fun aClosedPaneHandsOverToTheFocus() = desk {
        macFocuses(b)
        arrivesAt(b)
        mac.closePane(one, b)
        arrivesAt(a)
        assertFalse(following.paused)
        staysAt(a, 2_500)
        assertUntouched(a, c, d, e)
    }

    @Test fun floatingAndZoomedPanesCount() = desk {
        mac.floatPane(one, b)
        macFocuses(b)
        arrivesAt(b)
        mac.zoom(one, a, true)
        arrivesAt(a)
        macFocuses(b)
        arrivesAt(b)
        assertEquals(b, focusOf(one))
        assertUntouched()
    }

    @Test fun twoComputersShareOneFocus() = desk {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val laptop = client("Laptop", scope)
        try {
            laptop.state.first { it.findBlock(b) != null }
            laptop.ensureAttached(one)
            macFocuses(b, by = laptop)
            arrivesAt(b)
            macFocuses(a)
            arrivesAt(a)
            laptop.takes(one, b)
            macFocuses(b, by = laptop)
            arrivesAt(b)
            delay(1_000)
            assertEquals("The laptop keeps its pane", laptop.clientId, ownerOf(b))
            assertUntouched(a, c, d, e)
        } finally {
            laptop.stop(clean = true)
            scope.cancel()
        }
    }

    /** Needs `otherServer`, a second throwaway server. */
    @Test fun anotherHostNeverMovesTheScreen() {
        val address = arguments.getString("otherServer")
        assumeTrue("Needs a second server", address != null)
        desk(Settings(followFocus = true, followTabs = true)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val computer = client("Other", scope, address!!)
            val host = Host(name = "nas", addresses = listOf(address))
            val (sid, x) = computer.newSession("other")
            try {
                val y = computer.split(sid, x, horizontal = true)
                store.putHost(host)
                val other = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
                other.state.first { it.link == LinkState.Online && it.findBlock(y) != null }
                delay(3_500)
                repeat(3) {
                    computer.focusBlock(sid, x)
                    staysAt(a, 700)
                    computer.focusBlock(sid, y)
                    staysAt(a, 700)
                }
                assertNull(main { following.next })
                // A move that was about to happen here must not land there. The main thread is too busy to call it off.
                macFocuses(b)
                hub.state.first { it.views[one]?.currentTab?.focusedBlock == b }
                delay(60)
                main { phone.open(other, sid, y); SystemClock.sleep(600) }
                staysAt(y)
                assertEquals(host.id, main { (phone.current as Screen.Terminal).hostId })
                macFocuses(a)
                main { phone.open(hub, one, a) }
                staysAt(a)
                // Over there it follows that host, and this one is the one that doesn't count.
                main { phone.open(other, sid, y) }
                macFocuses(b)
                staysAt(y)
                computer.focusBlock(sid, x)
                arrivesAt(x)
                assertUntouched()
            } finally {
                main { phone.open(hub, one, a) }
                store.removeHost(host.id)
                computer.closeSession(sid)
                computer.stop(clean = true)
                scope.cancel()
            }
        }
    }

    @Test fun explicitCommandsStillWork() = desk(Settings(followFocus = true, remoteControl = true)) {
        mac.handoff(hub.clientId!!, one, c, "session.select", kotlinx.serialization.json.buildJsonObject { put("session_id", one); put("block_id", c) })
        arrivesAt(c)
        mac.handoff(hub.clientId!!, two, e, "session.select", kotlinx.serialization.json.buildJsonObject { put("session_id", two); put("block_id", e) })
        arrivesAt(e)
        assertTrue("The command is a choice", following.paused)
        macFocuses(e)
        macFocuses(d)
        staysAt(e)
        assertUntouched()
    }

    /** A finger on the pages is a choice, and tells the computer as it always has. */
    @Test fun aSwipeMovesTheFocusOnce() = desk {
        assumeTrue("Panes lie side by side in a wide window", main { activity.resources.configuration.screenWidthDp } < 600)
        val v = view(a)
        val at = IntArray(2).also { main { v.getLocationOnScreen(it) } }
        val y = at[1] + v.height * 0.6f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).let { it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; instrumentation.uiAutomation.injectInputEvent(it, true); it.recycle() }
        send(MotionEvent.ACTION_DOWN, v.width * 0.9f)
        for (i in 1..12) { SystemClock.sleep(16); send(MotionEvent.ACTION_MOVE, v.width * (0.9f - i * 0.06f)) }
        send(MotionEvent.ACTION_UP, v.width * 0.18f)
        arrivesAt(b)
        withTimeout(5_000) { while (focusOf(one) != b) delay(50) }
        assertTrue(following.paused)
        assertEquals(mapOf("session.focus_block" to 1), meddling)
        assertNotEquals(a, shown)
    }
}
