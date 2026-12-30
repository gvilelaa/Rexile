package dev.rexile

import android.content.ClipData
import android.net.Uri
import android.view.View
import android.view.inputmethod.CorrectionInfo
import androidx.test.core.app.ApplicationProvider
import dev.rexile.term.TerminalInput
import dev.rexile.ui.droppedFiles
import org.junit.Assert.assertEquals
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
        assertEquals("secret", line.toString())
    }
}
