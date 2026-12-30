package dev.rexile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.data.SshOptions
import dev.rexile.net.DeviceKey
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64

/** Needs scripts/test-ssh.sh on the computer, which prints the arguments to pass. */
@RunWith(AndroidJUnit4::class)
class SshTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val args = InstrumentationRegistry.getArguments()
    private val address = args.getString("sshAddress")
    private val key = args.getString("sshKey")?.let { String(Base64.getDecoder().decode(it)) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = AppStore(context)
    private val prompts = SshPrompts()
    private var asked = 0

    @Before fun setUp() {
        assumeTrue("No SSH server given", address != null && key != null)
        store.knownHosts.update { emptyMap() }
    }

    @After fun tearDown() {
        store.setSecret("ssh-key", null)
        store.knownHosts.update { emptyMap() }
        scope.cancel()
    }

    private fun connect(ssh: SshOptions = SshOptions(), trust: Boolean = true, to: String = address!!): HostHub = runBlocking {
        val answers = scope.launch { prompts.pending.collect { l -> l.forEach { asked++; it.answer.complete(trust) } } }
        val hub = HostHub(Host(name = "ssh", addresses = listOf(to), ssh = ssh), Router(store, Tailscale(context), prompts), { ClientInfo("Rexile", "test", "ssh") }, scope)
        hub.start()
        withTimeoutOrNull(20_000) { hub.state.first { it.link == LinkState.Online || it.link == LinkState.Failed } }
        answers.cancel()
        hub
    }

    @Test fun reachesTheSocketWithAnImportedEd25519Key() = runBlocking {
        store.setSecret("ssh-key", key)
        val hub = connect()
        assertEquals(hub.state.value.error, LinkState.Online, hub.state.value.link)
        assertEquals(1, asked)
        assertTrue(hub.call("server.status").isNotEmpty())
        hub.stop(clean = true)
        // The second time, the key is known and nobody has to answer.
        val again = connect(trust = false)
        assertEquals(LinkState.Online, again.state.value.link)
        assertEquals(1, asked)
        again.stop(clean = true)
    }

    @Test fun findsTheSocketPastLoginMessages() = runBlocking {
        store.setSecret("ssh-key", key)
        val hub = connect(to = "ssh://" + address!!.removePrefix("ssh://").substringBefore('/'))
        assertEquals(hub.state.value.error, LinkState.Online, hub.state.value.link)
        hub.stop(clean = true)
    }

    @Test fun passesThroughAJumpHost() = runBlocking {
        store.setSecret("ssh-key", key)
        // From the jump host, the target is the computer itself. The phone can't reach that name.
        val hub = connect(SshOptions(jumps = listOf(address!!.removePrefix("ssh://").substringBefore('/'))), to = address.replace("10.0.2.2", "127.0.0.1"))
        assertEquals(hub.state.value.error, LinkState.Online, hub.state.value.link)
        assertEquals("Each hop asks about its own key", 2, asked)
        hub.stop(clean = true)
    }

    @Test fun stopsWhenTheHostKeyIsRefused() {
        store.setSecret("ssh-key", key)
        val hub = connect(trust = false)
        assertTrue(hub.state.value.link != LinkState.Online)
        assertTrue(store.knownHosts.value.isEmpty())
        hub.stop(clean = true)
    }

    @Test fun signsWithTheHardwareKey() = signWith(DeviceKey.Curve.P256)

    @Test fun signsWithP384() = signWith(DeviceKey.Curve.P384)

    private fun signWith(curve: DeviceKey.Curve) = runBlocking {
        // Borrows the imported key once, to authorize the phone's own on the throwaway server.
        val file = args.getString("sshAuthorized")
        assumeTrue(file != null)
        assumeTrue(!DeviceKey.exists())
        DeviceKey.create(curve)
        try {
            store.setSecret("ssh-key", key)
            val first = connect()
            val (session, block) = first.newSession("key")
            first.terminal(session, block, "write") { put("data", kotlinx.serialization.json.JsonPrimitive("echo '${DeviceKey.publicLine()}' >> $file\n")) }
            kotlinx.coroutines.delay(1_500)
            first.closeSession(session)
            first.stop(clean = true)
            store.setSecret("ssh-key", null)
            val hub = connect()
            assertEquals(hub.state.value.error, LinkState.Online, hub.state.value.link)
            hub.stop(clean = true)
        } finally {
            DeviceKey.delete()
        }
    }
}
