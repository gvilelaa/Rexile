package dev.rexile

import dev.rexile.core.Carrier
import dev.rexile.core.Event
import dev.rexile.core.HISTORY_LIMIT
import dev.rexile.core.Handshake
import dev.rexile.core.History
import dev.rexile.core.PhoneNetwork
import dev.rexile.core.Return
import dev.rexile.core.RexException
import dev.rexile.core.Trouble
import dev.rexile.core.Way
import dev.rexile.core.historyReport
import dev.rexile.core.span
import dev.rexile.net.SignInRefused
import dev.rexile.net.TailnetBlocked
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {
    private var now = 1_000_000L
    // 2026-12-30 14:00:00 UTC
    private val history = History({ now }, { 1_798_639_200_000L - 1_000_000L + now })
    private val wifi = PhoneNetwork(Carrier.Wifi, false)
    private val timeout = SocketTimeoutException("secret")

    private fun pass(ms: Long) { now += ms }
    private fun events() = history.entries.value.map { it.event }
    private fun report() = historyReport("Rexile test", 1, history.since, history.entries.value, TimeZone.getTimeZone("UTC"))
    private fun lines() = report().lines().drop(3).map { it.substringAfter("  ") }

    private fun online() {
        history.start()
        history.attempt()
        pass(800)
        history.connected(Way.Direct)
    }

    private fun tryAndFail(took: Long, e: Throwable = timeout) {
        history.attempt()
        pass(took)
        history.failed(e)
    }

    @Test fun tellsATripToTheBackgroundInOrder() {
        history.network(wifi)
        online()
        for (b in listOf("a", "b", "c")) { history.wanted(b); pass(400); history.returned(b, resumed = false) }
        pass(60_000)
        history.leave()
        for (b in listOf("a", "b", "c")) history.parked(b)
        pass(20_000)
        history.stop(away = true)
        history.network(null)
        pass(100_000)
        history.back()
        for (b in listOf("a", "b", "c")) history.wanted(b)
        history.network(PhoneNetwork(Carrier.Mobile, vpn = true))
        history.start()
        history.attempt()
        pass(1_500)
        history.connected(Way.Ssh)
        history.returned("a", resumed = true)
        history.unresumed("b", 3)
        pass(500)
        history.returned("b", resumed = false)
        repeat(3) { history.missed("c"); pass(1_000) }
        history.stuck("c", timeout)
        assertEquals(
            """
            Rexile test
            Connection history of host 1 since 2026-12-30 14:00:00, up to 100 events

            2026-12-30 14:00:00  Network in use: Wi-Fi
            2026-12-30 14:00:00  Connected: direct, in 0.8 s
            2026-12-30 14:00:01  Terminal 1 opened: in 0.4 s
            2026-12-30 14:00:01  Terminal 2 opened: in 0.4 s
            2026-12-30 14:00:02  Terminal 3 opened: in 0.4 s
            2026-12-30 14:01:02  In the background
            2026-12-30 14:01:22  Disconnected in the background: connected for 1 min 21 s
            2026-12-30 14:01:22  Network lost
            2026-12-30 14:03:02  Back on screen: away for 2 min
            2026-12-30 14:03:02  Network back: mobile data with a VPN, after 1 min 40 s
            2026-12-30 14:03:03  Connected: SSH, in 1.5 s
            2026-12-30 14:03:03  Terminal 1 resumed: in 1.5 s
            2026-12-30 14:03:04  Terminal 2 reloaded: in 2.0 s, resume refused, the stream was gone (3)
            2026-12-30 14:03:07  Terminal 3 couldn’t connect: 3 tries in 5.0 s, no answer in time
            """.trimIndent(),
            report(),
        )
    }

    @Test fun retriesOfOneOutageAreOneEntry() {
        online()
        pass(720_000)
        history.failed(timeout)
        repeat(4) { tryAndFail(1_000, if (it == 3) ConnectException("10.0.0.7") else timeout); pass(2_000) }
        assertEquals(listOf("Connection lost: connected for 12 min, no answer in time", "Couldn’t connect: 4 tries in 10 s, nothing answered"), lines().drop(1))
        history.dropped("a")
        history.returned("a", resumed = true)
        assertEquals("Terminal 1 resumed: in under 0.1 s after its stream broke", lines().last())
        // What comes after a change of network says something else.
        history.network(wifi)
        repeat(500) { tryAndFail(100) }
        history.attempt()
        history.connected(Way.BuiltIn)
        assertEquals(7, events().size)
        assertEquals(500, (events()[5] as Event.Unreached).tries)
        assertEquals(505, (events()[6] as Event.Connected).tries)
        assertEquals(62_000L, (events()[6] as Event.Connected).tookMs)
    }

    @Test fun hangingUpTellsWhetherThereWasAConnection() {
        online()
        pass(5_000)
        history.stop(away = false)
        history.stop(away = false)
        history.start()
        tryAndFail(1_000)
        history.stop(away = true)
        assertEquals(listOf("Disconnected: connected for 5.0 s", "Couldn’t connect: 1 try in 1.0 s, no answer in time", "Stopped trying in the background"), lines().drop(1))
    }

    @Test fun aTerminalThatKeepsBreakingStaysOneEntry() {
        history.wanted("a")
        history.returned("a", resumed = false)
        repeat(50) {
            pass(1_000)
            repeat(20) { history.dropped("a") }
            pass(200)
            history.returned("a", resumed = true)
            history.returned("a", resumed = true)
        }
        assertEquals(listOf("Terminal 1 opened: in under 0.1 s", "Terminal 1 resumed: 50 times in 58 s, up to 0.2 s each"), lines())
        // Much later it's news.
        pass(600_000)
        history.dropped("a", 1011)
        history.returned("a", resumed = false)
        assertEquals("Terminal 1 reloaded: in under 0.1 s, the server had closed the stream (1011)", lines().last())
        repeat(100) { history.dropped("a"); pass(30_000); history.missed("a"); history.stuck("a", timeout) }
        assertEquals(4, events().size)
        assertEquals(100, (events()[3] as Event.Stuck).tries)
    }

    @Test fun goingFromTabToTabIsNoEvent() {
        history.wanted("a")
        history.returned("a", resumed = false)
        val before = events()
        repeat(3) { history.parked("a"); pass(10_000); history.wanted("a"); history.returned("a", resumed = true) }
        history.parked("a"); pass(300_000); history.wanted("a"); history.unresumed("a"); history.returned("a", resumed = false)
        // The terminal was closed to save memory and opened again.
        history.forget("a"); history.wanted("a"); history.returned("a", resumed = false)
        assertEquals(before, events())
        // A refusal is worth knowing about anyway.
        history.parked("a"); history.wanted("a"); history.unresumed("a", 5); history.returned("a", resumed = false)
        assertEquals(Return.Snapshot(Return.Why.Refused, 5), (events().last() as Event.Returned).how)
        // So is a trip to the background that began on another tab.
        history.parked("a"); history.leave(); pass(5_000); history.back(); history.wanted("a"); history.returned("a", resumed = true)
        assertEquals(Return.Resumed, (events().last() as Event.Returned).how)
    }

    @Test fun theOldestGoFirst() {
        for (i in 1..HISTORY_LIMIT + 30) {
            history.dropped("block $i")
            pass(i.toLong())
            history.returned("block $i", resumed = true)
            assertTrue(history.entries.value.size <= HISTORY_LIMIT)
        }
        val kept = events().map { it as Event.Returned }
        assertEquals(100, HISTORY_LIMIT)
        assertEquals((31..130).toList(), kept.map { it.terminal })
        assertEquals((31L..130L).toList(), kept.map { it.tookMs })
        assertTrue(report().contains("up to 100 events"))
        assertEquals(103, report().lines().size)
        history.clear()
        assertTrue(report().endsWith("No events"))
        history.leave()
        assertEquals(1, events().size)
    }

    @Test fun nothingPersonalGetsIntoTheReport() {
        val bad = "gv@mac.tail1234.ts.net 10.0.0.7 /home/gv token=s3cret\n2026-01-01 00:00:00  Forged: rm -rf ~"
        val errors = listOf(
            IOException(bad), IOException(bad, SignInRefused(bad, IOException(bad))), TailnetBlocked(bad, true), IllegalStateException(bad),
            java.net.UnknownHostException(bad), ConnectException(bad), SocketTimeoutException(bad), javax.net.ssl.SSLHandshakeException(bad),
            RexException(bad, bad, 42), RexException("closed", bad, 1008), RexException("closed", bad, -1), RexException("http", bad, 502),
            RexException("forbidden", bad), RexException("snapshot", bad), Handshake.Rejected(5),
        )
        for (e in errors) {
            history.network(wifi)
            online()
            history.failed(e)
            tryAndFail(100, e)
            history.dropped(bad + e.javaClass)
            history.missed(bad + e.javaClass)
            history.stuck(bad + e.javaClass, e)
            if (e is Handshake.Rejected) history.unresumed(bad + e.javaClass, e.reason)
            history.returned(bad + e.javaClass, resumed = false)
        }
        val safe = Regex("2026-12-30 14:\\d\\d:\\d\\d  (Network in use|Connected|Connection lost|Couldn’t connect|Terminal \\d+ (couldn’t connect|reloaded)): [A-Za-z0-9 .,’()-]+")
        val lines = report().lines().drop(3)
        assertEquals(events().size, lines.size)
        lines.forEach { assertTrue(it, safe.matches(it)) }
        for (word in listOf("gv", "tail1234", "10.0.0", "s3cret", "home", "Forged", "rm -rf")) assertFalse(word, word in report())
    }

    @Test fun aCauseThatLeadsBackToItselfEnds() {
        val a = Exception("a")
        a.initCause(Exception("b", a))
        assertEquals(Trouble(Trouble.Kind.Other), Trouble.of(a))
    }

    @Test fun durationsAreShort() {
        assertEquals(
            listOf("under 0.1 s", "9.9 s", "12 s", "1 min", "3 min 18 s", "2 h 5 min", "1 d 1 h"),
            listOf(0L, 9_900, 12_900, 60_000, 198_000, 7_500_000, 90_000_000).map(::span),
        )
    }
}
