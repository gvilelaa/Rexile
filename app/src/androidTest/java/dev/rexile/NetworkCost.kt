package dev.rexile

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.TerminalSession
import dev.rexile.core.closeSession
import dev.rexile.core.newSession
import dev.rexile.core.newTab
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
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
import org.junit.After
import org.junit.Before

/** Four sessions on a real server, and a way there that can be slow or break. The numbers go to the log as COST. */
abstract class NetworkCost {
    protected val context: android.content.Context = ApplicationProvider.getApplicationContext()
    protected val server = rexServer
    protected val slowNetwork = InstrumentationRegistry.getArguments().getString("slowNetwork") == "true"
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    protected val store = AppStore(context)
    protected val router = Router(store, Tailscale(context), SshPrompts())
    protected val net = URI(server).let { BadNetwork(it.host, it.port) }
    protected lateinit var setup: HostHub
    protected val made = ArrayList<Pair<String, String>>()

    protected fun hub(url: String) = HostHub(Host(name = "cost", addresses = listOf(url)), router, { ClientInfo("Rexile", "test", "cost") }, scope)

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

    protected fun log(s: String) { Log.i("COST", s) }

    protected fun terminal(h: HostHub, index: Int = 0, parent: CoroutineScope = scope, columns: Int = 50): TerminalSession {
        val (sid, bid) = made[index]
        h.show(bid, true)
        return TerminalSession(h, sid, bid, { Themes.builtIn[0] }, {}, parent).apply {
            setGrid(GridSize(columns, 40, 20, 40))
            setOwning(true)
        }
    }

    protected fun pumps() = Thread.getAllStackTraces().keys.count { it.name == "term-pump" && it.isAlive }
}
