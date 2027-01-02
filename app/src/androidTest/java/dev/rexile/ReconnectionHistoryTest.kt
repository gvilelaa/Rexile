package dev.rexile

import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.Event
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.Return
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.core.Trouble
import dev.rexile.core.closeSession
import dev.rexile.core.newSession
import dev.rexile.data.AppStore
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.Themes
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The history in Diagnostics, against a real server behind relays that decide which streams may go on. */
@RunWith(AndroidJUnit4::class)
class ReconnectionHistoryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.uiAutomation
    private val server = rexServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val relays = ArrayList<StreamRelay>()

    @Before fun reachable() = assumeTrue("No Rex server at $server", runCatching { (URL(server).openConnection() as HttpURLConnection).run { connectTimeout = 4_000; responseCode } }.isSuccess)

    @After fun clean() {
        scope.cancel()
        relays.forEach { it.close() }
    }

    private fun relay() = URI(server).let { StreamRelay(it.host, it.port) }.also { relays += it }

    private suspend fun until(what: String, ms: Long = 10_000, done: () -> Boolean) =
        assertTrue("Never got to: $what", withTimeoutOrNull(ms) { while (!done()) delay(20); true } == true)

    private inner class Side(name: String) {
        val relay = relay()
        val hub = HostHub(Host(name = name, addresses = listOf(relay.url)), Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "test") }, scope)
        lateinit var session: String
        lateinit var terminal: TerminalSession
        val events get() = hub.history.entries.value.map { it.event }
        val returns get() = events.filterIsInstance<Event.Returned>()

        suspend fun open() {
            hub.start()
            withTimeout(10_000) { hub.state.first { it.link == LinkState.Online } }
            val (s, b) = hub.newSession("history")
            session = s
            terminal = TerminalSession(hub, s, b, { Themes.builtIn[0] }, {}, scope)
            terminal.setGrid(GridSize(60, 30, 10, 20))
            terminal.setOwning(true)
            live()
        }

        suspend fun live() = withTimeout(20_000) { terminal.state.first { it == StreamState.Live } }

        suspend fun close() {
            terminal.close()
            runCatching { hub.closeSession(session) }
            hub.stop(clean = true)
        }
    }

    @Test fun tellsResumesSnapshotsAndFailuresApartOnTwoHosts() = runBlocking {
        val a = Side("a")
        val b = Side("b")
        a.open()
        b.open()
        assertEquals(listOf(Event.Connected::class, Event.Returned::class), a.events.map { it::class })
        assertEquals(Return.First, a.returns.single().how)

        // Away for a moment. One server still has the stream, and the other doesn't.
        b.relay.refuse = true
        for (s in listOf(a, b)) {
            s.hub.background = true
            s.terminal.stream(false)
        }
        delay(1_500)
        for (s in listOf(a, b)) {
            s.terminal.stream(true)
            s.hub.background = false
        }
        until("both are back") { a.returns.size == 2 && b.returns.size == 2 }
        assertEquals(Return.Resumed, a.returns.last().how)
        assertEquals(Return.Snapshot(Return.Why.Refused, 3), b.returns.last().how)
        for (s in listOf(a, b)) {
            assertEquals(listOf(Event.Away::class, Event.Back::class, Event.Returned::class), s.events.drop(2).map { it::class })
            assertTrue((s.events[3] as Event.Back).awayMs in 1_400..3_000)
        }

        // Output, however much, is no event.
        val before = a.events
        a.terminal.type("seq 1 20000\n")
        delay(1_500)
        assertEquals(before, a.events)

        // One drop of the stream alone is one entry.
        a.relay.cut()
        until("the stream went on") { a.returns.size == 3 }
        delay(500)
        assertEquals(before.size + 1, a.events.size)
        assertEquals(listOf(false, false, true), a.returns.map { it.broke })

        // Another terminal can't get through while the host is fine. It says so once, and goes on trying.
        a.relay.up = false
        val (s, block) = a.hub.newSession("history")
        val other = TerminalSession(a.hub, s, block, { Themes.builtIn[0] }, {}, scope)
        until("it gives up", 30_000) { a.events.last() is Event.Stuck }
        assertEquals(3, (a.events.last() as Event.Stuck).tries)
        repeat(2) { a.hub.nudge(); delay(3_000) }
        assertEquals("${a.events}", before.size + 2, a.events.size)
        assertTrue((a.events.last() as Event.Stuck).tries > 3)
        a.relay.up = true
        a.hub.nudge()
        until("it opens") { a.returns.size == 4 }
        assertEquals(Return.First, a.returns.last().how)
        assertTrue(a.returns.last().tries > 4)
        other.close()
        a.hub.closeSession(s)

        // The host goes out of reach for a while. However many tries that takes, they're one entry.
        val from = a.events.size
        val lasted = SystemClock.elapsedRealtime()
        a.relay.close()
        until("three tries", 20_000) { a.events.filterIsInstance<Event.Unreached>().sumOf { it.tries } >= 3 }
        val out = a.events.drop(from)
        assertEquals("$out", 1, out.count { it is Event.Lost })
        assertEquals("$out", 1, out.count { it is Event.Unreached })
        assertEquals("$out", 2, out.size)
        assertEquals(Trouble.Kind.Silence, out.filterIsInstance<Event.Unreached>().single().last.kind)
        assertTrue(out.filterIsInstance<Event.Unreached>().single().spanMs <= SystemClock.elapsedRealtime() - lasted)
        // None of that is the other host's.
        assertEquals(5, b.events.size)

        a.hub.history.clear()
        assertEquals(emptyList<Event>(), a.events)
        assertEquals(5, b.events.size)
        a.close()
        b.close()
    }

    // ---- In the app ----

    private fun match(n: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if ((n.text ?: n.contentDescription)?.contains(text) == true && n.isVisibleToUser) return n
        return (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let { match(it, text) } }
    }

    private fun page(n: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN in n.actionList) n else (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let(::page) }

    private fun find(text: String): AccessibilityNodeInfo {
        repeat(40) { i ->
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            val root = automation.rootInActiveWindow?.takeIf { it.packageName == context.packageName }
            root?.let { match(it, text) }?.let { return it }
            // It may be further down.
            if (i > 10 && i % 4 == 0) root?.let(::page)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id)
            SystemClock.sleep(200)
        }
        error("Missing $text")
    }

    private fun click(text: String) {
        SystemClock.sleep(500)
        var n = find(text)
        while (!n.isClickable) n = checkNotNull(n.parent)
        assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun show() = context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureHistory") != "true") return
        SystemClock.sleep(1_200)
        val image = checkNotNull(automation.takeScreenshot())
        File(context.cacheDir, "history-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    /** The whole way: two hosts, trips to the background, and then what Diagnostics shows, copies and clears. */
    @Test fun diagnosticsShowsCopiesAndClearsTheHistoryOfAHost() {
        val graph = context.graph
        assumeTrue("The app has hosts of its own", graph.store.hosts.value.isEmpty())
        val original = graph.store.settings.value
        graph.store.updateSettings { Settings(onboardingComplete = true, opening = false, tipsRead = 100, manualKeyboard = true, keepConnected = false, colorScheme = ColorSchemePref.Light) }
        val relay = relay()
        val secret = "zebra-private"
        val hosts = listOf(Host(name = "$secret laptop", addresses = listOf(relay.url)), Host(name = "$secret desk", addresses = listOf(relay().url)))
        lateinit var activity: android.app.Activity
        instrumentation.addMonitor(MainActivity::class.java.name, null, false).let { m ->
            show()
            activity = checkNotNull(instrumentation.waitForMonitorWithTimeout(m, 10_000))
        }
        // Added with the app already watching the network, as a person would. They have to hear about it too.
        SystemClock.sleep(1_000)
        hosts.forEach(graph.store::putHost)
        runBlocking { until("the app has the hosts") { hosts.all { graph.hub(it.id) != null } } }
        try {
            runBlocking {
                val c = withTimeout(10_000) { graph.activeWindow.first { it != null }!! }
                val hub = checkNotNull(graph.hub(hosts[0].id))
                withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
                val (sid, bid) = hub.newSession("$secret session", cwd = "/usr")
                withTimeout(10_000) { hub.state.first { it.findBlock(bid) != null } }
                instrumentation.runOnMainSync { c.open(hub, sid, bid) }
                fun returns() = hub.history.entries.value.map { it.event }.filterIsInstance<Event.Returned>()
                until("it opened") { returns().size == 1 }
                val terminal = graph.terminal(hub, sid, bid)
                terminal.type("echo $secret output\n")

                suspend fun trip(ms: Long) {
                    automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                    until("the background") { !graph.foreground.value }
                    delay(ms)
                    val n = returns().size
                    show()
                    until("the terminal is back", 20_000) { returns().size > n }
                }
                // Long enough for the output to end, so that the server has nothing more to say.
                delay(1_000)
                trip(2_000)
                assertEquals(Return.Resumed, returns().last().how)
                relay.refuse = true
                trip(2_000)
                assertEquals(Return.Snapshot(Return.Why.Refused, 3), returns().last().how)
                relay.refuse = false
                // Without Keep Connected, Rexile hangs up after 20 seconds.
                trip(22_000)
                assertTrue(hub.history.entries.value.any { (it.event as? Event.Stopped)?.away == true })

                instrumentation.runOnMainSync { c.push(dev.rexile.ui.Screen.Settings("diagnostics")) }
                find("Connection History")
                capture("diagnostics")
                click("Connection History")
                find("Disconnected in the background")
                find("Terminal 1 r")
                capture("light")
                graph.store.updateSettings { it.copy(colorScheme = ColorSchemePref.Dark) }
                capture("dark")
                graph.store.updateSettings { it.copy(colorScheme = ColorSchemePref.Light) }
                click("Copy history")
                var copied = ""
                instrumentation.runOnMainSync { copied = context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
                android.util.Log.i("RexileHistory", copied)
                val lines = copied.lines()
                assertTrue(copied, lines[1].startsWith("Connection history of host 1 since "))
                assertEquals(hub.history.entries.value.size + 3, lines.size)
                assertEquals(lines.drop(3).sorted().map { it.take(19) }, lines.drop(3).map { it.take(19) })
                for (what in listOf("Network in use: ", "Connected: direct, in ", "In the background", "Back on screen: away for ", "Terminal 1 resumed: in ", "resume refused, the stream was gone (3)", "Disconnected in the background: connected for ")) assertTrue("$what in $copied", what in copied)
                for (word in listOf(secret, "127.0.0.1", hosts[0].id, sid, bid, "/usr", "echo")) assertFalse("$word in $copied", word in copied)

                click("Clear history")
                find("Nothing yet")
                capture("empty")
                assertTrue(hub.history.entries.value.isEmpty())
                assertTrue(checkNotNull(graph.hub(hosts[1].id)).history.entries.value.isNotEmpty())
                hub.closeSession(sid)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            hosts.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
    }
}
