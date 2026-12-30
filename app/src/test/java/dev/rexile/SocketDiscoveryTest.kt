package dev.rexile

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSchException
import dev.rexile.net.RemoteDns
import dev.rexile.net.RexState
import dev.rexile.net.StreamSocketFactory
import dev.rexile.net.lookForRex
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class SocketDiscoveryTest {
    /** A search without limits would never end, and neither would the build. */
    @get:Rule val limit: Timeout = Timeout.seconds(30)
    private val threads = Executors.newCachedThreadPool()
    private val path = "/run/user/1000/rex/server.sock"
    private val answer = "you: uid 1000 over unix\nendpoint: unix://$path\npid: 7\n"

    @After fun tearDown() { threads.shutdownNow() }

    /** A command on the server. [run] writes from another thread, as JSch's does, and goes on after [connect]. */
    private inner class Command(private val refusal: JSchException? = null, private val run: Command.() -> Unit = {}) : ChannelExec() {
        lateinit var out: OutputStream
        lateinit var err: OutputStream
        lateinit var running: Future<*>
        var sent = ""
        val released = CountDownLatch(1)

        override fun setOutputStream(out: OutputStream) { this.out = out }
        override fun setErrStream(out: OutputStream) { err = out }
        override fun setCommand(command: String) { sent = command }
        override fun connect(timeout: Int) {
            refusal?.let { throw it }
            running = threads.submit(Callable { run() })
        }
        override fun disconnect() { released.countDown() }

        fun say(text: String) = out.write(text.toByteArray())
        val isReleased get() = released.count == 0L
    }

    private fun discover(c: Command, limitMs: Long = 10_000) = lookForRex(limitMs) { c }?.let { (it.state as RexState.Running).socket }
    private fun failure(work: () -> Unit): Throwable = runCatching(work).exceptionOrNull() ?: throw AssertionError("It went through")
    private fun <T> Future<T>.soon(): T = get(5, TimeUnit.SECONDS)

    private fun assertReadable(e: Throwable) {
        assertTrue("$e", e.javaClass == IOException::class.java)
        assertFalse("${e.message}", "secret" in e.message!!)
        assertTrue("${e.message}", "ssh://you@host" in e.message!!)
    }

    @Test fun findsTheAnswerAmongLoginMessagesInAnyPieces() {
        for (size in listOf(1, 7, 1_000)) {
            val c = Command {
                ("Welcome to the server\r\n\u001B[1m字\u001B[0m see unix:///motd\n" + answer).toByteArray().toList().chunked(size).forEach { out.write(it.toByteArray()) }
                out.close()
            }
            assertEquals(path, discover(c))
            assertTrue(c.isReleased)
        }
    }

    @Test fun typedPathsCantLeaveTheirQuotesInFish() {
        for (typed in listOf("/';id;'", "/a\\b", "/a;id", "/\$(id)", "/`id`", "/a b", "/a\nb", "/a!b", "relative")) {
            var opened = false
            val e = failure { lookForRex(typed = typed) { opened = true; Command() } }
            assertEquals(typed, IOException::class.java, e.javaClass)
            assertFalse(typed, opened)
        }
        val c = Command { say("rexile-path: Nothing\n$answer"); out.close() }
        assertEquals(path, (lookForRex(typed = path) { c }!!.state as RexState.Running).socket)
        assertTrue(c.sent, c.sent.startsWith("sh -lc 't='\\''$path'\\''; "))
        // Fish reads \\ and \' inside single quotes, so the script that sh gets has no backslash at all.
        assertFalse(c.sent, '\\' in c.sent.removePrefix("sh -lc ").replace("'\\''", ""))
    }

    @Test fun theAnswerIsEnoughWhenSomethingKeepsTheOutputOpen() {
        // As when a profile leaves an agent running in the background.
        val c = Command { say(answer) }
        assertEquals(path, discover(c, limitMs = 60_000))
        assertTrue(c.isReleased)
    }

    @Test fun halfAPathIsNoAnswer() {
        val c = Command { say("endpoint: unix:///run/us"); out.close() }
        assertNull(discover(c))
        assertTrue(c.isReleased)
    }

    @Test fun silenceEndsInTime() {
        val c = Command { say("secret") }
        val at = System.nanoTime()
        assertReadable(failure { discover(c, limitMs = 300) })
        val ms = (System.nanoTime() - at) / 1_000_000
        assertTrue("$ms ms", ms in 290..3_000)
        assertTrue(c.isReleased)
    }

    @Test fun aSlowDripEndsInTimeToo() {
        val c = Command { while (!released.await(20, TimeUnit.MILLISECONDS)) say("secret\n") }
        val at = System.nanoTime()
        assertReadable(failure { discover(c, limitMs = 300) })
        assertTrue(System.nanoTime() - at < 3_000_000_000)
        assertTrue(c.isReleased)
    }

    @Test fun endlessOutputStopsAtTheLimitAndFreesTheSession() {
        val taken = AtomicLong()
        for (text in listOf("secret\n".repeat(1_000), "secret".repeat(1_000))) {
            taken.set(0)
            val c = Command { while (true) { say(text); taken.addAndGet(text.length.toLong()) } }
            assertReadable(failure { discover(c, limitMs = 60_000) })
            assertTrue(c.isReleased)
            // The thread that reads for the whole session must not stay stuck in a full pipe.
            assertTrue(runCatching { c.running.soon() }.exceptionOrNull()?.cause is IOException)
            assertTrue("$taken bytes", taken.get() < 256 * 1024)
        }
    }

    @Test fun errorsTakeNoMemory() {
        val c = Command {
            val chunk = ByteArray(64 * 1024)
            repeat(16 * 1024) { err.write(chunk) }
            say(answer)
            out.close()
        }
        assertEquals(path, discover(c, limitMs = 60_000))
        assertTrue(c.isReleased)
    }

    @Test fun aRefusedCommandReleasesItsChannel() {
        val c = Command(JSchException("channel is not opened."))
        assertReadable(failure { discover(c) })
        assertTrue(c.isReleased)
    }

    @Test fun aDroppedSessionSaysSo() {
        val dropped = "The SSH connection dropped."
        assertEquals(dropped, failure { lookForRex { null } }.message)
        assertEquals(dropped, failure { lookForRex { throw JSchException("session is down") } }.message)
    }

    @Test fun endsAtOnceWhenTheSessionCloses() {
        val said = CountDownLatch(1)
        val c = Command { say("Welcome\n"); said.countDown() }
        val result = threads.submit(Callable { discover(c, limitMs = 60_000) })
        assertTrue(said.await(5, TimeUnit.SECONDS))
        assertFalse(result.isDone)
        // What JSch does to each channel when the login is closed.
        c.out.close()
        assertNull(result.soon())
        assertTrue(c.isReleased)
    }

    /** OkHttp reports anything but an IOException and then throws it again, which on Android ends the app. */
    @Test fun aRefusedCommandNeverEscapesFromOkHttp() {
        val escaped = CompletableFuture<Throwable?>()
        val calls = object : ThreadPoolExecutor(0, 4, 1, TimeUnit.SECONDS, SynchronousQueue()) {
            override fun afterExecute(r: Runnable, t: Throwable?) { escaped.complete(t) }
        }
        val http = OkHttpClient.Builder().dispatcher(Dispatcher(calls)).dns(RemoteDns)
            .socketFactory(StreamSocketFactory { discover(Command(JSchException("channel is not opened."))); throw AssertionError() }).build()
        val reported = CompletableFuture<IOException>()
        http.newCall(Request.Builder().url("http://localhost/").build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { reported.complete(e) }
            override fun onResponse(call: Call, response: Response) = response.close()
        })
        assertReadable(reported.soon())
        assertNull(escaped.soon())
        calls.shutdown()
    }
}
