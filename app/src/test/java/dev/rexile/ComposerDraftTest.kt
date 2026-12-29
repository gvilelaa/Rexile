package dev.rexile

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.ProcessInfo
import dev.rexile.core.ProgramStatus
import dev.rexile.core.TerminalRecipient
import dev.rexile.ui.Answers
import dev.rexile.ui.ComposerDraft
import dev.rexile.ui.insertText
import dev.rexile.ui.moveCursor
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalFoundationApi::class)
class ComposerDraftTest {
    @Test fun submitAddsExactlyOneReturnAndInsertAddsNone() {
        val paste = Answers.message("two\nlines", enter = false).getValue("parts").jsonArray
        val send = Answers.message("two\nlines").getValue("parts").jsonArray
        assertEquals(1, paste.size)
        assertEquals(paste, send.dropLast(1))
        assertEquals("""{"key":"enter"}""", send.last().toString())
    }

    @Test fun aDelayedReturnBelongsOnlyToTheSameProcessAndPrompt() {
        val process = ProcessInfo("codex", "codex", null, null, null, pid = 17)
        val target = BlockInfo(process = process)
        val ask = ProgramStatus("", ActivityState.Blocked, "permission", null, null, null, null, 1)
        val prompt = target.copy(statuses = mapOf("" to ask))
        assertTrue(TerminalRecipient.sameRecipient(target, target.copy(title = "Updated title")))
        assertTrue(TerminalRecipient.sameRecipient(prompt, prompt))
        assertFalse(TerminalRecipient.sameRecipient(target, target.copy(process = process.copy(pid = 18))))
        assertFalse(TerminalRecipient.sameRecipient(target, target.copy(exited = true)))
        assertFalse(TerminalRecipient.sameRecipient(target, null))
        assertFalse(TerminalRecipient.sameRecipient(target, prompt))
        assertFalse(TerminalRecipient.sameRecipient(prompt, target))
        assertFalse(TerminalRecipient.sameRecipient(prompt, prompt.copy(statuses = mapOf("" to ask.copy(updatedAt = 2)))))
    }

    @Test fun selectionsAndSharesKeepExistingDrafts() {
        val draft = ComposerDraft()
        draft.addText("Explain this")
        draft.addText("    warning: unused")
        assertEquals("Explain this\n    warning: unused", draft.text)
        assertEquals(TextRange(draft.text.length), draft.field.selection)
        draft.field.undoState.undo()
        assertEquals("Explain this", draft.text)
        draft.field.undoState.redo()
        assertEquals("Explain this\n    warning: unused", draft.text)
    }

    @Test fun onlyClearsTheMessageThatWasSent() {
        val draft = ComposerDraft()
        draft.addText("before")
        draft.addText("after")
        draft.finishSend("before")
        assertEquals("before\nafter", draft.text)
        draft.finishSend(draft.text)
        assertEquals("", draft.text)
        assertFalse(draft.field.undoState.canUndo)
        assertFalse(draft.field.undoState.canRedo)
    }

    @Test fun pasteReplacesOnlyTheSelection() {
        val field = TextFieldState("Use one here", TextRange(7, 4))
        field.insertText("two")
        assertEquals("Use two here", field.text.toString())
        assertEquals(TextRange(7), field.selection)
    }

    @Test fun inlineCodeWrapsASelectionAndKeepsItEditable() {
        val field = TextFieldState("run git", TextRange(4, 7))
        field.insertText("`", "`")
        assertEquals("run `git`", field.text.toString())
        assertEquals(TextRange(5, 8), field.selection)
        field.moveCursor(true)
        assertEquals(TextRange(8), field.selection)
        field.moveCursor(true)
        field.insertText("(", ")")
        assertEquals("run `git`()", field.text.toString())
        assertEquals(TextRange(10), field.selection)
    }

    @Test fun cursorDoesNotSplitAPairOrCombiningMark() {
        val field = TextFieldState("e\u0301🦖")
        for (index in listOf(2, 0, 0)) {
            field.moveCursor(false)
            assertEquals(TextRange(index), field.selection)
        }
        for (index in listOf(2, 4, 4)) {
            field.moveCursor(true)
            assertEquals(TextRange(index), field.selection)
        }
    }
}
