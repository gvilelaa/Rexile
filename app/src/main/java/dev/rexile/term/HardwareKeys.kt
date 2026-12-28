package dev.rexile.term

import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.rexile.core.KeyInput

/** Maps Android key events to Rex keys. */
object HardwareKeys {
    private val named = mapOf(
        KeyEvent.KEYCODE_ENTER to "enter", KeyEvent.KEYCODE_NUMPAD_ENTER to "enter", KeyEvent.KEYCODE_TAB to "tab",
        KeyEvent.KEYCODE_ESCAPE to "escape", KeyEvent.KEYCODE_DEL to "backspace", KeyEvent.KEYCODE_FORWARD_DEL to "delete",
        KeyEvent.KEYCODE_INSERT to "insert", KeyEvent.KEYCODE_MOVE_HOME to "home", KeyEvent.KEYCODE_MOVE_END to "end",
        KeyEvent.KEYCODE_PAGE_UP to "page_up", KeyEvent.KEYCODE_PAGE_DOWN to "page_down", KeyEvent.KEYCODE_DPAD_UP to "arrow_up",
        KeyEvent.KEYCODE_DPAD_DOWN to "arrow_down", KeyEvent.KEYCODE_DPAD_LEFT to "arrow_left", KeyEvent.KEYCODE_DPAD_RIGHT to "arrow_right",
    ) + (0..11).associate { KeyEvent.KEYCODE_F1 + it to "f${it + 1}" }

    private var accent = 0

    fun translate(code: Int, e: KeyEvent): KeyInput? {
        val ctrl = e.isCtrlPressed
        val meta = e.isMetaPressed
        // Right Alt types characters on many layouts. Only left Alt is a modifier.
        val alt = e.metaState and KeyEvent.META_ALT_LEFT_ON != 0
        val shift = e.isShiftPressed
        named[code]?.let { return KeyInput(it, ctrl, alt, shift, meta) }
        if (KeyEvent.isModifierKey(code) || e.isSystem) return null
        val keep = e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_META_MASK or KeyEvent.META_ALT_LEFT_ON).inv()
        // Without the bit for left Alt, a leftover generic Alt bit would still change the character.
        val state = if (alt && e.metaState and KeyEvent.META_ALT_RIGHT_ON == 0) keep and KeyEvent.META_ALT_ON.inv() else keep
        val raw = e.getUnicodeChar(state)
        if (raw == 0) return null
        if (raw and KeyCharacterMap.COMBINING_ACCENT != 0) {
            if (e.action == KeyEvent.ACTION_DOWN) accent = raw and KeyCharacterMap.COMBINING_ACCENT_MASK
            return KeyInput("unidentified")
        }
        val cp = if (accent != 0 && e.action == KeyEvent.ACTION_DOWN) KeyEvent.getDeadChar(accent, raw).also { accent = 0 }.takeIf { it != 0 } ?: raw else raw
        val base = e.getUnicodeChar(0) and KeyCharacterMap.COMBINING_ACCENT_MASK
        val text = String(Character.toChars(cp))
        val k = KeyInput.text(text, ctrl, alt, shift, meta)
        return if (base != 0) k.copy(codepoint = base) else k
    }
}
