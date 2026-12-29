package dev.rexile.ui

import dev.rexile.core.ActivityState
import dev.rexile.core.ServerOs

/**
 * Rows for coding agents, from each one's documented default keys. The same key does different things in different
 * agents (^Y turns off approvals in Gemini and retries in Qwen), so none of them borrows another's row.
 */
internal object AgentKeys {
    /**
     * [stop] interrupts, [ask] answers a question on screen and [keys] are the rest, the most used first. [newLine]
     * and [mode] go ahead of them. [queue] sends or lines up a message while the agent works.
     */
    private class Agent(
        val stop: Suggestion, val newLine: Suggestion?, val mode: Suggestion?, val keys: List<Suggestion>, val ask: List<Suggestion>, val queue: Suggestion? = null,
    )

    private val esc = key("esc", "escape", note = "stop")
    private val escTwice = key("esc esc", "escape", "escape", note = "stop")
    private val interrupt = key("^C", "ctrl+c", note = "stop")

    private val slash = text("/", note = null)
    private val at = text("@")
    private val bang = text("!")
    private val enter = key("↵", "enter")
    private val no = key("esc", "escape", note = "no")
    private val arrows = listOf(key("↑", "up"), key("↓", "down"))

    /** A list to move through, for agents that document no answer keys. */
    private val choose = listOf(enter) + arrows + no

    private fun shiftEnter() = key("⇧↵", "shift+enter", note = "new line")

    // The numbers are the choices on screen, whose wording changes, so only the first is named.
    private val numbers = listOf(text("1", note = "yes"), text("2"), text("3"), no, enter) + arrows
    private val yesNo = listOf(text("y", note = "yes"), text("n", note = "no"), enter, key("esc", "escape", note = "cancel"))

    private fun mode(note: String = "mode") = key("⇧⇥", "shift+tab", note = note)
    private fun ctrl(c: Char, note: String) = key("^${c.uppercaseChar()}", "ctrl+$c", note = note)
    private fun alt(os: ServerOs, c: Char, note: String) = key(if (os.pc) "Alt ${c.uppercaseChar()}" else "⌥${c.uppercaseChar()}", "alt+$c", note = note)
    private fun altEnter(os: ServerOs, note: String = "new line") = key(if (os.pc) "Alt↵" else "⌥↵", "alt+enter", note = note)
    private val newLine = ctrl('j', "new line")
    private fun twice(note: String) = key("esc esc", "escape", "escape", note = note)
    private fun leader(k: String, note: String) = key("^X $k", "ctrl+x", k, note = note)

    private fun agent(logo: String?, os: ServerOs): Agent = when (logo) {
        "claude" -> Agent(
            esc, newLine, mode(),
            listOf(slash, at, twice("rewind"), ctrl('r', "history"), ctrl('o', "details"), bang, ctrl('b', "background"), ctrl('t', "todos")),
            numbers + key("⇥", "tab", note = "comment"),
        )
        "codex" -> Agent(
            esc, newLine, mode("plan"),
            listOf(slash, at, twice("edit last"), ctrl('r', "history"), ctrl('t', "details"), ctrl('o', "copy reply"), bang, text("$", note = "skill")),
            listOf(text("y", note = "yes"), no, text("a", note = "session"), text("p", note = "prefix"), text("d", note = "deny"), enter) + arrows + ctrl('a', "full screen"),
            queue = key("⇥", "tab", note = "queue"),
        )
        "gemini" -> Agent(
            esc, newLine, mode(),
            listOf(slash, at, twice("rewind"), ctrl('r', "history"), ctrl('o', "expand"), bang, ctrl('t', "todos"), ctrl('b', "shells"), ctrl('y', "YOLO")),
            numbers,
        )
        "qwen" -> Agent(
            esc, newLine, mode(),
            listOf(slash, at, twice("rewind"), ctrl('r', "history"), ctrl('o', "expand"), bang, ctrl('y', "retry"), ctrl('b', "background"), ctrl('t', "tools")),
            numbers,
        )
        "antigravity" -> Agent(
            esc, newLine, mode(),
            listOf(slash, at, twice("rewind"), ctrl('o', "expand"), ctrl('r', "review"), bang),
            listOf(text("y", note = "yes"), text("n", note = "no"), enter, ctrl('g', "edit")) + arrows + no,
        )
        "copilot" -> Agent(
            escTwice, altEnter(os), mode(),
            listOf(slash, at, ctrl('r', "history"), ctrl('o', "expand"), bang, text("#", note = "issue"), ctrl('t', "reasoning")),
            listOf(text("y", note = "yes"), text("n", note = "no"), text("!", note = "allow all"), text("#", note = "deny all"), text("?", note = "details"), no),
            queue = ctrl('q', "queue"),
        )
        "opencode" -> Agent(
            esc, newLine, mode("agent"),
            listOf(slash, at, leader("u", "undo"), leader("n", "new"), leader("l", "sessions"), leader("m", "model"), ctrl('p', "commands"), leader("c", "compact")) +
                listOf(bang, leader("r", "redo"), ctrl('t', "variant"), leader("b", "sidebar")),
            listOf(enter, key("←", "left"), key("→", "right"), no) + arrows + ctrl('f', "full screen"),
        )
        "cursor" -> Agent(
            interrupt, newLine, mode(),
            listOf(slash, at, ctrl('r', "review"), ctrl('o', "expand"), bang, text("&", note = "cloud")),
            listOf(text("y", note = "run"), text("n", note = "skip"), key("⇥", "tab", note = "allow"), text("p", note = "change"), mode("run all"), no),
        )
        "amp" -> Agent(
            escTwice, newLine, null,
            listOf(slash, at, ctrl('o', "palette"), ctrl('r', "history"), ctrl('s', "model"), alt(os, 't', "details"), key("^C ^N", "ctrl+c", "ctrl+n", note = "new thread"), ctrl('g', "editor"), alt(os, 'r', "fast")),
            choose,
        )
        "grok" -> Agent(
            interrupt, altEnter(os), mode(),
            listOf(slash, at, twice("rewind"), ctrl('r', "resume"), ctrl('p', "commands"), bang, ctrl('b', "background"), ctrl('t', "todos"), ctrl('o', "auto-approve")),
            // Escape only moves away from the question here, so it isn't an answer.
            listOf(enter) + arrows + key("⇥", "tab", note = "next"),
        )
        "crush" -> Agent(
            escTwice, newLine, mode(),
            listOf(slash, at, ctrl('n', "new"), ctrl('s', "sessions"), ctrl('p', "commands"), ctrl('l', "model"), ctrl('d', "details"), bang, ctrl('t', "tasks"), ctrl('g', "help"), ctrl('y', "YOLO")),
            listOf(text("a", note = "allow"), text("d", note = "deny"), text("s", note = "session"), text("t", note = "diff"), text("f", note = "full screen"), enter) + arrows,
        )
        "droid" -> Agent(
            interrupt, shiftEnter(), mode("plan"),
            listOf(slash, at, ctrl('l', "autonomy"), ctrl('o', "transcript"), bang, ctrl('n', "model"), text("?", note = "help")),
            choose,
        )
        "devin" -> Agent(
            escTwice, altEnter(os), mode(),
            listOf(slash, at, ctrl('r', "history"), ctrl('o', "details"), bang, alt(os, 't', "thinking")),
            choose,
        )
        "goose" -> Agent(interrupt, newLine, null, listOf(slash, ctrl('r', "history"), key("⇥", "tab", note = "complete")), choose)
        // Aider and Hermes read a whole line, so their answers end with Return.
        "aider" -> Agent(
            interrupt, altEnter(os), null,
            listOf(slash) + arrows + listOf(bang, text("{", note = "multiline"), text("}", note = "end")),
            listOf(line("y", note = "yes"), line("n", note = "no"), line("a", note = "all"), line("s", note = "skip all"), line("d", note = "don't ask"), enter),
        )
        "hermes" -> Agent(
            interrupt, newLine, null,
            listOf(slash, twice("backtrack"), ctrl('x', "sessions"), bang, ctrl('t', "monitor")),
            listOf(line("o", note = "once"), line("d", note = "deny"), line("s", note = "session"), line("a", note = "always"), enter) + arrows,
        )
        "pi" -> Agent(
            esc, newLine, mode("thinking"),
            listOf(slash, at, ctrl('o', "tools"), ctrl('l', "model"), bang, ctrl('t', "thoughts"), ctrl('p', "next model")),
            choose,
            queue = altEnter(os, "queue"),
        )
        "omp" -> Agent(
            esc, newLine, mode("thinking"),
            listOf(slash, key(if (os.pc) "Alt⇧P" else "⌥⇧P", "alt+shift+p", note = "plan"), ctrl('r', "history"), ctrl('o', "tools"), alt(os, 'm', "model"), key("F5", "f5", note = "retry"), ctrl('t', "thoughts"), ctrl('p', "role")),
            listOf(ctrl('q', "approve"), key("esc", "escape", note = "deny"), enter) + arrows,
            queue = ctrl('q', "queue"),
        )
        "cline" -> Agent(
            esc, shiftEnter(), key("⇥", "tab", note = "plan/act"),
            listOf(slash, at, twice("undo"), ctrl('p', "commands"), ctrl('l', "clear"), mode("auto-approve")),
            yesNo,
            queue = ctrl('s', "steer"),
        )
        "kiro" -> Agent(
            esc, newLine, null,
            listOf(slash, at, ctrl('o', "expand"), bang, ctrl('x', "activity"), ctrl('g', "subagents")),
            listOf(enter, no) + arrows + key("⇥", "tab", note = "more"),
            queue = ctrl('s', "steer"),
        )
        "junie" -> Agent(
            esc, newLine, mode(),
            listOf(slash, at, ctrl('o', "transcript"), ctrl('p', "plan"), bang, text("?", note = "help"), ctrl('b', "brave")),
            choose,
        )
        "mistral" -> Agent(
            esc, newLine, mode("approvals"),
            listOf(slash, at, twice("rewind"), ctrl('r', "history"), ctrl('o', "tools"), bang),
            listOf(text("y", note = "once"), text("n", note = "deny"), text("1"), text("2"), text("3"), text("4")) + choose,
        )
        "mastra" -> Agent(
            esc, shiftEnter(), mode(),
            listOf(slash, ctrl('e', "expand"), bang, ctrl('t', "thoughts"), alt(os, 'z', "unclear"), ctrl('y', "YOLO")),
            listOf(text("y", note = "yes"), text("n", note = "no"), text("a", note = "always"), no),
            queue = ctrl('f', "queue"),
        )
        "poolside-icon" -> Agent(
            esc, altEnter(os), mode(),
            listOf(slash, at, twice("rewind"), ctrl('t', "tools"), alt(os, 'm', "model"), bang, text("$", note = "skill"), text("?", note = "help")),
            choose,
        )
        "prime-agent" -> Agent(
            esc, shiftEnter(), null,
            listOf(slash, at, ctrl('o', "detail"), ctrl('l', "model"), ctrl('s', "stash"), alt(os, 'm', "next model"), alt(os, 'a', "activity")),
            choose,
            queue = altEnter(os, "queue"),
        )
        "openclaw" -> Agent(
            esc, newLine, null,
            listOf(slash, ctrl('p', "sessions"), ctrl('o', "tools"), ctrl('l', "model"), bang, ctrl('g', "agents"), ctrl('t', "thoughts")),
            choose,
        )
        // An agent with no row of its own gets only what nearly all of them share.
        else -> Agent(esc, newLine, mode(), listOf(slash, at), numbers)
    }

    fun of(logo: String?, state: ActivityState?, os: ServerOs): List<Suggestion> {
        val a = agent(logo, os)
        return when (state) {
            ActivityState.Blocked -> a.ask
            // While it works, the next message is what gets typed.
            ActivityState.Working -> listOfNotNull(a.stop, a.newLine, a.queue, a.mode) + a.keys
            else -> listOfNotNull(a.newLine, a.mode) + a.keys + listOfNotNull(a.queue, a.stop)
        }
    }
}
