package dev.rexile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.*
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.Themes
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What someone types during an outage, while someone else uses the same terminal at the computer. */
@RunWith(AndroidJUnit4::class)
class TypeAheadTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = InstrumentationRegistry.getArguments().getString("rexServer") ?: "http://10.0.2.2:7399"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val net = java.net.URI(server).let { BadNetwork(it.host, it.port) }
    private lateinit var other: HostHub
    private lateinit var phone: HostHub
    private lateinit var t: TerminalSession
    private var session = ""
    private var block = ""
    private val unsent = java.util.concurrent.CopyOnWriteArrayList<HubSignal.Unsent>()

    private fun hub(address: String, up: () -> Boolean = { true }) = HostHub(
        Host(name = "test", addresses = listOf(address)), Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "test") }, scope, networkUp = up,
    ).also { it.start() }

    @Before fun connect() = runBlocking {
        other = hub(server)
        assumeTrue("No Rex server at $server", withTimeoutOrNull(8_000) { other.state.first { it.link == LinkState.Online } } != null)
        val made = other.newSession("type ahead")
        session = made.first
        block = made.second
        other.ensureAttached(session)
        phone = hub(net.url) { net.up }
        withTimeout(10_000) { phone.state.first { it.link == LinkState.Online && it.blocks[block]?.process != null } }
        scope.launch { phone.signals.collect { if (it is HubSignal.Unsent) unsent += it } }
        t = open()
        sees("$")
    }

    @After fun clean() = runBlocking {
        if (session.isEmpty()) return@runBlocking
        t.close()
        runCatching { other.closeSession(session) }
        phone.stop(clean = true)
        other.stop(clean = true)
        net.close()
        scope.cancel()
    }

    private suspend fun open(): TerminalSession {
        val t = TerminalSession(phone, session, block, { Themes.builtIn[0] }, {}, scope)
        t.setGrid(GridSize(70, 30, 10, 20))
        t.setOwning(true)
        withTimeout(10_000) { t.state.first { it == StreamState.Live } }
        return t
    }

    private suspend fun screen() = other.previewEnd(session, block, 9_000, "text").orEmpty()
    private suspend fun sees(text: String) {
        if (withTimeoutOrNull(8_000) { while (text !in screen()) delay(50); true } == null) fail("Didn’t find “$text” in:\n${screen()}")
    }
    private suspend fun neverSees(text: String) {
        delay(1_500)
        assertFalse(screen(), text in screen())
    }

    /** At the computer. */
    private suspend fun write(text: String) = other.terminal(session, block, "write") { put("data", text) }
    private suspend fun run(script: String) =
        write("clear; (exec bash <(echo ${android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)} | base64 -d))\r")

    /** The phone has what the server shows, and nothing is on its way. */
    private suspend fun drop() {
        delay(700)
        net.up = false
        net.cut()
        withTimeout(8_000) { phone.state.first { it.link != LinkState.Online } }
        delay(200)
        net.reset()
    }

    private suspend fun back() {
        net.up = true
        phone.nudge()
        withTimeout(15_000) { phone.state.first { it.link == LinkState.Online } }
    }

    private suspend fun told(why: Unsent, text: String?) {
        withTimeoutOrNull(5_000) { while (unsent.isEmpty()) delay(20) }
        assertEquals(listOf(why to text), unsent.map { it.why to it.text })
    }

    private val keys get() = net.sent["client.key"]?.get() ?: 0

    @Test fun anAnswerDoesNotReachTheNextPrompt() = runBlocking {
        run("read -p 'Delete build? [y/N] ' a; echo GOT-1-\$a; read -p 'Delete home? [y/N] ' b; echo GOT-2-\$b; sleep 60")
        sees("Delete build? [y/N]")
        drop()
        t.type("y\n")
        told(Unsent.Asked, null)
        write("n\r")
        sees("Delete home? [y/N]")
        back()
        neverSees("GOT-2")
        assertEquals(0, keys)
    }

    @Test fun enterDoesNotReachTheNextPrompt() = runBlocking {
        run("read -p 'Press Enter to publish 1 '; echo GOT-1; read -p 'Press Enter to publish 2 '; echo GOT-2; sleep 60")
        sees("publish 1")
        drop()
        t.key(KeyInput("enter"))
        write("\r")
        sees("publish 2")
        back()
        neverSees("GOT-2")
        assertEquals(0, keys)
        told(Unsent.Changed, null)
    }

    /** The same words again, in the same place. Only the program’s own report tells the two apart. */
    @Test fun anApprovalDoesNotReachTheSameQuestionAskedAgain() = runBlocking {
        run("for i in A B; do printf '\\033[2J\\033[HRun npm test?\\n'; printf '\\033]7501;state=blocked:kind=permission:app=claude\\033\\\\'; read -rsn1 k; printf '\\033]7501;state=working:app=claude\\033\\\\'; echo \"\$i-\$k\" >> \$HOME/got-$$; sleep 1; done; sleep 60")
        sees("Run npm test?")
        withTimeout(5_000) { phone.state.first { it.blocks[block]?.status?.state == ActivityState.Blocked } }
        val first = phone.state.value.blocks[block]?.status
        drop()
        t.type("1")
        write("2")
        withTimeout(5_000) { other.state.first { s -> s.blocks[block]?.status.let { it != null && it.state == ActivityState.Blocked && it.updatedAt != first?.updatedAt } } }
        back()
        delay(1_500)
        assertEquals(0, keys)
        assertEquals(ActivityState.Blocked, other.state.value.blocks[block]?.status?.state)
    }

    @Test fun aPasteDoesNotReachAnotherProgram() = runBlocking {
        drop()
        t.paste("echo PASTED\n")
        run("read -p 'Name to delete: ' a; echo GOT-\$a; sleep 60")
        sees("Name to delete:")
        back()
        neverSees("GOT-")
        told(Unsent.Changed, "echo PASTED")
    }

    /** The first half went out over a connection that was already dead. Return would run what’s left of the line. */
    @Test fun enterDoesNotRunALineThatLostItsMiddle() = runBlocking {
        t.type("echo keep-")
        sees("echo keep-")
        delay(500)
        net.strand()
        t.type("lost")
        delay(300)
        drop()
        t.type("-end\n")
        back()
        sees("echo keep-")
        neverSees("\nkeep-")
        sees("echo keep--end")
        told(Unsent.Unsure, null)
    }

    /** What was typed first is too old by then. The rest means something else without it. */
    @Test fun halfALineDoesNotArriveLate() = runBlocking {
        drop()
        t.type("echo not-")
        delay(6_000)
        t.type("whole\n")
        delay(7_000)
        back()
        neverSees("whole")
        assertEquals(0, keys)
        told(Unsent.Late, "echo not-whole")
    }

    @Test fun aFullQueueDoesNotSendAPart() = runBlocking {
        drop()
        t.type("echo ")
        repeat(600) { t.type("a") }
        t.type("\n")
        back()
        neverSees("aaa")
        assertEquals(0, keys)
        told(Unsent.Late, "echo " + "a".repeat(600))
    }

    @Test fun nothingIsSentAfterTwelveSeconds() = runBlocking {
        drop()
        t.type("echo too-late\n")
        delay(12_500)
        back()
        neverSees("too-late")
        assertEquals(0, keys)
        told(Unsent.Late, "echo too-late")
    }

    /** The queue belongs to the terminal on the server, not to the view that someone typed in. */
    @Test fun typingSurvivesReopeningTheTab() = runBlocking {
        drop()
        t.type("echo once-")
        t.close()
        t = TerminalSession(phone, session, block, { Themes.builtIn[0] }, {}, scope)
        t.setGrid(GridSize(70, 30, 10, 20))
        t.setOwning(true)
        back()
        sees("echo once-")
        withTimeout(10_000) { t.state.first { it == StreamState.Live } }
        t.type("only\n")
        sees("\nonce-only")
        delay(500)
        assertEquals(1, Regex("(?m)^once-only").findAll(screen()).count())
        assertEquals(3, keys)
        assertTrue("$unsent", unsent.isEmpty())
    }

    /** Fast typing for longer than one trip, across the drop and the return. */
    @Test fun ordinaryTypingArrivesOnceAndInOrder() = runBlocking {
        drop()
        val words = (1..40).joinToString("-") { "w$it" }
        for (c in "echo $words".take(60)) t.type(c.toString())
        launch { delay(50); back() }
        for (c in "echo $words".drop(60)) { t.type(c.toString()); delay(10) }
        t.key(KeyInput("enter"))
        withTimeout(8_000) { while ("\n$words" !in screen().replace(Regex("(?<=[\\w-]{70})\n"), "")) delay(100) }
        assertEquals("echo $words".length + 1, keys)
        assertTrue("$unsent", unsent.isEmpty())
    }

    @Test fun anAgentAtWorkGetsItsNextMessage() = runBlocking {
        write("clear; (exec -a claude bash <(echo ${android.util.Base64.encodeToString("printf '\\033]7501;state=working:app=claude\\033\\\\'; (for i in \$(seq 100); do echo step-\$i; sleep 0.2; done) & read -r l; echo HEARD:\$l; sleep 60".toByteArray(), android.util.Base64.NO_WRAP)} | base64 -d))\r")
        withTimeout(8_000) { phone.state.first { it.blocks[block]?.status?.state == ActivityState.Working && Programs.find(it.blocks[block]).agent } }
        drop()
        t.type("then the docs\n")
        delay(600)
        back()
        sees("HEARD:then the docs")
    }

    @Test fun aClosedPaneTakesItsTypingWithIt() = runBlocking {
        val next = other.split(session, block, horizontal = true)
        drop()
        t.type("echo gone\n")
        other.call("block.close") { put("session_id", session); put("block_id", block) }
        back()
        block = next
        neverSees("gone")
        assertEquals(0, keys)
        told(Unsent.Closed, null)
    }

    /** The same through the app: what the view shows has to match what the server says, and what stays behind becomes a draft. */
    @Test fun theAppKeepsWhatItCouldNotSend() = runBlocking {
        val graph = context.graph
        assumeTrue(graph.store.hosts.value.isEmpty())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        val host = Host(name = "bench", addresses = listOf(net.url))
        try {
            t.close()
            phone.stop(clean = true)
            graph.store.hosts.update { listOf(host) }
            phone = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
            withTimeout(10_000) { phone.state.first { it.link == LinkState.Online && it.findBlock(block) != null } }
            val c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
            suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }
            ui { c.open(phone, session, block) }
            withTimeout(8_000) { while (ui { c.terminal?.target?.blockId } != block) delay(50) }
            run("printf '\\033[1mbold\\033[0m 字 \\033[4mline\\033[0m\\n'; exec bash --norc")
            sees("bold")
            drop()
            ui { c.terminal!!.send("echo from-"); c.terminal!!.send("the-view\n") }
            back()
            sees("\nfrom-the-view")
            assertTrue(ui { c.drafts.toMap() }.isEmpty())

            drop()
            ui { c.terminal!!.send("for later\n") }
            write("clear; echo other\r")
            sees("other\n")
            back()
            withTimeout(8_000) { while (ui { c.drafts[host.id to block]?.text } != "for later") delay(50) }
            assertFalse("later" in screen())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            graph.store.hosts.update { emptyList() }
        }
    }
}
