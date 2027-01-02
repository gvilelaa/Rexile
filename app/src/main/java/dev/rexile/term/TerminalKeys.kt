package dev.rexile.term

import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import androidx.core.R
import dev.rexile.core.EnterRole
import dev.rexile.core.KeyInput
import dev.rexile.core.TerminalSession
import dev.rexile.data.*

/** What is typed into a [TerminalView]: on Android's keyboard, on a hardware one and on the key bar. */
internal class TerminalKeys(private val view: TerminalView) {
    /** Text an input method is still working on, such as pinyin before a choice. */
    private var input: TerminalInput? = null
    var compose = ""
        private set

    /**
     * Sends the word the keyboard is still holding, so that whatever comes next reaches the program after it.
     * The keyboard is told to start over, or it would send the word again.
     */
    fun commitTyping() {
        // Before the reset, which can make Android close the connection of a view that's going away.
        val word = compose
        val open = input?.reset() == true
        if (word.isEmpty()) {
            if (open) restart()
            return
        }
        setCompose("")
        typeText(word)
        restart()
    }

    fun send(k: KeyInput) = send(k, typed = false)

    /** Return on the key bar or Android's keyboard. Unlike an Enter that's part of a shortcut, it can start a line instead. */
    fun pressReturn() = send(KeyInput("enter"), typed = true)

    private fun send(k: KeyInput, typed: Boolean) {
        press(prepare(k) ?: return, typed)
    }

    /** Sends a key that must not wait for a connection. False if there's none to send it on. */
    fun sendNow(k: KeyInput): Boolean {
        val key = prepare(k) ?: return true
        view.jumpIfScrolled()
        return view.session?.keyNow(key) == true
    }

    /** [k] with what's latched on the bar, or null if a binding took it. */
    private fun prepare(k: KeyInput): KeyInput? {
        commitTyping()
        val (c, a, s) = view.mods.take()
        val key = if (c || a || s) k.copy(ctrl = k.ctrl || c, alt = k.alt || a, shift = k.shift || s) else k
        return key.takeUnless { view.host?.onKey(it) == true }
    }

    /**
     * Sends a key that doesn't come from a hardware keyboard, and folds the one on the screen if that sent a message.
     * Only a [typed] Return can start a line instead.
     */
    private fun press(k: KeyInput, typed: Boolean) {
        view.jumpIfScrolled()
        val s = view.session ?: return
        val line = if (typed && view.settings.returnStartsLine && k.key == "enter") EnterRole.lineKey(s.hub.state.value.blocks[s.blockId]) else null
        // Finding out reads the whole screen, so other keys don't.
        val sends = (view.settings.hideKeyboardAfterSend || line != null) && k.key == "enter" && enterRole(s, k) == EnterRole.Send
        if (sends && line != null) {
            s.key(line)
            return
        }
        // Typing that waits for the connection can still come back as a draft, and there's no reply to read yet.
        if (s.key(k) && sends) view.hideKeyboard()
    }

    private fun enterRole(s: TerminalSession, k: KeyInput) =
        EnterRole.of(k, s.hub.state.value.blocks[s.blockId], view.watcher.shown() ?: s.screen(), view.frame.altScreen)

    fun typeText(text: String) {
        if (text.isEmpty()) return
        view.cursor.wake()
        val (c, a, s) = view.mods.take()
        val split = Character.charCount(text.codePointAt(0))
        val head = text.take(split).let { if (s) it.uppercase() else it }
        // A single letter may continue a shortcut, such as the c of ctrl+b c.
        if ((c || a || text.length == 1) && view.host?.onKey(KeyInput.text(head, ctrl = c, alt = a)) == true) {
            if (text.length > split) view.session?.type(text.drop(split))
            return
        }
        view.jumpIfScrolled()
        if (c || a || s) {
            view.session?.key(KeyInput.text(head, ctrl = c, alt = a))
            if (text.length > split) view.session?.type(text.drop(split))
        } else {
            view.session?.type(text)
        }
    }

    fun connect(out: EditorInfo): InputConnection {
        // Never a password field unless someone chose it, not even for a password: Gboard pins a row of numbers over the
        // letters on any of them. Asking it neither to suggest nor to learn keeps what's typed at a prompt out of its dictionary.
        val secret = view.hidden || view.frame.passwordInput
        val literal = view.settings.textInput == TextInput.Literal
        val text = InputType.TYPE_CLASS_TEXT
        out.inputType =
            // Without suggestions Gboard still turns two spaces into a full stop. In a password that shows it types what it's told.
            if (literal) text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            else if (secret || !view.settings.autocorrect) text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            else text or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE or
            if (secret || view.settings.incognito) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
        // Pictures from the keyboard's clipboard or its own search.
        out.contentMimeTypes = arrayOf("image/*")
        out.initialSelStart = 0
        out.initialSelEnd = 0
        retire()
        return object : TerminalInput(
            view, !secret && view.settings.autocorrect, ::typeText,
            { view.jumpIfScrolled(); view.session?.key(KeyInput(it)) },
            { word ->
                view.host?.onTyping()
                setCompose(word)
                if (view.mods.any || view.host?.inSequence == true) commitTyping()
            },
            { a, b, start, end -> view.inputMethods.updateSelection(view, a, b, start, end) },
            ::pressReturn, literal, compose,
        ) {
            override fun commitContent(content: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
                if (flags and INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0 && runCatching { content.requestPermission() }.isFailure) return false
                view.host?.onPasteFiles(listOf(content.contentUri)) { content.releasePermission() } ?: return false
                return true
            }

            override fun performEditorAction(actionCode: Int): Boolean {
                pressReturn()
                return true
            }

            override fun sendKeyEvent(e: KeyEvent): Boolean {
                if (e.keyCode == KeyEvent.KEYCODE_DEL && !view.mods.any && compose.isEmpty() && !editable.isNullOrEmpty()) {
                    if (e.action == KeyEvent.ACTION_DOWN) backspace()
                    return true
                }
                if (e.keyCode == KeyEvent.KEYCODE_DEL && e.action == KeyEvent.ACTION_DOWN) backspaced()
                if (e.action == KeyEvent.ACTION_DOWN) view.onKeyDown(e.keyCode, e) else view.onKeyUp(e.keyCode, e)
                return true
            }

            override fun performContextMenuAction(id: Int): Boolean {
                when (id) {
                    android.R.id.paste, android.R.id.pasteAsPlainText -> view.pasteClipboard()
                    android.R.id.copy -> view.copySelection()
                    android.R.id.selectAll -> view.selectAll()
                    else -> return false
                }
                return true
            }
        }.also { input = it }
    }

    private fun setCompose(s: String) {
        if (compose == s) return
        compose = s
        view.kept.follow()
        view.invalidate()
    }

    /** The hardware key that's held, and what it does each time it repeats. */
    private var repeating: Pair<Int, () -> Unit>? = null
    private val repeater = object : Runnable {
        override fun run() {
            val (_, again) = repeating ?: return
            again()
            view.postDelayed(this, view.settings.keyRepeatInterval.toLong())
        }
    }

    /** Null when Android should handle the key. */
    fun down(code: Int, e: KeyEvent): Boolean? {
        if (view.session == null) return null
        // The app repeats keys on its own clock, so that the settings apply.
        if (e.repeatCount > 0) return true
        if (code == KeyEvent.KEYCODE_BACK) return null
        val hardware = e.device?.isVirtual == false
        val k = HardwareKeys.translate(code, e) ?: return null
        commitTyping()
        val (c, a, s) = view.mods.take()
        val sent = k.copy(ctrl = k.ctrl || c, alt = k.alt || a, shift = k.shift || s)
        stopRepeating()
        val held = sent.copy(action = "repeat")
        val again: (() -> Unit)?
        if (view.host?.onKey(sent) == true) {
            again = if (view.host?.repeats == true) ({ view.host?.onKey(held) }) else null
        } else {
            if (hardware) {
                view.jumpIfScrolled()
                view.session?.key(sent)
            } else press(sent, typed = true)
            val letter = !sent.ctrl && !sent.alt && !sent.meta && sent.text.singleOrNull()?.isLetter() == true
            again = if (letter && !view.settings.repeatLetters) null else ({ view.session?.key(held) })
        }
        if (hardware && view.settings.keyRepeat && again != null) {
            repeating = code to again
            view.postDelayed(repeater, view.settings.keyRepeatDelay.toLong())
        }
        return true
    }

    /** The same for a key that's let go. */
    fun up(code: Int, e: KeyEvent): Boolean? {
        if (repeating?.first == code) stopRepeating()
        return if (code == KeyEvent.KEYCODE_BACK || HardwareKeys.translate(code, e) == null) null else true
    }

    fun stopRepeating() {
        view.removeCallbacks(repeater)
        repeating = null
    }

    /** Tells the keyboard to start over. */
    fun restart() = view.inputMethods.restartInput(view)

    /** The connection that the keyboard has no longer counts. */
    fun retire() { input?.retire() }
}
