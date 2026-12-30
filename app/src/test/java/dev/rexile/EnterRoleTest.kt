package dev.rexile

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.EnterRole
import dev.rexile.core.KeyInput
import dev.rexile.core.ProcessInfo
import dev.rexile.core.ProgramStatus
import dev.rexile.core.Shown
import org.junit.Assert.assertEquals
import org.junit.Test

class EnterRoleTest {
    private val enter = KeyInput("enter")

    private fun pane(name: String, state: ActivityState? = null) = BlockInfo(
        process = ProcessInfo(name, name, null, null, null),
        statuses = state?.let { mapOf("" to ProgramStatus("", it, null, null, null, null, null, 0)) }.orEmpty(),
    )

    /** The cursor is at the end of the last row. */
    private fun shows(vararg rows: String) = Shown(60, rows.toList(), rows.last().length, rows.size - 1)

    private fun role(info: BlockInfo?, screen: Shown?, full: Boolean = false, key: KeyInput = enter) = EnterRole.of(key, info, screen, full)

    @Test fun linesAndMessagesAreSent() {
        assertEquals(EnterRole.Send, role(pane("zsh"), shows("$ make")))
        assertEquals(EnterRole.Send, role(pane("python3"), shows(">>> 1 + 1")))
        // Not every server says what runs there.
        assertEquals(EnterRole.Send, role(null, shows("$ ls")))
        for (agent in listOf("codex", "claude", "opencode", "pi")) for (full in listOf(true, false)) {
            assertEquals(EnterRole.Send, role(pane(agent), shows("> fix the tests"), full))
            assertEquals(EnterRole.Send, role(pane(agent, ActivityState.Working), shows("> and the docs"), full))
        }
    }

    @Test fun anyModifierKeepsTheMessageOpen() {
        for (spec in listOf("shift+enter", "alt+enter", "ctrl+enter", "cmd+enter", "ctrl+shift+enter"))
            for (name in listOf("codex", "zsh", "vim")) assertEquals(spec, EnterRole.NewLine, role(pane(name), shows("> one"), key = KeyInput.parse(spec)!!))
    }

    @Test fun answersAreNotMessages() {
        assertEquals(EnterRole.Answer, role(pane("claude", ActivityState.Blocked), shows("> ")))
        assertEquals(EnterRole.Answer, role(pane("sudo"), Shown.hidden))
        assertEquals(EnterRole.Answer, role(pane("apt"), shows("Do you want to continue? [Y/n] y")))
        // The picker of an agent that's at rest.
        assertEquals(EnterRole.Answer, role(pane("codex"), shows("Select a model", "", "› 1. Fast", "  2. Careful"), true))
    }

    @Test fun fullScreenProgramsDecideForThemselves() {
        for (name in listOf("vim", "less", "tmux", "unheard-of")) assertEquals(EnterRole.Program, role(pane(name), shows("text"), true))
        assertEquals(EnterRole.Program, role(null, shows("text"), true))
        assertEquals(EnterRole.Program, role(pane("zsh"), null))
    }

    @Test fun otherKeysHaveNoRole() {
        for (spec in listOf("up", "tab", "escape", "ctrl+c", "ctrl+j", "a")) assertEquals(spec, null, role(pane("codex"), shows("> "), key = KeyInput.parse(spec)!!))
        assertEquals(null, role(pane("zsh"), shows("$ "), key = enter.copy(action = "repeat")))
    }
}
