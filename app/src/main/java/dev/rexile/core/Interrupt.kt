package dev.rexile.core

/**
 * What a Ctrl+C from the screen could cost. It comes from the program in front and from what that says about itself, and
 * never from the screen, because the question comes up each time a finger lands on the key.
 */
object Interrupt {
    /** Whether [k] is the plain Ctrl+C. With Shift it copies in many terminals, and with Alt it's another key. */
    fun isOne(k: KeyInput) = k.key == "key_c" && k.ctrl && !k.alt && !k.shift && !k.meta

    /** They read a line at a time, and nothing says whether one of them runs it or waits for the next. */
    private val readers = setOf(
        "ipython", "irb", "iex", "ghci", "psql", "pgcli", "sqlite", "sqlite3", "duckdb", "duck", "mysql", "mariadb", "redis-cli", "mongosh", "mongo", "ollama", "llama-cli",
    )

    /** These read lines too, unless they were given a script. */
    private val interpreters = setOf("node", "nodejs", "python", "python3", "ruby", "julia")

    /** They can have another prompt inside, which the server knows nothing about. */
    private val windows = setOf("ssh", "mosh", "mosh-client", "zellij", "screen", "docker", "podman", "kubectl", "adb", "sudo", "su", "doas")

    private val ProcessInfo.isShell get() = Programs.find(BlockInfo(process = this)) == Programs.shell

    /**
     * Whether a script may be what's in front in [info]. A server on Linux doesn't name the ones that a shell runs. They're
     * below the pane's own shell, and so is a shell that someone started inside it, but that one edits its line itself.
     */
    fun couldBeScript(info: BlockInfo) = info.parents.isNotEmpty() && info.process?.let { it.script == null && it.isShell } == true

    /**
     * Whether it could clear something that someone was writing, and there's nothing that's known to need a quick stop.
     * True as well where that can't be told, since a key that's held still interrupts, and a cleared prompt is gone.
     * [lineReader] is what was in front while the terminal passed on whole lines.
     */
    fun mayClear(info: BlockInfo?, lineReader: ProcessInfo? = null): Boolean {
        val process = info?.process ?: return true
        if (info.exited) return true
        // A record that an agent left behind doesn't make the shell after it busy.
        if (process.isShell) return process.script == null && !(couldBeScript(info) && lineReader != null && info.sameProgram(lineReader))
        val program = info.program
        if (program.agent) return !info.working
        val command = Programs.command(info)
        val asks = program.logo == "tmux" || command in readers || command in windows || command in interpreters && process.script == null
        return asks && !info.working
    }
}
