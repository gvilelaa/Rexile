package dev.rexile

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.ControlConnection
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.core.UploadItem
import dev.rexile.core.closeSession
import dev.rexile.core.newSession
import dev.rexile.core.upload
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.Themes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What someone who types notices of a connection that died without a word, or that only paused. Every key is a request
 * that the server answers, so this never depends on a program echoing it.
 */
@RunWith(AndroidJUnit4::class)
class DeadConnectionTest {
    private val context: android.content.Context = ApplicationProvider.getApplicationContext()
    private val args = InstrumentationRegistry.getArguments()
    private val server = rexServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val router = Router(AppStore(context), Tailscale(context), SshPrompts())
    private lateinit var setup: HostHub

    private fun hub(url: String) = HostHub(Host(name = "typing", addresses = listOf(url)), router, { ClientInfo("Rexile", "test", "typing") }, scope)

    @Before fun prepare() = runBlocking {
        setup = hub(server)
        setup.start()
        val up = withTimeoutOrNull(10_000) { setup.state.first { it.link == LinkState.Online } } != null
        assumeTrue("No Rex server at $server: ${setup.state.value.error}", up)
    }

    @After fun clean() {
        setup.stop(clean = true)
        scope.cancel()
    }

    /** What the app does about a small write without a reply. Only [Current] is in the app. */
    private enum class Policy {
        Current,

        /** Asks after two seconds and allows the shorter wait of [HostHub.checkUp]. */
        Probe,

        /** Asks after two seconds and waits as long as ever. */
        ProbeOnly,
    }

    /** One kind of network trouble. [begin] runs right before the first key. */
    private class Case(
        val name: String,
        val delayMs: Long = 25,
        val echo: Boolean = true,
        val dies: Boolean = false,
        val typeMs: Long = 14_000,
        val begin: suspend CoroutineScope.(BadNetwork, HostHub, TerminalSession) -> Unit = { _, _, _ -> },
    )

    private class Outcome(
        val noticedMs: Long?, val onlineMs: Long?, val liveMs: Long?, val longestWaitMs: Long, val drops: Int, val probes: Int,
        /** Keys sent before the loss was noticed, after it, and those that arrived, in order of arrival. */
        val before: List<Int>, val after: List<Int>, val arrived: List<Int>,
        /** Why the app still wasn't back a minute after the last key, or null when it was. */
        val stuck: String?,
    ) {
        val lost = (before + after) - arrived.toSet()
        val repeated = arrived.size - arrived.toSet().size
        val inOrder = arrived == arrived.sorted()
        override fun toString() = "noticed=$noticedMs online=$onlineMs live=$liveMs waited=$longestWaitMs drops=$drops probes=$probes " +
            "typed=${before.size + after.size} lost=${lost.size} lostAfterNotice=${after.count { it in lost }} repeated=$repeated ordered=$inOrder" + (stuck?.let { " stuck=$it" } ?: "")
    }

    private fun connection(h: HostHub): ControlConnection? {
        fun Any.read(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
        return (h.read("live") as StateFlow<*>).value?.read("conn") as ControlConnection?
    }

    private fun since(at: Long) = (System.nanoTime() - at) / 1_000_000

    /** Tries [policy] from outside the app: one question per wait, and none while a paste is on its way. */
    private fun CoroutineScope.follow(h: HostHub, policy: Policy, typedAt: () -> Long, longest: (Long) -> Unit): Job = launch {
        var probed = 0L
        while (true) {
            delay(20)
            val c = connection(h) ?: continue
            val asked = c.askedAt
            if (asked == 0L) continue
            longest(since(asked))
            if (policy == Policy.Current || asked == probed || since(asked) < 2_000 || typedAt() < asked || c.askedBytes > 4_096) continue
            probed = asked
            if (policy == Policy.Probe) h.checkUp() else c.send("client.set_label", kotlinx.serialization.json.buildJsonObject {
                put("label", kotlinx.serialization.json.JsonPrimitive("typing"))
            })
        }
    }

    /** Whether the connection gets to where every request has its reply. */
    private suspend fun settles(h: HostHub): Boolean = withTimeoutOrNull(60_000) {
        var calm = 0
        while (calm < 10) {
            delay(50)
            if (h.state.value.link == LinkState.Online && connection(h)?.askedAt == 0L) calm++ else calm = 0
        }
        true
    } ?: false

    /** Types a numbered word every 400 ms through [case], then reads on the server which of them arrived. */
    private suspend fun trial(case: Case, policy: Policy = Policy.Current, turn: Int = 0): Outcome {
        val net = java.net.URI(server).let { BadNetwork(it.host, it.port, case.delayMs) }
        val (sid, bid) = setup.newSession("typing")
        val computer = TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false)
        val phone = hub(net.url)
        val work = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job]))
        phone.show(bid, true)
        val t = TerminalSession(phone, sid, bid, { Themes.builtIn[0] }, {}, scope).apply { setGrid(GridSize(60, 30, 10, 20)); setOwning(true) }
        try {
            phone.start()
            withTimeout(60_000) { t.state.first { it == StreamState.Live } }
            val file = "~/typed-${System.nanoTime()}"
            computer.type((if (case.echo) "" else "stty -echo; ") + "cat > $file\n")
            delay(1_000)
            check(settles(phone)) { "Never got quiet: ${phone.state.value.error}" }
            net.reset()
            val drops = phone.state.value.drops
            var longest = 0L
            var typedAt = 0L
            work.follow(phone, policy, { typedAt }) { longest = maxOf(longest, it) }
            case.begin(work, net, phone, t)
            delay(turn * 90L)

            val start = System.nanoTime()
            var noticed: Long? = null
            var online: Long? = null
            var live: Long? = null
            work.launch {
                phone.state.first { it.drops > drops }
                noticed = since(start)
                phone.state.first { it.link == LinkState.Online }
                online = since(start)
                t.state.first { it == StreamState.Live }
                live = since(start)
            }
            val before = ArrayList<Int>()
            val after = ArrayList<Int>()
            var n = 0
            fun done() = if (case.dies) live != null && since(start) > live!! + 2_000 else since(start) > case.typeMs
            while (!done() && since(start) < 45_000) {
                (if (noticed == null) before else after) += ++n
                t.type("k$n ")
                typedAt = System.nanoTime()
                delay(400)
            }
            val stuck = if (settles(phone)) null else phone.state.value.error
            work.cancel()
            delay(500)

            computer.type("\n")
            computer.key(KeyInput.parse("ctrl+d")!!)
            computer.type("stty echo; clear; grep -o 'k[0-9]* ' $file; echo end-\$((40+2))\n")
            var text = ""
            withTimeout(20_000) {
                while ("end-42" !in text) {
                    delay(100)
                    text = setup.previewEnd(sid, bid, format = "text").orEmpty()
                }
            }
            val arrived = text.lines().mapNotNull { Regex("k(\\d+)").matchEntire(it.trim())?.groupValues?.get(1)?.toInt() }
            return Outcome(noticed, online, live, longest, phone.state.value.drops - drops, net.sent["client.set_label"]?.get() ?: 0, before, after, arrived, stuck)
        } finally {
            work.cancel()
            t.close()
            phone.stop(clean = true)
            computer.close()
            runCatching { setup.closeSession(sid) }
            net.close()
        }
    }

    private val dead: suspend CoroutineScope.(BadNetwork, HostHub, TerminalSession) -> Unit = { net, _, _ -> net.strand() }

    private fun pause(ms: Long): suspend CoroutineScope.(BadNetwork, HostHub, TerminalSession) -> Unit = { net, _, _ ->
        net.held = true
        launch { delay(ms); net.held = false }
    }

    private fun slower(rttMs: Long): suspend CoroutineScope.(BadNetwork, HostHub, TerminalSession) -> Unit = { net, _, _ -> net.delayMs = rttMs / 2 }

    private fun pasting(bytesPerSecond: Int = 10_000, dies: Boolean = false): suspend CoroutineScope.(BadNetwork, HostHub, TerminalSession) -> Unit = { net, _, t ->
        net.uplink = bytesPerSecond
        // Random, because the socket compresses what repeats.
        val random = java.util.Random(1)
        repeat(3) { t.paste((1..700).joinToString("") { java.math.BigInteger(250, random).toString(36) + "\n" }) }
        if (dies) { delay(1_000); net.strand() }
    }

    private fun uploading(queueMs: Long, dies: Boolean): suspend CoroutineScope.(BadNetwork, HostHub, TerminalSession) -> Unit = { net, h, t ->
        net.uplink = 48_000
        net.uplinkQueueMs = queueMs
        val file = ByteArray(700_000).also { java.util.Random(1).nextBytes(it) }
        launch { runCatching { h.upload(t.sessionId, t.blockId, listOf(UploadItem("upload.bin", file.size.toLong()) { file.inputStream() })) } }
        delay(1_500)
        if (dies) net.strand()
    }

    /** Takes minutes, so it only runs with `-e typingPolicies true`. The numbers go to the log as COST. */
    @Test fun comparesPoliciesForAnUnansweredKey() = runBlocking {
        assumeTrue("Pass typingPolicies=true to measure", args.getString("typingPolicies") == "true")
        val only = args.getString("typingCase")?.split(',')
        val rounds = args.getString("typingRounds")?.toInt() ?: 5
        val cases = listOf(
            Case("dead", dies = true, begin = dead),
            Case("dead-no-echo", echo = false, dies = true, begin = dead),
            Case("dead-rtt-1000", delayMs = 500, dies = true, begin = dead),
            Case("dead-paste", dies = true, begin = pasting(dies = true)),
            Case("dead-upload", dies = true, begin = uploading(1_000, dies = true)),
            Case("no-echo", echo = false),
            Case("rtt-1000", delayMs = 500),
            Case("rtt-jumps-3000", begin = slower(3_000)),
            Case("rtt-jumps-6000", begin = slower(6_000)),
            Case("pause-3000", begin = pause(3_000)),
            Case("pause-5000", begin = pause(5_000)),
            Case("pause-8000", begin = pause(8_000)),
            Case("pause-12000", typeMs = 20_000, begin = pause(12_000)),
            Case("paste", typeMs = 20_000, begin = pasting()),
            Case("paste-slow", typeMs = 26_000, begin = pasting(bytesPerSecond = 5_000)),
            Case("upload-queue-1000", typeMs = 20_000, begin = uploading(1_000, dies = false)),
            Case("upload-queue-5000", typeMs = 20_000, begin = uploading(5_000, dies = false)),
        )
        for (case in cases) if (only == null || case.name in only) {
            // Mostly waiting, so the policies share the same minute and the same load.
            (0 until rounds).flatMap { i -> Policy.entries.map { p -> scope.async { Triple(p, i, runCatching { trial(case, p, i) }) } } }
                .awaitAll().forEach { (p, i, r) -> Log.i("COST", "typing ${case.name} $p $i ${r.getOrElse { "failed=$it" }}") }
        }
    }

    /** The reply to a key is enough to find out, even when the program shows nothing. */
    @Test fun aDeadConnectionIsNoticedWhileTypingWithoutEcho() = runBlocking {
        val got = trial(Case("dead", echo = false, dies = true, begin = dead))
        Log.i("COST", "typing dead without echo $got")
        assertEquals(1, got.drops)
        assertTrue("Noticed only after ${got.noticedMs} ms", got.noticedMs!! < 13_000)
        // What went into the dead connection is gone. Nothing typed from then on may be lost, repeated or swapped.
        assertEquals(got.after, got.arrived)
    }

    /** Giving up on a connection loses what was typed into it, so a pause it can survive must not end it. */
    @Test fun aPauseKeepsTheConnectionAndEveryKey() = runBlocking {
        val got = trial(Case("pause", echo = false, typeMs = 9_000, begin = pause(7_000)))
        Log.i("COST", "typing through a pause $got")
        assertEquals("Dropped a connection that came back: $got", 0, got.drops)
        assertEquals(got.before, got.arrived)
    }
}
