package dev.rexile

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.ProgramStatus
import dev.rexile.core.reconnectDelay
import dev.rexile.core.needsAlertAfter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceTest {
    @Test fun stopsAfterTwoRetriesAndNeverRetriesForbidden() {
        for (background in listOf(true, false)) {
            assertTrue(reconnectDelay(2, false, background)!! > reconnectDelay(1, false, background)!!)
            assertNull(reconnectDelay(3, false, background))
            assertNull(reconnectDelay(1, true, background))
        }
    }

    @Test fun reconnectOnlyReportsNewNotableStatus() {
        val working = ProgramStatus("id", ActivityState.Working, null, null, null, null, null, 1)
        val done = working.copy(state = ActivityState.Done, updatedAt = 2)
        assertEquals(true, done.needsAlertAfter(working))
        assertEquals(false, done.needsAlertAfter(done))
        assertEquals(false, working.needsAlertAfter(null))
        assertEquals(false, done.needsAlertAfter(working.copy(updatedAt = 3)))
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
