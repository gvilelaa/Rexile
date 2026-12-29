package dev.rexile.ui

import dev.rexile.core.KeyInput
import dev.rexile.data.ShortcutItem
import dev.rexile.term.TerminalView

/** A key, or a few in a row, that's worth having at hand in the program on screen. */
data class Suggestion(val label: String, val steps: List<Step>, val note: String? = null) {
    sealed interface Step
    data class Press(val key: String) : Step
    data class Type(val text: String) : Step

    companion object {
        fun of(i: ShortcutItem) = Suggestion(
            i.label,
            if (i.text) listOfNotNull(Type(i.send), Press("enter").takeIf { i.enter }) else i.send.split(' ').filter { it.isNotEmpty() }.map(::Press),
        )
    }

    fun send(v: TerminalView) = steps.forEach { s ->
        when (s) {
            is Press -> KeyInput.parse(s.key)?.let(v::send)
            is Type -> { v.commitTyping(); v.session()?.type(s.text) }
        }
    }
}

/** Presses [keys] in turn. */
internal fun key(label: String, vararg keys: String, note: String? = null) = Suggestion(label, keys.map { Suggestion.Press(it) }, note)

/** Types [t] and leaves it on the line, for the person to finish or send. */
internal fun text(t: String, label: String = t.trim(), note: String? = null) = Suggestion(label, listOf(Suggestion.Type(t)), note)

/** Types [t] and sends it, for programs that read a line at a time. */
internal fun line(t: String, label: String = t, note: String? = null) = Suggestion(label, listOf(Suggestion.Type(t), Suggestion.Press("enter")), note)
