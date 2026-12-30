package dev.rexile.term

import android.icu.text.BreakIterator
import android.text.Editable
import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest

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
    private val enter: () -> Unit = { type("\n") },
    /** Sends a word as it's written, for keyboards that compose without being asked to. */
    private val literal: Boolean = false,
    /** A word that the last connection was still composing. The keyboard has forgotten it, so it goes out before what comes next. */
    private var held: String = "",
) : BaseInputConnection(view, true) {
    private var sent = ""
    private var depth = 0
    private var active = true
    private var extraBackspaces = 0
    private var deletes = 0
    private var entered = false

    /**
     * The code units and code points of each character sent, while the text itself isn't kept. Gboard remembers an emoji
     * that it typed and then asks to delete all of its units at once, which is still one character.
     */
    private val sizes = ArrayDeque<Pair<Int, Int>>()

    override fun getCursorCapsMode(reqModes: Int) = 0

    /**
     * Samsung Keyboard asks this for its place in the text before it reopens a word, as it does for a letter after a full stop.
     * Without an answer it takes the start of the text for it, and the word is there twice.
     */
    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
        val e = editable
        if (!rememberText || e == null) return null
        return ExtractedText().apply {
            text = e.toString()
            partialStartOffset = -1
            selectionStart = Selection.getSelectionStart(e)
            selectionEnd = Selection.getSelectionEnd(e)
        }
    }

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
        // Last, because the key clears what's remembered here.
        if (mirror(e)) enter()
    }

    /** Sends what changed. True if Enter comes after it. */
    private fun mirror(e: Editable): Boolean {
        val start = getComposingSpanStart(e)
        val end = getComposingSpanEnd(e)
        // A composing suffix stays local until accepted, except what the program already has of it: reopening
        // an existing word alone must never remove it from the remote prompt.
        val pending = if (!literal && start >= 0 && end == e.length) maxOf(start, sent.commonPrefixWith(e).length) else e.length
        val next = whole(e.substring(0, pending))
        val common = sent.commonPrefixWith(next).length
        if (extraBackspaces > 0 || deletes > 0 || next != sent) release()
        val gone = characters(sent.substring(common)).size
        repeat(gone + extraBackspaces) { erase("backspace") }
        repeat(deletes) { erase("delete") }
        extraBackspaces = 0
        deletes = 0
        var added = next.substring(common)
        val enters = entered && added.endsWith('\n')
        entered = false
        if (enters) added = added.dropLast(1)
        sent = next
        if (!rememberText) {
            repeat(gone) { sizes.removeLastOrNull() }
            characters(added).forEach { sizes += it.length to it.codePointCount(0, it.length) }
            while (sizes.size > 512) sizes.removeFirst()
        }
        if (added.isNotEmpty()) type(added)
        composing(held + whole(e.substring(pending)))
        if (!active) return enters
        if (start < 0) {
            val cut = if (!rememberText) e.length else maxOf(e.length - 512, e.lastIndexOf('\n') + 1)
            if (cut > 0) {
                val offset = if (e.getOrNull(cut)?.isLowSurrogate() == true) cut + 1 else cut
                e.delete(0, offset)
                sent = whole(e.toString())
            }
        }
        selection(Selection.getSelectionStart(e), Selection.getSelectionEnd(e), start, end)
        return enters
    }

    /** Leaves out halves of characters, which some keyboards write or delete one at a time. They can't be sent. */
    private fun whole(s: String) = if (s.none { it.isSurrogate() }) s else buildString {
        s.codePoints().forEach { if (it !in 0xD800..0xDFFF) appendCodePoint(it) }
    }

    /**
     * What someone sees as single characters. Each is erased with one backspace, although programs disagree on one made of
     * several code points, such as an emoji with a skin tone: some take it whole, others a part at a time. More could be too many.
     */
    private fun characters(s: String): List<String> {
        if (s.length < 2) return if (s.isEmpty()) emptyList() else listOf(s)
        val breaks = BreakIterator.getCharacterInstance()
        breaks.setText(s)
        var from = 0
        return generateSequence { breaks.next().takeIf { it != BreakIterator.DONE } }.map { to -> s.substring(from, to).also { from = to } }.toList()
    }

    /** How many characters that aren't kept here [length] units or code points before the cursor are. */
    private fun unseen(length: Int, points: Boolean): Int {
        var left = length
        var count = 0
        while (left > 0) {
            val size = sizes.removeLastOrNull()
            left -= if (size == null) 1 else if (points) size.second else size.first
            count++
        }
        return count
    }

    /** A Backspace that went to the program another way. */
    fun backspaced() { sizes.removeLastOrNull() }

    /** One press of Backspace, which takes a whole visible character as it does in any text field. */
    fun backspace(): Boolean {
        val e = editable ?: return false
        val at = Selection.getSelectionStart(e).coerceAtLeast(0)
        return deleteSurroundingText(characters(e.substring(0, at)).lastOrNull()?.length ?: 1, 0)
    }

    private fun release() {
        if (held.isEmpty()) return
        val word = held
        held = ""
        type(word)
    }

    /** The view lost the keyboard, which is when a composed word goes out too. */
    override fun closeConnection() {
        super.closeConnection()
        if (!active || held.isEmpty()) return
        release()
        composing("")
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        val e = editable ?: return false
        // Many keyboards press Enter by typing it, alone or after the word they were composing. Other text with a line
        // break in it was pasted from the keyboard's clipboard.
        entered = text.isNotEmpty() && text.indexOf('\n') == text.length - 1 && (text.length == 1 || getComposingSpanStart(e) >= 0)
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
        extraBackspaces += unseen(before.coerceIn(0, 200) - left, points)
        deletes += (after.coerceIn(0, 200) - right).coerceAtLeast(0)
        return if (points) super.deleteSurroundingTextInCodePoints(before.coerceIn(0, 200), after.coerceIn(0, 200))
        else super.deleteSurroundingText(before.coerceIn(0, 200), after.coerceIn(0, 200))
    }

    /** Forgets everything. True if the keyboard was still at a word, which it would send again. */
    fun reset(): Boolean {
        val open = editable?.let { getComposingSpanStart(it) >= 0 } == true
        val hadText = !editable.isNullOrEmpty()
        sent = ""
        held = ""
        extraBackspaces = 0
        deletes = 0
        entered = false
        editable?.let {
            removeComposingSpans(it)
            it.clear()
            Selection.setSelection(it, 0)
        }
        if (active && hadText) selection(0, 0, -1, -1)
        return open
    }

    fun retire() {
        active = false
        reset()
    }
}
