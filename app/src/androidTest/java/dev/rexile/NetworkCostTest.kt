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
import kotlinx.coroutines.withTimeout
import org.junit.After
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
