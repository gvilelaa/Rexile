package dev.rexile.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One key press, in the form that client.key takes. */
data class KeyInput(
    val key: String,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
    val meta: Boolean = false,
    val text: String = "",
    val codepoint: Int = 0,
    val action: String = "press",
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("key", key)
        put("mods", listOfNotNull("shift".takeIf { shift }, "ctrl".takeIf { ctrl }, "alt".takeIf { alt }, "super".takeIf { meta }).joinToString("+"))
        // Shift has done its work once it changed the text, so programs shouldn't see it again.
        put("consumed_mods", if (shift && text.isNotEmpty()) "shift" else "")
        put("text", text)
        put("unshifted_codepoint", codepoint)
        put("composing", false)
        put("action", action)
    }

    /** What client.key takes to press it in a block. */
    fun payload(sessionId: String, blockId: String): JsonObject = buildJsonObject {
        put("session_id", sessionId)
        put("block_id", blockId)
        put("key", toJson())
    }

    companion object {
        private val named = mapOf(
            '`' to "backquote", '\\' to "backslash", '[' to "bracket_left", ']' to "bracket_right", ',' to "comma", '=' to "equal",
            '-' to "minus", '.' to "period", '\'' to "quote", ';' to "semicolon", '/' to "slash", ' ' to "space",
        )
        private val shifted = mapOf(
            '~' to '`', '|' to '\\', '{' to '[', '}' to ']', '<' to ',', '+' to '=', '_' to '-', '>' to '.', '"' to '\'', ':' to ';', '?' to '/',
            '!' to '1', '@' to '2', '#' to '3', '$' to '4', '%' to '5', '^' to '6', '&' to '7', '*' to '8', '(' to '9', ')' to '0',
        )

        /** Names the key that types [c] on a US keyboard, and whether it needs shift. */
        fun physical(c: Char): Triple<String, Char, Boolean>? {
            val shift = c.isUpperCase() && c in 'A'..'Z' || c in shifted
            val base = shifted[c] ?: c.lowercaseChar()
            val name = when (base) {
                in 'a'..'z' -> "key_$base"
                in '0'..'9' -> "digit_$base"
                else -> named[base] ?: return null
            }
            return Triple(name, base, shift)
        }

        /** Plain text, whatever its length. Single characters keep their key, so bindings can match. */
        fun text(s: String, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false, meta: Boolean = false): KeyInput {
            val p = if (s.length == 1) physical(s[0]) else null
            if (p == null) return KeyInput("unidentified", ctrl, alt, shift, meta, text = s)
            val (name, base, needsShift) = p
            // A control or command chord types nothing by itself.
            val typed = if (ctrl || meta) "" else s
            return KeyInput(name, ctrl, alt, shift || needsShift, meta, typed, base.code)
        }

        private val aliases = mapOf(
            "esc" to "escape", "return" to "enter", "del" to "delete", "pgup" to "page_up", "pgdn" to "page_down", "up" to "arrow_up",
            "down" to "arrow_down", "left" to "arrow_left", "right" to "arrow_right", "ins" to "insert",
        )

        /** Reads a shortcut such as "ctrl+shift+c", "alt+enter" or "f5". */
        fun parse(spec: String): KeyInput? {
            val t = spec.trim()
            if (t.isEmpty()) return null
            val cut = if (t.endsWith("+")) t.length - 1 else t.lastIndexOf('+') + 1
            val mods = t.substring(0, cut).split('+').filter { it.isNotBlank() }.map { it.trim().lowercase() }
            if (mods.any { it !in setOf("ctrl", "control", "alt", "opt", "option", "shift", "cmd", "super", "meta") }) return null
            val ctrl = "ctrl" in mods || "control" in mods
            val alt = mods.any { it == "alt" || it == "opt" || it == "option" }
            val shift = "shift" in mods
            val meta = mods.any { it == "cmd" || it == "super" || it == "meta" }
            val key = t.substring(cut)
            if (key.length == 1) {
                val c = key[0]
                return text(if (shift) c.uppercase() else c.lowercase(), ctrl, alt, shift, meta)
            }
            val k = key.lowercase()
            if (k == "space") return text(" ", ctrl, alt, shift, meta)
            val name = aliases[k] ?: k
            val known = name in setOf(
                "escape", "enter", "tab", "backspace", "delete", "insert", "home", "end", "page_up", "page_down", "arrow_up", "arrow_down", "arrow_left", "arrow_right",
            ) || Regex("f([1-9]|1[0-9]|2[0-4])").matches(name)
            return if (known) KeyInput(name, ctrl, alt, shift, meta) else null
        }
    }
}
