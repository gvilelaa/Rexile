package dev.rexile

import android.content.ClipData
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.ExtractedTextRequest
import androidx.test.core.app.ApplicationProvider
import dev.rexile.term.TerminalInput
import dev.rexile.ui.droppedFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class TerminalInputTest {
    private val line = StringBuilder()
    private fun input(remember: Boolean = true) = TerminalInput(
        View(ApplicationProvider.getApplicationContext()), remember, { line.append(it) },
        { line.delete(line.offsetByCodePoints(line.length, -1), line.length) },
        {}, { _, _, _, _ -> },
    )

    @Test fun dropsOnlyAcceptContentAndNeverInterpretText() {
        val image = Uri.parse("content://photos/1")
        val document = Uri.parse("content://documents/2")
        val clip = ClipData.newRawUri("image", image)
        clip.addItem(ClipData.Item(image))
        clip.addItem(ClipData.Item(document))
        assertEquals(listOf(image, document), clip.droppedFiles())
        clip.addItem(ClipData.Item(Uri.parse("file:///private")))
        assertEquals(null, clip.droppedFiles())
        assertEquals(null, ClipData.newPlainText("text", "echo hello\n").droppedFiles())
    }

    @Test fun revisitsCommittedText() {
        val ime = input()
        ime.commitText("ola mndo ", 1)
        assertEquals("ola mndo ", ime.getTextBeforeCursor(40, 0).toString())
        ime.setComposingRegion(4, 8)
        ime.commitText("mundo", 1)
        assertEquals("ola mundo ", line.toString())
        ime.commitCorrection(CorrectionInfo(0, "ola", "olá"))
        assertEquals("olá mundo ", line.toString())
        ime.commitCorrection(CorrectionInfo(0, "ola", "olá"))
        assertEquals("olá mundo ", line.toString())
    }

    @Test fun batchesAndUnicode() {
        val ime = input()
        ime.commitText("um 🦖", 1)
        ime.deleteSurroundingText(2, 0)
        assertEquals("um ", line.toString())
        ime.beginBatchEdit()
        ime.deleteSurroundingText(3, 0)
        ime.commitText("dois ", 1)
        ime.endBatchEdit()
        assertEquals("dois ", line.toString())
    }

    @Test fun commandsAndExplicitShift() {
        val ime = input()
        assertEquals(0, ime.getCursorCapsMode(-1))
        ime.setComposingText("codex", 1)
        ime.commitText("Codex ", 1)
        ime.setComposingText("README", 1)
        ime.finishComposingText()
        assertEquals("codex README", line.toString())
        ime.reset()
        ime.setComposingText("claude", 1)
        ime.commitText("Claude", 1)
        assertEquals("codex READMEclaude", line.toString())
    }

    @Test fun enterIsPressedOnceAndAPasteNeverPressesIt() {
        val sent = ArrayList<String>()
        for (remember in listOf(true, false)) {
            val ime = TerminalInput(
                View(ApplicationProvider.getApplicationContext()), remember, { sent += it }, { sent += it }, {}, { _, _, _, _ -> }, { sent += "ENTER" },
            )
            fun expect(vararg all: String) { assertEquals(all.toList(), sent); sent.clear() }
            ime.commitText("ls", 1)
            ime.commitText("\n", 1)
            expect("ls", "ENTER")
            ime.setComposingText("olá", 1)
            ime.commitText("olá\n", 1)
            expect("olá", "ENTER")
            // The word and the key as one edit, with a correction on the way.
            ime.setComposingText("teh", 1)
            ime.beginBatchEdit()
            ime.commitText("the", 1)
            ime.commitText("\n", 1)
            ime.endBatchEdit()
            expect("the", "ENTER")
            // Gboard on Android 10.
            ime.setComposingText("ola", 1)
            ime.beginBatchEdit()
            ime.commitText("Olá\n", 1)
            ime.setComposingText("", 1)
            ime.endBatchEdit()
            expect("Olá", "ENTER")
            ime.setComposingText("a", 1)
            ime.finishComposingText()
            ime.commitText("\n", 1)
            ime.commitText("\n", 1)
            expect("a", "ENTER", "ENTER")
            ime.commitText("echo 1\n", 1)
            ime.commitText("echo 2\necho 3", 1)
            expect("echo 1\n", "echo 2\necho 3")
            ime.commitText("", 1)
            expect()
        }
    }

    /** What a keyboard says goes to [sent] at once, with “<” for a backspace. */
    private fun literal(sent: StringBuilder, held: String = "", pending: (String) -> Unit = {}) = TerminalInput(
        View(ApplicationProvider.getApplicationContext()), false, { sent.append(it) }, { sent.append('<') }, pending, { _, _, _, _ -> }, { sent.append('⏎') }, true, held,
    )

    @Test fun literalInputWaitsForNoWordAndRemembersNone() {
        val sent = StringBuilder()
        val shown = ArrayList<String>()
        val ime = literal(sent) { shown += it }
        fun expect(all: String) { assertEquals(all, sent.toString()); sent.clear() }
        for (c in "git -C ~/a.b  x") ime.commitText(c.toString(), 1)
        expect("git -C ~/a.b  x")
        assertEquals("", ime.getTextBeforeCursor(100, 0).toString())
        // Nothing here to correct, so all a keyboard can do is erase what the program has.
        ime.deleteSurroundingText(2, 0)
        expect("<<")
        // Some compose all the same.
        ime.setComposingText("s", 1)
        expect("s")
        ime.setComposingText("so", 1)
        expect("o")
        ime.setComposingText("só", 1)
        expect("<ó")
        ime.commitText("só ", 1)
        expect(" ")
        assertEquals("", ime.getTextBeforeCursor(100, 0).toString())
        ime.setComposingText("ls", 1)
        ime.commitText("ls\n", 1)
        expect("ls⏎")
        assertEquals(setOf(""), shown.toSet())
        // A key from the bar in the middle of a word. Only then does the keyboard have to start over.
        ime.setComposingText("vi", 1)
        assertEquals(true, ime.reset())
        assertEquals(false, ime.reset())
        expect("vi")
    }

    @Test fun aWordFromTheLastConnectionGoesOutOnceAndFirst() {
        for (literal in listOf(true, false)) {
            val sent = StringBuilder()
            var shown = "hel"
            fun next() = if (literal) literal(sent, "hel") { shown = it } else TerminalInput(
                View(ApplicationProvider.getApplicationContext()), true, { sent.append(it) }, { sent.append('<') }, { shown = it }, { _, _, _, _ -> }, { sent.append('⏎') }, false, "hel",
            )
            fun expect(what: String, all: String, f: (TerminalInput) -> Unit) {
                shown = "hel"
                val ime = next()
                // Keyboards do this as they start.
                ime.finishComposingText()
                assertEquals("$what, too early", "", sent.toString())
                assertEquals(what, "hel", shown)
                f(ime)
                assertEquals(what, all, sent.toString())
                assertEquals(what, "", shown)
                sent.clear()
            }
            expect("A letter", "helo ") { it.commitText("o", 1); it.commitText(" ", 1) }
            expect("A composed word", "helo ") { it.setComposingText("o", 1); if (!literal) assertEquals("helo", shown); it.commitText("o ", 1) }
            expect("Return", "hel⏎") { it.commitText("\n", 1) }
            expect("Backspace", "hel<") { it.deleteSurroundingText(1, 0) }
            expect("Closing the keyboard", "hel") { it.closeConnection() }
            shown = "hel"
            next().apply { retire(); closeConnection(); commitText("", 1) }
            assertEquals("Another connection has it", "", sent.toString())
        }
    }

    @Test fun noContextForSecrets() {
        val ime = input(false)
        ime.commitText("secret", 1)
        assertEquals("", ime.getTextBeforeCursor(100, 0).toString())
        // Not even the word a keyboard is still composing.
        ime.setComposingText("more", 1)
        assertEquals(null, ime.getExtractedText(ExtractedTextRequest(), 0))
        assertEquals("secret", line.toString())
    }

    /** What the server gets, with “<” for a backspace, and the word that waits here. Halves of characters fail at once. */
    private class Prompt(remember: Boolean = true, literal: Boolean = false) {
        val sent = StringBuilder()
        var shown = ""
        val ime = TerminalInput(
            View(ApplicationProvider.getApplicationContext()), remember, { sent.append(well(it)) }, { sent.append(if (it == "backspace") '<' else '>') },
            { shown = well(it) }, { _, _, _, _ -> }, { sent.append('⏎') }, literal,
        )

        private fun well(s: String) = s.also { assertFalse("Half a character in “$it”", it.codePoints().anyMatch { c -> c in 0xD800..0xDFFF }) }
        fun edit(f: TerminalInput.() -> Unit) { ime.beginBatchEdit(); ime.f(); ime.endBatchEdit() }
        fun expect(all: String, waiting: String = "") {
            assertEquals(all, sent.toString())
            assertEquals(waiting, shown)
            sent.clear()
        }
    }

    /**
     * Synthetic, from a recording of Samsung Keyboard on Android 13. After a full stop it takes its place in the text from the
     * extracted text, and without one from the start.
     */
    @Test fun samsungKeyboardReopensAWordAfterAFullStop() {
        fun Prompt.letterAfterStop(letter: String) {
            val before = ime.getTextBeforeCursor(64, 0).toString().substringAfterLast(' ')
            val at = ime.getExtractedText(ExtractedTextRequest(), 0)?.let { it.startOffset + it.selectionStart } ?: 0
            ime.setComposingRegion(maxOf(at - before.length, 0), at)
            ime.setComposingText(before + letter, 1)
        }
        fun Prompt.stop() { ime.finishComposingText(); ime.commitText(".", 1); ime.finishComposingText() }
        for (start in listOf("", "cat ", "x".repeat(700) + " ")) Prompt().apply {
            ime.commitText(start, 1)
            ime.setComposingText("a", 1)
            expect(start, "a")
            stop()
            letterAfterStop("b")
            expect("a.", "b")
            stop()
            letterAfterStop("c")
            ime.commitText("a.b.c ", 1)
            expect("b.c ")
            val kept = ime.getExtractedText(ExtractedTextRequest(), 0)!!
            assertEquals(ime.getTextBeforeCursor(9_000, 0).toString(), kept.text.toString())
            assertEquals(minOf(512, start.length + 6), kept.text.length)
            assertEquals(kept.text.length, kept.selectionEnd)
        }
    }

    /** Synthetic: the calls that Android documents for composing, in the order that these ways of writing need. */
    @Test fun composedScriptsArriveOnceAndOnlyWhenAccepted() {
        for (remember in listOf(true, false)) Prompt(remember).apply {
            // Pinyin, one half chosen before the other.
            for (s in listOf("n", "ni", "ni h", "ni hao")) { ime.setComposingText(s, 1); expect("", s) }
            edit { commitText("你", 1); setComposingText("hao", 1) }
            expect("你", "hao")
            ime.commitText("好", 1)
            expect("好")
            // Zhuyin
            for (s in listOf("ㄓ", "ㄓㄨ", "ㄓㄨˋ", "註")) { ime.setComposingText(s, 1); expect("", s) }
            ime.finishComposingText()
            expect("註")
            // Japanese, with a candidate that's passed over.
            for (s in listOf("k", "か", "かn", "かん", "かんj", "かんじ", "漢字", "感じ")) { ime.setComposingText(s, 1); expect("", s) }
            ime.commitText("感じ", 1)
            expect("感じ")
            // Hangul: a consonant moves on to the next syllable.
            for (s in listOf("ㅎ", "하", "한")) { ime.setComposingText(s, 1); expect("", s) }
            edit { commitText("하", 1); setComposingText("나", 1) }
            expect("하", "나")
            edit { finishComposingText(); commitText("\n", 1) }
            expect("나⏎")
            // Taken back, by the keyboard and with Backspace.
            ime.setComposingText("ni", 1)
            ime.setComposingText("n", 1)
            ime.setComposingText("", 1)
            ime.finishComposingText()
            expect("")
            ime.setComposingText("か", 1)
            ime.commitText("", 1)
            expect("")
        }
    }

    @Test fun acceptedTextCanBeConvertedAgain() {
        Prompt().apply {
            ime.commitText("x 漢字", 1)
            expect("x 漢字")
            // Opened and left alone.
            ime.setComposingRegion(2, 4)
            ime.finishComposingText()
            expect("")
            ime.setComposingRegion(2, 4)
            ime.setComposingText("かんじ", 1)
            expect("<<", "かんじ")
            ime.setComposingText("感じ", 1)
            expect("", "感じ")
            ime.commitText("感じ", 1)
            expect("感じ")
            // Backspace in a word that's open again shows at once.
            ime.commitText(" git", 1)
            ime.setComposingRegion(5, 8)
            ime.setComposingText("gi", 1)
            expect(" git<")
            ime.setComposingText("gin", 1)
            expect("", "n")
            ime.commitText("gin ", 1)
            expect("n ")
        }
    }

    @Test fun oneBackspaceForEachVisibleCharacter() {
        val seen = mapOf(
            "a face" to "😀", "a heart with a variation selector" to "❤️", "a skin tone" to "👍🏽", "a ZWJ sequence" to "👨‍👩‍👧", "a flag" to "🇧🇷", "a key cap" to "1️⃣",
            "a combining accent" to "e\u0301", "a character outside of the BMP" to "𠮷", "Han" to "你", "Hangul" to "한", "Hangul in parts" to "\u1112\u1161\u11ab",
        )
        for ((name, c) in seen) {
            fun expect(how: String, all: String, f: Prompt.() -> Unit) = Prompt().run {
                ime.commitText("ab$c", 1)
                sent.clear()
                f()
                assertEquals("$name $how", all, sent.toString())
                assertEquals("$name $how", "ab", ime.getTextBeforeCursor(100, 0).toString())
            }
            expect("by units", "<") { ime.deleteSurroundingText(c.length, 0) }
            expect("by code points", "<") { ime.deleteSurroundingTextInCodePoints(c.codePointCount(0, c.length), 0) }
            expect("with Backspace", "<") { ime.backspace() }
            expect("and written again", "<$c<") { ime.backspace(); ime.commitText(c, 1); ime.backspace() }
        }
        // Half by half, as a keyboard that only counts units does.
        Prompt().apply {
            ime.commitText("a😀", 1)
            ime.deleteSurroundingText(1, 0)
            ime.deleteSurroundingText(1, 0)
            expect("a😀<")
            ime.commitText("b", 1)
            ime.deleteSurroundingText(1, 0)
            expect("b<")
            // Nothing left here, so the program takes it from what it has.
            repeat(2) { ime.backspace() }
            expect("<<")
        }
    }

    /** Gboard on Android 16 deletes an emoji that it typed by its units, even where it can't read any text. Synthetic, from a recording. */
    @Test fun anEmojiIsOneCharacterWhereNoTextIsKept() {
        for (literal in listOf(false, true)) Prompt(remember = false, literal = literal).apply {
            for (s in listOf("a", "b", "😀", "☺️", "👍🏽", "x")) ime.commitText(s, 1)
            expect("ab😀☺️👍🏽x")
            assertEquals("", ime.getTextBeforeCursor(100, 0).toString())
            ime.backspaced()
            ime.deleteSurroundingText(4, 0)
            ime.deleteSurroundingText(2, 0)
            expect("<<")
            ime.deleteSurroundingTextInCodePoints(1, 0)
            expect("<")
            // Several at once are as many as they are, also beyond what was typed here.
            ime.deleteSurroundingText(4, 0)
            expect("<<<<")
            ime.setComposingText("你😀", 1)
            ime.commitText("你😀", 1)
            sent.clear()
            ime.deleteSurroundingText(3, 0)
            expect("<<")
        }
    }

    /** Synthetic, from recordings of Gboard on Android 16, which corrects by position since Android 14. */
    @Test fun replacesByPosition() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        Prompt().apply {
            ime.commitText("ls ", 1)
            ime.replaceText(2, 3, ". ", 1, null)
            expect("ls <. ")
            ime.reset()
            ime.commitText("a👍🏽 ", 1)
            ime.replaceText(1, 6, "你好", 1, null)
            expect("a👍🏽 <<你好")
            // A word that waits goes with what replaces it.
            ime.setComposingText("ni", 1)
            expect("", "ni")
            ime.replaceText(3, 5, "尼", 1, null)
            expect("尼")
            // Half of a character, and places that aren't there.
            ime.reset()
            ime.commitText("x😀", 1)
            ime.replaceText(2, 3, "", 1, null)
            expect("x😀<")
            ime.replaceText(90, 99, "y", 1, null)
            expect("y")
        }
    }

    /** Whatever is accepted, changed or cut by position, the halves of a character never part. */
    @Test fun longLinesKeepWholeCharacters() {
        Prompt().apply {
            for (i in 0 until 400) ime.commitText(if (i % 3 == 0) "a" else "😀", 1)
            assertEquals(400, sent.codePointCount(0, sent.length))
            val kept = ime.getTextBeforeCursor(9_000, 0).toString()
            assertTrue("${kept.length}", kept.length in 510..512)
            assertFalse(kept[0].isLowSurrogate())
            sent.clear()
            ime.setComposingText("你", 1)
            ime.commitText("你", 1)
            expect("你")
        }
    }

    @Test fun literalInputSendsCompositionAsItChanges() {
        Prompt(remember = false, literal = true).apply {
            for (s in listOf("ㅎ", "하", "한")) ime.setComposingText(s, 1)
            ime.commitText("한", 1)
            expect("ㅎ<하<한")
            for (s in listOf("n", "ni", "你")) ime.setComposingText(s, 1)
            ime.commitText("你", 1)
            expect("ni<<你")
        }
    }
}
