package dev.rexile

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.ControlConnection
import dev.rexile.core.DataChannel
import dev.rexile.core.GridSize
import dev.rexile.core.Handshake
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.TERMINAL_PROTOCOL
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

/** What the app keeps of each screen's images. In step with rexterm.cpp. */
private const val IMAGE_LIMIT = 48L shl 20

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

    /**
     * Numbered content that hardly compresses and that both sides can work out: text, images or both. Each chunk is
     * 3 KiB of pixels, and [across] of them make a row of an image. With [cutShort] the last chunk never comes.
     */
    private class History(val name: String, val lines: Int = 0, val wide: Boolean = false,
        val images: Int = 0, val across: Int = 1, val height: Int = 1024, val cutShort: Boolean = false) {
        val imageBytes = 3072L * across * height

        /** What the app may keep of it: images up to its limit, and compressed text. */
        val keeps get() = minOf(IMAGE_LIMIT, images * imageBytes) + minOf(lines, 100_000) * 340L

        /** Awk works with doubles, which hold every product of this generator exactly. */
        private fun next(x: Long) = x * 16807 % 2147483647

        val command: String get() = buildList {
            if (lines > 0) {
                val cell = if (wide) """v=int(x/65536)%768;s=s sprintf("%c%c%c%c",240,157,144+int(v/64),128+v%64)""" else """s=s sprintf("%c",33+int(x/65536)%94)"""
                add("""LC_ALL=C awk 'BEGIN{for(n=1;n<=$lines;n++){x=n;s=sprintf("%07d ",n);for(i=0;i<70;i++){x=x*16807%2147483647;$cell};print s}}'""")
            }
            if (images > 0) add(
                """LC_ALL=C awk 'BEGIN{A="$ALPHABET";x=1;for(p=0;p<64;p++){s="";for(i=0;i<4096;i++){x=x*16807%2147483647;s=s substr(A,int(x/65536)%64+1,1)};c[p]=s};""" +
                    """for(n=1;n<=$images;n++){for(j=0;j<${across * height - if (cutShort) 1 else 0};j++)printf "\033_G%sm=%d;%s\033\\",j?"":"a=T,q=2,f=24,s=${1024 * across},v=$height,c=40,r=10,i=" n ",",j<${across * height - 1},c[(n*7+j)%64];${if (cutShort) "" else """printf "\nimage-%05d\n",n"""}}}'""",
            )
        }.joinToString("; ")

        fun codepoints(n: Int): IntArray {
            var x = n.toLong()
            return IntArray(70) {
                x = next(x)
                if (wide) 0x1D400 + (x / 65536 % 768).toInt() else 33 + (x / 65536 % 94).toInt()
            }
        }

        private val pool by lazy {
            var x = 1L
            List(64) { android.util.Base64.decode(String(CharArray(4096) { x = next(x); ALPHABET[(x / 65536 % 64).toInt()] }), 0) }
        }

        /** The colour that image [n] has at a pixel. */
        fun pixel(n: Int, x: Int, y: Int): Int {
            val row = pool[(n * 7 + y * across + x / 1024) % 64]
            return (0..2).fold(0xFF) { v, i -> v shl 8 or (row[x % 1024 * 3 + i].toInt() and 255) }
        }

        private companion object {
            const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        }
    }

    /** What the server sends for a pane right now. Its own limits decide that, whatever the program printed. */
    private suspend fun volume(sid: String, bid: String): Pair<Long, Long> {
        setup.ensureAttached(sid)
        val ticket = setup.ticket(sid, bid, "terminal", TERMINAL_PROTOCOL)
        val started = System.nanoTime()
        val (channel, _) = DataChannel.open(setup.route(), TERMINAL_PROTOCOL, Handshake.hello(ticket))
        var bytes = 0L
        var last = started
        while (true) {
            bytes += withTimeoutOrNull(2_000) { channel.incoming.receive() }?.size ?: break
            last = System.nanoTime()
        }
        channel.finish()
        return bytes to (last - started) / 1_000_000
    }

    private suspend fun await(what: String, ms: Long, every: Long = 20, done: suspend () -> Boolean) {
        withTimeoutOrNull(ms) { while (!done()) delay(every) } ?: throw AssertionError("Waited ${ms}ms for $what")
    }

    private fun pumps() = Thread.getAllStackTraces().keys.count { it.name == "term-pump" && it.isAlive }

    /** Prints a numbered line about every 10 ms until a key comes. Interrupting a loop can take the next command with it. */
    private fun chatter(name: String) = "n=0; until read -rsn1 -t .01; do echo $name-\$((++n)).; done; echo over-''$name-\$n.\n"

    /** Stops [chatter] and waits until its end is on this screen. Returns how many lines it printed. */
    private suspend fun quiet(writer: TerminalSession, name: String, t: TerminalSession): Int {
        writer.type("q")
        val f = NativeTerminal.Frame()
        val over = Regex("over-$name-(\\d+)\\.")
        var count = 0
        await("the last output", 20_000) {
            if (t.terminal.value?.update(f) == true) over.find(Links.screenText(f))?.let { count = it.groupValues[1].toInt() }
            count > 0
        }
        return count
    }

    /** Checks every row that's left by scrolling past it, because one string of it all might not fit in the heap. */
    private fun verify(term: NativeTerminal, h: History, live: String, liveCount: Int): String {
        val f = NativeTerminal.Frame()
        val number = Regex("^$live-(\\d+)\\.$")
        val rows = ArrayList<Int>()
        val lives = ArrayList<Int>()
        val labels = LinkedHashMap<Int, Int>()
        var next = 0
        var at = 0
        while (true) {
            term.scrollToRow(at)
            assertTrue(term.update(f))
            val cells = IntArray(f.cols * 4)
            for (y in 0 until f.rows) {
                if (f.scrollOffset + y < next) continue
                assertEquals("Skipped rows", next, f.scrollOffset + y)
                next++
                f.row(y, cells)
                if (h.lines > 0 && (0..6).all { cells[it * 4] in 48..57 } && cells[7 * 4] in intArrayOf(0, 32)) {
                    val n = (0..6).fold(0) { v, i -> v * 10 + cells[i * 4] - 48 }
                    val text = h.codepoints(n)
                    for (i in text.indices) if (cells[(8 + i) * 4] != text[i]) throw AssertionError("Row $n differs in column $i")
                    rows += n
                } else {
                    val text = String(CharArray(40) { cells[it * 4].let { c -> if (c in 33..126) c.toChar() else ' ' } }).trim()
                    number.find(text)?.let { lives += it.groupValues[1].toInt() }
                    if (text.startsWith("image-")) labels[text.substring(6).toInt()] = next - 1
                }
            }
            if (f.atBottom) break
            at += f.rows
        }
        if (h.lines > 0) assertEquals("Lost, repeated or mixed up rows", (rows.first()..h.lines).toList(), rows)
        assertEquals("Lost or repeated live output", (1..liveCount).toList(), lives)

        // The newest images that fit are all there, and nothing is left of the others.
        val kept = labels.filter { (n, row) ->
            term.scrollToRow((row - 11).coerceAtLeast(0))
            assertTrue(term.update(f))
            val p = term.placements(20, 40).firstOrNull { it.id == n.toLong() } ?: return@filter false
            val b = checkNotNull(term.image(p.id, p.generation)) { "No pixels for image $n" }
            assertEquals(1024 * h.across, b.width)
            for (y in 0 until b.height step 97) for (x in 0 until b.width step 61) assertEquals("Image $n at $x,$y", h.pixel(n, x, y), b.getPixel(x, y))
            b.recycle()
            true
        }.keys
        if (h.images > 0) assertEquals("Kept other images", (1..h.images).toList().takeLast(minOf(h.images, (IMAGE_LIMIT / h.imageBytes).toInt())), kept.toList())
        term.scrollToBottom()
        return "rows=${rows.size} (from ${rows.firstOrNull()}) images=${kept.size} of ${labels.size} total=$next"
    }

    /**
     * Opens histories up to the most that a server keeps, while the program goes on. The screen has to come before the
     * end, the memory must follow what the app keeps and not what it's sent, and closing has to give it back. By default
     * that's one history of 96 MiB in images, twice what the app keeps. `largeHistory` picks others by name, or `all`.
     */
    @Test fun largeHistoriesStayWithinTheirLimits() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val known = listOf(
            History("default", lines = 2_000, images = 32),
            History("small", lines = 2_000),
            History("medium", lines = 40_000),
            History("text", lines = 250_000),
            History("wide", lines = 120_000, wide = true),
            History("images", images = 60),
            History("both", lines = 90_000, wide = true, images = 60),
            History("single", images = 1, across = 4, height = 9_216),
            History("unfinished", images = 1, across = 4, height = 9_216, cutShort = true),
            History("unfinished-max", images = 1, across = 9, height = 9_984, cutShort = true),
        )
        val names = args.getString("largeHistory")?.split(',') ?: listOf("default")
        val rounds = args.getString("largeRounds")?.toInt() ?: 1
        val cases = if (names == listOf("all")) known.filter { it.name != "default" && it.name != "unfinished-max" } else names.map { n -> known.first { it.name == n } }
        val runtime = Runtime.getRuntime()
        log("large heap limit=${runtime.maxMemory() shr 20}MiB low=${context.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice}")
        for (h in cases) {
            val pane = setup.newSession("large-${h.name}").also { made += it }
            val (sid, bid) = pane
            // It has the size of the later view, so that opening it doesn't lay out the history again.
            val writer = TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false).apply {
                setGrid(GridSize(80, 40, 20, 40))
                setOwning(true)
            }
            val phone = hub(server)
            fun open() = TerminalSession(phone, sid, bid, { Themes.builtIn[0] }, {}, scope).apply {
                setGrid(GridSize(80, 40, 20, 40))
                setOwning(true)
            }
            try {
                delay(800)
                writer.type(h.command + "; echo filled-''up\n")
                await("the program to print it all", 240_000, 500) { setup.previewEnd(sid, bid, 2_000)?.contains("filled-up") == true }
                val (bytes, wire) = volume(sid, bid)
                log("large ${h.name} sends=${bytes}B (${"%.1f".format(java.util.Locale.ROOT, bytes / 1048576.0)}MiB) transfer alone=${wire}ms")
                phone.start()
                await("the pane to show up", 10_000) { phone.state.value.run { link == LinkState.Online && findBlock(bid) != null } }
                phone.show(bid, true)
                repeat(rounds) { round ->
                    val live = "live$round"
                    writer.type(chatter(live))
                    delay(300)
                    val watch = MemoryWatch()
                    val started = System.nanoTime()
                    fun ms() = (System.nanoTime() - started) / 1_000_000
                    val t = open()
                    try {
                        val f = NativeTerminal.Frame()
                        await("the first screen", 120_000, 2) { t.terminal.value?.update(f) == true }
                        val first = ms()
                        val early = f.restoring
                        assertTrue("The first screen is empty", live in Links.screenText(f))
                        await("the rest", 240_000, 5) { t.terminal.value?.update(f) == true && !f.restoring }
                        val end = ms()
                        val peak = watch.stop() - watch.before
                        val kept = MemoryWatch.settled() - watch.before
                        val count = quiet(writer, live, t)
                        val content = verify(t.terminal.value!!, h, live, count)
                        val read = MemoryWatch.settled() - watch.before
                        t.close()
                        await("the decoder to stop", 5_000) { t.terminal.value == null && pumps() == 0 }
                        val closed = MemoryWatch.settled() - watch.before
                        log("large ${h.name} round=$round first=${first}ms early=$early end=${end}ms peak[$peak] n=${watch.samples} kept[$kept] read[$read] closed[$closed] before[${watch.before}] live=$count $content")
                        // Ghostty puts an image that's still on its way ahead of the first screen, whatever its size.
                        if (!h.cutShort) {
                            if (bytes > 32 shl 20) assertTrue("Waited for the whole history", early)
                            assertTrue("Grew by $peak for what should take ${h.keeps shr 20}MiB", peak.anonKb < h.keeps / 1024 + 16 * 1024)
                            // Skipping what doesn't fit has to be quick, or the screen stands still for a minute.
                            assertTrue("Took ${end}ms, and ${wire}ms without the decoder", end < wire * 4 + 10_000)
                        }
                        assertTrue("Kept $closed", closed.gone())
                    } finally {
                        watch.close()
                        t.close()
                    }
                }
                if (bytes > 32 shl 20) {
                    // Closing halfway stops the decoder and gives back what it had built.
                    val before = MemoryWatch.settled()
                    val t = open()
                    try {
                        val f = NativeTerminal.Frame()
                        await("the first screen", 120_000, 2) { t.terminal.value?.update(f) == true }
                        delay(wire / 3)
                        assertTrue(t.terminal.value!!.update(f))
                        val held = MemoryWatch.settled() - before
                        val started = System.nanoTime()
                        t.close()
                        await("the decoder to stop", 5_000, 2) { t.terminal.value == null && pumps() == 0 }
                        val took = (System.nanoTime() - started) / 1_000_000
                        val left = MemoryWatch.settled() - before
                        log("large ${h.name} closed halfway=${f.restoring} in ${took}ms held[$held] left[$left]")
                        assertTrue("Kept $left", left.gone())
                    } finally {
                        t.close()
                    }
                }
            } finally {
                writer.close()
                phone.stop(clean = true)
                // Undo would keep all of it in the server's memory for a while.
                setup.call("session.destroy") { put("session_id", sid) }
                made -= pane
            }
        }
    }

    /**
     * Loses the connection or closes the pane while a history loads, before the first screen and after it. Either way
     * the next screen is whole, with every line that the program printed meanwhile, and nothing of the last one stays.
     */
    @Test fun cancelsAndReconnectsWhileAHistoryLoads() = runBlocking {
        val rounds = InstrumentationRegistry.getArguments().getString("largeRounds")?.toInt() ?: 1
        val h = History("cancelled", lines = 20_000)
        val (sid, bid) = made.first()
        val size = GridSize(80, 40, 20, 40)
        val writer = TerminalSession(setup, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false).apply {
            setGrid(size)
            setOwning(true)
        }
        val phone = hub(net.url)
        fun files() = java.io.File("/proc/self/fd").list()!!.size
        fun open() = TerminalSession(phone, sid, bid, { Themes.builtIn[0] }, {}, scope).apply {
            setGrid(size)
            setOwning(true)
        }
        suspend fun gone(t: TerminalSession) = await("the decoder to stop", 5_000) { t.terminal.value == null && pumps() == 0 }
        try {
            delay(800)
            writer.type(h.command + "; echo filled-''up\n")
            await("the program to print it all", 60_000, 200) { setup.previewEnd(sid, bid, 2_000)?.contains("filled-up") == true }
            phone.start()
            await("the pane to show up", 10_000) { phone.state.value.run { link == LinkState.Online && findBlock(bid) != null } }
            phone.show(bid, true)
            var before = MemoryWatch.settled()
            var opened = files()
            repeat(rounds) { round ->
                for (ready in listOf(false, true)) for (cut in listOf(false, true)) {
                    val case = "live$round-${if (ready) "after" else "before"}-${if (cut) "cut" else "close"}"
                    writer.type(chatter(case))
                    delay(300)
                    net.reset()
                    // The first screen takes a few KiB, so this is slow enough to stop on either side of it.
                    net.downRate = if (ready) 200 * 1024 else 1024
                    var t = open()
                    val f = NativeTerminal.Frame()
                    try {
                        await("the stream to begin", 20_000, 2) { net.tickets.get() == 1 }
                        if (ready) await("the first screen", 20_000, 2) { t.terminal.value?.update(f) == true }
                        else delay(500)
                        assertEquals("Not on the way to the first screen", ready, t.terminal.value != null)
                        assertTrue("The history is over already", !ready || f.restoring)
                        val at = net.bytesDown.get()
                        if (cut) net.cut() else {
                            t.close()
                            gone(t)
                        }
                        net.downRate = 0
                        if (cut) {
                            // Cuts in a row make the next attempts wait longer. That isn't what this measures.
                            await("the loss to show", 5_000) { phone.state.value.link != LinkState.Online }
                            phone.nudge()
                        } else t = open()
                        val started = System.nanoTime()
                        await("the whole history", 60_000, 5) { t.state.value == StreamState.Live && t.terminal.value?.update(f) == true && !f.restoring }
                        val back = (System.nanoTime() - started) / 1_000_000
                        val count = quiet(writer, case, t)
                        val content = verify(t.terminal.value!!, h, case, count)
                        t.close()
                        gone(t)
                        // Buffers and pools fill during the first one.
                        if (round == 0 && !ready && !cut) {
                            before = MemoryWatch.settled()
                            opened = files()
                        }
                        log("$case at ${at}B whole again in ${back}ms tickets=${net.tickets} resumes=${net.resumes} left[${MemoryWatch.settled() - before}] files=${files() - opened} live=$count $content")
                    } finally {
                        t.close()
                    }
                }
            }
            val left = MemoryWatch.settled() - before
            assertTrue("Kept $left", left.gone())
            assertTrue("Left ${files() - opened} files open", files() - opened <= 4)
        } finally {
            net.downRate = 0
            writer.close()
            phone.stop(clean = true)
        }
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

    /** The server starts a long read at the oldest line. Only its end is wanted, so little else may come along. */
    @Test fun theEndOfAHistoryIsReadOnce() = runBlocking {
        val tally = WireTally()
        val counted = java.net.URI(server).let { BadNetwork(it.host, it.port, tally = tally) }
        val phone = hub(counted.url)
        phone.start()
        try {
            withTimeout(10_000) { phone.state.first { it.link == LinkState.Online && made.all { (_, b) -> it.findBlock(b) != null } } }
            // Shorter than the first read, than the end that's asked for, and longer than both. Characters of three bytes
            // fall on every cut, and random text doesn't compress away.
            listOf(60, 300, 2_000).forEachIndexed { i, lines ->
                val (sid, bid) = made[i]
                setup.ensureAttached(sid)
                val script = "for n in \$(seq $lines); do echo \"\$n ─→ \$(head -c 24 /dev/urandom | base64)\"; done; echo written-$i; sleep 60"
                setup.terminal(sid, bid, "write") { put("data", "exec bash -c '${script.replace("'", "'\\''")}'\r") }
                withTimeout(20_000) { while (setup.previewEnd(sid, bid, 9_000, "text")?.contains("\nwritten-$i") != true) delay(100) }
                val all = setup.terminal(sid, bid, "format") { put("format", "text"); put("trim", true) }.str("content")!!
                tally.take()
                val end = phone.previewEnd(sid, bid, format = "text")!!
                val read = tally.take().filterKeys { it.startsWith("< reply terminal.") }
                val size = all.encodeToByteArray().size
                log("end of $size B in ${read.values.sumOf { it.messages }} replies of ${read.values.sumOf { it.bytes }} B")
                assertTrue("Not the end", all.endsWith(end))
                if (size <= 24_000) assertEquals("Not all of it", all, end)
                else assertTrue("Too little: ${end.length}", end.encodeToByteArray().size in 23_900..24_000)
                assertTrue("Read more than it needed", read.values.sumOf { it.bytes } < minOf(size, 24_000 + 4_000))
            }
        } finally {
            phone.stop(clean = true)
            counted.close()
        }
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
