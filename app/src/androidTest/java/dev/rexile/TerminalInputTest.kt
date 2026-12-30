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

    @Test fun noContextForSecrets() {
        val ime = input(false)
        ime.commitText("secret", 1)
        assertEquals("", ime.getTextBeforeCursor(100, 0).toString())
        assertEquals("secret", line.toString())
    }
}
