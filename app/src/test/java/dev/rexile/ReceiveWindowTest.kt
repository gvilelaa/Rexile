package dev.rexile

import dev.rexile.net.ReceiveWindow
import dev.rexile.net.RoundTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiveWindowTest {
    private val ms = 1_000_000L

    /** Reads [bytes] over a link with this rate and round trip, as far as the window lets the server send. Returns the window. */
    private fun read(bytes: Int, perSecond: Long, tripMs: Long): ReceiveWindow {
        val w = ReceiveWindow(RoundTrip().apply { took(tripMs * ms) }, 0)
        val chunk = 8 * 1024
        // What the server may still send, and grants on their way to it by when they arrive.
        var allowed = ReceiveWindow.START
        val grants = ArrayDeque<Pair<Long, Int>>()
        var now = 0L
        var left = bytes
        while (left > 0) {
            while (grants.isNotEmpty() && grants.first().first <= now) allowed += grants.removeFirst().second
            if (allowed < chunk) {
                now = grants.first().first
                continue
            }
            allowed -= chunk
            left -= chunk
            now += chunk * 1_000_000_000L / perSecond
            val more = w.taken(chunk, now)
            if (more > 0) grants.addLast(now + tripMs * ms to more)
        }
        return w
    }

    @Test fun growsOnAFastNetworkThatIsFarAway() = assertEquals(ReceiveWindow.MAX, read(32 shl 20, 20_000_000, 150).size)

    @Test fun staysSmallWhereItWouldOnlyQueue() = assertEquals(ReceiveWindow.START, read(8 shl 20, 100_000, 150).size)

    @Test fun aSlowReaderGetsNoMore() {
        // Nothing read means nothing granted, whatever time goes by.
        val w = ReceiveWindow(RoundTrip().apply { took(20 * ms) }, 0)
        assertEquals(0, w.taken(1_000, 10_000 * ms))
        assertEquals(0, w.taken(ReceiveWindow.START / 8 * 5 - 1_001, 20_000 * ms))
        // Then exactly as much as was read.
        assertEquals(ReceiveWindow.START / 8 * 5, w.taken(1, 30_000 * ms))
        assertEquals(ReceiveWindow.START, w.size)
    }

    @Test fun aBacklogIsNotAFastNetwork() {
        val w = ReceiveWindow(RoundTrip().apply { took(200 * ms) }, 0)
        // All that was waiting goes at once, and then it trickles at 200 KB a second.
        w.taken(1_000, 800 * ms)
        w.taken(ReceiveWindow.START - 1_000, 801 * ms)
        for (i in 1..100) w.taken(8_000, (801 + 40L * i) * ms)
        assertEquals(ReceiveWindow.START, w.size)
    }

    @Test fun neverAllowsMoreThanItsSize() {
        val w = ReceiveWindow(RoundTrip().apply { took(10 * ms) }, 0)
        var open = ReceiveWindow.START
        repeat(20_000) { i ->
            open -= 1_000
            open += w.taken(1_000, i * 20_000L)
            assertTrue(open in 0..w.size && w.size <= ReceiveWindow.MAX)
        }
    }
}
