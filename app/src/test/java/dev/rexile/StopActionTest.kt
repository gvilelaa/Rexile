package dev.rexile

import dev.rexile.core.*
import dev.rexile.ui.stopOf
import org.junit.Assert.*
import org.junit.Test

class StopActionTest {
    @Test fun stopIsOnlyForAnAgentReportingWork() {
        val status = ProgramStatus("", ActivityState.Working, null, "codex", null, null, null, 321)
        val info = BlockInfo(process = ProcessInfo("codex", "/bin/codex", "codex", null, null))
        fun shown(s: ProgramStatus) = stopOf(info.copy(statuses = mapOf("" to s)), ServerOs.Linux)
        assertEquals("stop", shown(status)?.note)
        assertNull(shown(status.copy(state = ActivityState.Blocked)))
        assertNull(shown(status.copy(kind = "auth")))
        assertNull(stopOf(info.copy(observed = status.copy(inferred = true)), ServerOs.Linux))
        assertNull(stopOf(info.copy(statuses = mapOf("" to status), exited = true), ServerOs.Linux))
    }
}
