package dev.rexile.ui

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.Programs
import dev.rexile.core.ServerOs

/** The row of keys for what's in a pane: its program, and for an agent, what it's doing. */
object Suggestions {
    private val interpreters = setOf("node", "python", "ruby", "julia")

    fun of(info: BlockInfo?, os: ServerOs = ServerOs.Mac): List<Suggestion> {
        val program = Programs.find(info)
        if (program.agent) return AgentKeys.of(program.logo, info?.status?.state, os)
        val process = info?.process
        // A script keeps the shell's name, and it reads the keys itself.
        if (program == Programs.shell) return ToolKeys.shell(os, atPrompt = process != null && process.script == null)
        return ToolKeys.of(program.logo, Programs.command(info), Programs.task(info), repl = program.logo in interpreters && process?.script == null, os)
    }
}
