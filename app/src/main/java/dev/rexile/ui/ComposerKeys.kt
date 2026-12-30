package dev.rexile.ui

import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import java.text.BreakIterator

/** Everything on this row edits the local draft. Nothing here writes to the terminal. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ComposerKeys(field: TextFieldState, ink: Ink, onNotice: (String) -> Unit, close: () -> Unit) {
    val feel = LocalFeel.current
    val context = LocalContext.current
    val undo = field.undoState
    val row = rememberScrollState()
    val echo = remember { KeyEcho() }
    Box(
        Modifier.fillMaxWidth().height(KEY_ROW.dp).onPlaced { echo.within(it) }.padding(horizontal = 8.dp).padding(top = 5.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(Modifier.widthIn(max = 680.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            KeyGroup(ink) {
                IconTap(Glyphs.Undo, "Undo edit", { feel(Feel.Key); undo.undo() }, tint = ink.text, enabled = undo.canUndo)
                IconTap(Glyphs.Undo, "Redo edit", { feel(Feel.Key); undo.redo() }, Modifier.graphicsLayer { scaleX = -1f }, tint = ink.text, enabled = undo.canRedo)
            }
            Box(Modifier.weight(1f, fill = false).clip(CircleShape).background(ink.chip)) {
                Row(Modifier.fadeOverflow(row).horizontalScroll(row).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Key("", "Paste into draft", ink, null, icon = Glyphs.Paste) {
                        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                        val words = if (clip == null) "" else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text }.joinToString("\n")
                        if (words.isEmpty()) onNotice("No text on the clipboard.") else { feel(Feel.Key); field.insertText(words) }
                    }
                    for (forward in listOf(false, true)) {
                        Key(
                            "", if (forward) "Move right" else "Move left", ink, echo, repeats = true,
                            icon = if (forward) Glyphs.ArrowRight else Glyphs.ArrowLeft, hint = if (forward) "end" else "start", upName = if (forward) "Move to the end" else "Move to the start",
                            onUp = { feel(Feel.Lift); field.edit { selection = TextRange(if (forward) length else 0) } },
                        ) { feel(Feel.Tick); field.moveCursor(forward) }
                    }
                    Key("` `", "Inline code", ink, echo, icon = Glyphs.Code) { feel(Feel.Key); field.insertText("`", "`") }
                    for (ch in listOf("/", "@", "#", "~", "|", "$", "\\")) {
                        Key(ch, "Insert $ch", ink, echo) { feel(Feel.Key); field.insertText(ch) }
                    }
                }
            }
            KeyGroup(ink) {
                Key("", "Close composer and keep draft", ink, null, icon = Glyphs.ChevronDown) { feel(Feel.Off); close() }
            }
        }
        echo.Draw()
    }
}

/** Paired marks wrap a selection, or leave the cursor between them. A plain paste replaces the selection. */
internal fun TextFieldState.insertText(prefix: String, suffix: String? = null) = edit {
    val a = selection.min
    val b = selection.max
    if (suffix == null) {
        replace(a, b, prefix)
        selection = TextRange(a + prefix.length)
    } else {
        replace(b, b, suffix)
        replace(a, a, prefix)
        selection = TextRange(a + prefix.length, b + prefix.length)
    }
}

/** Move by what looks like a character, including accents and emoji. */
internal fun TextFieldState.moveCursor(forward: Boolean) {
    val at = selection
    val to = if (!at.collapsed) {
        if (forward) at.max else at.min
    } else {
        val characters = BreakIterator.getCharacterInstance().also { it.setText(text.toString()) }
        if (forward) characters.following(at.end) else characters.preceding(at.end)
    }
    if (to != BreakIterator.DONE) edit { selection = TextRange(to) }
}
