package dev.rexile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.Event
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.Probe
import dev.rexile.core.Trouble
import dev.rexile.core.probe
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.data.ProxyKind
import dev.rexile.data.SshOptions
import dev.rexile.net.LocalNetwork
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** `restricted=true` says that Android 16 blocks the local network for the app. docs/testing.md has the commands. */
@RunWith(AndroidJUnit4::class)
class LocalNetworkTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val restricted = args.getString("restricted") == "true"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val me = ClientInfo("Rexile", "test", "test")

    /** Android 16 has no such permission, so the test says that it's missing. The rest is what the app uses. */
    private fun router(missing: Boolean = true) =
        Router(AppStore(context), Tailscale(context), SshPrompts(), LocalNetwork(context).apply { if (missing) denied = { true } })

    private fun tried(address: String, ssh: SshOptions = SshOptions(), router: Router = router()): String = runBlocking(Dispatchers.IO) {
        when (val r = probe(router, Host(name = "studio", addresses = listOf(address), ssh = ssh), address, me)) {
            is Probe.Works -> "works"
            is Probe.Fails -> r.why
        }
    }

    private fun assertBlamed(host: String, said: String) = assertTrue(said, "local network, so it can’t reach $host." in said && "Nearby devices" in said)

    @After fun tearDown() = scope.cancel()

    @Test fun blamesNobodyWhenPacketsGetThrough() {
        assumeTrue("The local network is blocked", !restricted)
        assertEquals("works", tried(server))
        assertEquals("Nothing answered at that address.", tried("http://${java.net.URI(server).host}:1"))
        assertEquals("Nothing answered at that address.", tried("http://127.0.0.1:1"))
    }

    @Test fun saysThatAndroidBlocksAWebAddress() = runBlocking {
        assumeTrue("The local network isn't blocked", restricted)
        assertBlamed("10.0.2.2", tried(server))
        assertBlamed("rexile-nothing.local", tried("http://rexile-nothing.local:7297"))
        assertEquals("Nothing answered at that address.", tried("http://127.0.0.1:1"))
        // Without a word from Android, a guess would be wrong more often than right.
        assertEquals("The server took too long to answer.", tried(server, router = router(missing = false)))

        val hub = HostHub(Host(name = "studio", addresses = listOf(server)), router(), { me }, scope)
        hub.start()
        val st = withTimeout(40_000) { hub.state.first { it.error != null } }
        assertBlamed("10.0.2.2", st.error!!)
        assertTrue("It goes on trying, for when the permission is back", st.link == LinkState.Reconnecting)
        assertEquals(Trouble.Kind.LocalNetwork, hub.history.entries.value.map { it.event }.filterIsInstance<Event.Unreached>().single().last.kind)
        hub.stop(clean = true)
    }

    /** The key or the password never gets to the server, so nothing may call it wrong. */
    @Test fun saysThatAndroidBlocksAnSshLogin() {
        assumeTrue("The local network isn't blocked", restricted)
        assertBlamed("10.0.2.2", tried("ssh://you@10.0.2.2:2299"))
        assertBlamed("10.0.2.2", tried("ssh://you@studio.example", SshOptions(jumps = listOf("you@10.0.2.2:2299"))))
        for (kind in listOf(ProxyKind.Socks5, ProxyKind.Http)) assertBlamed("10.0.2.2", tried("ssh://you@studio.example", SshOptions(proxy = kind, proxyAddress = "10.0.2.2:1080")))
    }
}
