package dev.rexile.ui

import dev.rexile.core.ActivityState
import dev.rexile.core.KeyInput
import dev.rexile.core.Program
import dev.rexile.core.ProgramStatus
import dev.rexile.core.ServerOs
import dev.rexile.term.TerminalView

/** A key, or a few in a row, that's worth having at hand in the program on screen. */
data class Suggestion(val label: String, val steps: List<Step>, val note: String? = null) {
    sealed interface Step
    data class Press(val key: String) : Step
    data class Type(val text: String) : Step

    fun send(v: TerminalView) = steps.forEach { s ->
        when (s) {
            is Press -> KeyInput.parse(s.key)?.let(v::send)
            is Type -> { v.commitTyping(); v.session()?.type(s.text) }
        }
    }
}

object Suggestions {
    private fun key(label: String, vararg keys: String, note: String? = null) = Suggestion(label, keys.map { Suggestion.Press(it) }, note)
    private fun text(t: String, label: String = t, note: String? = null) = Suggestion(label, listOf(Suggestion.Type(t)), note)

    /** A command for a program that listens to keys, which Escape first brings back to that state. */
    private fun vi(t: String) = Suggestion(t, listOf(Suggestion.Press("escape"), Suggestion.Type(t)) + if (t.startsWith(":")) listOf(Suggestion.Press("enter")) else emptyList())

    private fun agent(os: ServerOs) = listOf(text("/"), text("@"), key("⇧⇥", "shift+tab", note = "mode"), key(if (os.pc) "Alt↵" else "⌥↵", "alt+enter", note = "new line"), key("esc esc", "escape", "escape"), key("^C", "ctrl+c"))
    private fun claude(os: ServerOs) = agent(os).dropLast(1) + listOf(text("!"), key("^O", "ctrl+o", note = "details"), key("^R", "ctrl+r", note = "history"), key("^B", "ctrl+b", note = "background"), key("^C", "ctrl+c"))

    // The numbers are the choices on screen, whose wording changes, so only the first is named.
    private val ask = listOf(text("1", note = "yes"), text("2"), text("3"), key("esc", "escape", note = "no"), key("↵", "enter"))
    private val vim = listOf(vi(":w"), vi(":q"), vi(":wq"), vi(":q!"), vi("u"), key("^R", "ctrl+r", note = "redo"), vi("gg"), vi("G"), vi("dd"), vi("/"), key("^W", "ctrl+w"))
    private val pager = listOf(text("q"), key("space", "space"), text("b"), text("/"), text("n"), text("N"), text("g"), text("G"))
    private val monitor = listOf(text("q"), text("/"), key("F3", "f3"), key("F5", "f5"), key("F6", "f6"), key("F9", "f9"))
    private val tmux = listOf("c", "n", "p", "d", "z", "[").map { key("^B $it", "ctrl+b", it) }
    private val shell = listOf(key("^R", "ctrl+r", note = "history"), key("^C", "ctrl+c"), text("|"), text("~"), text("/"), text("-"), text(" && ", "&&"), key("^L", "ctrl+l"), key("^D", "ctrl+d"), key("^W", "ctrl+w"), key("^U", "ctrl+u"), key("^A", "ctrl+a"), key("^E", "ctrl+e"))

    // PowerShell has no ^A to the start of the line, ^E, ^U or ^D, and Escape clears the line. Older ones lack &&.
    private val powershell = listOf(key("^R", "ctrl+r", note = "history"), key("^C", "ctrl+c"), key("esc", "escape", note = "clear"), text("|"), text("~"), text("\\"), text("-"), text("; ", ";"), key("^L", "ctrl+l"), key("^W", "ctrl+w"))

    fun of(p: Program, status: ProgramStatus?, os: ServerOs = ServerOs.Mac): List<Suggestion> = when {
        p.agent && status?.state == ActivityState.Blocked -> ask
        p.name == "Claude Code" -> claude(os)
        p.agent -> agent(os)
        p.name in setOf("Neovim", "Vim") -> vim
        p.name in setOf("Pager", "Git", "Bat", "Delta") -> pager
        p.name in setOf("Monitor", "htop", "top", "btop") -> monitor
        p.name == "tmux" -> tmux
        os == ServerOs.Windows -> powershell
        else -> shell
    }
}
