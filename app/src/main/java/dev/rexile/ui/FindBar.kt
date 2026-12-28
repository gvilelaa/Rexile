package dev.rexile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay

/** Finds text in the screen and all of its history, from the newest match back. */
@Composable
fun FindBar(view: TerminalView?, blockId: String, ink: Ink, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var total by remember { mutableStateOf(0) }
    var at by remember { mutableStateOf(-1) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    androidx.compose.runtime.DisposableEffect(view, blockId) {
        onDispose { view?.find("") }
    }
    VisibleEffect(view, blockId, query) {
        val v = view ?: return@VisibleEffect
        delay(60)
        var terminal = v.session()?.terminal?.value
        v.find(query)
        total = 0
        at = -1
        if (query.isEmpty()) return@VisibleEffect
        val out = IntArray(2)
        var chosen = false
        while (true) {
            val more = v.findMore(out)
            total = out[0]
            at = out[1]
            if (!chosen && total > 0) {
                chosen = true
                v.findStep(older = true)
            }
            if (more) {
                delay(4)
            } else {
                v.awaitSearchUpdate()
                delay(100)
                val current = v.session()?.terminal?.value
                if (current !== terminal || total == 0) {
                    terminal = current
                    v.find(query)
                    chosen = false
                }
            }
        }
    }
    fun step(older: Boolean) { view?.findStep(older); val out = IntArray(2); view?.findMore(out); total = out[0]; at = out[1] }
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp).clip(CircleShape).background(ink.chip).height(44.dp).padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Glyphs.Search, null, Modifier.size(17.dp), tint = ink.soft)
        BasicTextField(
            query, { query = it }, singleLine = true, cursorBrush = SolidColor(rx.accent), textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink.text),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onSearch = { step(true) }),
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp).focusRequester(focus).onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (it.key) {
                    Key.Enter -> { step(!it.isShiftPressed); true }
                    Key.DirectionUp -> { step(true); true }
                    Key.DirectionDown -> { step(false); true }
                    Key.Escape -> { onClose(); true }
                    else -> false
                }
            },
            decorationBox = { inner -> if (query.isEmpty()) Text("Find in history", color = ink.faint); inner() },
        )
        if (query.isNotEmpty()) Text(if (total == 0) "None" else "${at + 1} of $total", color = ink.soft, style = MaterialTheme.typography.labelMedium)
        IconTap(Glyphs.ChevronUp, "Older match", { step(true) }, tint = ink.text, reach = 38.dp, enabled = total > 0)
        IconTap(Glyphs.ChevronDown, "Newer match", { step(false) }, tint = ink.text, reach = 38.dp, enabled = total > 0)
        IconTap(Glyphs.Close, "Stop finding", onClose, tint = ink.soft, size = 17.dp, reach = 38.dp)
    }
}
