package dev.rexile

import dev.rexile.core.*
import dev.rexile.ui.TabRow
import org.junit.Assert.assertEquals
import org.junit.Test

class TabRowTest {
    private fun pane(id: String) = Pane(id, "", TERMINAL, null, Rect4.Full, "l", floating = false, minimized = false)
    private fun shell(name: String, status: ProgramStatus? = null) = BlockInfo(process = ProcessInfo(name, "/usr/bin/$name", name, null, "/home/me/shop"), home = "/home/me", statuses = listOfNotNull(status).associateBy { it.id })
    private fun status(state: ActivityState, message: String? = null, kind: String? = null) = ProgramStatus("", state, kind, "claude", null, message, null, 1)
    private fun row(vararg blocks: Pair<String, BlockInfo>) = TabRow(Tab("t", "", blocks.first().first, null, blocks.map { pane(it.first) }), HostState(blocks = blocks.toMap()), true)

    @Test fun aShellSaysWhereItIs() = assertEquals("~/shop", row("a" to shell("bash")).says)

    @Test fun anAgentSaysWhatItDoes() {
        assertEquals("Running the tests", row("a" to shell("claude", status(ActivityState.Working, "Running the tests"))).says)
        assertEquals("Working · ~/shop", row("a" to shell("claude", status(ActivityState.Working))).says)
        assertEquals("~/shop", row("a" to shell("claude", status(ActivityState.Done))).says)
    }

    @Test fun aQuestionWithoutWordsStillSaysThatItIsOne() = assertEquals("Needs approval", row("a" to shell("claude", status(ActivityState.Blocked, kind = "permission"))).says)

    @Test fun aSplitSaysWhatIsInIt() {
        assertEquals("htop · Neovim", row("a" to shell("htop"), "b" to shell("nvim")).says)
        // Unless one of its panes has something to say.
        assertEquals("May I?", row("a" to shell("htop"), "b" to shell("claude", status(ActivityState.Blocked, "May I?"))).says)
    }
}
