package dev.rexile

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.Interrupt
import dev.rexile.core.KeyInput
import dev.rexile.core.ProcessInfo
import dev.rexile.core.ProgramStatus
import dev.rexile.core.ProgressReport
import dev.rexile.data.ShortcutItem
import dev.rexile.ui.Suggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterruptTest {
    private fun status(state: ActivityState, app: String? = null, inferred: Boolean = false) = ProgramStatus("", state, null, app, null, null, null, 0, inferred = inferred)
    private fun pane(name: String, state: ActivityState? = null, script: String? = null) =
        BlockInfo(process = ProcessInfo(name, "/usr/bin/$name", name, script, null), statuses = state?.let { mapOf("" to status(it)) }.orEmpty())

    private fun held(info: BlockInfo?) = Interrupt.mayClear(info)

    @Test fun aShellAtItsPromptIsHeld() {
        for (shell in listOf("bash", "zsh", "fish", "nu", "pwsh")) assertTrue(shell, held(pane(shell)))
        assertFalse("A script keeps the shell’s name", held(pane("bash", script = "/home/me/deploy.sh")))
        // Linux doesn't name the script. A prompt edits its line, and a script leaves that to the terminal.
        val below = pane("bash").copy(parents = listOf(7))
        assertTrue(held(below))
        assertFalse(Interrupt.mayClear(below, below.process!!.copy(cwd = "/tmp")))
        assertTrue("Another process", Interrupt.mayClear(below, below.process!!.copy(pid = 8)))
        assertTrue("The pane’s own shell", Interrupt.mayClear(pane("bash"), pane("bash").process))
        // An agent that was killed can leave its record behind.
        val left = pane("zsh").copy(statuses = mapOf("" to status(ActivityState.Working, app = "claude")))
        assertTrue(held(left))
    }

    @Test fun whatRunsStopsAtOnce() {
        for (name in listOf("make", "cargo", "vite", "sleep", "curl", "vim", "redis-server", "unheard-of")) assertFalse(name, held(pane(name)))
        assertFalse(held(pane("python3", script = "/srv/app.py")))
        assertFalse(held(pane("node", script = "/srv/server.js")))
    }

    @Test fun anAgentIsHeldUnlessItWorks() {
        for (agent in listOf("claude", "codex", "opencode", "grok")) {
            assertFalse(agent, held(pane(agent, ActivityState.Working)))
            for (state in listOf(null, ActivityState.Idle, ActivityState.Done, ActivityState.Blocked, ActivityState.Error)) assertTrue("$agent $state", held(pane(agent, state)))
        }
        // Without a report, what's on its screen or in its title counts.
        assertFalse(held(pane("claude").copy(observed = status(ActivityState.Working, inferred = true))))
        assertTrue(held(pane("claude").copy(observed = status(ActivityState.Done, inferred = true))))
        assertTrue("Paused", held(pane("claude").copy(report = ProgressReport(ActivityState.Working, 40, paused = true))))
    }

    @Test fun whatCantBeToldIsHeld() {
        assertTrue(held(null))
        assertTrue(held(BlockInfo()))
        assertTrue(held(pane("make").copy(exited = true)))
        // Programs that read lines, and those with another terminal inside.
        for (name in listOf("python3", "node", "irb", "psql", "sqlite3", "ollama", "ssh", "tmux", "zellij", "docker", "sudo")) assertTrue(name, held(pane(name)))
        assertTrue(held(pane("python3", script = "/usr/bin/ipython")))
        // Until they say that they're busy.
        assertFalse(held(pane("ssh").copy(report = ProgressReport(ActivityState.Working, 40))))
    }

    @Test fun onlyPlainCtrlCInterrupts() {
        for (spec in listOf("ctrl+c", "control+C")) assertTrue(spec, Interrupt.isOne(KeyInput.parse(spec)!!))
        for (spec in listOf("c", "ctrl+shift+c", "ctrl+alt+c", "cmd+c", "ctrl+d", "escape")) assertFalse(spec, Interrupt.isOne(KeyInput.parse(spec)!!))
        fun own(keys: String, text: Boolean = false) = Suggestion.of(ShortcutItem("Mine", keys, text = text)).interrupts
        assertEquals(listOf(true, true, false, false), listOf(own("ctrl+c"), own("ctrl+c ctrl+n"), own("ctrl+x m"), own("ctrl+c", text = true)))
    }
}
