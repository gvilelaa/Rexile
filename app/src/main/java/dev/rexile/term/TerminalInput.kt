package dev.rexile.term

import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CorrectionInfo

/**
 * The IME can revisit a committed word, even across a space. Mirror only recent
 * local typing, never terminal output. Replace the edited suffix in key order.
 */
internal open class TerminalInput(
    view: View,
    private val rememberText: Boolean,
    private val type: (String) -> Unit,
    private val erase: (String) -> Unit,
    private val composing: (String) -> Unit,
    private val selection: (Int, Int, Int, Int) -> Unit,
) : BaseInputConnection(view, true) {
    private var sent = ""
    private var depth = 0
    private var active = true
    private var extraBackspaces = 0
    private var deletes = 0

    override fun getCursorCapsMode(reqModes: Int) = 0

    override fun beginBatchEdit(): Boolean {
        depth++
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (depth > 0 && --depth == 0 && active) sync()
        return depth > 0
    }

    private fun sync() {
        val e = editable ?: return
        val start = getComposingSpanStart(e)
        val end = getComposingSpanEnd(e)
        // A composing suffix stays local until accepted. Reopening an existing
        // word alone must never remove it from the remote prompt.
        val pending = if (end == e.length && start >= sent.length) start else e.length
        val next = e.substring(0, pending)
        val common = sent.commonPrefixWith(next).length
        repeat(sent.codePointCount(common, sent.length) + extraBackspaces) { erase("backspace") }
        repeat(deletes) { erase("delete") }
        extraBackspaces = 0
        deletes = 0
        val added = next.substring(common)
        sent = next
        if (added.isNotEmpty()) type(added)
        composing(e.substring(pending))
        if (!active) return
        if (start < 0) {
            val cut = if (!rememberText) e.length else maxOf(e.length - 512, e.lastIndexOf('\n') + 1)
            if (cut > 0) {
                val offset = if (e.getOrNull(cut)?.isLowSurrogate() == true) cut + 1 else cut
                e.delete(0, offset)
                sent = sent.drop(offset)
            }
        }
        selection(Selection.getSelectionStart(e), Selection.getSelectionEnd(e), start, end)
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        val e = editable ?: return false
        // Some keyboards title-case the first word on acceptance despite
        // caps mode being off. Preserve explicitly typed lowercase commands.
        val word = text.toString().trimEnd()
        val literal = if (getComposingSpanStart(e) == 0 && e.isNotEmpty() &&
            e[0].isLowerCase() && word.equals(e.toString(), ignoreCase = true))
            e.toString() + text.substring(word.length) else text
        return super.commitText(literal, newCursorPosition)
    }

    override fun commitCorrection(info: CorrectionInfo): Boolean {
        val e = editable ?: return false
        val old = info.oldText ?: return false
        val replacement = info.newText ?: return false
        val at = info.offset
        if (at >= 0 && e.toString().startsWith(replacement.toString(), at) && replacement.length >= old.length) return true
        if (old.isEmpty() || at !in 0..(e.length - old.length) || e.substring(at, at + old.length) != old.toString()) return false
        beginBatchEdit()
        e.replace(at, at + old.length, replacement)
        endBatchEdit()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) = deleteAround(beforeLength, afterLength, false)
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) = deleteAround(beforeLength, afterLength, true)

    private fun deleteAround(before: Int, after: Int, points: Boolean): Boolean {
        val e = editable ?: return false
        val start = minOf(Selection.getSelectionStart(e), Selection.getSelectionEnd(e)).coerceAtLeast(0)
        val end = maxOf(Selection.getSelectionStart(e), Selection.getSelectionEnd(e)).coerceAtLeast(start)
        // BaseInputConnection excludes the composing range from surrounding text.
        val from = minOf(start, getComposingSpanStart(e).takeIf { it >= 0 } ?: start)
        val to = maxOf(end, getComposingSpanEnd(e))
        val left = if (points) Character.codePointCount(e, 0, from) else from
        val right = if (points) Character.codePointCount(e, to, e.length) else e.length - to
        extraBackspaces += (before.coerceIn(0, 200) - left).coerceAtLeast(0)
        deletes += (after.coerceIn(0, 200) - right).coerceAtLeast(0)
        return if (points) super.deleteSurroundingTextInCodePoints(before.coerceIn(0, 200), after.coerceIn(0, 200))
        else super.deleteSurroundingText(before.coerceIn(0, 200), after.coerceIn(0, 200))
    }

    fun reset() {
        val hadText = !editable.isNullOrEmpty()
        sent = ""
        extraBackspaces = 0
        deletes = 0
        editable?.let {
            removeComposingSpans(it)
            it.clear()
            Selection.setSelection(it, 0)
        }
        if (active && hadText) selection(0, 0, -1, -1)
    }

    fun retire() {
        active = false
        reset()
    }
}
