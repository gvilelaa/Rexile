package dev.rexile

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rexile.core.GridSize
import dev.rexile.core.LinkState
import dev.rexile.core.newSession
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.core.leaves
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import java.net.URI
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.add
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What counts as live while a stream drops and resumes. */
@RunWith(AndroidJUnit4::class)
class LiveStreamTest : LiveServer() {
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
            Log.i("RexileStates", "$what: ${it.joinToString(" > ")}")
            seen.clear()
        }
    }

    private suspend fun relayed(test: suspend (StreamRelay) -> Unit) {
        val u = URI(server)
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
            val held = CountDownLatch(1)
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
            val ending = CountDownLatch(1)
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
