package dev.rexile

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.Themes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Measures what connecting costs on a slow network: time, messages and bytes. The numbers go to the log as COST. */
@RunWith(AndroidJUnit4::class)
class NetworkCostTest {
    private val context: android.content.Context = ApplicationProvider.getApplicationContext()
    private val server = InstrumentationRegistry.getArguments().getString("rexServer") ?: "http://10.0.2.2:7399"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = AppStore(context)
    private val router = Router(store, Tailscale(context), SshPrompts())
    private val net = java.net.URI(server).let { BadNetwork(it.host, it.port) }
    private lateinit var setup: HostHub
    private val made = ArrayList<Pair<String, String>>()

    private fun hub(url: String) = HostHub(Host(name = "cost", addresses = listOf(url)), router, { ClientInfo("Rexile", "test", "cost") }, scope)

    @Before fun prepare() = runBlocking {
        setup = hub(server)
        setup.start()
        withTimeout(10_000) { setup.state.first { it.link == LinkState.Online } }
        repeat(4) { i -> made += setup.newSession("cost-$i").also { (s, _) -> repeat(2) { setup.newTab(s) } } }
        delay(800)
    }

    @After fun clean() = runBlocking {
        made.forEach { (s, _) -> runCatching { setup.closeSession(s) } }
        setup.stop(clean = true)
        net.close()
        scope.cancel()
    }

    private fun log(s: String) { Log.i("COST", s) }

    @Test fun defaultModeDisconnectsAfterGraceAndCanReopen() = runBlocking {
        val graph = context.graph
        assumeTrue(graph.store.hosts.value.isEmpty() && !graph.foreground.value && !graph.settings.value.keepConnected)
        try {
            graph.store.hosts.update { listOf(Host(name = "phone", addresses = listOf(net.url))) }
            val h = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
            withContext(Dispatchers.Main) { graph.enterForeground() }
            withTimeout(10_000) { h.state.first { it.link == LinkState.Online } }
            val start = android.os.SystemClock.elapsedRealtime()
            withContext(Dispatchers.Main) { graph.leaveForeground() }
            withTimeout(25_000) { h.state.first { it.link == LinkState.Off } }
            val elapsed = android.os.SystemClock.elapsedRealtime() - start
            log("default disconnect after ${elapsed}ms")
            assertTrue(elapsed >= 19_900)
            assertTrue(!ConnectionService.running)
            net.reset()
            delay(1_500)
            assertEquals(0, net.connections.get())
            withContext(Dispatchers.Main) { graph.enterForeground() }
            withTimeout(10_000) { h.state.first { it.link == LinkState.Online } }
            assertTrue(net.connections.get() > 0)
        } finally {
            withContext(Dispatchers.Main) {
                if (graph.foreground.value) graph.leaveForeground()
                graph.disconnectAll()
                graph.store.hosts.update { emptyList() }
            }
        }
    }

    @Test fun backgroundChecksWaitForConnectivityAndReuseRecentReplies() = runBlocking {
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        val h = HostHub(Host(name = "phone", addresses = listOf(net.url)), router,
            { ClientInfo("Rexile", "test", "phone") }, scope, networkUp = online::get)
        h.background = true
        h.start()
        try {
            repeat(2) {
                h.checkUpAndWait()
                delay(1_500)
                assertEquals("Dialed without a network: $net", 0, net.connections.get())
                online.set(true)
                h.checkUp()
                withTimeout(5_000) { h.state.first { it.link == LinkState.Online } }
                delay(800)
                net.reset()
                h.checkUpAndWait()
                delay(200)
                assertEquals("Probed a fresh connection: $net", 0, net.messages)
                if (it == 0) {
                    online.set(false)
                    net.cut()
                    withTimeout(5_000) { h.state.first { it.link != LinkState.Online } }
                }
            }
            val added = setup.newSession("new-while-away").also { made += it }
            val old = made.removeAt(0)
            setup.closeSession(old.first)
            delay(500)
            assertEquals("Reloaded layouts off screen: $net", 0, net.messages)
            h.background = false
            withTimeout(5_000) {
                h.state.first { old.first !in it.order && it.blocks[added.second]?.process != null }
            }
            Unit
        } finally {
            h.stop(clean = true)
        }
    }

    /** Another client prints a burst and changes just one of the four sessions while this phone is away. */
    @Test fun appSwitchDuringOutput() = runBlocking {
        val graph = context.graph
        assumeTrue(graph.store.hosts.value.isEmpty() && !graph.foreground.value)
        val original = graph.settings.value
        val (sid, bid) = made.first()
        val phoneHost = Host(name = "phone", addresses = listOf(net.url))
        val remote = TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false)
        try {
            graph.store.updateSettings { it.copy(keepConnected = false, followRex = false) }
            graph.store.hosts.update { listOf(phoneHost) }
            val phone = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
            val t = withContext(Dispatchers.Main) {
                graph.enterForeground()
                graph.terminal(phone, sid, bid).apply {
                    holders++
                    setGrid(GridSize(60, 30, 10, 20))
                    setOwning(true)
                    stream(true)
                }
            }
            withTimeout(10_000) { t.state.first { it == StreamState.Live } }
            delay(1_000)
            withContext(Dispatchers.Main) { graph.leaveForeground() }
            delay(500)
            net.reset()
            val changed = made.last().first
            val before = phone.state.value.views.getValue(changed).tabs.size
            val cpu = android.os.Process.getElapsedCpuTime()
            setup.newTab(changed)
            remote.type("head -c 245760 /dev/urandom | base64; echo resumed-''battery-check\n")
            delay(2_500)
            log("away during burst cpu=${android.os.Process.getElapsedCpuTime() - cpu}ms $net")
            val away = net.bytesDown.get()
            val requests = net.messages
            net.reset()
            withContext(Dispatchers.Main) { graph.enterForeground() }
            withTimeout(10_000) {
                phone.state.first { it.views[changed]?.tabs?.size == before + 1 }
                val hits = IntArray(2)
                while (hits[0] == 0) {
                    delay(100)
                    val term = t.terminal.value ?: continue
                    term.find("resumed-battery-check")
                    while (term.findMore(hits)) delay(5)
                }
            }
            delay(1_000)
            log("return after burst $net")
            assertEquals(0, requests)
            assertTrue("Received $away bytes off screen", away < 32_768)
            assertTrue("Reloaded unrelated sessions: $net", (net.sent["session.view"]?.get() ?: 0) < made.size)
        } finally {
            remote.close()
            withContext(Dispatchers.Main) {
                if (graph.foreground.value) graph.leaveForeground()
                graph.closeTerminal(phoneHost.id, bid)
                graph.disconnectAll()
                graph.store.hosts.update { emptyList() }
                graph.store.updateSettings { original }
            }
        }
    }

    private fun terminal(h: HostHub): TerminalSession {
        val (sid, bid) = made[0]
        h.show(bid, true)
        return TerminalSession(h, sid, bid, { Themes.builtIn[0] }, {}, scope).apply {
            setGrid(GridSize(50, 40, 20, 40))
            setOwning(true)
        }
    }

    @Test fun connectsAndRecovers() = runBlocking {
        net.delayMs = 150
        val h = hub(net.url)
        val t = terminal(h)
        val t0 = System.nanoTime()
        fun ms(from: Long) = (System.nanoTime() - from) / 1_000_000
        h.start()
        withTimeout(30_000) { h.state.first { it.link == LinkState.Online } }
        val online = ms(t0)
        withTimeout(30_000) { t.state.first { it == StreamState.Live } }
        val live = ms(t0)
        delay(2_500)
        log("open rtt=300 online=${online}ms live=${live}ms $net")

        net.reset()
        val t1 = System.nanoTime()
        net.cut()
        withTimeout(5_000) { h.state.first { it.link != LinkState.Online } }
        withTimeout(30_000) { h.state.first { it.link == LinkState.Online } }
        val again = ms(t1)
        withTimeout(30_000) { t.state.first { it == StreamState.Live } }
        log("cut online=${again}ms live=${ms(t1)}ms")
        delay(2_500)
        log("cut $net")
        t.close()
        h.stop(clean = true)
    }

    @Test fun noticesASilentDeath() = runBlocking {
        net.delayMs = 50
        val h = hub(net.url)
        val t = terminal(h)
        h.start()
        withTimeout(30_000) { t.state.first { it == StreamState.Live } }
        delay(1_000)
        net.strand()
        val t0 = System.nanoTime()
        withTimeout(80_000) { h.state.first { it.link != LinkState.Online } }
        val noticed = (System.nanoTime() - t0) / 1_000_000
        withTimeout(30_000) { h.state.first { it.link == LinkState.Online } }
        withTimeout(30_000) { t.state.first { it == StreamState.Live } }
        log("strand noticed=${noticed}ms back=${(System.nanoTime() - t0) / 1_000_000}ms")
        t.close()
        h.stop(clean = true)
    }

    @Test fun idlesQuietly() = runBlocking {
        val h = hub(net.url)
        val t = terminal(h)
        h.start()
        withTimeout(30_000) { t.state.first { it == StreamState.Live } }
        delay(3_000)
        net.reset()
        delay(30_000)
        log("idle 30s foreground $net")
        t.close()
        h.stop(clean = true)
    }
}
