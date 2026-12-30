package dev.rexile

import com.jcraft.jsch.ChannelExec
import dev.rexile.net.Look
import dev.rexile.net.PathState
import dev.rexile.net.RexLogin
import dev.rexile.net.RexStarts
import dev.rexile.net.RexState
import dev.rexile.net.StartAnswer
import dev.rexile.net.StartQuestion
import dev.rexile.net.lookForRex
import dev.rexile.net.rexState
import dev.rexile.net.startRex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class RexStartsTest {
    @get:Rule val limit: Timeout = Timeout.seconds(30)
    @get:Rule val folder = TemporaryFolder()

    // ---- What a login finds ----

    private val path = "/run/user/1000/rex/server.sock"
    private val stopped = "Error: no Rex server is running at $path, and autostart is disabled"

    @Test fun onlyAPlainNoMeansStopped() {
        assertEquals(RexState.Stopped(path), rexState("4", ".", null, stopped))
        assertEquals(RexState.Stopped(path, staysOn = false), rexState("4", ".l", null, stopped))
        // A socket that nobody listens on is still there after a crash.
        assertEquals(RexState.Stopped(path), rexState("4", ".", path, stopped))
        for ((code, said) in listOf(
            "4" to "Error: connecting to Rex server unix://$path timed out after 10s; increase --timeout: context deadline exceeded",
            "1" to stopped, "2" to "Error: unknown flag: --autostart", "4" to "", "127" to "",
        )) {
            assertTrue(said, rexState(code, ".", null, said) is RexState.Unclear)
            // Better than nothing, as it was before.
            assertEquals(RexState.Running(path), rexState(code, ".", path, said))
        }
    }

    @Test fun aServerThatIsNotForStartingIsLeftAlone() {
        assertEquals(RexState.Reserved("/run/rex/server.sock"), rexState("4", ".", path, "Error: REX_SERVER: no Rex server is running at /run/rex/server.sock, and autostart is disabled"))
        assertEquals(RexState.Reserved(path), rexState("4", ".m", null, stopped))
        val refused = "Error: connecting to Rex server unix://$path: connecting to API control: failed to WebSocket dial: failed to send handshake request: Get \"http://rex/api/control\": dial unix $path: connect: permission denied"
        assertEquals(RexState.Denied(path), rexState("4", ".", path, refused))
        assertEquals(RexState.Denied("/usr/local/bin/rex", program = true), rexState("exec", ".", null, "/usr/local/bin/rex"))
        assertEquals(RexState.Missing, rexState("none", ".", null, ""))
        assertEquals("A server whose rex isn’t on the PATH", RexState.Running(path), rexState("none", ".", path, ""))
    }

    /** Runs a command in the shell of this computer, with nothing on its PATH but what the test put there. */
    private inner class Shell(private val home: File) : ChannelExec() {
        private lateinit var out: OutputStream
        private lateinit var command: String
        override fun setCommand(command: String) { this.command = command }
        override fun setOutputStream(out: OutputStream) { this.out = out }
        override fun setErrStream(out: OutputStream) {}
        override fun connect(timeout: Int) {
            val p = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true).also { it.environment().apply { clear(); put("HOME", home.path) } }.start()
            Thread { p.inputStream.copyTo(out); out.close() }.start()
        }
        override fun disconnect() {}
    }

    private fun home(): File {
        // The script looks there too, and must never reach a real one from here.
        assumeTrue(listOf("/opt/homebrew/bin/rex", "/usr/local/bin/rex").none { File(it).exists() })
        val home = folder.newFolder()
        val bin = File(home, "bin").apply { mkdir() }
        for (tool in listOf("sh", "cat", "dirname", "grep", "head")) {
            val at = listOf("/usr/bin/$tool", "/bin/$tool").first { File(it).exists() }
            Files.createSymbolicLink(File(bin, tool).toPath(), File(at).toPath())
        }
        program(File(bin, "id"), "echo 4294967")
        File(home, ".profile").writeText("echo Welcome\nPATH='$bin'\n")
        return home
    }

    private fun program(at: File, text: String) = at.run { parentFile!!.mkdirs(); writeText("#!/bin/sh\n$text\n"); setExecutable(true) }
    private fun look(home: File, typed: String? = null): Look = lookForRex(typed = typed) { Shell(home) }!!

    @Test fun theCommandTellsTheCasesApartAndStartsNothing() {
        val home = home()
        val log = File(home, "log")
        assertEquals(RexState.Missing, look(home).state)
        val local = File(home, ".local/bin/rex")
        program(local, "echo \"$*\" >> '$log'\necho 'warning: old config' >&2\necho '$stopped' >&2\nexit 4")
        local.setExecutable(false)
        assertEquals(RexState.Denied(local.path, program = true), look(home).state)
        local.setExecutable(true)
        assertEquals(path, (look(home).state as RexState.Stopped).socket)
        assertEquals("--autostart=false whoami", log.readText().trim())
        // The first rex knows of no server, but the next one does.
        program(File(home, "bin/rex"), "echo '$stopped' >&2; exit 4")
        program(local, "echo 'endpoint: unix:///tmp/other.sock'")
        assertEquals(RexState.Running("/tmp/other.sock"), look(home).state)
        program(local, "echo 'Error: unknown flag: --autostart' >&2; exit 2")
        File(home, "bin/rex").delete()
        assertEquals(RexState.Unclear("Error: unknown flag: --autostart"), look(home).state)
        File(home, ".profile").appendText("export REX_AUTOSTART=0\n")
        program(local, "echo '$stopped' >&2; exit 4")
        assertEquals(RexState.Reserved(path), look(home).state)
    }

    @Test fun theCommandLooksAtATypedPathWithoutChangingIt() {
        val home = home()
        fun at(path: String) = look(home, path).typed
        assertEquals(PathState.Nothing, at("$home/no/such/server.sock"))
        // Quotes and spaces would reach the login shell, which can be fish, so such paths are refused before it runs.
        File(home, "it's here").mkdir()
        assertThrows(IOException::class.java) { at("$home/it's here/server.sock") }
        val odd = File(home, "its-here").apply { mkdir() }
        assertEquals(PathState.Nothing, at("$odd/server.sock"))
        File(odd, "file").writeText("")
        assertEquals(PathState.Other, at("$odd/file"))
        odd.setExecutable(false)
        assertEquals(PathState.Denied, at("$odd/server.sock"))
        odd.setExecutable(true)
    }

    @Test fun theStartCommandSaysHowItWent() {
        val home = home()
        val log = File(home, "log")
        program(File(home, "bin/rex"), "echo \"$*\" >> '$log'\necho 'Rex server running'")
        assertEquals("", startRex(10_000) { Shell(home) })
        assertEquals("server start", log.readText().trim())
        program(File(home, "bin/rex"), "echo 'Error: the disk is full' >&2; exit 1")
        assertEquals("the disk is full", startRex(10_000) { Shell(home) })
        program(File(home, "bin/rex"), "exit 3")
        assertEquals("exit status 3", startRex(10_000) { Shell(home) })
    }

    // ---- Who gets to start it ----

    private inner class Server(private val comesUp: Boolean = true, private val takesMs: Long = 0, private val fails: String = "") : RexLogin {
        val starts = AtomicInteger()
        @Volatile var up = false
        @Volatile var drops = false
        override suspend fun look() = if (up) RexState.Running(path) else RexState.Stopped(path)
        override suspend fun start(limitMs: Long): String {
            starts.incrementAndGet()
            if (drops) throw IOException("dropped")
            // As a real command does when it's interrupted.
            try { delay(takesMs) } catch (e: CancellationException) { throw IOException("interrupted") }
            up = comesUp
            return fails
        }
    }

    @Volatile private var there = true
    private var kept = 0
    private val rex = RexStarts(limitMs = 600, pollMs = 10) { there }

    private fun CoroutineScope.connect(s: Server, always: Boolean = false, key: String = "studio"): Deferred<Result<RexState>> = async(Dispatchers.Default) {
        runCatching { rex.start(key, RexState.Stopped(path), "Studio", "you@studio", always, { kept++ }, s) }
    }
    private suspend fun question(): StartQuestion = withTimeout(5_000) { rex.questions.first { it.isNotEmpty() } }.first()
    private fun Result<*>.reason() = exceptionOrNull()!!.message!!

    @Test fun startsOnceSomeoneAgrees() = runBlocking {
        val s = Server()
        val a = connect(s)
        val q = question()
        assertEquals("Studio" to "you@studio", q.host to q.login)
        assertEquals("Nothing happens before the answer", 0, s.starts.get())
        q.answer.complete(StartAnswer.Once)
        assertEquals(RexState.Running(path), a.await().getOrThrow())
        assertEquals(1, s.starts.get())
        assertEquals(0, kept)
        assertTrue(rex.questions.value.isEmpty())
    }

    @Test fun manyConnectionsShareOneQuestionAndOneStart() = runBlocking {
        val s = Server(takesMs = 100)
        val all = List(8) { connect(s) }
        val q = question()
        delay(100)
        assertEquals(1, rex.questions.value.size)
        q.answer.complete(StartAnswer.Always)
        all.awaitAll().forEach { assertEquals(RexState.Running(path), it.getOrThrow()) }
        assertEquals(1, s.starts.get())
        assertEquals(1, kept)
    }

    @Test fun aNoCountsForAllUntilSomeoneTriesAgain() = runBlocking {
        val s = Server()
        val all = List(8) { connect(s) }
        question().answer.complete(StartAnswer.No)
        all.awaitAll().forEach { assertEquals(RexStarts.STOPPED, it.reason()) }
        // What the hub does by itself afterwards, over and over.
        repeat(3) { assertEquals(RexStarts.STOPPED, connect(s).await().reason()) }
        assertEquals(0, s.starts.get())
        rex.tryAgain("studio")
        val again = connect(s)
        question().answer.complete(StartAnswer.Once)
        assertTrue(again.await().isSuccess)
        assertEquals(1, s.starts.get())
    }

    @Test fun nothingIsAskedOrStartedWithNobodyThere() = runBlocking {
        there = false
        val s = Server()
        for (always in listOf(true, false)) assertEquals(RexStarts.STOPPED, connect(s, always).await().reason())
        assertEquals(0, s.starts.get())
        // It wasn't a no, so coming back is enough.
        there = true
        assertTrue(connect(s, always = true).await().isSuccess)
        assertEquals(1, s.starts.get())
    }

    @Test fun aServerThatKeepsEndingIsNotStartedUnasked() = runBlocking {
        val s = Server()
        assertTrue(connect(s, always = true).await().isSuccess)
        rex.runs("studio")
        s.up = false
        val again = connect(s, always = true)
        question().answer.complete(StartAnswer.No)
        assertEquals(RexStarts.STOPPED, again.await().reason())
        assertEquals(1, s.starts.get())
    }

    @Test fun aStartThatFailsOrTakesTooLongIsNotRepeated() = runBlocking {
        for ((s, text) in listOf(Server(comesUp = false) to "doesn’t answer yet", Server(comesUp = false, fails = "the disk is full") to "It said: the disk is full")) {
            val key = text
            val all = List(3) { connect(s, key = key) }
            question().answer.complete(StartAnswer.Once)
            all.awaitAll().forEach { assertTrue(it.reason(), text in it.reason()) }
            assertTrue(text in connect(s, always = true, key = key).await().reason())
            assertEquals(1, s.starts.get())
            // It came up late, or someone else started it.
            rex.runs(key)
        }
    }

    @Test fun aLostLoginLeavesTheStartToTheNextOne() = runBlocking {
        val s = Server().apply { drops = true }
        val a = connect(s)
        question().answer.complete(StartAnswer.Once)
        assertEquals("dropped", a.await().reason())
        assertTrue(rex.questions.value.isEmpty())
        // The command may have arrived. The next login waits for it instead of asking or sending it again.
        val b = connect(s)
        delay(50)
        assertTrue(rex.questions.value.isEmpty())
        s.up = true
        assertTrue(b.await().isSuccess)
        assertEquals(1, s.starts.get())
    }

    @Test fun someoneCanStopWaiting() = runBlocking {
        val s = Server(takesMs = 400)
        val a = connect(s)
        val q = question()
        q.answer.complete(StartAnswer.Once)
        delay(50)
        q.stopped.complete(Unit)
        assertTrue("stopped waiting" in a.await().reason())
        assertTrue(rex.questions.value.isEmpty())
        assertTrue("stopped waiting" in connect(s).await().reason())
        assertEquals(1, s.starts.get())
    }

    @Test fun aConnectionThatEndsTakesItsQuestionWithIt() = runBlocking {
        val s = Server()
        val a = connect(s)
        question()
        val b = connect(s)
        a.cancelAndJoin()
        // The one that waited asks for itself.
        val q = question()
        assertFalse(q.answer.isCompleted)
        q.answer.complete(StartAnswer.Once)
        assertTrue(b.await().isSuccess)
        assertEquals(1, s.starts.get())
        assertNull(rex.questions.value.firstOrNull())
    }
}
