package dev.rexile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.arr
import dev.rexile.core.objects
import dev.rexile.ui.shortcutMethod
import dev.rexile.ui.saveToDownloads
import dev.rexile.core.GridSize
import dev.rexile.core.readTheme
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonArray
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.Keymap
import dev.rexile.core.LayoutNode
import dev.rexile.core.Layouts
import dev.rexile.core.Side
import dev.rexile.core.Tab
import dev.rexile.core.leaves
import dev.rexile.ui.Controller
import dev.rexile.ui.Shortcuts
import dev.rexile.core.LinkState
import dev.rexile.core.PortForwarder
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalRecipient
import dev.rexile.core.TerminalSession
import dev.rexile.core.UploadItem
import dev.rexile.core.download
import dev.rexile.core.downloadFolder
import dev.rexile.core.upload
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import dev.rexile.term.hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URL

/**
 * Runs against a real Rex server. Start a throwaway one on the computer with
 * scripts/test-server.sh, then run the connected tests with an emulator.
 */
@RunWith(AndroidJUnit4::class)
class LiveServerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = InstrumentationRegistry.getArguments().getString("rexServer") ?: "http://10.0.2.2:7399"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var hub: HostHub
    private var made: String? = null

    /** Carries TCP to the server, and can cut every connection at once, as a lost network does. */
    private class FlakyProxy(private val host: String, private val port: Int) {
        private val listener = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        private val sockets = java.util.Collections.synchronizedSet(HashSet<java.net.Socket>())
        @Volatile var up = true
        val url = "http://127.0.0.1:${listener.localPort}"

        init {
            kotlin.concurrent.thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val a = listener.accept()
                        if (!up) {
                            a.close()
                            continue
                        }
                        val b = java.net.Socket(host, port)
                        sockets += a
                        sockets += b
                        for ((x, y) in listOf(a to b, b to a)) kotlin.concurrent.thread(isDaemon = true) {
                            runCatching { x.getInputStream().copyTo(y.getOutputStream(), 4096) }
                            runCatching { x.close() }
                            runCatching { y.close() }
                        }
                    }
                }
            }
        }

        fun cut() {
            up = false
            synchronized(sockets) { sockets.toList() }.forEach { s -> runCatching { s.setSoLinger(true, 0) }; runCatching { s.close() } }
            sockets.clear()
        }

        fun close() {
            cut()
            listener.close()
        }
    }

    /** Someone sees that a host is out of reach, and it comes back by itself once the network does. */
    @Test fun offlineIsReportedAndRecovers() = runBlocking {
        val u = java.net.URI(server)
        val proxy = FlakyProxy(u.host, u.port)
        try {
            proxy.cut()
            hub.configure(hub.host.copy(addresses = listOf(proxy.url)))
            withTimeout(20_000) { hub.state.first { it.link == LinkState.Failed } }
            assertEquals(3, hub.state.value.drops)
            proxy.up = true
            hub.nudge()
            withTimeout(5_000) { hub.state.first { it.link == LinkState.Online } }
            Unit
        } finally {
            proxy.close()
        }
    }

    /** What's typed while the connection is away for a moment arrives once, in order. */
    @Test fun typingWaitsOutAShortOutage() = runBlocking {
        val u = java.net.URI(server)
        val proxy = FlakyProxy(u.host, u.port)
        try {
            hub.configure(hub.host.copy(addresses = listOf(proxy.url)))
            withTimeout(10_000) { hub.state.first { it.link == LinkState.Online && it.route?.contains("127.0.0.1") == true } }
            val t = open()
            val previous = checkNotNull(hub.currentLink())
            proxy.cut()
            withTimeout(5_000) { hub.state.first { it.link != LinkState.Online } }
            t.type("echo typed-")
            t.type("while-away\n")
            delay(300)
            proxy.up = true
            hub.nudge()
            waitFor(t, "\ntyped-while-away")
            // Ordinary typing survives a brief outage, an approval against the previous connection does not.
            assertTrue(!hub.callNow(emptyList(), link = previous))
            assertTrue(hub.callNow(emptyList(), link = hub.currentLink()))
            t.close()
            closeTestSession()
        } finally {
            proxy.close()
        }
    }

    /** An address that leads nowhere holds up the next one only for a moment. */
    @Test fun aDeadAddressDoesNotHoldUpTheNext() = runBlocking {
        hub.stop(clean = true)
        // Listens, but never answers.
        val silent = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val began = System.nanoTime()
        hub.configure(hub.host.copy(addresses = listOf("http://127.0.0.1:${silent.localPort}", server)))
        hub.start()
        withTimeout(6_000) { hub.state.first { it.link == LinkState.Online } }
        assertTrue((System.nanoTime() - began) / 1_000_000 < 4_000)
        silent.close()
    }

    @Test fun previewsOnlyTheEndOfALongHistory() = runBlocking {
        val t = open()
        t.type("clear; for i in \$(seq 1 3000); do echo \"history line \$i of many\"; done; echo the-very-end\n")
        waitFor(t, "\nthe-very-end")
        val end = hub.previewEnd(t.sessionId, t.blockId, 8_000)!!
        assertTrue(end.length < 20_000)
        assertTrue("the-very-end" in end && "history line 3000 of many" in end && "history line 5 of" !in end)
        t.close()
    }

    @Test fun losesNoOutputWhenConnectionsDrop() = runBlocking {
        val u = java.net.URI(server)
        val proxy = FlakyProxy(u.host, u.port)
        hub.configure(hub.host.copy(addresses = listOf(proxy.url)))
        withTimeout(10_000) { hub.state.first { it.link == LinkState.Online && it.route?.contains("127.0.0.1") == true } }
        val t = open()
        t.type("clear; for i in \$(seq 1 400); do echo \"line-\$i ends\"; sleep 0.01; done; echo all-done\n")
        waitFor(t, "line-60 ends")
        repeat(2) {
            proxy.cut()
            delay(900)
            proxy.up = true
            withTimeout(15_000) { t.state.first { it == StreamState.Live } }
            delay(300)
        }
        waitFor(t, "\nall-done")
        // The server can't resend bytes that were in flight when the connection died. It then refuses the resume,
        // and the app loads a new snapshot instead. Either way, every line has to be there once.
        val term = t.terminal.value!!
        withTimeout(5_000) { while (!term.selectAll()) delay(50) }
        val lines = term.selectionText().lines().map { it.trim() }.filter { it.matches(Regex("line-\\d+ ends")) }
        assertEquals((1..400).map { "line-$it ends" }, lines)
        t.close()
        closeTestSession()
        proxy.close()
    }

    @Before fun connect() = runBlocking {
        val store = AppStore(context)
        hub = HostHub(Host(name = "test", addresses = listOf(server)), Router(store, Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "test") }, scope)
        hub.start()
        val up = runCatching { withTimeout(8_000) { hub.state.first { it.link == LinkState.Online } } }.isSuccess
        assumeTrue("No Rex server at $server: ${hub.state.value.error}", up)
    }

    // Close before taking down the test proxy so subsequent measurements start from a clean host.
    private suspend fun closeTestSession() {
        made?.let { hub.closeSession(it) }
        made = null
    }

    @After fun clean() = runBlocking {
        runCatching { closeTestSession() }.getOrNull()
        hub.stop(clean = true)
        scope.cancel()
    }

    private suspend fun open(): TerminalSession {
        val (session, block) = hub.newSession("test")
        made = session
        val t = TerminalSession(hub, session, block, { Themes.builtIn[0] }, {}, scope)
        t.setGrid(GridSize(60, 30, 10, 20))
        t.setOwning(true)
        withTimeout(10_000) { t.state.first { it == StreamState.Live } }
        withTimeout(5_000) { while (frame(t).cols != 60) delay(50) }
        return t
    }

    @Test fun correctionReachesShellInOrder() = runBlocking {
        val t = open()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val view = dev.rexile.term.TerminalView(context)
                view.attach(t)
                val input = requireNotNull(view.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
                input.commitText("echo mndo ", 1)
                input.setComposingRegion(5, 9)
                input.commitText("mundo", 1)
                input.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
            }
            waitFor(t, "\nmundo")
        } finally {
            t.close()
        }
    }

    @Test fun readsColorsWithoutTakingOwnership() = runBlocking {
        val (sid, bid) = hub.newSession("theme")
        made = sid
        hub.ensureAttached(sid)
        hub.terminal(sid, bid, "set_theme") {
            put("background", "112233")
            put("foreground", "ffeedd")
            put("cursor", "abcdef")
            putJsonArray("palette") { add("2=12aa56") }
        }
        val theme = requireNotNull(hub.readTheme(sid, bid))
        assertEquals(0xff112233.toInt(), theme.background)
        assertEquals(0xffffeedd.toInt(), theme.foreground)
        assertEquals(0xffabcdef.toInt(), theme.cursor)
        assertEquals(0xff12aa56.toInt(), theme.ansi[2])
    }

    private suspend fun HostHub.wear(at: Pair<String, String>, t: TermTheme) = terminal(at.first, at.second, "set_theme") {
        put("background", hex(t.background))
        put("foreground", hex(t.foreground))
        put("cursor", hex(t.cursor))
        putJsonArray("palette") { t.palette().forEachIndexed { i, c -> if (c != 0) add("$i=${hex(c)}") } }
    }

    @Test fun followsTheThemeOfTheComputer() = runBlocking {
        val graph = context.graph
        val original = graph.settings.value
        assumeTrue(graph.store.hosts.value.isEmpty() && graph.store.themes.value.isEmpty())
        graph.store.updateSettings { Settings(defaults = it.defaults) }
        // Stands for Rex on a computer, which owns a terminal of its own.
        val mac = HostHub(hub.host, Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rex", "test", "Desk") }, scope)
        mac.start()
        try {
            withTimeout(10_000) { mac.online.first { it } }
            val at = mac.newSession("desktop")
            made = at.first
            mac.ensureAttached(at.first)
            mac.call("session.own_block") {
                put("session_id", at.first)
                putJsonArray("block_ids") { add(at.second) }
                put("mode", "take")
            }
            mac.wear(at, Themes.find("Claude Dark")!!)
            graph.store.putHost(hub.host)
            val phone = withTimeout(5000) { graph.hubs.first { it.isNotEmpty() }.first() }
            phone.start()
            withTimeout(8000) { graph.settings.first { it.rexScheme == "dark" } }
            // It gets its name back, and nothing is added to the list.
            assertEquals("Claude Dark", graph.theme().name)
            assertEquals("Desk", graph.settings.value.rexFrom)
            assertTrue(graph.store.themes.value.isEmpty())

            // The computer goes to its light theme, which is one that Rexile doesn't know.
            val odd = Themes.find("Claude Light")!!.copy(background = 0xfffafbfc.toInt(), extended = mapOf(200 to 0xff010203.toInt()))
            mac.wear(at, odd)
            phone.restart()
            withTimeout(8000) { graph.settings.first { it.rexScheme == "light" } }
            assertEquals("Rex · Desk", graph.theme().name)
            assertTrue(graph.theme().looksLike(odd))
            assertEquals("Claude Dark", graph.settings.value.darkTheme)
            // Another one takes its place.
            mac.wear(at, odd.copy(background = 0xfff0f1f2.toInt()))
            phone.restart()
            withTimeout(8000) { while (graph.theme().background != 0xfff0f1f2.toInt()) delay(50) }
            assertEquals(1, graph.store.themes.value.size)

            // A choice made here stays.
            graph.store.updateSettings { it.withTheme(Themes.find("Nord Light")!!) }
            phone.restart()
            withTimeout(8000) { phone.online.first { it } }
            assertTrue(!graph.syncThemes())
            assertEquals("Nord Light", graph.theme().name)
            // Until following is turned on again.
            withTimeout(8000) { while (phone.state.value.link != LinkState.Online) delay(50) }
            assertTrue(withTimeout(8000) { graph.followRex() })
            assertEquals(0xfff0f1f2.toInt(), graph.theme().background)
        } finally {
            graph.store.removeHost(hub.host.id)
            graph.store.updateSettings { original }
            graph.store.themes.update { emptyList() }
            mac.stop(true)
            // Files are written a moment later, and the process may end with this test.
            delay(500)
        }
    }

    @Test fun phoneRegainsVisiblePane() = runBlocking {
        val t = open()
        hub.visibleBlocks.value = setOf(t.blockId)
        val desktop = HostHub(hub.host, Router(AppStore(context), Tailscale(context), SshPrompts()),
            { ClientInfo("Desktop", "test", "test") }, scope)
        desktop.start()
        try {
            desktop.ensureAttached(t.sessionId)
            desktop.terminal(t.sessionId, t.blockId, "resize") { put("columns", 132); put("rows", 50) }
            desktop.call("session.own_block") {
                put("session_id", t.sessionId)
                putJsonArray("block_ids") { add(t.blockId) }
                put("mode", "take")
            }
            withTimeout(5000) {
                hub.state.first { it.findBlock(t.blockId)?.third?.owner == desktop.clientId }
                hub.state.first { it.findBlock(t.blockId)?.third?.owner == hub.clientId }
                while (frame(t).cols != 60) delay(50)
            }
        } finally {
            desktop.stop(true)
            t.close()
        }
    }

    private fun frame(t: TerminalSession) = NativeTerminal.Frame().also { t.terminal.value?.update(it) }

    private fun text(t: TerminalSession): String {
        val f = NativeTerminal.Frame()
        val term = t.terminal.value ?: return ""
        term.invalidate()
        if (!term.update(f)) return ""
        return (0 until f.rows).joinToString("\n") { y ->
            (0 until f.cols).joinToString("") { x ->
                val i = f.index(x, y)
                val cp = f.cells.get(i)
                if (cp == 0 || f.cells.get(i + 3) and NativeTerminal.GRAPHEME != 0) " " else String(Character.toChars(cp))
            }.trimEnd()
        }
    }

    private suspend fun waitFor(t: TerminalSession, what: String) {
        val ok = runCatching { withTimeout(8_000) { while (what !in text(t)) delay(50) } }.isSuccess
        assertTrue("Didn't find '$what' in:\n${text(t)}", ok)
    }

    /** Claiming comes before the stream, so nothing is ever drawn at the size of another screen. */
    @Test fun opensAtThisScreensSize() = runBlocking {
        val (session, block) = hub.newSession("test")
        made = session
        val t = TerminalSession(hub, session, block, { Themes.builtIn[0] }, {}, scope)
        t.setGrid(GridSize(47, 21, 10, 20))
        t.setOwning(true)
        withTimeout(10_000) { t.terminal.first { it != null } }
        assertEquals(47 to 21, frame(t).let { it.cols to it.rows })
        t.close()
    }

    @Test fun rearrangesPanes() = runBlocking {
        val (session, a) = hub.newSession("test")
        made = session
        val b = hub.split(session, a, horizontal = true)
        suspend fun tabs(ok: (List<Tab>) -> Boolean) = withTimeout(8_000) { hub.state.first { s -> s.views[session]?.tabs?.let(ok) == true } }.views.getValue(session).tabs
        val tab = tabs { it.single().panes.size == 2 }.single()
        assertEquals(listOf(a, b), tab.layout!!.leaves())
        hub.resizePane(session, Layouts.resize(tab.layout!!, a, Side.Right, 0.2f)!!)
        val wide = tabs { (it.single().layout as? LayoutNode.Split)?.ratio?.let { r -> r > 0.65f } == true }.single()
        Layouts.balance(wide.layout!!).forEach { hub.resizePane(session, it) }
        tabs { (it.single().layout as? LayoutNode.Split)?.ratio == 0.5f }
        hub.moveBlock(session, a, b, Side.Down)
        tabs { it.single().layout?.leaves() == listOf(b, a) }
        hub.breakOut(session, a)
        assertEquals(listOf(listOf(b), listOf(a)), tabs { it.size == 2 && it.all { t -> t.panes.size == 1 } }.map { t -> t.panes.map { it.blockId } })
    }

    @Test fun submitsPasteAndReturnTogether() = runBlocking {
        assumeTrue((hub.state.value.apiRevision ?: 0) >= 69)
        val term = open()
        try {
            term.submit("printf '%s%s' ordered- submit", enter = true)
            waitFor(term, "ordered-submit")
        } finally {
            term.close()
        }
    }

    @Test fun browserAndViewerUseTheirOwnTerminalStreams() = runBlocking {
        assumeTrue((hub.state.value.apiRevision ?: 0) >= 69)
        val (sid, bid) = hub.newSession("test", cwd = "/usr")
        made = sid
        val pane = withTimeout(5_000) { hub.state.first { it.findBlock(bid) != null }.findBlock(bid)!!.third }
        suspend fun checkItem(path: String, file: Boolean, expected: String) {
            val id = hub.openItem(sid, pane, path, file)
            val block = withTimeout(5_000) { hub.state.first { it.findBlock(id) != null }.findBlock(id)!!.third }
            assertTrue(block.isTerminal)
            assertEquals(if (file) "Viewer" else "Files", block.displayName)
            val t = TerminalSession(hub, sid, id, { Themes.builtIn[0] }, {}, scope)
            try {
                t.setGrid(GridSize(80, 28, 10, 20))
                t.setOwning(true)
                withTimeout(10_000) { t.state.first { it == StreamState.Live } }
                waitFor(t, expected)
                assertEquals(80, frame(t).cols)
                val actions = hub.terminal(sid, id, "shortcuts").arr("actions").objects()
                val methods = actions.mapNotNull { shortcutMethod(block.creator, it) }
                val toggle = if (file) "toggle_wrap" else "toggle_hidden"
                assertTrue("Expected $toggle in $methods", toggle in methods)
                hub.terminal(sid, id, toggle)
                hub.terminal(sid, id, toggle)
                t.key(KeyInput("arrow_down"))
                assertTrue(hub.terminal(sid, id, "size").isNotEmpty())
            } finally {
                t.close()
            }
        }
        checkItem("/usr", false, "bin")
        checkItem("/etc/hosts", true, "localhost")
    }

    @Test fun listsFolders() = runBlocking {
        val (session, block) = hub.newSession("test", cwd = "/")
        made = session
        val l = hub.listDir(session, block, "/usr/", files = false)
        assertEquals("ok" to "/usr", l.status to l.path.trimEnd('/'))
        assertTrue("bin" in l.entries.map { it.name })
        val narrow = hub.listDir(session, block, "/usr/", files = true, prefix = "BI")
        assertTrue(narrow.entries.any { it.name == "bin" && !it.file })
        assertTrue(narrow.entries.all { it.name.startsWith("bi", ignoreCase = true) })
        assertTrue(!narrow.truncated)
        assertEquals("missing", hub.listDir(session, block, "/nowhere/", files = true).status)
    }

    /** The server adds its config file to this app's own keys, and knows every action they name. */
    @Test fun resolvesKeysOnTheServer() = runBlocking {
        val offer = Shortcuts.offer(Controller(context.graph, context, scope).actions)
        val m = Keymap.parse(hub.call("client.keymap") { offer.forEach { (k, v) -> put(k, v) } })
        assertEquals(listOf("ctrl+shift+p"), m.keyFor["client.palette.toggle"])
        assertTrue(m.bindings.size >= Shortcuts.keymap.bindings.size)
        assertEquals(emptyList<String>(), m.problems)
    }

    @Test fun decodesTheSnapshotAndFollowsOutput() = runBlocking {
        val t = open()
        t.type("echo re\"\"xile-$((40+2)) ção\n")
        waitFor(t, "rexile-42 ção")
        val f = frame(t)
        assertEquals(60, f.cols)
        assertEquals(30, f.rows)
        t.close()
    }

    @Test fun sendsKeysInOrder() = runBlocking {
        val t = open()
        // Before the shell's prompt the kernel edits the line, and it knows no arrows.
        withTimeout(8_000) { while (text(t).isBlank()) delay(50) }
        delay(300)
        t.type("echo abXc")
        t.key(KeyInput.parse("left")!!)
        t.key(KeyInput("backspace"))
        t.key(KeyInput.parse("ctrl+e")!!)
        for (c in "defghijklmnop") t.type(c.toString())
        t.key(KeyInput("enter"))
        waitFor(t, "\nabcdefghijklmnop")
        t.close()
    }

    /** Keys go out one by one, to a program that answers while it prints without a pause, over a slow and uneven network. */
    @Test fun everyKeyArrivesOnceAndInOrderDuringOutput() = runBlocking {
        val u = java.net.URI(server)
        val net = BadNetwork(u.host, u.port, delayMs = 60)
        net.jitterMs = 80
        try {
            hub.configure(hub.host.copy(addresses = listOf(net.url)))
            withTimeout(10_000) { hub.state.first { it.link == LinkState.Online && it.route?.contains("127.0.0.1") == true } }
            val t = open()
            withTimeout(8_000) { while (text(t).isBlank()) delay(50) }
            hub.terminal(t.sessionId, t.blockId, "write") { put("data", EchoProgram.line("endless") + "\r") }
            fun answer() = EchoProgram.read(text(t).lineSequence().first())
            withTimeout(15_000) { while (answer() != 0 to 0L) delay(50) }
            val typed = java.io.ByteArrayOutputStream()
            for (i in 0 until 300) {
                val key = when (i % 5) {
                    3 -> KeyInput("arrow_down", action = if (i % 2 == 0) "press" else "repeat")
                    4 -> KeyInput.text(if (i % 2 == 0) "ã" else "你")
                    else -> KeyInput.text(('a' + i % 26).toString())
                }
                t.key(key)
                typed.write(key.bytes())
                delay(if (i % 50 < 10) 0 else 15)
            }
            val all = EchoProgram.answer(typed.toByteArray())
            withTimeoutOrNull(20_000) { while (answer()?.first != all.first) delay(50) }
            // The checksum covers every byte before it, so one answer is enough.
            assertEquals(all, answer())
            assertEquals(300, net.sent["client.key"]?.get())
            hub.terminal(t.sessionId, t.blockId, "write") { put("data", EchoProgram.END) }
            t.close()
            closeTestSession()
        } finally {
            net.close()
        }
    }

    /** Otherwise a key waits until the one before it has been to the server and back. The relays here can't show that. */
    @Test fun aKeyDoesNotWaitForTheOneBefore() = runBlocking {
        hub.route().http.socketFactory.createSocket().use { assertTrue(it.tcpNoDelay) }
    }

    @Test fun drawsColorsAndGraphemes() = runBlocking {
        val t = open()
        t.type("printf '\\n\\033[31;1mR\\033[0m\\033[48;2;1;2;3mB\\033[0m 👩‍💻 字\\n'\n")
        waitFor(t, "字")
        val term = t.terminal.value!!
        term.invalidate()
        val f = NativeTerminal.Frame().also { term.update(it) }
        val y = (0 until f.rows).last { row -> f.cells.get(f.index(0, row)) == 'R'.code && f.cells.get(f.index(1, row)) == 'B'.code }
        assertEquals(Themes.builtIn[0].ansi[1], f.cells.get(f.index(0, y) + 1))
        assertTrue(f.cells.get(f.index(0, y) + 3) and NativeTerminal.BOLD != 0)
        assertEquals(0xFF010203.toInt(), f.cells.get(f.index(1, y) + 2))
        val emoji = f.index(3, y)
        assertTrue(f.cells.get(emoji + 3) and NativeTerminal.GRAPHEME != 0)
        assertEquals("👩‍💻", term.grapheme(f.cells.get(emoji)))
        t.close()
    }

    @Test fun selectsAndScrolls() = runBlocking {
        val t = open()
        t.type("clear; seq 1 200; echo pick-me-now\n")
        waitFor(t, "\npick-me-now")
        val term = t.terminal.value!!
        val f = frame(t)
        val row = text(t).lines().indexOfLast { it == "pick-me-now" }
        assertTrue(term.selectWord(1, row))
        assertEquals("pick-me-now", term.selectionText())
        assertTrue(f.scrollTotal > 150)
        term.scroll(-50)
        assertTrue("pick-me-now" !in text(t))
        term.scrollToBottom()
        assertTrue("pick-me-now" in text(t))
        t.close()
    }

    @Test fun folderArchiveIncludesNestedAndHiddenFiles() = runBlocking {
        val t = open()
        val folder = "rexile-${java.util.UUID.randomUUID()}"
        val path = "/tmp/$folder"
        try {
            t.type("mkdir -p $path/sub && echo hidden-marker > $path/sub/.example && echo folder-ready\n")
            waitFor(t, "\nfolder-ready")
            val d = hub.downloadFolder(t.sessionId, t.blockId, path) { cache(context.cacheDir) }
            try {
                assertEquals("$folder.tar", d.name)
                val tar = d.file.readBytes()
                assertEquals(0, tar.size % 512)
                assertTrue(tar.takeLast(1024).all { it == 0.toByte() })
                val uri = hub.downloadFolder(t.sessionId, t.blockId, path) { saveToDownloads(context, "application/x-tar") }
                try {
                    val saved = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    assertTrue(saved.contentEquals(tar))
                } finally {
                    context.contentResolver.delete(uri, null, null)
                }
                val data = tar.toString(Charsets.ISO_8859_1)
                assertTrue("$folder/sub/.example" in data && "hidden-marker" in data)
            } finally {
                d.file.delete()
                d.file.parentFile?.delete()
            }
        } finally {
            t.type("rm -f $path/sub/.example; rmdir $path/sub $path; echo folder-clean\n")
            try { waitFor(t, "\nfolder-clean") } finally { t.close() }
        }
    }

    @Test fun composedFilesAndReturnStayOnTheOriginalConnection() = runBlocking {
        val t = open()
        try {
            withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.process != null && it.findBlock(t.blockId) != null } }
            val target = TerminalRecipient(hub, t.sessionId, t.blockId)
            val body = "file".encodeToByteArray()
            val files = listOf(UploadItem("file.bin", body.size.toLong()) { body.inputStream() })
            hub.upload(t.sessionId, t.blockId, files, {}, target)
            assertTrue(target.pathsMayBePresent)
            waitFor(t, "file.bin")
            t.key(KeyInput.parse("ctrl+u")!!)
            dev.rexile.ui.Answers.say(target, "printf '%s%s' same- connection", enter = true, attachments = false)
            waitFor(t, "same-connection")

            val staged = TerminalRecipient(hub, t.sessionId, t.blockId)
            hub.restart()
            withTimeout(8_000) { hub.state.first { it.link == LinkState.Online } }
            val upload = runCatching { hub.upload(t.sessionId, t.blockId, files, {}, staged) }
            val enter = runCatching { dev.rexile.ui.Answers.say(staged, "", enter = true, attachments = true) }
            assertTrue(upload.exceptionOrNull() is java.io.IOException)
            assertTrue(!staged.pathsMayBePresent)
            assertTrue(enter.exceptionOrNull() is java.io.IOException)
        } finally {
            t.close()
        }
    }

    @Test fun movesFilesBothWays() = runBlocking {
        val t = open()
        val body = ByteArray(300_000) { (it * 7).toByte() }
        hub.upload(t.sessionId, t.blockId, listOf(UploadItem("up load.bin", body.size.toLong()) { body.inputStream() }))
        waitFor(t, "load.bin")
        t.key(KeyInput.parse("ctrl+u")!!)
        t.type("printf 'from-server' > dl-test.txt; echo wrote\n")
        waitFor(t, "\nwrote")
        val d = hub.download(t.sessionId, t.blockId, "dl-test.txt") { cache(context.cacheDir) }
        try {
            assertEquals("from-server", d.file.readText())
        } finally {
            d.file.delete()
            d.file.parentFile?.delete()
        }
        t.type("rm dl-test.txt\n")
        t.close()
    }

    @Test fun streamsLargeDownloadAndReportsCompletionOnce() = runBlocking {
        val t = open()
        val path = "/tmp/rexile-${java.util.UUID.randomUUID()}.bin"
        val size = 4 * 1024 * 1024 + 19
        try {
            t.type("yes Rexile | head -c $size > $path; echo made-file\n")
            waitFor(t, "\nmade-file")
            val progress = ArrayList<Float>()
            val start = System.nanoTime()
            val uri = hub.download(t.sessionId, t.blockId, path, { progress.add(it) }) {
                saveToDownloads(context, "application/octet-stream")
            }
            try {
                val millis = (System.nanoTime() - start) / 1_000_000
                android.util.Log.i("COST", "download ${size}B in ${millis}ms with ${progress.size} progress updates")
                assertEquals(1f, progress.last())
                assertTrue(progress.zipWithNext().all { (a, b) -> a in 0f..b && a < 1f })
                assertTrue(progress.size <= millis / 100 + 2)
                val pattern = "Rexile\n".encodeToByteArray()
                val buf = ByteArray(32 * 1024)
                var count = 0
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        for (i in 0 until n) {
                            if (buf[i] != pattern[(count + i) % pattern.size]) throw AssertionError("Wrong byte at ${count + i}")
                        }
                        count += n
                    }
                }
                assertEquals(size, count)
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
        } finally {
            t.type("rm -f $path; echo removed-file\n")
            try { waitFor(t, "\nremoved-file") } finally { t.close() }
        }
    }

    @Test fun tunnelCanReplyAfterRemoteEof() = runBlocking {
        val t = open()
        val port = 18109
        val fwd = PortForwarder(hub, "127.0.0.1", port, 0, scope)
        try {
            t.type("python3 -c 'import socket; s=socket.create_server((\"127.0.0.1\",$port)); s.settimeout(10); " +
                "print(\"half-ready\"); c,_=s.accept(); c.settimeout(5); c.sendall(b\"!\"); c.shutdown(socket.SHUT_WR); " +
                "print(c.makefile().read())'\n")
            waitFor(t, "\nhalf-ready")
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                java.net.Socket("127.0.0.1", fwd.localPort).use { client ->
                    client.soTimeout = 4_000
                    assertEquals('!'.code, client.getInputStream().read())
                    assertEquals(-1, client.getInputStream().read())
                    client.getOutputStream().write("received-reply".encodeToByteArray())
                    client.shutdownOutput()
                }
            }
            waitFor(t, "\nreceived-reply")
        } finally {
            fwd.close()
            t.close()
        }
    }

    @Test fun slowForwardedReceiverGetsEveryByte() = runBlocking {
        val t = open()
        try {
            // Wait before reading so the sender can fill its queue. Echo after EOF to force
            // a full drain in each direction, including a final short chunk.
            t.type("python3 -c 'import socket, time; s=socket.create_server((\"127.0.0.1\",0)); " +
                "s.settimeout(15); print(\"slow-\"+\"port\",s.getsockname()[1]); c,_=s.accept(); " +
                "c.settimeout(15); time.sleep(1); data=c.makefile(\"rb\").read(); c.sendall(data); c.close()'\n")
            waitFor(t, "\nslow-port ")
            val port = text(t).substringAfter("\nslow-port ").substringBefore('\n').trim().toInt()
            val fwd = PortForwarder(hub, "127.0.0.1", port, 0, scope)
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    java.net.Socket("127.0.0.1", fwd.localPort).use { client ->
                        client.soTimeout = 15_000
                        val pattern = java.util.Random(31)
                        val expected = ByteArray(32 * 1024)
                        val received = ByteArray(expected.size)
                        val output = client.getOutputStream()
                        repeat(256) {
                            pattern.nextBytes(expected)
                            output.write(expected)
                        }
                        output.write(7)
                        client.shutdownOutput()
                        pattern.setSeed(31)
                        val input = java.io.DataInputStream(client.getInputStream())
                        repeat(256) {
                            pattern.nextBytes(expected)
                            input.readFully(received)
                            assertTrue("Corrupt tunnel chunk $it", expected.contentEquals(received))
                        }
                        assertEquals(7, input.read())
                        assertEquals(-1, input.read())
                    }
                }
            } finally {
                fwd.close()
            }
        } finally {
            t.close()
        }
    }

    @Test fun expiryStopsAnAlreadyOpenForwardWithoutWaitingForTheTimer() = runBlocking {
        val t = open()
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        val address = java.net.InetAddress.getByName("127.82.1.4")
        val fwd = PortForwarder(hub, "127.0.0.1", 18119, 0, scope, address) { allowed.get() }
        try {
            t.type("python3 -c 'import socket; s=socket.create_server((\"127.0.0.1\",18119)); print(\"expiry-ready\"); c,_=s.accept(); c.sendall(b\"!\"); c.sendall(c.recv(1))'\n")
            waitFor(t, "\nexpiry-ready")
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                java.net.Socket(address, fwd.localPort).use { client ->
                    client.soTimeout = 5000
                    assertEquals(33, client.getInputStream().read())
                    allowed.set(false)
                    try {
                        client.getOutputStream().write(65)
                        assertEquals(-1, client.getInputStream().read())
                    } catch (_: java.net.SocketException) {
                        // A TCP reset also closes the expired stream.
                    }
                }
            }
        } finally {
            fwd.close()
            t.close()
        }
    }

    @Test fun forwardsPorts() = runBlocking {
        val t = open()
        t.type("python3 -m http.server 18099 --bind 127.0.0.1\n")
        waitFor(t, "Serving HTTP")
        val fwd = PortForwarder(hub, "127.0.0.1", 18099, 0, scope)
        try {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                val page = URL("http://127.0.0.1:${fwd.localPort}/").readText()
                assertTrue("Directory listing" in page)
                java.net.Socket("127.0.0.1", fwd.localPort).use { idle ->
                    idle.soTimeout = 3_000
                    idle.getOutputStream().write("GET / HTTP/1.0\r\n".encodeToByteArray())
                    delay(500) // keep a reader blocked with an incomplete HTTP request
                    fwd.close()
                    // TCP may reset if close wins the race with reading the incomplete request.
                    // A SocketTimeoutException still fails the test.
                    try {
                        assertEquals(-1, idle.getInputStream().read())
                    } catch (_: java.net.SocketException) {
                        // The peer reset the connection.
                    }
                }
            }
        } finally {
            fwd.close()
            t.key(KeyInput.parse("ctrl+c")!!)
            t.close()
        }
    }

    @Test fun receivesAgentEventsWhileTerminalIsPausedAndRestoresOutput() = runBlocking {
        val t = open()
        try {
            val first = t.terminal.value
            t.stream(false)
            delay(500)
            t.type("echo background-output\n")
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
            val state = withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status != null } }
            assertEquals("Allow?", state.blocks[t.blockId]?.status?.message)
            assertTrue("background-output" !in text(t))
            t.stream(true)
            waitFor(t, "background-output")
            // It went on where it stopped, instead of loading everything again.
            assertTrue(t.terminal.value === first)
        } finally {
            t.close()
        }
    }

    /** No OSC 7501 until the very end. The foreground process owns the signals, never the shell. */
    @Test fun followsAnAgentWithoutStatusReports() = runBlocking {
        val t = open()
        val alerts = java.util.concurrent.CopyOnWriteArrayList<dev.rexile.core.ActivityState>()
        val watching = scope.launch {
            hub.signals.collect {
                if (it is dev.rexile.core.HubSignal.Status && it.blockId == t.blockId) alerts += it.status.state
            }
        }
        try {
            val script = """
                read -rsn1 k
                printf '\033]0;⠸ Print a test | work\007'
                read -rsn1 k
                printf '\033[2J\033[HWould you like to proceed?\n› 1. Yes (y)\n  2. No (esc)\n'
                printf '\033]0;[ ! ] Action Required | Print a test | work\007'
                read -rsn1 k
                printf '\033]0;[ . ] Action Required | Print a test | work\007'
                printf '\033]0;⠇ Print a test | work\007'
                read -rsn1 k
                printf '\033[2J\033[H• Tests passed.\n\n  Worked for 10s • 19:41\n'
                printf '\033]0;Print a test | work\007'
                read -rsn1 k
                printf '\033]7501;state=idle:app=codex\007'
                printf '\033]0;⠸ Print a test | work\007'
                read -rsn1 k
            """.trimIndent()
            val encoded = android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)
            t.type("(exec -a codex bash <(echo $encoded | base64 -d))\n")
            withTimeout(8_000) { hub.state.first { it.blocks[t.blockId]?.program?.logo == "codex" } }
            suspend fun step(state: dev.rexile.core.ActivityState) {
                t.type("x")
                withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status?.let { s -> s.inferred && s.state == state } == true } }
            }
            step(dev.rexile.core.ActivityState.Working)
            step(dev.rexile.core.ActivityState.Blocked)
            assertEquals(null, dev.rexile.ui.Answers.read(hub, t.sessionId, t.blockId))
            step(dev.rexile.core.ActivityState.Working)
            step(dev.rexile.core.ActivityState.Done)
            t.type("x")
            withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.statuses?.get("")?.state == dev.rexile.core.ActivityState.Idle } }
            delay(500)
            assertEquals(null, hub.state.value.blocks[t.blockId]?.status)
            assertEquals(listOf(dev.rexile.core.ActivityState.Blocked, dev.rexile.core.ActivityState.Done), alerts.toList())
        } finally {
            watching.cancel()
            t.close()
        }
    }

    /** OpenCode's idle record must survive the separate observation of the final reply. */
    @Test fun followsOpenCodeThroughIdle() = runBlocking {
        val t = open()
        try {
            val script = """
                read -rsn1 k
                printf '\033]7501;state=working:app=opencode\007'
                read -rsn1 k
                printf '\033[2J\033[HAll tests passed.\n\n Build · Test · 2.0s · 2.0s ttft\n\n  ┃\n  ┃\n  ┃\n  ┃  Build · Test\n'
                printf '\033]7501;state=idle:app=opencode\007'
                read -rsn1 k
                printf '\033]7501;state=working:app=opencode\007'
                read -rsn1 k
                printf '\033[2J\033[HStopped.\n\n Build · Test · 1.0s · interrupted\n\n  ┃\n  ┃\n  ┃\n  ┃  Build · Test\n'
                printf '\033]7501;state=idle:app=opencode\007'
                read -rsn1 k
            """.trimIndent()
            val encoded = android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)
            t.type("(exec -a opencode bash <(echo $encoded | base64 -d))\n")
            withTimeout(8_000) { hub.state.first { it.blocks[t.blockId]?.program?.logo == "opencode" } }
            suspend fun step(state: dev.rexile.core.ActivityState) {
                t.type("x")
                withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.statuses?.get("")?.state == state } }
            }
            step(dev.rexile.core.ActivityState.Working)
            step(dev.rexile.core.ActivityState.Idle)
            val done = withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status?.inferred == true } }.blocks[t.blockId]!!
            assertEquals(dev.rexile.core.ActivityState.Idle, done.statuses[""]?.state)
            assertEquals(dev.rexile.core.ActivityState.Done, done.status?.state)
            assertEquals("All tests passed.", done.status?.message)
            step(dev.rexile.core.ActivityState.Working)
            step(dev.rexile.core.ActivityState.Idle)
            delay(600)
            assertEquals(null, hub.state.value.blocks[t.blockId]?.status)
        } finally {
            t.close()
        }
    }

    /** An agent at work turns its title every second. Away from the screen that costs no update and no request. */
    @Test fun staysQuietInTheBackgroundUntilSomethingMatters() = runBlocking {
        val u = java.net.URI(server)
        val net = BadNetwork(u.host, u.port)
        val phone = HostHub(Host(name = "phone", addresses = listOf(net.url)), Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "phone") }, scope)
        val t = open()
        try {
            phone.start()
            withTimeout(10_000) { phone.state.first { it.blocks[t.blockId]?.process != null } }
            delay(1_000)
            phone.background = true
            var updates = 0
            val count = scope.launch { phone.state.collect { updates++ } }
            delay(200)
            net.reset()
            updates = 0
            t.type("for i in 1 2 3 4 5 6 7 8 9 10; do printf \"\\033]0;Step \$i\\007\"; sleep 0.3; done\n")
            delay(4_500)
            assertEquals(0, updates)
            assertEquals("$net", 0, net.messages)
            // What needs a person comes through at once.
            val alert = scope.async { withTimeout(5_000) { phone.signals.first { it is dev.rexile.core.HubSignal.Status } } }
            delay(100)
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
            assertEquals(t.blockId, (alert.await() as dev.rexile.core.HubSignal.Status).blockId)
            // And everything is up to date again once someone looks.
            phone.background = false
            withTimeout(3_000) { phone.state.first { it.blocks[t.blockId]?.title != null } }
            count.cancel()
        } finally {
            phone.stop(clean = true)
            net.close()
            t.close()
        }
    }

    /** Opt in as for the test below. */
    @Test fun openAppPostsAlertsForPanesOffScreen() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testAlerts") == "true")
        val graph = context.graph
        assumeTrue(graph.store.hosts.value.isEmpty())
        val original = graph.settings.value
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        assertTrue(manager.areNotificationsEnabled())
        val t = open()
        val host = hub.host.copy(addresses = listOf(server))
        val activity = InstrumentationRegistry.getInstrumentation().startActivitySync(
            android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        fun alerts(channel: String) = manager.activeNotifications.any { it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == channel }
        try {
            graph.store.updateSettings { it.copy(notifyActivity = true) }
            graph.store.hosts.update { listOf(host) }
            val observer = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
            withTimeout(10_000) { observer.state.first { it.link == LinkState.Online } }
            assertTrue(graph.foreground.value)
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude\\033\\\\'\n")
            withTimeout(5_000) { while (!alerts(Notifier.WAITING)) delay(50) }
            t.type("printf '\\033]7501;state=done:app=claude:msg=RG9uZQ==\\033\\\\'\n")
            withTimeout(5_000) { while (!alerts(Notifier.DONE)) delay(50) }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() }
            graph.store.hosts.update { emptyList() }
            graph.store.updateSettings { original }
            manager.cancel("${host.id}/${t.blockId}", 0)
            t.close()
        }
    }

    /** Opt in only on an empty test install with notification permission. */
    @Test fun backgroundServicePostsAgentAlert() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testAlerts") == "true")
        val graph = context.graph
        assumeTrue(graph.store.hosts.value.isEmpty())
        val original = graph.settings.value
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        assertTrue(manager.areNotificationsEnabled())
        val t = open()
        val net = java.net.URI(server).let { BadNetwork(it.host, it.port) }
        val host = hub.host.copy(addresses = listOf(net.url))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenOff = InstrumentationRegistry.getArguments().getString("testAlertsScreenOff") == "true"
        val power = context.getSystemService(android.os.PowerManager::class.java)
        fun key(name: String) = instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_$name").close()
        val intent = android.content.Intent(context, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            graph.store.updateSettings { it.copy(keepConnected = true, notifyActivity = true) }
            graph.store.hosts.update { listOf(host) }
            val observer = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
            withTimeout(10_000) { observer.state.first { it.link == LinkState.Online } }
            instrumentation.runOnMainSync { activity.finish() }
            withTimeout(5_000) { while (!ConnectionService.running) delay(50) }
            if (screenOff) {
                key("SLEEP")
                withTimeout(5_000) { while (power.isInteractive) delay(50) }
            }
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
            withTimeout(5_000) {
                while (manager.activeNotifications.none {
                    it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.WAITING
                }) delay(50)
            }
            val alert = manager.activeNotifications.first { it.tag == "${host.id}/${t.blockId}" }.notification
            assertEquals("Claude Code needs you", alert.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
            if (android.os.Build.VERSION.SDK_INT >= 30) assertEquals(Notifier.CONTACT + "Claude Code needs you", alert.shortcutId)
            for (kind in listOf(Notifier.WAITING, Notifier.FAILED, Notifier.DONE, Notifier.MESSAGES)) assertTrue(kind, graph.notifier.popsUp(kind))
            // The agent says the same in a message of its own, which doesn't take the alert's place.
            t.type("printf '\\033]9;Claude is waiting for your input\\007'\n")
            delay(700)
            assertEquals(Notifier.WAITING, manager.activeNotifications.single { it.tag == "${host.id}/${t.blockId}" }.notification.channelId)
            // Approved on the computer, so there's nothing left to tell.
            t.type("printf '\\033]7501;state=working:app=claude\\033\\\\'\n")
            withTimeout(5_000) { while (manager.activeNotifications.any { it.tag == "${host.id}/${t.blockId}" }) delay(50) }
            // A subagent's news isn't the agent's.
            t.type("printf '\\033]7501;state=done:id=sub:app=claude\\033\\\\'\n")
            withTimeout(5_000) { observer.state.first { it.blocks[t.blockId]?.statuses?.containsKey("sub") == true } }
            delay(500)
            assertTrue(manager.activeNotifications.none { it.tag == "${host.id}/${t.blockId}" })
            // The main agent finishes without a message. The service can still fetch its last reply.
            t.type("printf '\\n● All tests passed\\n\\033]7501;state=done:app=claude\\033\\\\'\n")
            withTimeout(7_000) {
                while (manager.activeNotifications.none {
                    it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.DONE
                }) delay(50)
            }
            val done = manager.activeNotifications.single { it.tag == "${host.id}/${t.blockId}" }.notification
            assertEquals("Claude Code is done", done.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
            // Where it was comes last, on a line of its own.
            assertEquals("All tests passed", done.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().lines().first())
            if (screenOff) assertTrue(!power.isInteractive)
            t.type("printf '\\033]7501;state=working:app=claude\\033\\\\'\n")
            withTimeout(5_000) { while (manager.activeNotifications.any { it.tag == "${host.id}/${t.blockId}" }) delay(50) }
            // One that failed says so, and the agent's news outlives what its subagents do next.
            t.type("printf '\\033]7501;state=error:app=claude:msg=T29wcw==\\033\\\\'\n")
            withTimeout(5_000) {
                while (manager.activeNotifications.none { it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.FAILED }) delay(50)
            }
            // While disconnected the server advances to Done. Bootstrap must
            // recover that change even if no further events arrive.
            graph.network.value = false
            net.cut()
            withTimeout(5_000) { observer.state.first { it.link != LinkState.Online } }
            manager.cancel("${host.id}/${t.blockId}", 0)
            t.type("printf '\\033]7501;state=done:app=claude:msg=RG9uZQ==\\033\\\\'\n")
            withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status?.state == dev.rexile.core.ActivityState.Done } }
            delay(1_500)
            assertTrue(observer.state.value.link != LinkState.Online)
            graph.network.value = true
            observer.checkUp()
            withTimeout(10_000) {
                while (manager.activeNotifications.none {
                    it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.DONE
                }) delay(50)
            }
            if (screenOff) assertTrue(!power.isInteractive)
        } finally {
            if (screenOff) key("WAKEUP")
            graph.network.value = true
            instrumentation.runOnMainSync { activity.finish(); ConnectionService.stop(context) }
            graph.store.hosts.update { emptyList() }
            graph.store.updateSettings { original }
            manager.cancel("${host.id}/${t.blockId}", 0)
            net.close()
            t.close()
            delay(300)
        }
    }

    @Test fun reportsProgramStatus() = runBlocking {
        val t = open()
        t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
        val s = withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status != null } }.blocks[t.blockId]!!.status!!
        assertEquals("Allow?", s.message)
        assertNotNull(s.app)
        t.close()
    }

    @Test fun undoesClosesOneByOne() = runBlocking {
        val (sid, first) = hub.newSession("undo")
        made = sid
        hub.ensureAttached(sid)
        val second = hub.newTab(sid)
        val third = hub.newTab(sid)
        suspend fun tabs() = hub.state.value.views[sid]?.tabs.orEmpty().flatMap { it.panes }.map { it.blockId }
        withTimeout(5_000) { while (tabs().size != 3) delay(50) }
        for (b in listOf(second, third)) hub.closeTab(sid, hub.state.value.findBlock(b)!!.second.id)
        withTimeout(5_000) { while (tabs() != listOf(first)) delay(50) }
        assertEquals(HostHub.Reopened(sid, third), hub.undoClose())
        assertEquals(HostHub.Reopened(sid, second), hub.undoClose())
        withTimeout(5_000) { while (tabs().toSet() != setOf(first, second, third)) delay(50) }
    }

    /** A session keeps its ID when it comes back, but no client is attached to it any more. */
    @Test fun showsATerminalWhoseSessionCameBack() = runBlocking {
        val before = open()
        val (sid, block) = before.sessionId to before.blockId
        before.close()
        // At once, after the list has seen it go, and as when another client did both.
        for ((wait, elsewhere) in listOf(false to false, true to false, false to true, true to true)) {
            hub.closeSession(sid)
            if (wait) withTimeout(5_000) { hub.state.first { it.findBlock(block) == null } }
            if (elsewhere) hub.call("client.undo_close") else assertEquals(HostHub.Reopened(sid, block), hub.undoClose())
            withTimeout(5_000) { hub.state.first { it.findBlock(block) != null } }
            val t = TerminalSession(hub, sid, block, { Themes.builtIn[0] }, {}, scope)
            t.setGrid(GridSize(60, 30, 10, 20))
            t.setOwning(true)
            val live = withTimeoutOrNull(8_000) { t.state.first { it == StreamState.Live } }
            assertEquals("Waited $wait, elsewhere $elsewhere: ${t.error.value}", StreamState.Live, live)
            t.close()
        }
    }

    /** The time between a program's report and its removal is the program's. Only its end may shorten it. */
    @Test fun followsProgressReports() = runBlocking {
        val t = open()
        try {
            fun progress() = hub.state.value.blocks[t.blockId]?.status?.progress
            suspend fun shownFor(command: String): Long {
                t.type(command + "\n")
                withTimeout(10_000) { while (progress() != 40) delay(20) }
                val since = System.nanoTime()
                withTimeout(10_000) { while (hub.state.value.blocks[t.blockId]?.status != null) delay(20) }
                return (System.nanoTime() - since) / 1_000_000
            }
            // The shell reports and then starts another program.
            val removed = shownFor("printf '\\033]9;4;1;40\\007'; sleep 2; printf '\\033]9;4;0\\007'")
            // The server says nothing about the progress of a program that dies.
            val killed = shownFor("bash -c 'printf \"\\033]9;4;1;40\\007\"; sleep 2; kill -9 \$\$'")
            android.util.Log.i("COST", "progress removed=${removed}ms killed=${killed}ms")
            assertTrue("Shown for $removed ms of 2000", removed in 1_500..3_500)
            assertTrue("Shown for $killed ms of 2000", killed in 1_500..3_500)
        } finally {
            t.close()
        }
    }

    /** In the background edits wait for someone to look, and only the latest of a kind is kept. */
    @Test fun progressIsCurrentAfterTheBackground() = runBlocking {
        val t = open()
        try {
            suspend fun away(command: String, ms: Long): Int? {
                hub.background = true
                t.type(command + "\n")
                delay(ms)
                hub.background = false
                delay(500)
                return hub.state.value.blocks[t.blockId]?.report?.progress
            }
            assertEquals("Kept for a program that died", null, away("bash -c 'printf \"\\033]9;4;1;30\\007\"; sleep 1; kill -9 \$\$'", 2_000))
            assertEquals("Lost for a program that runs", 40, away("bash -c 'printf \"\\033]9;4;1;40\\007\"; sleep 4; true'", 1_500))
            withTimeout(10_000) { while (hub.state.value.blocks[t.blockId]?.report != null) delay(50) }
        } finally {
            hub.background = false
            t.close()
        }
    }

    /** The server checks the list of actions that it gets, so this finds a schema it can't read. */
    @Test fun offersEveryActionWithItsArguments() = runBlocking {
        val run = InstrumentationRegistry.getInstrumentation()
        lateinit var offer: kotlinx.serialization.json.JsonObject
        lateinit var names: Set<String>
        run.runOnMainSync {
            val c = Controller(context.graph, context, scope)
            offer = Shortcuts.offer(c.actions)
            names = c.actions.map { it.name }.toSet()
        }
        hub.call("client.keymap") { offer.forEach { (k, v) -> put(k, v) } }
        val mine = hub.call("client.inspect") { put("client_id", hub.clientId!!) }["actions"].toString()
        assertTrue(mine.contains("pane.resize") && mine.contains("\"enum\""))
        // Keep the expected action identifiers independent of the implementation.
        val expectedActions = """
            client.window.new client.window.close client.close client.settings client.palette.toggle client.version.copy
            client.debug.copy client.diagnostics client.agents.setup client.url.open client.sidebar.toggle
            client.sidebar.activity.toggle client.config.copy_path client.font.increase client.font.decrease client.font.reset
            client.theme.change client.appearance.switch_mode client.sidebar.filter.focus client.keyboard.show
            client.keyboard.hide session.new session.select session.next session.previous session.rename session.close
            session.undo_close session.refresh session.switch client.host.add client.host.remove client.host.forward_port
            client.host.close_port_forward client.tab.new client.tab.previous client.tab.next client.tab.goto
            client.tab.move.backward client.tab.move.forward client.tab.rename client.tab.close client.tab.close_others
            client.tab.move client.tab.move_to_new_window pane.split.left pane.split.right pane.split.up pane.split.down
            pane.focus_previous pane.focus_next pane.focus.left pane.focus.right pane.focus.up pane.focus.down pane.move.left
            pane.move.right pane.move.up pane.move.down pane.zoom pane.move_to_new_tab pane.close pane.split pane.split.auto
            pane.close_others pane.move_to_tab pane.go_to_directory pane.insert_path pane.copy_id pane.rename pane.balance
            pane.resize pane.float pane.new_floating pane.minimize_floating pane.minimize_all_floating pane.paste pane.copy
            pane.select_all pane.send_key client.prompt.previous client.prompt.next client.scroll.page_up client.scroll.page_down
            client.scroll.lines client.scroll.pages client.scroll.top client.scroll.bottom client.composer.open pane.insert_photo
            pane.insert_file pane.go_to pane.view_activity client.setting.interface.appearance.scheme
            client.setting.interface.appearance.tint client.setting.interface.tab_closing.last_tab
            client.setting.interface.active_panes.active_border client.setting.interface.active_panes.active_border_color
            client.setting.interface.active_panes.active_border_opacity
            client.setting.interface.active_panes.active_border_animation client.setting.interface.splits_focus.autobalance
            client.setting.interface.animation.style client.setting.themes.light.palette client.setting.themes.dark.palette
            client.setting.terminal.typography.font client.setting.terminal.typography.size
            client.setting.terminal.typography.line_height client.setting.terminal.colors.contrast
            client.setting.terminal.colors.palette client.setting.terminal.colors.bold_bright
            client.setting.terminal.cursor.blink client.setting.terminal.cursor.style client.setting.terminal.cursor.force
            client.setting.terminal.cursor.shaders client.setting.terminal.cursor.shader client.setting.terminal.scrolling.smooth
            client.setting.terminal.resizing.smooth client.setting.terminal.titles.prefer_generated
            client.setting.developer.mode.enabled client.setting.keyboard.on_screen.autocorrect
            client.setting.keyboard.on_screen.keep_open client.setting.keyboard.on_screen.open_manually
            client.setting.keyboard.hardware.key_repeat client.setting.keyboard.hardware.repeat_delay
            client.setting.keyboard.hardware.repeat_interval client.setting.keyboard.hardware.repeat_letters
            client.setting.keyboard.key_bar.symbols client.setting.keyboard.key_bar.haptics
        """.trim().split(Regex("\\s+"))
        assertEquals(128, expectedActions.toSet().size)
        assertEquals(emptyList<String>(), expectedActions.filter { it !in names })
    }

    @Test fun mouseSelectsAndImagesArrive() = runBlocking {
        val t = open()
        // Four by four pixels of blue, as a program on the server would send them.
        val blue = android.util.Base64.encodeToString(ByteArray(48) { if (it % 3 == 2) -1 else 0 }, android.util.Base64.NO_WRAP)
        t.type("clear; printf '\\033_Ga=T,f=24,s=4,v=4,c=6,r=3;$blue\\033\\\\'; echo; echo; echo; echo select-me\n")
        waitFor(t, "\nselect-me")
        val term = t.terminal.value!!
        withTimeout(5_000) { while (frame(t).imageChanges == 0) delay(50) }
        val p = term.placements(10, 20).single()
        assertEquals(60f, p.width)
        assertEquals(0xFF0000FF.toInt(), term.image(p.id, p.generation)!!.getPixel(0, 0))
        val s = dev.rexile.data.Settings()
        lateinit var view: dev.rexile.term.TerminalView
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            view = dev.rexile.term.TerminalView(context)
            view.configure(s, Themes.builtIn[0], dev.rexile.term.Fonts.load(context, context.cacheDir, s.font))
            view.attach(t)
            view.layout(0, 0, 900, 1400)
        }
        // The view asked for a size of its own, and a resize ends a selection.
        withTimeout(5_000) { while (frame(t).cols == 60) delay(50) }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(900, 1400, android.graphics.Bitmap.Config.ARGB_8888))
            view.draw(canvas)
            val f = NativeTerminal.Frame()
            term.invalidate()
            term.update(f)
            val y = (0 until f.rows).first { r -> f.cells.get(f.index(0, r)) == 's'.code && f.cells.get(f.index(6, r)) == '-'.code }
            val m = dev.rexile.term.CellMetrics(dev.rexile.term.Fonts.load(context, context.cacheDir, s.font), s.fontSize * context.resources.displayMetrics.scaledDensity, s.lineHeight)
            val density = context.resources.displayMetrics.density
            val scale = minOf(1f, (900 - 2 * (6 * density).toInt()) / (f.cols * m.cellW).toFloat())
            fun send(action: Int, col: Int) {
                val at = android.os.SystemClock.uptimeMillis()
                val prop = arrayOf(android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = android.view.MotionEvent.TOOL_TYPE_MOUSE })
                val place = arrayOf(android.view.MotionEvent.PointerCoords().apply { x = (6 * density).toInt() + (col + 0.5f) * m.cellW * scale; this.y = (y + 0.5f) * m.cellH * scale })
                view.onTouchEvent(android.view.MotionEvent.obtain(at, at, action, 1, prop, place, 0, android.view.MotionEvent.BUTTON_PRIMARY, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0))
            }
            send(android.view.MotionEvent.ACTION_DOWN, 0)
            send(android.view.MotionEvent.ACTION_MOVE, 3)
            send(android.view.MotionEvent.ACTION_MOVE, 5)
            assertEquals("select", term.selectionText())
        }
        t.close()
    }

    /** A picture from the keyboard goes to the server as a file, and its path is typed into the terminal. */
    @Test fun pastedPicturesAreUploaded() = runBlocking {
        val t = open()
        val file = java.io.File(context.cacheDir, "camera").apply { mkdirs() }.resolve("pasted-picture.png")
        file.outputStream().use { android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
        var got = emptyList<android.net.Uri>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = dev.rexile.term.TerminalView(context)
            view.host = object : dev.rexile.term.TerminalView.Host {
                override fun onPasteFiles(uris: List<android.net.Uri>, done: () -> Unit) { got = uris; done() }
            }
            view.attach(t)
            val info = android.view.inputmethod.EditorInfo()
            val input = requireNotNull(view.onCreateInputConnection(info))
            assertTrue(info.contentMimeTypes!!.contains("image/*"))
            assertTrue(input.commitContent(android.view.inputmethod.InputContentInfo(uri, android.content.ClipDescription("picture", arrayOf("image/png"))), 0, null))
        }
        assertEquals(listOf(uri), got)
        dev.rexile.ui.uploadAll(context, hub, t.sessionId, t.blockId, got) {}
        waitFor(t, "pasted-picture")
        t.close()
    }

    @Test fun aSecondViewLeavesTheFirstOneWatching() = runBlocking {
        val t = open()
        var first = 0
        var took = 0
        val a = object : TerminalSession.Watcher { override fun onOutput() { first++ }; override fun onTakeOver() { took++ } }
        val b = object : TerminalSession.Watcher { override fun onOutput() {}; override fun onTakeOver() {} }
        t.watch(a)
        t.watch(b)
        t.unwatch(b)
        assertEquals(1, took)
        t.type("echo still-watching\n")
        waitFor(t, "\nstill-watching")
        assertTrue(first > 0)
        // The size stays while either of them wants it.
        t.hold(a, true)
        t.hold(b, true)
        t.hold(b, false)
        delay(400)
        assertEquals(hub.clientId, hub.state.value.findBlock(t.blockId)?.third?.owner)
        t.hold(a, false)
        withTimeout(5_000) { hub.state.first { it.findBlock(t.blockId)?.third?.owner == null } }
        t.close()
    }

    /** Every state of a terminal, with the screen it had: 0 for none, then 1 for the first one and so on. */
    private inner class States(private val t: TerminalSession) {
        private val screens = ArrayList<NativeTerminal>()
        private val seen = ArrayList<String>()
        private var last: StreamState? = null

        init {
            // Unconfined runs this where the state is set, so that a short one isn't missed.
            scope.launch(Dispatchers.Unconfined) { t.state.collect { add(it) } }
        }

        @Synchronized private fun add(s: StreamState) {
            last = s
            seen += "$s ${screen()}"
        }

        @Synchronized fun screen(): Int {
            val now = t.terminal.value ?: return 0
            if (screens.none { it === now }) screens += now
            return screens.indexOfFirst { it === now } + 1
        }

        /** What has happened since the last time. */
        @Synchronized fun take(what: String): List<String> = seen.toList().also {
            android.util.Log.i("RexileStates", "$what: ${it.joinToString(" > ")}")
            seen.clear()
        }
    }

    private suspend fun relayed(test: suspend (StreamRelay) -> Unit) {
        val u = java.net.URI(server)
        val relay = StreamRelay(u.host, u.port)
        try {
            hub.configure(hub.host.copy(addresses = listOf(relay.url)))
            withTimeout(10_000) { hub.state.first { it.link == LinkState.Online && it.route?.contains("127.0.0.1") == true } }
            test(relay)
            closeTestSession()
        } finally {
            relay.close()
        }
    }

    private suspend fun until(what: String, ms: Long = 8_000, done: () -> Boolean) =
        assertTrue("Never got to: $what", withTimeoutOrNull(ms) { while (!done()) delay(10); true } == true)

    private suspend fun live(t: TerminalSession, ms: Long = 5_000) = withTimeout(ms) { t.state.first { it == StreamState.Live } }

    /** A stream goes on in the middle of its snapshot. There's a connection again, but nothing of it to see yet. */
    @Test fun aSnapshotResumedBeforeItsScreenIsNotLive() = runBlocking {
        // Right after the welcome, and in the middle of the screen.
        for (at in listOf(0L, 200L)) relayed { relay ->
            relay.limit = at
            val (session, block) = hub.newSession("test")
            made = session
            val t = TerminalSession(hub, session, block, { Themes.builtIn[0] }, {}, scope)
            val states = States(t)
            t.setGrid(GridSize(60, 30, 10, 20))
            t.setOwning(true)

            until("the first part") { relay.started.get() == 1 && relay.sent == at }
            relay.cut()
            until("a resume") { relay.resumed.get() == 1 }
            delay(500)
            val without = states.take("resumed at $at without a frame")
            assertTrue("$without", without.none { "Live" in it })
            relay.limit = Long.MAX_VALUE
            live(t)
            assertEquals(listOf("Live 1"), states.take("then the rest"))
            assertEquals(1, relay.started.get())

            // The same with an earlier screen, which a refused resume leaves behind.
            relay.limit = at
            relay.refuse = true
            relay.cut()
            until("a new stream") { relay.started.get() == 2 && relay.sent == at }
            t.type("echo news\n")
            relay.refuse = false
            relay.cut()
            until("a resume") { relay.resumed.get() == 2 }
            delay(500)
            val with = states.take("refused, then resumed at $at with a frame")
            assertTrue("$with", with.none { "Live" in it })
            assertEquals(1, states.screen())
            relay.limit = Long.MAX_VALUE
            live(t)
            waitFor(t, "\nnews")
            assertEquals(listOf("Live 2"), states.take("then the rest"))
            t.close()
        }
    }

    /** A screen that's already there needs no output to be live again, nor the rest of its history. */
    @Test fun aPublishedScreenIsLiveOnceItsStreamGoesOn() = runBlocking {
        relayed { relay ->
            val t = open()
            waitFor(t, "$")
            delay(500)
            val states = States(t)
            val sent = relay.sent
            relay.cut()
            until("a resume") { relay.resumed.get() == 1 }
            live(t, 1_000)
            assertEquals(listOf("Live 1", "Reconnecting 1", "Live 1"), states.take("idle"))
            assertEquals(sent, relay.sent)
            t.type("echo still-here\n")
            waitFor(t, "\nstill-here")

            // A refusal in between brings a new snapshot, and the old screen isn't live meanwhile.
            relay.refuse = true
            relay.limit = 0
            relay.cut()
            until("a new stream") { relay.started.get() == 2 }
            delay(300)
            assertEquals(listOf("Reconnecting 1"), states.take("refused").distinct())
            relay.refuse = false
            relay.limit = Long.MAX_VALUE
            live(t)
            assertEquals(listOf("Live 2"), states.take("then the snapshot"))

            t.type("clear; seq -f 'history %g, long enough to take a while' 1 40000; echo the-end\n")
            waitFor(t, "\nthe-end")
            relay.refuse = true
            relay.limit = 100_000
            relay.cut()
            until("a part of the history") { relay.started.get() == 3 && relay.sent == 100_000L }
            relay.refuse = false
            live(t)
            assertTrue("the-end" in text(t))
            states.take("a long history")
            relay.cut()
            until("a resume") { relay.resumed.get() == 2 }
            live(t, 1_000)
            assertTrue(frame(t).restoring)
            assertEquals(listOf("Reconnecting 3", "Live 3"), states.take("resumed in the history"))
            relay.limit = Long.MAX_VALUE
            until("the rest of the history") { !frame(t).restoring }
            t.type("echo all-there\n")
            waitFor(t, "\nall-there")
            assertEquals(3, relay.started.get())
            assertTrue(states.take("then the rest").isEmpty())
            t.close()
        }
    }

    /** Switching tabs pauses a stream, and what's on screen upon returning is from before. */
    @Test fun aTerminalOutOfSightIsLiveOnlyOnceItsStreamGoesOn() = runBlocking {
        relayed { relay ->
            val t = open()
            waitFor(t, "$")
            delay(500)
            val states = States(t)
            t.stream(false)
            delay(500)
            assertEquals(listOf("Live 1", "Reconnecting 1"), states.take("away"))
            relay.up = false
            t.stream(true)
            delay(700)
            assertTrue(states.take("back without a connection").none { "Live" in it })
            relay.up = true
            live(t)
            assertEquals(listOf("Live 1"), states.take("then with one"))
            assertEquals(1, relay.started.get())

            // Refused on return.
            t.stream(false)
            delay(300)
            relay.refuse = true
            relay.limit = 200
            t.stream(true)
            until("a new stream") { relay.started.get() == 2 && relay.sent == 200L }
            delay(300)
            assertEquals(listOf("Reconnecting 1"), states.take("away, back and refused").distinct())

            // Away again in the middle of that snapshot. It can't be parked, so there's another one.
            t.stream(false)
            delay(300)
            t.stream(true)
            until("another stream") { relay.started.get() == 3 && relay.sent == 200L }
            delay(300)
            val again = states.take("away and back in the middle of a snapshot")
            assertTrue("$again", again.none { "Live" in it })
            relay.refuse = false
            relay.limit = Long.MAX_VALUE
            live(t)
            assertEquals(listOf("Live 2"), states.take("then the snapshot"))
            t.type("echo back-again\n")
            waitFor(t, "\nback-again")
            t.close()
        }
    }

    /** The decoder can be behind the network, and get to the screen of a stream only after its connection has gone. */
    @Test fun aScreenThatComesAfterTheDropWaitsForAConnection() = runBlocking {
        relayed { relay ->
            val t = open()
            waitFor(t, "$")
            val states = States(t)
            relay.refuse = true
            relay.limit = 0
            relay.cut()
            until("a new stream") { relay.started.get() == 2 }
            states.take("a new stream")
            // Publishing a screen takes this lock, so the decoder stays behind for as long as it's held.
            val held = java.util.concurrent.CountDownLatch(1)
            val holder = kotlin.concurrent.thread { synchronized(t) { held.await() } }
            relay.limit = Long.MAX_VALUE
            until("the snapshot") { relay.sent > 200 }
            delay(300)
            relay.up = false
            relay.refuse = false
            relay.cut()
            delay(300)
            held.countDown()
            holder.join()
            until("the new screen") { states.screen() == 2 }
            delay(300)
            states.take("a screen after the drop")
            assertEquals(StreamState.Reconnecting, t.state.value)
            relay.up = true
            live(t)
            assertEquals(listOf("Live 2"), states.take("then a connection"))
            assertEquals(2, relay.started.get())

            // The same when the program has ended. It must not look alive because of its last screen.
            relay.refuse = true
            relay.limit = 0
            relay.cut()
            until("a third stream") { relay.started.get() == 3 }
            val ending = java.util.concurrent.CountDownLatch(1)
            val holding = kotlin.concurrent.thread { synchronized(t) { ending.await() } }
            t.type("exit\n")
            relay.limit = Long.MAX_VALUE
            until("the end of the stream") { relay.ended }
            delay(300)
            ending.countDown()
            holding.join()
            until("the last screen") { states.screen() == 3 }
            delay(300)
            states.take("a screen after the end")
            assertEquals(StreamState.Ended, t.state.value)
            t.close()
        }
    }
}
