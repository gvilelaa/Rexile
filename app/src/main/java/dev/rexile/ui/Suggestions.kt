package dev.rexile.ui

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.HostState
import dev.rexile.core.LinkState
import dev.rexile.core.ProgramStatus
import dev.rexile.core.Programs
import dev.rexile.core.ServerOs
import dev.rexile.core.StreamState
import dev.rexile.data.EVERY_PROGRAM
import dev.rexile.data.ShortcutItem

/** The row of keys for what's in a pane: its program, and for an agent, what it's doing. */
object Suggestions {
    private val interpreters = setOf("node", "python", "ruby", "julia")

    /** A title or a screen hint does not tell us which keys would approve a request. */
    internal fun allowed(status: ProgramStatus?): Boolean =
        status?.kind != "auth" && !(status?.state == ActivityState.Blocked && status.inferred)

    /** A question can change while a finger is down or a previous row is fading away. */
    internal fun current(expected: BlockInfo?, now: BlockInfo?): Boolean =
        now?.exited != true && allowed(now?.status) && now?.process == expected?.process && now?.status == expected?.status

    internal fun canAnswer(expected: BlockInfo, blockId: String, connectedAt: Long, now: HostState, stream: StreamState): Boolean =
        expected.status?.state == ActivityState.Blocked && stream == StreamState.Live && now.link == LinkState.Online &&
            now.connectedAt == connectedAt && current(expected, now.blocks[blockId])

    /** What a person's own keys for a program are saved under. */
    fun id(info: BlockInfo?): String = Programs.find(info).let { it.logo ?: if (it == Programs.shell) "shell" else it.name }

    /**
     * The row with a person's [own] keys in it: in front, so they're at hand, but behind the key that stops a working
     * agent and behind the answers to a question.
     */
    fun of(info: BlockInfo?, os: ServerOs, own: Map<String, List<ShortcutItem>>): List<Suggestion> {
        if (!allowed(info?.status)) return emptyList()
        val row = of(info, os)
        val mine = (own[id(info)].orEmpty() + own[EVERY_PROGRAM].orEmpty()).map(Suggestion::of)
        val agent = Programs.find(info).agent
        return when {
            mine.isEmpty() -> row
            agent && info?.status?.state == ActivityState.Blocked -> row + mine
            agent && info?.status?.state == ActivityState.Working -> row.take(1) + mine + row.drop(1)
            else -> mine + row
        }
    }

    fun of(info: BlockInfo?, os: ServerOs = ServerOs.Mac): List<Suggestion> {
        if (!allowed(info?.status)) return emptyList()
        val program = Programs.find(info)
        if (program.agent) return AgentKeys.of(program.logo, info?.status?.state, os)
        val process = info?.process
        // A script keeps the shell's name, and it reads the keys itself.
        if (program == Programs.shell) return ToolKeys.shell(os, atPrompt = process != null && process.script == null)
        return ToolKeys.of(program.logo, Programs.command(info), Programs.task(info), repl = program.logo in interpreters && process?.script == null, os)
    }
}
