package dev.rexile.ui

import dev.rexile.core.ActivityState
import dev.rexile.core.ServerOs

/**
 * Rows for coding agents, from each one's documented default keys. The same key does different things in different
 * agents (^Y turns off approvals in Gemini and retries in Qwen), so none of them borrows another's row.
 */
internal object AgentKeys {
    /** [stop] interrupts, [keys] are for any other time, and [ask] answers a question on screen. */
    private class Agent(val stop: Suggestion, val keys: List<Suggestion>, val ask: List<Suggestion>)

    private val esc = key("esc", "escape", note = "stop")
    private val escTwice = key("esc esc", "escape", "escape", note = "stop")
    private val interrupt = key("^C", "ctrl+c", note = "stop")

    private val slash = text("/", note = null)
    private val at = text("@")
    private val bang = text("!")
    private val shell = listOf(slash, at, bang)

    private val enter = key("↵", "enter")
    private val no = key("esc", "escape", note = "no")
    private val arrows = listOf(key("↑", "up"), key("↓", "down"))

    /** A list to move through, for agents that document no answer keys. */
    private val choose = listOf(enter) + arrows + no

    // The numbers are the choices on screen, whose wording changes, so only the first is named.
    private val numbers = listOf(text("1", note = "yes"), text("2"), text("3")) + choose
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
            esc,
            listOf(mode(), twice("rewind"), ctrl('o', "details")) + shell + listOf(newLine, ctrl('r', "history"), ctrl('b', "background"), ctrl('t', "todos")),
            numbers + key("⇥", "tab", note = "comment"),
        )
        "codex" -> Agent(
            esc,
            listOf(mode("plan"), twice("edit last"), ctrl('t', "details")) + shell + listOf(text("$", note = "skill"), newLine, ctrl('r', "history"), ctrl('o', "copy reply"), key("⇥", "tab", note = "queue")),
            listOf(text("y", note = "yes"), text("a", note = "session"), text("p", note = "prefix"), text("d", note = "deny"), no, enter) + arrows + ctrl('a', "full screen"),
        )
        "gemini" -> Agent(
            esc,
            listOf(mode(), twice("rewind"), ctrl('o', "expand")) + shell + listOf(newLine, ctrl('r', "history"), ctrl('t', "todos"), ctrl('b', "shells"), ctrl('y', "YOLO")),
            numbers,
        )
        "qwen" -> Agent(
            esc,
            listOf(mode(), twice("rewind"), ctrl('o', "expand")) + shell + listOf(newLine, ctrl('r', "history"), ctrl('t', "tools"), ctrl('b', "background"), ctrl('y', "retry")),
            numbers,
        )
        "antigravity" -> Agent(
            esc,
            listOf(mode(), twice("rewind"), ctrl('o', "expand")) + shell + listOf(newLine, ctrl('r', "review")),
            listOf(text("y", note = "yes"), text("n", note = "no"), ctrl('g', "edit"), enter) + arrows + no,
        )
        "copilot" -> Agent(
            escTwice,
            listOf(mode(), ctrl('o', "expand"), ctrl('r', "history")) + shell + listOf(text("#", note = "issue"), altEnter(os), ctrl('t', "reasoning"), ctrl('q', "queue")),
            listOf(text("y", note = "yes"), text("n", note = "no"), text("!", note = "allow all"), text("#", note = "deny all"), text("?", note = "details"), no),
        )
        "opencode" -> Agent(
            esc,
            listOf(mode("agent"), ctrl('p', "commands"), leader("n", "new"), leader("l", "sessions"), leader("m", "model"), leader("u", "undo"), leader("r", "redo"), leader("c", "compact")) +
                listOf(slash, at, bang, newLine, ctrl('t', "variant"), leader("b", "sidebar")),
            listOf(enter, key("←", "left"), key("→", "right")) + arrows + ctrl('f', "full screen") + no,
        )
        "cursor" -> Agent(
            interrupt,
            listOf(mode(), ctrl('r', "review"), ctrl('o', "expand")) + shell + listOf(text("&", note = "cloud"), newLine),
            listOf(text("y", note = "run"), text("n", note = "skip"), key("⇥", "tab", note = "allow"), text("p", note = "change"), mode("run all"), no),
        )
        "amp" -> Agent(
            escTwice,
            listOf(ctrl('o', "palette"), ctrl('s', "model"), alt(os, 't', "details"), newLine, ctrl('r', "history"), slash, at, alt(os, 'r', "fast"), ctrl('g', "editor"), key("^C ^N", "ctrl+c", "ctrl+n", note = "new thread")),
            choose,
        )
        "grok" -> Agent(
            interrupt,
            listOf(mode(), twice("rewind"), ctrl('p', "commands"), ctrl('r', "resume"), slash, at, bang, altEnter(os), ctrl('t', "todos"), ctrl('b', "background"), ctrl('o', "auto-approve")),
            // Escape only moves away from the question here, so it isn't an answer.
            listOf(enter) + arrows + key("⇥", "tab", note = "next"),
        )
        "crush" -> Agent(
            escTwice,
            listOf(mode(), ctrl('p', "commands"), ctrl('n', "new"), ctrl('s', "sessions"), ctrl('l', "model"), ctrl('d', "details")) + shell + listOf(newLine, ctrl('t', "tasks"), ctrl('g', "help"), ctrl('y', "YOLO")),
            listOf(text("a", note = "allow"), text("s", note = "session"), text("d", note = "deny"), text("t", note = "diff"), text("f", note = "full screen"), enter) + arrows,
        )
        "droid" -> Agent(
            interrupt,
            listOf(mode("plan"), ctrl('l', "autonomy"), ctrl('o', "transcript"), ctrl('n', "model")) + shell + listOf(text("?", note = "help")),
            choose,
        )
        "devin" -> Agent(
            escTwice,
            listOf(mode(), ctrl('o', "details"), altEnter(os), ctrl('r', "history"), alt(os, 't', "thinking")) + shell,
            choose,
        )
        "goose" -> Agent(interrupt, listOf(newLine, ctrl('r', "history"), slash, key("⇥", "tab", note = "complete")), choose)
        // Aider and Hermes read a whole line, so their answers end with Return.
        "aider" -> Agent(
            interrupt,
            listOf(altEnter(os), slash, bang, text("{", note = "multiline"), text("}", note = "end")) + arrows,
            listOf(line("y", note = "yes"), line("n", note = "no"), line("a", note = "all"), line("s", note = "skip all"), line("d", note = "don't ask"), enter),
        )
        "hermes" -> Agent(
            interrupt,
            listOf(newLine, twice("backtrack"), slash, bang, ctrl('x', "sessions"), ctrl('t', "monitor")),
            listOf(line("o", note = "once"), line("s", note = "session"), line("a", note = "always"), line("d", note = "deny")) + enter + arrows,
        )
        "pi" -> Agent(
            esc,
            listOf(mode("thinking"), ctrl('o', "tools"), ctrl('t', "thoughts"), ctrl('l', "model"), slash, at, bang, newLine, altEnter(os, "queue"), ctrl('p', "next model")),
            choose,
        )
        "omp" -> Agent(
            esc,
            listOf(mode("thinking"), key(if (os.pc) "Alt⇧P" else "⌥⇧P", "alt+shift+p", note = "plan"), ctrl('o', "tools"), alt(os, 'm', "model"), slash, newLine, ctrl('q', "queue"), key("F5", "f5", note = "retry"), ctrl('p', "role"), ctrl('r', "history"), ctrl('t', "thoughts")),
            listOf(ctrl('q', "approve"), enter) + arrows + key("esc", "escape", note = "deny"),
        )
        "cline" -> Agent(
            esc,
            listOf(key("⇥", "tab", note = "plan/act"), mode("auto-approve"), twice("undo"), ctrl('p', "commands"), slash, at, ctrl('s', "steer"), ctrl('l', "clear")),
            yesNo,
        )
        "kiro" -> Agent(
            esc,
            listOf(ctrl('o', "expand"), newLine) + shell + listOf(ctrl('s', "steer"), ctrl('x', "activity"), ctrl('g', "subagents")),
            listOf(enter) + arrows + key("⇥", "tab", note = "more") + no,
        )
        "junie" -> Agent(
            esc,
            listOf(mode(), ctrl('o', "transcript"), ctrl('p', "plan")) + shell + listOf(newLine, text("?", note = "help"), ctrl('b', "brave")),
            choose,
        )
        "mistral" -> Agent(
            esc,
            listOf(mode("approvals"), twice("rewind"), ctrl('o', "tools")) + shell + listOf(newLine, ctrl('r', "history")),
            listOf(text("y", note = "once"), text("n", note = "deny"), text("1"), text("2"), text("3"), text("4")) + choose,
        )
        "mastra" -> Agent(
            esc,
            listOf(mode(), ctrl('e', "expand"), ctrl('t', "thoughts"), slash, bang, ctrl('f', "queue"), alt(os, 'z', "unclear"), ctrl('y', "YOLO")),
            listOf(text("y", note = "yes"), text("n", note = "no"), text("a", note = "always"), no),
        )
        "poolside-icon" -> Agent(
            esc,
            listOf(mode(), twice("rewind"), ctrl('t', "tools"), alt(os, 'm', "model")) + shell + listOf(text("$", note = "skill"), altEnter(os), text("?", note = "help")),
            choose,
        )
        "prime-agent" -> Agent(
            esc,
            listOf(ctrl('o', "detail"), ctrl('l', "model"), slash, at, altEnter(os, "queue"), ctrl('s', "stash"), alt(os, 'm', "next model"), alt(os, 'a', "activity")),
            choose,
        )
        "openclaw" -> Agent(
            esc,
            listOf(ctrl('o', "tools"), ctrl('p', "sessions"), ctrl('l', "model"), ctrl('g', "agents"), slash, bang, newLine, ctrl('t', "thoughts")),
            choose,
        )
        // An agent with no row of its own gets only what nearly all of them share.
        else -> Agent(esc, listOf(slash, at, mode(), newLine), numbers)
    }

    fun of(logo: String?, state: ActivityState?, os: ServerOs): List<Suggestion> {
        val a = agent(logo, os)
        return when (state) {
            ActivityState.Blocked -> a.ask
            ActivityState.Working -> listOf(a.stop) + a.keys
            else -> a.keys + a.stop
        }
    }
}
