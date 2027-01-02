package dev.rexile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.DataChannel
import dev.rexile.core.GridSize
import dev.rexile.core.Handshake
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.TERMINAL_PROTOCOL
import dev.rexile.core.TerminalSession
import dev.rexile.core.newSession
import dev.rexile.core.str
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import java.io.File
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import org.junit.Test
import org.junit.runner.RunWith

/** What the app keeps of each screen's images. In step with rexterm.cpp. */
private const val IMAGE_LIMIT = 48L shl 20

/** Measures what restoring a long or large history costs. */
@RunWith(AndroidJUnit4::class)
class HistoryCostTest : NetworkCost() {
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
                val slow = URI(server).let { BadNetwork(it.host, it.port, delayMs = 50, downRate = rate) }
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
        fun files() = File("/proc/self/fd").list()!!.size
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

    /** The server starts a long read at the oldest line. Only its end is wanted, so little else may come along. */
    @Test fun theEndOfAHistoryIsReadOnce() = runBlocking {
        val tally = WireTally()
        val counted = URI(server).let { BadNetwork(it.host, it.port, tally = tally) }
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
}
