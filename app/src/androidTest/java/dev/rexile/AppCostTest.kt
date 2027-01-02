package dev.rexile

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.RexJson
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.core.closeSession
import dev.rexile.core.newSession
import dev.rexile.core.newTab
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the whole app costs around a terminal, and not the terminal itself. Needs an app without hosts and a Rex server. */
@RunWith(AndroidJUnit4::class)
class AppCostTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = context.graph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val baseline = InstrumentationRegistry.getArguments().getString("baseline") == "true"
    private val net = URI(rexServer).let { BadNetwork(it.host, it.port) }
    private val host = Host(name = "Cost", addresses = listOf(net.url))
    private val before = graph.store.settings.value
    private val made = ArrayList<String>()

    /** Stands for Rex on a computer, straight on the server. */
    private val desk = HostHub(Host(name = "desk", addresses = listOf(rexServer)), Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rex", "test", "Desk") }, scope)

    @Before fun prepare(): Unit = runBlocking {
        assumeTrue("Needs an app without hosts", graph.store.hosts.value.isEmpty() && graph.store.themes.value.isEmpty())
        desk.start()
        withTimeout(10_000) { desk.state.first { it.link == LinkState.Online } }
    }

    @After fun clean(): Unit = runBlocking {
        graph.store.removeHost(host.id)
        graph.store.updateSettings { before }
        graph.store.themes.update { emptyList() }
        made.forEach { withTimeoutOrNull(5_000) { runCatching { desk.closeSession(it) } } }
        desk.stop(clean = true)
        net.close()
        scope.cancel()
        // Files are written a moment later, and the process may end with this test.
        delay(500)
    }

    private fun log(s: String) = Log.i("COST", s)
    private suspend fun session(name: String) = desk.newSession(name).also { made += it.first; desk.ensureAttached(it.first) }
    private suspend fun say(at: Pair<String, String>, line: String) { desk.terminal(at.first, at.second, "write") { put("data", "$line\r") } }
    /** Through JSON, so that this also runs against an earlier build, whose settings had other fields. */
    private fun settings(follow: Boolean) = graph.store.updateSettings {
        RexJson.decodeFromString(Settings.serializer(), """{"onboardingComplete":true,"setupFinished":true,"opening":false,"tipsRead":100,"defaults":${it.defaults},"manualKeyboard":true,"followRex":$follow}""")
    }

    private suspend fun phone(): HostHub {
        graph.store.putHost(host)
        return withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
    }

    private suspend fun HostHub.online() = withTimeout(20_000) { state.first { it.link == LinkState.Online } }

    private suspend fun wear(at: Pair<String, String>, t: TermTheme) {
        desk.call("session.own_block") { put("session_id", at.first); putJsonArray("block_ids") { add(at.second) }; put("mode", "take") }
        desk.terminal(at.first, at.second, "set_theme") {
            put("background", hex(t.background)); put("foreground", hex(t.foreground)); put("cursor", hex(t.cursor))
            putJsonArray("palette") { t.palette().forEachIndexed { i, c -> if (c != 0) add("$i=${hex(c)}") } }
        }
    }

    private fun hex(c: Int) = "%06x".format(c and 0xFFFFFF)

    /** Coming back to the app looks for a new theme on the computer, whose first terminal has a long history. */
    @Test fun theComputersThemeCostsLittle(): Unit = runBlocking {
        settings(follow = true)
        val long = session("long")
        val small = long.first to desk.newTab(long.first)
        say(long, "for i in \$(seq 1 60000); do echo \"line \$i of a build that prints a good deal\"; done; echo all-''written")
        withTimeout(20_000) { while (desk.previewEnd(long.first, long.second, 2_000, "text")?.contains("all-written") != true) delay(100) }
        val dark = Themes.find("Claude Dark")!!
        wear(long, dark)
        wear(small, dark)
        // A good mobile network.
        net.delayMs = 40
        net.downRate = 2_000_000
        val hub = phone()
        hub.start()
        withTimeout(20_000) { graph.settings.first { it.rexScheme == "dark" } }
        assertEquals("Claude Dark", graph.theme().name)
        hub.online()
        delay(1_000)
        val was = net.bytesDown.get()
        val started = System.nanoTime()
        assertTrue(graph.rexTheme.syncAll())
        val bytes = net.bytesDown.get() - was
        log("theme on return: $bytes B in ${(System.nanoTime() - started) / 1_000_000} ms")
        if (!baseline) assertTrue("Read $bytes B for a theme", bytes < 60_000)
    }

    /** Most hosts have no theme to find. Only the first connection may wait to learn that. */
    @Test fun terminalsDoNotWaitForAThemeThatIsNotThere(): Unit = runBlocking {
        settings(follow = true)
        val (sid, bid) = session("plain")
        net.delayMs = 100
        val hub = phone()
        for (round in 1..3) {
            val started = System.nanoTime()
            if (round == 1) hub.start() else hub.restart()
            val t = TerminalSession(hub, sid, bid, { Themes.builtIn[0] }, {}, scope)
            try {
                t.setGrid(GridSize(60, 30, 10, 20))
                t.setOwning(true)
                withTimeout(20_000) { t.state.first { it == StreamState.Live } }
                assertEquals("This server has a theme from elsewhere", "", graph.settings.value.rexScheme)
                log("start $round rtt=200 live=${(System.nanoTime() - started) / 1_000_000}ms")
            } finally {
                t.close()
            }
            delay(1_500)
        }
    }

    /** Agents in other sessions change their titles all the time. None of it shows on this screen. */
    @Test fun workInOtherSessionsLeavesTheScreenAlone(): Unit = runBlocking {
        settings(follow = false)
        val here = session("here")
        val others = List(6) { session("agent $it") }
        val hub = phone()
        val activity = launchApp()
        try {
            val c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
            hub.online()
            withTimeout(10_000) { hub.state.first { it.findBlock(here.second) != null } }
            main { c.open(hub, here.first, here.second) }
            delay(4_000)
            suspend fun cpu(ms: Long): Long {
                val from = main { Debug.threadCpuTimeNanos() }
                delay(ms)
                return (main { Debug.threadCpuTimeNanos() } - from) / 1_000_000 * 1_000 / ms
            }
            val rest = cpu(5_000)
            others.forEach { say(it, "i=0; while [ \$i -lt 400 ]; do i=\$((i+1)); printf '\\033]0;step %s of the plan\\007' \$i; sleep 0.1; done") }
            delay(3_000)
            log("main thread, ms of CPU per second: $rest at rest, ${cpu(6_000)} and ${cpu(6_000)} with six busy neighbors")
            assertTrue(hub.state.value.blocks[others[0].second]?.title?.startsWith("step") == true)
        } finally {
            main { activity.finish() }
        }
    }
}
