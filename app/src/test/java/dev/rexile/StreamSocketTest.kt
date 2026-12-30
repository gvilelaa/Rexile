package dev.rexile

import dev.rexile.net.StreamSocketFactory
import dev.rexile.net.StreamSocketFactory.Streams
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class StreamSocketTest {
    private val threads = Executors.newCachedThreadPool()
    private val released = AtomicInteger()
    private val written = ByteArrayOutputStream()
    private val to = InetSocketAddress.createUnresolved("localhost", 80)

    @After fun tearDown() { threads.shutdownNow() }

    private fun streams() = Streams(ByteArrayInputStream(byteArrayOf(7)), written) { released.incrementAndGet() }
    private fun socket(open: (Int) -> Streams): Socket = StreamSocketFactory(open).createSocket()
    private fun <T> later(work: () -> T): Future<T> = threads.submit(Callable { work() })
    private fun <T> Future<T>.soon(): T = get(5, TimeUnit.SECONDS)
    private fun error(work: () -> Unit) = runCatching(work).exceptionOrNull()

    private fun assertUnusable(s: Socket) {
        assertTrue(s.isClosed)
        assertTrue(error { s.getInputStream() } is SocketException)
        assertTrue(error { s.getOutputStream() } is SocketException)
    }

    @Test fun carriesDataUntilClosedAndReleasesOnce() {
        val s = socket { assertEquals(3_000, it); streams() }
        assertFalse(s.isConnected)
        s.connect(to, 3_000)
        assertTrue(s.isConnected && !s.isClosed)
        assertEquals(7, s.getInputStream().read())
        s.getOutputStream().write(9)
        assertEquals(listOf<Byte>(9), written.toByteArray().toList())
        assertEquals(0, released.get())
        s.close()
        s.close()
        assertEquals(1, released.get())
        assertUnusable(s)
    }

    @Test fun neverOpensOnceClosed() {
        val opened = AtomicInteger()
        val s = socket { opened.incrementAndGet(); streams() }
        s.close()
        assertTrue(error { s.connect(to, 1_000) } is SocketException)
        assertEquals(0, opened.get())
        assertFalse(s.isConnected)
        assertUnusable(s)
    }

    @Test fun releasesAChannelThatOpensAfterTheClose() {
        val opening = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val s = socket {
            opening.countDown()
            assertTrue(answer.await(10, TimeUnit.SECONDS))
            streams()
        }
        val connect = later { error { s.connect(to, 1_000) } }
        assertTrue(opening.await(5, TimeUnit.SECONDS))
        // Neither close may wait for the network.
        listOf(later { s.close() }, later { s.close() }).forEach { it.soon() }
        assertFalse(connect.isDone)
        assertEquals(0, released.get())

        answer.countDown()
        val result = connect.soon()
        assertEquals(1, released.get())
        assertTrue("$result", result is SocketException)
        assertFalse(s.isConnected)
        assertUnusable(s)
        s.close()
        assertEquals(1, released.get())
    }

    @Test fun aFailedOpeningKeepsItsReasonAndReleasesNothing() {
        val reason = IOException("no")
        val s = socket { throw reason }
        assertSame(reason, error { s.connect(to, 1_000) })
        assertFalse(s.isConnected)
        assertTrue(error { s.getInputStream() } is IOException)
        s.close()
        assertUnusable(s)
        assertEquals(0, released.get())
    }

    @Test fun releasesOnceWhoeverComesFirst() {
        repeat(3_000) { round ->
            val opened = AtomicInteger()
            val start = CyclicBarrier(3)
            // The barrier sits at the end of the opening, right before the socket learns about the channel.
            val s = socket { opened.incrementAndGet(); start.await(5, TimeUnit.SECONDS); streams() }
            val connect = later { error { s.connect(to, 1_000) } }
            val closes = List(2) { later { start.await(5, TimeUnit.SECONDS); s.close() } }
            closes.forEach { it.soon() }
            val e = connect.soon()
            assertTrue("$e", e == null || e is SocketException)
            assertEquals(1, opened.get())
            assertEquals("round $round", 1, released.getAndSet(0))
            assertUnusable(s)
        }
    }

    @Test fun twoClosesOfAnOpenSocketReleaseItOnce() {
        repeat(3_000) { round ->
            val s = socket { streams() }
            s.connect(to, 1_000)
            val start = CyclicBarrier(2)
            List(2) { later { start.await(5, TimeUnit.SECONDS); s.close() } }.forEach { it.soon() }
            assertEquals("round $round", 1, released.getAndSet(0))
        }
    }
}
