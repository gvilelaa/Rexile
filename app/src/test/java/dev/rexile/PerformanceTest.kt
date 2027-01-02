package dev.rexile

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockEdit
import dev.rexile.core.BlockInfo
import dev.rexile.core.HostState
import dev.rexile.core.LinkState
import dev.rexile.core.Pane
import dev.rexile.core.ProgramStatus
import dev.rexile.core.Rect4
import dev.rexile.core.SessionView
import dev.rexile.core.TERMINAL
import dev.rexile.core.Tab
import dev.rexile.core.needsAlertAfter
import dev.rexile.core.patience
import dev.rexile.core.reconnectDelay
import dev.rexile.core.sameTitle
import dev.rexile.core.sameWithin
import dev.rexile.net.Pipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceTest {
    @Test fun batchMatchesSequentialEditsWithoutChangingEarlierSnapshots() {
        val state = HostState(blocks = (0 until 512).associate { "$it" to BlockInfo(title = "p$it", unread = true) })
        val title: BlockEdit = { it.copy(title = it.title.orEmpty() + "!") }
        val read: BlockEdit = { it.copy(unread = false, pwd = it.title) }
        val changes = (1..512).associate { "$it" to listOf(title, read) }
        val expected = changes.entries.fold(state) { s, (id, edits) ->
            val next = edits.fold(s.blocks[id] ?: BlockInfo()) { b, f -> f(b) }
            s.copy(blocks = s.blocks + (id to next))
        }
        val actual = state.edited(changes)
        assertEquals(expected, actual)
        assertEquals(expected.blocks.keys.toList(), actual.blocks.keys.toList())
        assertTrue(state.blocks.values.all { it.unread })
        assertTrue(actual.blocks["0"] === state.blocks["0"])
        assertTrue(actual === actual.edited(mapOf("1" to listOf(read))))
        assertTrue(state === state.edited(emptyMap()))
        assertTrue("512" !in state.edited(changes, existingOnly = true).blocks)
    }

    @Test fun aSessionOnlyHearsOfItsOwnBlocks() {
        fun view(id: String, vararg blocks: String) = SessionView(id, id, 1, "t$id", listOf(Tab("t$id", "", blocks.first(), null, blocks.map { Pane(it, "", TERMINAL, null, Rect4.Full, "l", floating = false, minimized = false) })))
        val state = HostState(
            link = LinkState.Online, order = listOf("a", "b"), views = mapOf("a" to view("a", "1", "2"), "b" to view("b", "3")),
            blocks = listOf("1", "2", "3", "new").associateWith { BlockInfo(title = it) },
        )
        fun changed(id: String) = state.edited(mapOf(id to listOf<BlockEdit> { it.copy(title = "other") }))
        fun same(next: HostState) = state.sameWithin("a", "1", next)
        assertTrue(same(state) && same(changed("3")))
        assertTrue(!same(changed("1")) && !same(changed("2")))
        // A pane that isn't in the layout yet.
        assertTrue(!state.sameWithin("a", "new", changed("new")))
        assertTrue(!same(state.copy(link = LinkState.Reconnecting)) && !same(state.copy(connectedAt = 5)))
        assertTrue(!same(state.copy(views = state.views + ("b" to view("b", "3", "4")))))
    }

    @Test fun retriesFurtherApartAndNeverWhenRefused() {
        for (background in listOf(true, false)) {
            val waits = (1..20).map { reconnectDelay(it, false, background)!! }
            assertEquals(waits.sorted(), waits)
            assertTrue(waits.first() <= 1_000 && waits.last() <= 15 * 60_000)
            assertNull(reconnectDelay(1, true, background))
        }
        // Away from the screen an unreachable server costs far less.
        assertTrue(reconnectDelay(20, false, true)!! >= 10 * reconnectDelay(20, false, false)!!)
    }

    @Test fun waitsLongerOnSlowNetworks() {
        assertEquals(10_000, patience(20, 0, hurry = false))
        assertEquals(20_000, patience(2_000, 0, hurry = false))
        assertTrue(patience(20, 0, hurry = true) < patience(20, 0, hurry = false))
        // A long paste over a slow link isn't a dead connection.
        assertTrue(patience(20, 500_000, hurry = false) >= 60_000)
    }

    @Test fun aTurningMarkIsNoNewTitle() {
        assertTrue(sameTitle("⠂ Fix the build", "⠐ Fix the build"))
        assertTrue(sameTitle("✳ Fix the build", "⠐ Fix the build"))
        assertTrue(!sameTitle("⠂ Fix the build", "⠂ Run the tests"))
        assertTrue(!sameTitle("1 file", "2 files"))
        assertTrue(!sameTitle(null, "a"))
    }

    @Test fun pipeCarriesEverythingInOrder() {
        val pipe = Pipe(1_000)
        val data = ByteArray(300_000) { (it * 7).toByte() }
        val writer = kotlin.concurrent.thread {
            var at = 0
            while (at < data.size) { val n = minOf(777, data.size - at); pipe.output.write(data, at, n); at += n }
            pipe.output.close()
        }
        assertTrue(data.contentEquals(pipe.input.readBytes()))
        writer.join()
        // A reader that leaves lets a blocked writer go.
        val full = Pipe(10)
        val stuck = kotlin.concurrent.thread { runCatching { full.output.write(ByteArray(100)) } }
        full.input.close()
        stuck.join(2_000)
        assertTrue(!stuck.isAlive)
    }

    @Test(timeout = 3_000) fun singleBytesArriveImmediatelyAndClosingUnblocksReaders() {
        val pipe = Pipe(8)
        pipe.output.write(255)
        assertEquals(255, pipe.input.read())
        val read = java.util.concurrent.FutureTask { runCatching { pipe.input.read() }.exceptionOrNull() }
        kotlin.concurrent.thread { read.run() }
        pipe.input.close()
        assertTrue(read.get() is java.io.IOException)
    }

    @Test fun reconnectOnlyReportsNewNotableStatus() {
        val working = ProgramStatus("id", ActivityState.Working, null, null, null, null, null, 1)
        val done = working.copy(state = ActivityState.Done, updatedAt = 2)
        assertEquals(true, done.needsAlertAfter(working))
        assertEquals(false, done.needsAlertAfter(done))
        assertEquals(false, working.needsAlertAfter(null))
        assertEquals(false, done.needsAlertAfter(working.copy(updatedAt = 3)))
    }

    @Test fun subagentsDontSpeakForTheirAgent() {
        val agent = ProgramStatus("", ActivityState.Working, null, null, null, null, null, 1)
        val sub = agent.copy(id = "sub", state = ActivityState.Done, updatedAt = 2)
        assertEquals(agent, BlockInfo(statuses = listOf(agent, sub).associateBy { it.id }).main)
        assertEquals(sub, BlockInfo(statuses = mapOf("sub" to sub)).main)
    }

    @Test fun statusRecomputedOnCopyAndTiesUseLatestUpdate() {
        val one = ProgramStatus("a", ActivityState.Blocked, null, null, null, null, null, 1)
        val two = one.copy(id = "b", updatedAt = 2)
        val working = two.copy(id = "c", state = ActivityState.Working, updatedAt = 3)
        val info = BlockInfo(statuses = listOf(one, two, working).associateBy { it.id })
        assertEquals(two, info.status)
        assertEquals(one, info.copy(statuses = info.statuses - "b").status)
        assertNull(info.copy(statuses = emptyMap()).status)
    }
}
