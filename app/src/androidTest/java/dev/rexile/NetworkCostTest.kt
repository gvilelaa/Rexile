package dev.rexile

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.ControlConnection
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.core.obj
import dev.rexile.core.str
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.put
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
    private val slowNetwork = InstrumentationRegistry.getArguments().getString("slowNetwork") == "true"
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

    private fun terminal(h: HostHub, index: Int = 0, parent: CoroutineScope = scope, columns: Int = 50): TerminalSession {
        val (sid, bid) = made[index]
        h.show(bid, true)
        return TerminalSession(h, sid, bid, { Themes.builtIn[0] }, {}, parent).apply {
            setGrid(GridSize(columns, 40, 20, 40))
            setOwning(true)
        }
    }

    @Test fun mountingManyPanesDoesNotEvictLiveSessions() = runBlocking {
        val ids = made.map { it.first }.toSet()
        val state = withTimeout(5_000) { setup.state.first { s -> ids.all { s.views[it]?.tabs?.size == 3 } } }
        val panes = state.sessions.filter { it.id in ids }.flatMap { s -> s.tabs.map { s.id to it.panes.first().blockId } }
        val graph = context.graph
        withContext(Dispatchers.Main) {
            fun obtain() = panes.map { (sid, id) -> graph.terminal(setup, sid, id) }
            try {
                // Compose calls remember for the whole split, then runs the effects.
                val mounted = obtain()
                mounted.forEach { it.holders++ }
                yield()
                val retained = mounted.zip(obtain()).count { (a, b) -> a === b }
                assertEquals("Lost a newly mounted pane", panes.size, retained)
                // A second window holds the oldest one while the others go idle.
                mounted.first().holders++
                mounted.forEach(graph::releaseTerminal)
                yield()
                val remaining = obtain()
                val low = context.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice
                assertEquals(if (low) 2 else 6, mounted.zip(remaining).count { (a, b) -> a === b })
                assertTrue(remaining.first() === mounted.first() && remaining.last() === mounted.last())
                graph.releaseTerminal(mounted.first())
            } finally {
                panes.forEach { (_, id) -> graph.closeTerminal(setup.host.id, id) }
            }
        }
    }

    /** Reopen growing histories on the same control connection. Use a direct connection so the
     * proxy's queues and threads aren't part of the memory and descriptor samples. */
    @Test fun repeatedStreamsReleaseDecoders() = runBlocking {
        val rounds = InstrumentationRegistry.getArguments().getString("soakRounds")?.toInt() ?: 4
        require(rounds > 0)
        val phone = hub(server)
        fun pumps() = Thread.getAllStackTraces().keys.count { it.name == "term-pump" && it.isAlive }
        val idle = pumps()
        phone.start()
        try {
            repeat(rounds) { round ->
                val window = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job]))
                val readers = made.indices.map { terminal(phone, it, window) }
                try {
                    withTimeout(25_000) {
                        readers.forEachIndexed { i, t ->
                            t.state.first { it == StreamState.Live }
                            t.type("head -c 24576 /dev/urandom | base64 -w 32; echo cycle-''$round-$i\n")
                        }
                        readers.forEachIndexed { i, t ->
                            val f = NativeTerminal.Frame()
                            while (t.terminal.value?.update(f) != true || f.restoring || "cycle-$round-$i" !in Links.screenText(f)) delay(25)
                        }
                    }
                } finally {
                    if (round % 2 == 0) readers.forEach { it.close() }
                    window.cancel()
                }
                delay(100)
                withTimeout(5_000) {
                    while (readers.any { it.terminal.value != null } || pumps() > idle) delay(100)
                }
                if (round == 0 || (round + 1) % 4 == 0 || round + 1 == rounds) {
                    val files = java.io.File("/proc/self/fd").list()?.size
                    val native = android.os.Debug.getNativeHeapAllocatedSize() / 1024
                    log("closed round=${round + 1} pumps=${pumps()} fd=$files native=${native}KiB pss=${android.os.Debug.getPss()}KiB")
                }
            }
        } finally {
            phone.stop(clean = true)
        }
    }

    @Test fun restoreFromSavedPane() = runBlocking {
        val phone = hub(net.url)
        val (sid, bid) = made.first()
        val baseline = InstrumentationRegistry.getArguments().getString("baseline") == "true"
        net.delayMs = 150
        if (!baseline) phone.prepareRestore(sid, bid)
        val started = System.nanoTime()
        phone.start()
        try {
            // This is when the UI can mount the view. It can't join the bootstrap itself.
            withTimeout(10_000) { phone.state.first { it.findBlock(bid) != null } }
            val t = terminal(phone)
            try {
                withTimeout(10_000) { t.state.first { it == StreamState.Live } }
                log("saved pane rtt=300 live=${(System.nanoTime() - started) / 1_000_000}ms $net")
                if (!baseline) {
                    assertEquals(0, net.sent["session.attach"]?.get() ?: 0)
                    assertEquals(0, net.sent["data.connect"]?.get() ?: 0)
                }
                val frame = NativeTerminal.Frame()
                t.type("echo saved-''ready\n")
                withTimeout(5_000) {
                    while (t.terminal.value?.update(frame) != true || "saved-ready" !in Links.screenText(frame)) delay(25)
                }
            } finally {
                t.close()
            }
        } finally {
            phone.stop(clean = true)
        }
    }

    @Test fun staleSavedPaneDoesNotHideTheActualLayout() = runBlocking {
        val (actual, bid) = made.first()
        for (old in listOf("session:${java.util.UUID.randomUUID()}", made.last().first)) {
            val phone = hub(net.url)
            phone.prepareRestore(old, bid)
            phone.start()
            try {
                val state = withTimeout(10_000) { phone.state.first { it.link == LinkState.Online } }
                assertEquals(actual, state.findBlock(bid)?.first?.id)
                assertEquals(0, net.sent["data"]?.get() ?: 0)
            } finally {
                phone.stop(clean = true)
            }
        }
    }

    @Test fun restoresConcurrentHistoriesAndLiveSuffix() = runBlocking {
        // High entropy keeps the snapshot large even when compressed. Number every line so a
        // gap or duplication at the transition from snapshot to live output is detectable.
        val phone = hub(net.url)
        val terminals = made.indices.map { terminal(phone, it) }
        try {
            made.forEachIndexed { i, (sid, bid) ->
                val writer = TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false)
                try {
                    writer.type("head -c 192000 /dev/urandom | base64 -w 32 | awk '{printf \"row-%05d %s\\n\",NR,$0}'; echo filled-''$i\n")
                } finally {
                    writer.close()
                }
            }
            withTimeout(15_000) {
                made.forEachIndexed { i, (sid, bid) ->
                    while (setup.previewEnd(sid, bid)?.contains("filled-$i") != true) delay(100)
                }
            }
            net.delayMs = 25
            val started = System.nanoTime()
            fun elapsed() = (System.nanoTime() - started) / 1_000_000
            phone.start()
            withTimeout(25_000) {
                terminals.forEachIndexed { i, t ->
                    t.state.first { it == StreamState.Live }
                    t.type("echo suffix-''$i\n")
                }
                val ready = elapsed()
                terminals.forEachIndexed { i, t ->
                    val term = t.terminal.value!!
                    val f = NativeTerminal.Frame()
                    while (!term.update(f) || f.restoring || "suffix-$i" !in Links.screenText(f)) delay(10)
                }
                log("4 × 8000 lines ready=${ready}ms live suffix=${elapsed()}ms $net")
                terminals.forEachIndexed { i, t ->
                    val term = t.terminal.value!!
                    while (!term.selectAll()) delay(50)
                    val content = term.selectionText()
                    assertTrue("filled-$i" in content && "suffix-$i" in content)
                    var next = 1
                    for (line in content.lineSequence()) {
                        if (line.startsWith("row-")) assertEquals(next++, line.substring(4, 9).toInt())
                    }
                    assertEquals(8001, next)
                }
            }
        } finally {
            terminals.forEach { it.close() }
            phone.stop(clean = true)
        }
    }

    /**
     * A long history over 10 KiB/s, whole and with a cut on the way. A ping on that stream would wait behind everything
     * the server has already written. By default the history is just long enough for that to matter. With
     * `slowNetwork=true` it's 3 MiB, which takes over five minutes, and a second one gets cut.
     */
    @Test fun slowHistoryArrivesInOneGo() = runBlocking {
        val lines = if (slowNetwork) 60_000 else 14_000
        val rate = 10 * 1024
        // Random text that's 75% of its size once compressed, with the number of its line.
        val expected = lines * 56_000L / rate
        val cases = if (slowNetwork) listOf("whole", "cut") else listOf("whole")
        cases.mapIndexed { i, case ->
            async(Dispatchers.Default) {
                val (sid, bid) = made[i]
                val slow = java.net.URI(server).let { BadNetwork(it.host, it.port, delayMs = 50, downRate = rate) }
                val phone = hub(slow.url)
                val t = terminal(phone, i, columns = 90)
                val writer = TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false)
                try {
                    writer.type("head -c ${lines * 48} /dev/urandom | base64 -w 64 | awk '{printf \"row-%06d %s\\n\",NR,$0}'; echo filled-''$i\n")
                    withTimeout(60_000) { while (setup.previewEnd(sid, bid)?.contains("filled-$i") != true) delay(200) }
                    val started = System.nanoTime()
                    fun ms() = (System.nanoTime() - started) / 1_000_000
                    phone.start()
                    val watch = launch { t.state.collect { log("$case ${ms()}ms stream=$it") } }
                    var first = 0L
                    val complete = withTimeoutOrNull(expected * 3 / 2 + 60_000) {
                        t.state.first { it == StreamState.Live }
                        first = ms()
                        writer.type("echo live-''$i\n")
                        if (case == "cut") {
                            delay(expected / 3)
                            slow.cut()
                        }
                        val f = NativeTerminal.Frame()
                        while (t.terminal.value?.update(f) != true || f.restoring || "live-$i" !in Links.screenText(f)) delay(50)
                        ms()
                    }
                    watch.cancel()
                    val drops = phone.state.value.drops
                    log("$case history at 10 KiB/s first=${first}ms complete=${complete}ms resumes=${slow.resumes} restarts=${slow.tickets.get() - 1} control drops=$drops $slow")
                    assertTrue("$case never finished: $slow", complete != null)
                    if (slowNetwork) assertTrue("Too short: $slow", slow.bytesDown.get() >= 3 * 1024 * 1024)
                    val term = t.terminal.value!!
                    while (!term.selectAll()) delay(50)
                    val rows = term.selectionText().lines()
                    assertEquals("$case lost, repeated or mixed up lines", (1..lines).toList(),
                        rows.filter { it.startsWith("row-") }.map { it.substring(4, 10).toInt() })
                    assertEquals(1, rows.count { it.trim() == "live-$i" })
                    assertTrue(rows.indexOfFirst { it.trim() == "live-$i" } > rows.indexOfLast { it.startsWith("row-") })
                    if (case == "whole") {
                        assertEquals("Started over: $slow", 1, slow.tickets.get())
                        assertEquals(0, drops)
                        // Loopback lets the server write megabytes ahead, so its own pings wait too. After five minutes
                        // without an answer it closes the stream behind the last byte, and the app resumes with no loss.
                        if (!slowNetwork) assertEquals("Dropped a stream that was only slow", 0, slow.resumes.get())
                    } else assertTrue("Started over again after the cut: $slow", slow.tickets.get() <= 2)
                } finally {
                    writer.close()
                    t.close()
                    phone.stop(clean = true)
                    slow.close()
                }
            }
        }.forEach { it.await() }
    }

    /** The control connection goes on, so only the stream's own watch can find this. It waits for the server's pings. */
    @Test fun noticesAStreamThatDiedAlone() = runBlocking {
        assumeTrue(slowNetwork)
        val phone = hub(net.url)
        val t = terminal(phone)
        val writer = made.first().let { (sid, bid) -> TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false) }
        phone.start()
        try {
            withTimeout(10_000) { t.state.first { it == StreamState.Live } }
            // An idle stream has to outlast the watch when only the server's pings show that it's there.
            delay(200_000)
            assertEquals("Dropped an idle stream: $net", 1, net.tickets.get() + net.resumes.get())
            net.strandData()
            val started = System.nanoTime()
            writer.type("echo after-''death\n")
            withTimeout(220_000) {
                val f = NativeTerminal.Frame()
                while (t.terminal.value?.update(f) != true || "after-death" !in Links.screenText(f)) delay(100)
            }
            log("stream died alone, back=${(System.nanoTime() - started) / 1_000_000}ms $net")
            assertEquals(0, phone.state.value.drops)
        } finally {
            writer.close()
            t.close()
            phone.stop(clean = true)
        }
    }

    /** Verify independent stream positions while the server keeps producing output offline. */
    @Test fun concurrentTerminalsCatchUpAfterRepeatedCuts() = runBlocking {
        net.delayMs = 50
        val phone = hub(net.url)
        val terminals = made.indices.map { terminal(phone, it) }
        val writers = made.map { (sid, bid) ->
            TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false)
        }
        phone.start()
        try {
            withTimeout(20_000) { terminals.forEach { t -> t.state.first { it == StreamState.Live } } }
            repeat(3) { round ->
                net.reset()
                writers.forEachIndexed { i, writer ->
                    // Split the marker so the echo of the command itself cannot satisfy the check.
                    writer.type("seq 1 5000; sleep 0.2; echo caught-''up-$round-$i\n")
                }
                delay(60)
                net.up = false
                net.cut()
                withTimeout(5_000) { phone.state.first { it.link != LinkState.Online } }
                delay(500)
                val started = System.nanoTime()
                net.up = true
                phone.nudge()
                withTimeout(20_000) {
                    phone.state.first { it.link == LinkState.Online }
                    terminals.forEachIndexed { i, t ->
                        t.state.first { it == StreamState.Live }
                        val hits = IntArray(2)
                        do {
                            delay(50)
                            val term = t.terminal.value ?: continue
                            term.find("caught-up-$round-$i")
                            while (term.findMore(hits)) delay(5)
                        } while (hits[0] == 0)
                        assertEquals(1, hits[0])
                    }
                }
                log("4 streams round=$round caught up in ${(System.nanoTime() - started) / 1_000_000}ms $net")
            }
        } finally {
            writers.forEach { it.close() }
            terminals.forEach { it.close() }
            phone.stop(clean = true)
        }
    }

    @Test fun slowControlConsumerPreservesEventOrderAndCanResume() = runBlocking {
        val observer = ControlConnection.dial(setup.route())
        val sid = made.first().first
        try {
            observer.greet(ClientInfo("Rexile", "test", "slow reader"), null)
            observer.call("session.bootstrap") { put("event_scope", "all") }
            // Deliberately don't read this client's events until the other side has
            // generated more than its queue can hold. The next RPC must wait behind them.
            val count = 320
            repeat(count) {
                setup.setLabel(dev.rexile.core.LabelKind.Session, sid, sid, "burst-$it")
            }
            val reply = observer.send("server.version")
            delay(200)
            assertTrue("Control events did not apply backpressure", !reply.isCompleted)
            withTimeout(10_000) {
                var received = 0
                var last = -1L
                while (received < count) {
                    val event = observer.events.receive()
                    if (event.type != "session_event" || event.payload.str("session_id") != sid) continue
                    if (event.payload.obj("event")?.str("type") != "session_label_changed") continue
                    assertTrue(event.seq > last)
                    last = event.seq
                    received++
                }
                assertTrue(reply.await().isNotEmpty())
            }
        } finally {
            observer.close(clean = true)
        }
    }

    @Test fun overlappingLayoutChanges() = runBlocking {
        net.delayMs = 150
        val phone = hub(net.url)
        val sid = made.first().first
        phone.start()
        try {
            withTimeout(15_000) { phone.state.first { it.blocks.size >= 12 } }
            delay(800)
            net.reset()
            repeat(16) {
                setup.setLabel(dev.rexile.core.LabelKind.Session, sid, sid, "revision-$it")
                delay(70)
            }
            withTimeout(5_000) { phone.state.first { it.views[sid]?.label == "revision-15" } }
            delay(600)
            assertEquals("revision-15", phone.state.value.views[sid]?.label)
            log("16 layout changes rtt=300 $net")
            if (InstrumentationRegistry.getArguments().getString("baseline") != "true") {
                assertTrue("Redundant reads: $net", (net.sent["session.view"]?.get() ?: 0) in 1..8)
            }
        } finally {
            phone.stop(clean = true)
        }
    }

    /** More layouts than the phone reads at once. Time the first useful list and the last pane. */
    @Test fun opensLargeHost() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val count = args.getString("hostSessions")?.toInt() ?: 36
        require(count in 4..128)
        setup.background = true
        while (made.size < count) made += setup.newSession("large-${made.size}")
        val phone = hub(net.url)
        net.delayMs = 150
        val ids = made.map { it.first }.toSet()
        val started = System.nanoTime()
        fun ms() = (System.nanoTime() - started) / 1_000_000
        try {
            phone.start()
            val first = withTimeout(15_000) { phone.state.first { s -> s.views.keys.any(ids::contains) } }
            val visible = ms()
            if (count > 64 && args.getString("baseline") != "true") {
                assertTrue("Waited for every session before publishing any", first.views.size < count)
                assertTrue(first.sessions.map { it.id } == first.order.take(first.views.size))
            }
            val online = withTimeout(15_000) { phone.state.first { it.link == LinkState.Online } }
            val ready = ms()
            assertTrue(online.views.keys.containsAll(ids))
            val blocks = online.sessions.filter { it.id in ids }.flatMap { it.tabs }.flatMap { it.panes }.map { it.blockId }
            assertEquals(made.size + 8, blocks.size)
            withTimeout(25_000) { phone.state.first { s -> blocks.all { s.blocks[it]?.process != null } } }
            log("large host visible=${visible}ms first=${first.views.size} online=${ready}ms ${blocks.size} panes=${ms()}ms $net")
        } finally {
            phone.stop(clean = true)
            // The extra PTYs belong only to this fixture. Don't keep them open for Undo.
            for ((sid, _) in made.drop(4)) setup.call("session.destroy") { put("session_id", sid) }
            made.subList(4, made.size).clear()
        }
        Unit
    }

    /**
     * A pane that opens while the layouts are still on their way is known only from its events until its own layout
     * comes. The end of the first load must not take those away, nor keep what closed in the meantime.
     */
    @Test fun eventsDuringTheFirstLoadOutliveIt() = runBlocking {
        val count = InstrumentationRegistry.getArguments().getString("hostSessions")?.toInt() ?: 8
        setup.background = true
        while (made.size < count) made += setup.newSession("load-${made.size}")
        val relay = java.net.URI(server).let { StreamRelay(it.host, it.port) }
        val phone = hub(relay.url)
        suspend fun close(session: Pair<String, String>) {
            made -= session
            setup.closeSession(session.first)
        }
        fun info(session: Pair<String, String>) = phone.state.value.blocks[session.second]
        /** Opens and closes sessions while the layouts are held back, and lets go of the new one's last. */
        suspend fun changeWhileLoading() {
            val gone = made.last()
            val opened = setup.newSession("late", command = "printf '\\033]7;file:///usr\\007\\033]9;4;1;40\\007'; sleep 6; printf '\\033]9;4;0\\007'").also { made += it }
            val brief = setup.newSession("brief", command = "printf '\\033]9;4;1;70\\007'; sleep 60").also { made += it }
            withTimeout(5_000) { while (info(opened)?.report?.progress != 40 || info(opened)?.pwd == null || info(brief)?.report?.progress != 70) delay(20) }
            val reported = System.nanoTime()
            close(gone)
            close(brief)
            withTimeout(5_000) { while (info(brief) != null) delay(20) }
            relay.hold = { "\"session.view\"" in it && opened.first in it }
            withTimeout(15_000) { phone.awaitViews() }
            assertEquals("Lost with the first load", 40, info(opened)?.report?.progress)
            relay.hold = { false }
            withTimeout(15_000) { phone.state.first { it.link == LinkState.Online && it.order.toSet() == it.views.keys && opened.first in it.views && gone.first !in it.views && brief.first !in it.views } }
            assertTrue(info(opened)?.pwd != null && info(opened)?.title != null)
            withTimeout(10_000) { while (info(opened)?.report != null) { assertEquals(40, info(opened)?.report?.progress); delay(20) } }
            val shown = (System.nanoTime() - reported) / 1_000_000
            log("progress through a load of ${made.size} sessions=${shown}ms")
            assertTrue("Shown for $shown ms of 6000", shown > 4_500)
            assertTrue("Kept a closed pane", info(gone) == null && info(brief) == null)
            val panes = phone.state.value.views.values.flatMap { it.tabs }.flatMap { it.panes }.map { it.blockId }.toSet()
            assertEquals(emptySet<String>(), phone.state.value.blocks.keys - panes)
        }
        try {
            relay.hold = { "\"session.view\"" in it }
            phone.start()
            withTimeout(10_000) { phone.online.first { it } }
            changeWhileLoading()

            // Closed during an outage, so no event will ever say so.
            val missed = made.last()
            val (runs, dies) = made
            for (s in listOf(runs, dies)) {
                setup.ensureAttached(s.first)
                setup.terminal(s.first, s.second, "write") { put("data", "bash -c 'printf \"\\033]9;4;1;20\\007\"; sleep 60; true'\n") }
            }
            withTimeout(15_000) { while (info(missed) == null || listOf(runs, dies).any { info(it)?.report?.progress != 20 || info(it)?.parents.isNullOrEmpty() }) delay(20) }
            relay.hold = { "\"session.bootstrap\"" in it || "\"session.view\"" in it }
            relay.cutControl()
            withTimeout(5_000) { phone.online.first { !it } }
            close(missed)
            setup.terminal(dies.first, dies.second, "write") { put("data", "\u0003") }
            delay(500)
            relay.hold = { "\"session.view\"" in it }
            withTimeout(15_000) { phone.online.first { it } }
            changeWhileLoading()
            assertEquals("Kept a pane that closed during the outage", null, info(missed))
            withTimeout(10_000) { while (info(dies)?.report != null) delay(20) }
            assertEquals("Lost over the outage", 20, info(runs)?.report?.progress)
        } finally {
            phone.stop(clean = true)
            relay.close()
            for ((sid, _) in made.drop(4)) setup.call("session.destroy") { put("session_id", sid) }
            made.subList(4, made.size).clear()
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

    @Test fun outputDoesNotMaskASilentControlSocket() = runBlocking {
        val h = hub(net.url)
        val t = terminal(h)
        val (sid, bid) = made.first()
        val writer = TerminalSession(setup, sid, bid, { Themes.builtIn.first() }, {}, scope, initiallyActive = false)
        h.start()
        try {
            withTimeout(10_000) { t.state.first { it == StreamState.Live } }
            delay(1_000)
            writer.type("for n in \$(seq 1 160); do echo pulse-\$n; sleep 0.1; done\n")
            val term = t.terminal.value!!
            val frame = NativeTerminal.Frame()
            withTimeout(4_000) {
                while (!term.update(frame) || "pulse-2" !in Links.screenText(frame)) delay(50)
            }
            net.strandControl()
            val started = System.nanoTime()
            h.checkUp()
            val recovered = withTimeoutOrNull(12_000) {
                h.state.first { it.drops > 0 && it.link == LinkState.Online }
                h.call("server.version")
            }
            log("control-only loss during output recovered=${recovered != null} elapsed=${(System.nanoTime() - started) / 1_000_000}ms")
            assertTrue(t.terminal.value === term && term.update(frame))
            assertTrue(Links.screenText(frame).contains("pulse-"))
            if (InstrumentationRegistry.getArguments().getString("baseline") != "true") {
                assertTrue("Continuous output prevented control recovery", recovered != null)
                // The very same data socket still needs a guard when the next outage takes both.
                val before = h.state.value.drops
                net.strand()
                h.checkUp()
                withTimeout(18_000) {
                    h.state.first { it.drops > before && it.link == LinkState.Online }
                    writer.key(dev.rexile.core.KeyInput.parse("ctrl+c")!!)
                    writer.type("echo 'after-'second-cut\n")
                    while (t.terminal.value?.update(frame) != true || "after-second-cut" !in Links.screenText(frame)) delay(50)
                }
                log("caught up after a second, full outage on the same stream")
            }
        } finally {
            t.close()
            writer.close()
            h.stop(clean = true)
        }
    }

    @Test fun incomingEventsCannotHideALostUplink() = runBlocking {
        val phone = hub(net.url)
        val sid = made.first().first
        phone.start()
        try {
            withTimeout(10_000) { phone.state.first { it.blocks.size >= 12 } }
            delay(500)
            net.reset()
            net.strandControl(uplinkOnly = true)
            val started = System.nanoTime()
            phone.checkUp()
            val events = launch {
                var revision = 0
                while (true) {
                    setup.setLabel(dev.rexile.core.LabelKind.Session, sid, sid, "one-way-${revision++}")
                    delay(200)
                }
            }
            try {
                val recovered = withTimeoutOrNull(12_000) {
                    phone.state.first { it.drops > 0 && it.link == LinkState.Online }
                    phone.call("server.version")
                }
                log("one-way control recovered=${recovered != null} elapsed=${(System.nanoTime() - started) / 1_000_000}ms $net")
                assertTrue(net.bytesDown.get() > 1_000)
                if (InstrumentationRegistry.getArguments().getString("baseline") != "true") {
                    assertTrue("Unsolicited control messages masked a lost uplink", recovered != null)
                }
            } finally {
                events.cancelAndJoin()
            }
        } finally {
            phone.stop(clean = true)
        }
    }

    @Test fun delayedReplyCannotAnswerANewerProbe() = runBlocking {
        val phone = hub(net.url)
        phone.start()
        try {
            withTimeout(10_000) { phone.state.first { it.blocks.size >= 12 } }
            delay(750)
            net.reset()
            net.delayMs = 500
            val previous = async { phone.call("server.version") }
            // Wait until the request leaves the proxy. Unrelated events from the server
            // can arrive at any time, including while the request is queued for delivery.
            withTimeout(5_000) { while (!net.forwarded("server.version")) delay(10) }
            assertTrue(!previous.isCompleted)
            net.strandControl(uplinkOnly = true)
            val started = System.nanoTime()
            phone.checkUp()
            val recovered = withTimeoutOrNull(12_000) {
                previous.await()
                net.delayMs = 0
                phone.state.first { it.drops > 0 && it.link == LinkState.Online }
                phone.call("server.version")
            }
            assertTrue(previous.isCompleted && !previous.isCancelled)
            log("late reply recovered=${recovered != null} elapsed=${(System.nanoTime() - started) / 1_000_000}ms $net")
            if (InstrumentationRegistry.getArguments().getString("baseline") != "true") {
                assertTrue("An earlier reply masked a lost health check", recovered != null)
            }
        } finally {
            phone.stop(clean = true)
        }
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
