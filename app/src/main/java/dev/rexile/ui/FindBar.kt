package dev.rexile.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Finds text in the screen and all of its history, from the newest match back. It takes the place of the keys, near the thumbs. */
@Composable
fun FindBar(view: TerminalView?, blockId: String, ink: Ink, initial: String, onClose: () -> Unit) {
    val field = remember(blockId, initial) { TextFieldState(initial) }
    val query = field.text.toString()
    var total by remember { mutableIntStateOf(0) }
    var at by remember { mutableIntStateOf(-1) }
    // Whether the search has been through everything, so that "None" is the answer and not the start.
    var complete by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // A sheet or menu that asked for this may still be on its way out, and until then its window has the keyboard.
    val window = LocalWindowInfo.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(blockId, initial) {
        snapshotFlow { window.isWindowFocused }.first { it }
        if (focus.requestFocus() && initial.isEmpty()) keyboard?.show()
    }
    androidx.compose.runtime.DisposableEffect(view, blockId) {
        onDispose { view?.find("") }
    }
    VisibleEffect(view, blockId, query) {
        val v = view ?: return@VisibleEffect
        total = 0
        at = -1
        complete = false
        if (query.isNotEmpty()) delay(60)
        var terminal = v.session()?.terminal?.value
        v.find(query)
        if (query.isEmpty()) return@VisibleEffect
        val out = IntArray(2)
        var chosen = false
        while (true) {
            val more = v.findMore(out)
            total = out[0]
            at = out[1]
            complete = !more
            if (!chosen && total > 0) {
                chosen = true
                v.findStep(older = true)
                v.findMore(out)
                at = out[1]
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
    fun step(older: Boolean) {
        if (total == 0 || view == null) return
        view.findStep(older)
        val out = IntArray(2)
        view.findMore(out)
        total = out[0]
        at = out[1]
    }
    androidx.activity.compose.BackHandler { onClose() }
    val feel = LocalFeel.current
    fun go(older: Boolean) { if (total > 0) { feel(Feel.Tick); step(older) } }
    BoxWithConstraints(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 800.dp).padding(horizontal = 8.dp)) {
        val oneRow = maxWidth >= 460.dp
        val compact = maxWidth < 350.dp || LocalDensity.current.fontScale > 1.2f || oneRow && maxWidth < 680.dp
        val said = when {
            query.isEmpty() -> if (oneRow) "" else "All history"
            total > 0 && at >= 0 -> if (compact) "${at + 1}/$total" else "${at + 1} of $total"
            total > 0 -> count(total, "match", "matches")
            complete -> "No matches"
            else -> "Searching…"
        }
        @Composable fun matches(modifier: Modifier) {
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Rolling(said, at, Modifier.shake(query.takeIf { complete && total == 0 && it.isNotEmpty() }).semantics { liveRegion = LiveRegionMode.Polite }) {
                        Text(it, color = if (total > 0) ink.text else ink.soft, style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                StepButton("Older", Glyphs.ArrowUp, total > 0, ink, compact) { go(true) }
                Spacer(Modifier.width(6.dp))
                StepButton("Newer", Glyphs.ArrowDown, total > 0, ink, compact) { go(false) }
            }
        }
        Column {
            if (!oneRow) matches(Modifier.fillMaxWidth().height(SLOT.dp))
            Row(Modifier.fillMaxWidth().height(KEY_ROW.dp).padding(top = 5.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).height(KEY.dp).clip(CircleShape).background(ink.chip).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Search, null, Modifier.size(17.dp), tint = ink.soft)
                    BasicTextField(
                        field, lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(ink.tone(rx.accent)), textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink.text),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false, showKeyboardOnFocus = initial.isEmpty()),
                        onKeyboardAction = { go(true) },
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp).focusRequester(focus).semantics { contentDescription = "Find in history" }.onPreviewKeyEvent {
                            if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (it.key) {
                                Key.Enter, Key.NumPadEnter, Key.F3 -> { step(!it.isShiftPressed); true }
                                Key.DirectionUp -> { step(true); true }
                                Key.DirectionDown -> { step(false); true }
                                Key.Escape -> { onClose(); true }
                                else -> false
                            }
                        },
                        decorator = { inner ->
                            Box(Modifier.fillMaxWidth().height(KEY.dp), contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) Text("Find in history", Modifier.clearAndSetSemantics {}, color = ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                inner()
                            }
                        },
                    )
                    if (query.isNotEmpty()) IconTap(Glyphs.Close, "Clear search", { field.clearText(); focus.requestFocus(); keyboard?.show() }, Modifier.popIn(), tint = ink.soft, size = 16.dp)
                }
                if (oneRow) matches(Modifier.width(if (compact) 194.dp else 330.dp))
                Spacer(Modifier.width(6.dp))
                StepButton("Done", Glyphs.Check, true, ink, compact, onClose)
            }
        }
    }
}

@Composable
private fun StepButton(text: String, icon: ImageVector, enabled: Boolean, ink: Ink, compact: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val shown = animateFloatAsState(if (enabled) 1f else 0.4f, moving(Motion.tint()), label = "step")
    Row(
        Modifier.springy(source, 0.92f).sizeIn(minWidth = KEY.dp, minHeight = KEY.dp).clip(CircleShape).background(ink.chip)
            .clickable(source, LocalIndication.current, enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (text == "Done") "Stop finding" else "$text match" }.graphicsLayer { alpha = shown.value }
            .padding(horizontal = if (compact) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (compact || text != "Done") Icon(icon, null, Modifier.size(17.dp), tint = ink.text)
        if (!compact) Text(text, Modifier.padding(start = if (text == "Done") 0.dp else 5.dp).clearAndSetSemantics {}, color = ink.text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1)
    }
}

private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
