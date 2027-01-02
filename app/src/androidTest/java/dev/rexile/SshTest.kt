package dev.rexile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import dev.rexile.core.ClientInfo
import dev.rexile.core.DataChannel
import dev.rexile.core.Handshake
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.Probe
import dev.rexile.core.TERMINAL_PROTOCOL
import dev.rexile.core.closeSession
import dev.rexile.core.newSession
import dev.rexile.core.probe
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.data.SshOptions
import dev.rexile.net.Address
import dev.rexile.net.DeviceKey
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.StartAnswer
import dev.rexile.net.StartQuestion
import dev.rexile.net.Tailscale
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Needs scripts/test-ssh.sh on the computer, which prints the arguments to pass. */
@RunWith(AndroidJUnit4::class)
class SshTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val args = InstrumentationRegistry.getArguments()
    private val address = args.getString("sshAddress")
    private val key = args.getString("sshKey")?.let { String(Base64.getDecoder().decode(it)) }
    /** A second server with a key of its own. It stops answering whoever offers another one. */
    private val otherAddress = args.getString("sshOtherAddress")
    private val otherKey = args.getString("sshOtherKey")?.let { String(Base64.getDecoder().decode(it)) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = AppStore(context)
    @Volatile private var there = true
    private val prompts = SshPrompts { there }
    private var asked = 0

    @Before fun setUp() {
        assumeTrue("No SSH server given", address != null && key != null)
        store.knownHosts.update { emptyMap() }
        forgetKeys()
    }

    private fun forgetKeys() {
        store.readKeys()
        store.sshKeys.value.forEach { store.removeKey(it.id) }
    }

    @After fun tearDown() {
        forgetKeys()
        store.knownHosts.update { emptyMap() }
        scope.cancel()
    }

    private fun connect(ssh: SshOptions = SshOptions(), trust: Boolean = true, to: String = address!!, store: AppStore = this.store): HostHub = runBlocking {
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

    /** All channels share one login. A terminal that prints more than anyone reads must not hold up the keys of another. */
    @Test fun aStalledStreamDoesNotHoldUpTheLogin() = stalls(SshOptions(), address!!)

    @Test fun norBehindAJumpHost() =
        stalls(SshOptions(jumps = listOf(address!!.removePrefix("ssh://").substringBefore('/'))), address.replace("10.0.2.2", "127.0.0.1"))

    private fun stalls(ssh: SshOptions, to: String) = runBlocking {
        store.setSecret("ssh-key", key)
        val hub = connect(ssh, to = to)
        assertEquals(hub.state.value.error, LinkState.Online, hub.state.value.link)
        val (sid, bid) = hub.newSession("stalled")
        try {
            hub.ensureAttached(sid)
            val (stream, _) = DataChannel.open(hub.route(), TERMINAL_PROTOCOL, Handshake.hello(hub.ticket(sid, bid, "terminal", TERMINAL_PROTOCOL)))
            try {
                // Random, or the server's compression makes next to nothing of it.
                hub.terminal(sid, bid, "write") { put("data", "base64 /dev/urandom | head -c 20000000; echo all-''printed\r") }
                // Long enough to fill every buffer on the way.
                delay(4_000)
                repeat(5) { withTimeout(2_000) { hub.call("server.status") } }
                // And nothing is lost once someone reads on.
                var read = 0L
                val end = StringBuilder()
                withTimeout(60_000) {
                    for (chunk in stream.incoming) {
                        read += chunk.size
                        end.append(chunk.utf8())
                        if (end.length > 200_000) end.delete(0, end.length - 100)
                        if ("all-printed" in end) break
                    }
                }
                assertTrue("Only $read bytes", read > 5_000_000)
            } finally {
                stream.finish()
            }
        } finally {
            hub.closeSession(sid)
            hub.stop(clean = true)
        }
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

    @Test fun eachHostSignsInWithItsOwnKey() = runBlocking {
        assumeTrue("No second SSH server given", otherAddress != null && otherKey != null)
        val first = store.importKey("First", key!!, "")
        val other = store.importKey("Other", otherKey!!, args.getString("sshOtherPassphrase").orEmpty())
        val a = SshOptions().signingWith(listOf(first.id))
        val b = SshOptions().signingWith(listOf(other.id))
        fun works(store: AppStore, ssh: SshOptions, to: String) = connect(ssh, to = to, store = store).run {
            assertEquals(state.value.error, LinkState.Online, state.value.link)
            stop(clean = true)
        }
        works(store, a, address!!)
        works(store, b, otherAddress!!)
        // Past the last write, so that opening the files again can't disturb it.
        delay(2_500)
        val restarted = AppStore(context)
        works(restarted, a, address)
        works(restarted, b, otherAddress)
        // The first host changes to the wrong key, which the second doesn't notice.
        val refused = connect(b, to = address, store = restarted)
        assertEquals(LinkState.Failed, refused.state.value.link)
        assertEquals("The server refused the sign-in. Check which keys this host uses, or set a password.", refused.state.value.error)
        refused.stop(clean = true)
        works(restarted, b, otherAddress)
        works(restarted, a, address)
    }

    @Test fun aJumpHostGetsTheSameKeysInTheOrderOfTheLibrary() = runBlocking {
        assumeTrue("No second SSH server given", otherAddress != null && otherKey != null)
        val other = store.importKey("Other", otherKey!!, args.getString("sshOtherPassphrase").orEmpty())
        val first = store.importKey("First", key!!, "")
        // The target stops answering if it sees the first server's key before its own.
        val ssh = SshOptions(jumps = listOf(address!!.removePrefix("ssh://").substringBefore('/'))).signingWith(listOf(first.id, other.id))
        val hub = connect(ssh, to = otherAddress!!.replace("10.0.2.2", "127.0.0.1"))
        assertEquals(hub.state.value.error, LinkState.Online, hub.state.value.link)
        hub.stop(clean = true)
    }

    @Test fun aServerThatStopsAnsweringHasNotRefusedTheKey() = runBlocking {
        assumeTrue("No second SSH server given", otherAddress != null)
        val first = store.importKey("First", key!!, "")
        val hub = connect(SshOptions().signingWith(listOf(first.id)), to = otherAddress!!)
        withTimeoutOrNull(5_000) { hub.state.first { it.error != null } }
        assertEquals("The server took too long to answer.", hub.state.value.error)
        assertTrue("Gave up on a server that never refused", hub.state.value.link != LinkState.Failed)
        hub.stop(clean = true)
    }

    @Test fun saysWhenThereWereTooManyKeys() = runBlocking {
        val keys = List(14) { i ->
            val pem = java.io.ByteArrayOutputStream().also { KeyPair.genKeyPair(JSch(), KeyPair.ECDSA, 256).writePrivateKey(it) }.toString()
            store.importKey("Key $i", pem, "").id
        }
        val hub = connect(SshOptions().signingWith(keys))
        assertEquals(hub.state.value.error, LinkState.Failed, hub.state.value.link)
        assertEquals("The server refused the sign-in after too many tries. Choose fewer keys for this host.", hub.state.value.error)
        hub.stop(clean = true)
    }

    // ---- A server that isn't running ----

    /** Where the throwaway SSH server keeps its made-up rex, which does as the file "mode" says. */
    private val fake = args.getString("sshFake")
    private val login get() = "ssh://" + address!!.removePrefix("ssh://").substringBefore('/')
    private var questions = 0

    private fun onServer(command: String): String {
        val at = Address.parseSsh(address!!)
        val jsch = JSch().apply { addIdentity("test", key!!.encodeToByteArray(), null, null) }
        val session = jsch.getSession(at.user, at.host, at.port).apply { setConfig("StrictHostKeyChecking", "no"); connect(10_000) }
        try {
            val channel = session.openChannel("exec") as com.jcraft.jsch.ChannelExec
            channel.setCommand("sh -lc '$command' 2>&1")
            val out = channel.inputStream
            channel.connect(10_000)
            return out.readBytes().decodeToString().substringAfter("Updates are waiting\n").trim()
        } finally {
            session.disconnect()
        }
    }

    private fun starts() = onServer("[ -f \"\$HOME/starts\" ] && cat \"\$HOME/starts\"").lines().filter { it.isNotEmpty() }

    /** Runs [test] with a rex that does [mode], and puts the working one back. */
    private fun withRex(mode: String, answer: StartAnswer? = StartAnswer.Once, test: suspend CoroutineScope.() -> Unit) = runBlocking {
        assumeTrue("No made-up rex", fake != null)
        store.setSecret("ssh-key", key)
        onServer("rm -f \"\$HOME/starts\" \"\$HOME/run/server.sock\"; echo $mode > \"\$HOME/mode\"")
        val keys = scope.launch { prompts.pending.collect { l -> l.forEach { it.answer.complete(true) } } }
        val asks = scope.launch {
            var last: StartQuestion? = null
            prompts.starts.questions.collect { l ->
                val q = l.firstOrNull() ?: return@collect
                if (q !== last) { last = q; questions++ }
                if (answer != null) q.answer.complete(answer)
            }
        }
        try {
            test()
        } finally {
            hubs.forEach { it.stop(clean = true) }
            store.hosts.update { emptyList() }
            keys.cancel()
            asks.cancel()
            // A server on its way must not turn up in the next test.
            if (mode in setOf("slow", "late", "drop")) delay(4_500)
            onServer("rm -f \"\$HOME/mode\" \"\$HOME/starts\" \"\$HOME/run/server.sock\"")
        }
    }

    private val hubs = ArrayList<HostHub>()
    private val router = Router(store, Tailscale(context), prompts)

    private fun hub(to: String = login, always: Boolean = false): HostHub {
        val host = Host(name = "Studio", addresses = listOf(to), ssh = SshOptions(), startServer = always)
        store.hosts.update { it + host }
        return HostHub(host, router, { ClientInfo("Rexile", "test", "ssh") }, scope).also { hubs += it; it.start() }
    }

    private suspend fun HostHub.comesUp(ms: Long = 25_000) {
        withTimeoutOrNull(ms) { state.first { it.link == LinkState.Online } }
        assertEquals(state.value.error, LinkState.Online, state.value.link)
        assertTrue(call("server.status").isNotEmpty())
    }

    /** Waits for the hub to have tried a few times by itself. */
    private suspend fun HostHub.fails(ms: Long = 25_000): String {
        withTimeoutOrNull(ms) { state.first { it.link == LinkState.Failed && it.drops >= 3 } }
        assertEquals(LinkState.Failed, state.value.link)
        return state.value.error!!
    }

    @Test fun startsAStoppedServerOnceSomeoneAgrees() = withRex("stopped", StartAnswer.Always) {
        val hub = hub()
        hub.comesUp()
        assertEquals(listOf("start"), starts())
        assertTrue(store.hosts.value.single().startServer)
        hub.restart()
        hub.comesUp()
        assertEquals("A running server is left alone", listOf("start"), starts())
        assertEquals(1, questions)
        hub.stop(clean = true)
        // From now on it goes without a question, unless that was only just done.
        onServer("rm -f \"\$HOME/run/server.sock\"")
        hub.start()
        hub.comesUp()
        assertEquals(1, questions)
        assertEquals(2, starts().size)
    }

    @Test fun aRefusalIsNotAskedAboutAgainUntilSomeoneTriesAgain() = withRex("stopped", StartAnswer.No) {
        val hub = hub()
        assertEquals("Rex isn’t running there. Try again if you want Rexile to start it.", hub.fails())
        assertEquals(1, questions)
        assertEquals(emptyList<String>(), starts())
        hub.restart()
        withTimeoutOrNull(10_000) { while (questions < 2) delay(50) }
        assertEquals(2, questions)
        // Someone starts it on the computer, and the phone finds it by itself.
        onServer("rex server start; echo own > \"\$HOME/starts\"")
        hub.comesUp()
        assertEquals(listOf("own"), starts())
    }

    @Test fun parallelConnectionsAndTestsStartItOnce() = withRex("slow", answer = null) {
        val all = List(4) { hub() }
        val q = withTimeoutOrNull(15_000) { prompts.starts.questions.first { it.isNotEmpty() } }!!.single()
        val tests = List(3) { async(Dispatchers.IO) { probe(router, all[0].host.copy(id = "probe"), login, ClientInfo("Rexile", "test", "ssh")) } }.awaitAll()
        for (t in tests) assertEquals("Signed in, but Rex isn’t running there. Rexile can start it when it connects.", (t as Probe.Fails).why)
        assertEquals(1, questions)
        assertEquals(emptyList<String>(), starts())
        q.answer.complete(StartAnswer.Once)
        all.forEach { it.comesUp() }
        assertEquals(listOf("start"), starts())
        assertEquals(1, questions)
    }

    @Test fun waitsForAServerThatTakesItsTime() = withRex("late") {
        hub().comesUp()
        assertEquals(listOf("start"), starts())
    }

    @Test fun aLoginLostDuringTheStartIsFollowedUpByTheNext() = withRex("drop") {
        hub().comesUp()
        assertEquals(listOf("start"), starts())
        assertEquals(1, questions)
    }

    @Test fun someoneCanStopWaitingForAServer() = withRex("silent", answer = null) {
        // An interrupted command ends in its own way at each stage.
        for (ms in listOf(5L, 90L, 300L)) {
            val other = hub()
            val q = withTimeoutOrNull(15_000) { prompts.starts.questions.first { it.isNotEmpty() } }!!.single()
            q.answer.complete(StartAnswer.Once)
            delay(ms)
            q.stopped.complete(Unit)
            other.fails()
            other.stop(clean = true)
            prompts.starts.runs(dev.rexile.net.SshLink.serverOf(Address.parseSsh(login), other.host))
        }
        onServer("rm -f \"\$HOME/starts\"")
        questions = 0
        val hub = hub()
        val q = withTimeoutOrNull(15_000) { prompts.starts.questions.first { it.isNotEmpty() } }!!.single()
        q.answer.complete(StartAnswer.Once)
        withTimeoutOrNull(10_000) { while (starts().isEmpty()) delay(200) }
        q.stopped.complete(Unit)
        assertEquals("You stopped waiting for Rex to start there. Rexile connects if it still does.", hub.fails())
        assertEquals(listOf("start"), starts())
        assertEquals(1, questions)
    }

    @Test fun aFailedStartSaysWhyAndIsNotRepeated() = withRex("broken") {
        assertEquals("Rex didn’t start there. It said: starting Rex server: the disk is full", hub(always = true).fails())
        assertEquals(listOf("start"), starts())
        assertEquals(0, questions)
    }

    @Test fun nothingStartsWhileTheAppIsAway() = withRex("stopped") {
        there = false
        val hub = hub(always = true)
        hub.fails()
        assertEquals(emptyList<String>(), starts())
        there = true
        hub.nudge()
        hub.comesUp()
        assertEquals(listOf("start"), starts())
        assertEquals(0, questions)
    }

    @Test fun aServerOutOfBoundsIsLeftAlone() = withRex("denied") {
        assertEquals("Signed in, but that user isn’t allowed to open $fake/run/server.sock. Check which user runs Rex there.", hub(always = true).fails())
        assertEquals(emptyList<String>(), starts())
        assertEquals(0, questions)
    }

    @Test fun saysWhenRexIsNotInstalled() = withRex("stopped") {
        onServer("mv \"\$HOME/bin/rex\" \"\$HOME/bin/away\"")
        try {
            assertEquals("Signed in, but Rex isn’t installed for that user. If it is, add the socket’s path to the address.", hub(always = true).fails())
            assertEquals(0, questions)
        } finally {
            onServer("mv \"\$HOME/bin/away\" \"\$HOME/bin/rex\"")
        }
        assertEquals(emptyList<String>(), starts())
    }

    @Test fun aTypedPathIsTheOnlyOneUsed() = withRex("stopped") {
        assertEquals("Signed in, but there’s no socket at $fake/typo.sock. Check the path in the address, and that the server runs there.", hub("$login$fake/typo.sock", always = true).fails())
        assertEquals("Signed in, but $fake/authorized isn’t a socket. Check the path in the address.", hub("$login$fake/authorized").fails())
        assertEquals("Nothing is started for a wrong path", emptyList<String>(), starts())
        assertEquals(0, questions)
        hub("$login$fake/run/server.sock").comesUp()
        assertEquals(listOf("start"), starts())
        assertEquals(1, questions)
        // Now that it runs, the wrong one still isn't replaced.
        assertEquals("Signed in, but there’s no server at $fake/typo.sock. Rex runs at $fake/run/server.sock, so change the path in the address.", hub("$login$fake/typo.sock").fails())
    }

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
            delay(1_500)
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
