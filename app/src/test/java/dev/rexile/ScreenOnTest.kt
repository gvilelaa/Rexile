package dev.rexile

import dev.rexile.core.*
import dev.rexile.data.Settings
import dev.rexile.ui.Attention
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenOnTest {
    private fun status(state: ActivityState, inferred: Boolean = false) = ProgramStatus("", state, null, null, null, null, null, 0, inferred)

    @Test fun onlyWorkInProgressCounts() {
        fun reported(s: ActivityState) = BlockInfo(statuses = mapOf("" to status(s))).working
        assertTrue(reported(ActivityState.Working))
        for (s in ActivityState.entries - ActivityState.Working) assertFalse(s.name, reported(s))

        assertTrue(BlockInfo(observed = status(ActivityState.Working, inferred = true)).working)
        assertFalse(BlockInfo(observed = status(ActivityState.Blocked, inferred = true)).working)
        assertFalse(BlockInfo(observed = status(ActivityState.Done, inferred = true)).working)

        assertTrue(BlockInfo(report = ProgressReport(ActivityState.Working, 40)).working)
        assertTrue(BlockInfo(report = ProgressReport(ActivityState.Working, null)).working)
        assertFalse(BlockInfo(report = ProgressReport(ActivityState.Working, 40, paused = true)).working)
        assertFalse(BlockInfo(report = ProgressReport(ActivityState.Error, 40)).working)

        assertFalse(BlockInfo().working)
        assertFalse(BlockInfo(statuses = mapOf("" to status(ActivityState.Working)), exited = true).working)
        // An agent that asks something, while its helpers go on.
        assertFalse(BlockInfo(statuses = mapOf("" to status(ActivityState.Blocked), "sub" to status(ActivityState.Working))).working)
    }

    @Test fun offUnlessChosen() = assertFalse(Settings().keepScreenOn)

    @Test fun theLimitCountsFromTheLastTouch() = runTest {
        val attention = Attention { currentTime }
        val calls = mutableListOf<Pair<Long, Boolean>>()
        val held = launch { attention.hold(1_000) { calls += currentTime to it } }
        runCurrent()
        assertEquals(listOf(0L to true), calls)

        advanceTimeBy(700)
        repeat(50) { attention.here() }
        advanceTimeBy(900)
        assertTrue("Still held at $currentTime", calls.all { it.second })
        // Many touches cost one more look at the clock, when the first timer ran out.
        assertEquals(listOf(0L to true, 1_000L to true), calls)

        advanceTimeBy(5_000)
        assertEquals(1_700L to false, calls.last())
        val before = calls.size
        advanceTimeBy(60_000)
        assertEquals("Nothing runs once the limit has passed", before, calls.size)

        attention.here()
        runCurrent()
        assertEquals(currentTime to true, calls.last())
        held.cancel()
        runCurrent()
        assertEquals(currentTime to false, calls.last())
    }

    /** Work that starts long after the last touch doesn't get the screen, as nobody may be there. */
    @Test fun workThatStartsLaterDoesNotStartTheLimitAgain() = runTest {
        val attention = Attention { currentTime }
        advanceTimeBy(1_500)
        val calls = mutableListOf<Boolean>()
        val held = launch { attention.hold(1_000) { calls += it } }
        runCurrent()
        assertEquals(listOf(false), calls)
        held.cancel()
    }
}
