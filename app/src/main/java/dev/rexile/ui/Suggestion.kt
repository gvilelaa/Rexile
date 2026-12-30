package dev.rexile.ui

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.Interrupt
import dev.rexile.core.KeyInput
import dev.rexile.core.KeySpec
import dev.rexile.core.ServerOs
import dev.rexile.data.ShortcutItem
import dev.rexile.term.TerminalView

/** A key, or a few in a row, that's worth having at hand in the program on screen. */
data class Suggestion(val label: String, val steps: List<Step>, val note: String? = null) {
    /** Whether one of the keys is Ctrl+C. */
    val interrupts by lazy(LazyThreadSafetyMode.NONE) { steps.any { it is Press && KeyInput.parse(it.key)?.let(Interrupt::isOne) == true } }

    /** The label in words where it's drawn with symbols, for a screen reader. */
    fun spoken(os: ServerOs): String = if (steps.isEmpty() || steps.any { it !is Press } || label.none { it in SYMBOLS } && !label.startsWith("M-")) label
        else steps.joinToString(", ") { KeySpec.spoken((it as Press).key, os) }

    sealed interface Step
    data class Press(val key: String) : Step
    data class Type(val text: String) : Step

    companion object {
        private const val SYMBOLS = "^⌃⌥⌘⇧⇥⇤↑↓←→↵⏎⌫"

        fun of(i: ShortcutItem) = Suggestion(
            i.label,
            if (i.text) listOfNotNull(Type(i.send), Press("enter").takeIf { i.enter }) else i.send.split(' ').filter { it.isNotEmpty() }.map(::Press),
        )
    }

    internal fun send(c: Controller, v: TerminalView, expected: BlockInfo?, connectedAt: Long) {
        val session = v.session() ?: return
        val hub = session.hub
        val current = hub.state.value
        if (!Suggestions.current(expected, current.blocks[session.blockId])) return
        if (expected?.status?.state == ActivityState.Blocked) {
            // Never queue an answer alongside typing. It belongs to this prompt and this connection only.
            val link = hub.currentLink()
            c.attempt {
                val now = hub.state.value
                if (v.session() !== session || !Suggestions.canAnswer(expected, session.blockId, connectedAt, now, session.state.value)) {
                    c.toast("The terminal changed. Nothing was sent.")
                    return@attempt
                }
                val keys = Answers.keys(session.sessionId, session.blockId, steps)
                if (!hub.callNow(keys.map { "client.key" to it }, link = link)) c.toast("Connection lost. Nothing was sent.")
            }
            return
        }
        val now = interrupts && c.graph.settings.value.holdToInterrupt
        steps.forEach { s ->
            when (s) {
                is Press -> KeyInput.parse(s.key)?.let { if (!now) v.send(it) else if (!v.sendNow(it)) return c.toast(InterruptGuard.LOST) }
                is Type -> { v.commitTyping(); session.type(s.text) }
            }
        }
    }
}

/** Presses [keys] in turn. */
internal fun key(label: String, vararg keys: String, note: String? = null) = Suggestion(label, keys.map { Suggestion.Press(it) }, note)

/** Types [t] and leaves it on the line, for the person to finish or send. */
internal fun text(t: String, label: String = t.trim(), note: String? = null) = Suggestion(label, listOf(Suggestion.Type(t)), note)

/** Types [t] and sends it, for programs that read a line at a time. */
internal fun line(t: String, label: String = t, note: String? = null) = Suggestion(label, listOf(Suggestion.Type(t), Suggestion.Press("enter")), note)
