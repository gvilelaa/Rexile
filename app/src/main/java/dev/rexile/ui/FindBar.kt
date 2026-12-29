package dev.rexile.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Finds text in the screen and all of its history, from the newest match back. It takes the place of the keys, near the thumbs. */
@Composable
fun FindBar(view: TerminalView?, blockId: String, ink: Ink, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var total by remember { mutableStateOf(0) }
    var at by remember { mutableStateOf(-1) }
    // Whether the search has been through everything, so that "None" is the answer and not the start.
    var complete by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // A sheet or menu that asked for this may still be on its way out, and until then its window has the keyboard.
    val window = LocalWindowInfo.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        snapshotFlow { window.isWindowFocused }.first { it }
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }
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
        complete = false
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
    fun step(older: Boolean) { view?.findStep(older); val out = IntArray(2); view?.findMore(out); total = out[0]; at = out[1] }
    androidx.activity.compose.BackHandler { onClose() }
    val feel = LocalFeel.current
    fun go(older: Boolean) { feel(Feel.Tick); step(older) }
    Column(Modifier.fillMaxWidth().height((SLOT + KEY_ROW).dp).wrapContentWidth().widthIn(max = 680.dp).padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth().height(SLOT.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(start = 8.dp)) {
                // A higher number is an older match, further up.
                val said = if (query.isEmpty()) "Searches all of the history" else if (total > 0) if (at < 0) count(total, "match", "matches") else "${at + 1} of $total" else if (complete) "No matches" else "Searching…"
                Rolling(said, at, Modifier.shake(query.takeIf { complete && total == 0 && it.isNotEmpty() }).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(it, color = if (total > 0) ink.text else ink.soft, style = if (total > 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium, maxLines = 1)
                }
            }
            StepButton("Older", "Older match", Glyphs.ArrowUp, total > 0, ink) { go(true) }
            Spacer(Modifier.width(6.dp))
            StepButton("Newer", "Newer match", Glyphs.ArrowDown, total > 0, ink) { go(false) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(KEY.dp).clip(CircleShape).background(ink.chip).padding(start = 15.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyphs.Search, null, Modifier.size(17.dp), tint = ink.soft)
                BasicTextField(
                    query, { query = it }, singleLine = true, cursorBrush = SolidColor(ink.tone(rx.accent)), textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink.text),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onSearch = { go(true) }),
                    modifier = Modifier.weight(1f).padding(horizontal = 11.dp).focusRequester(focus).semantics { contentDescription = "Find in history" }.onPreviewKeyEvent {
                        if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (it.key) {
                            Key.Enter -> { step(!it.isShiftPressed); true }
                            Key.DirectionUp -> { step(true); true }
                            Key.DirectionDown -> { step(false); true }
                            Key.Escape -> { onClose(); true }
                            else -> false
                        }
                    },
                    decorationBox = { inner -> if (query.isEmpty()) Text("Find in history", Modifier.clearAndSetSemantics {}, color = ink.faint, maxLines = 1); inner() },
                )
                if (query.isNotEmpty()) IconTap(Glyphs.Close, "Clear", { query = "" }, Modifier.popIn(), tint = ink.soft, size = 16.dp, reach = 42.dp)
            }
            val source = remember { MutableInteractionSource() }
            Box(Modifier.padding(start = 6.dp).springy(source, 0.94f).height(KEY.dp).clip(CircleShape).background(ink.chip).clickable(source, null, role = Role.Button, onClick = onClose).padding(horizontal = 17.dp).semantics { contentDescription = "Stop finding" }, contentAlignment = Alignment.Center) {
                Text("Done", Modifier.clearAndSetSemantics {}, color = ink.text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

@Composable
private fun StepButton(text: String, label: String, icon: ImageVector, enabled: Boolean, ink: Ink, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val shown = animateFloatAsState(if (enabled) 1f else 0.4f, moving(Motion.tint()), label = "step")
    Row(
        Modifier.springy(source, 0.92f).height(38.dp).clip(CircleShape).background(ink.chip).clickable(source, LocalIndication.current, enabled, role = Role.Button, onClick = onClick).padding(start = 12.dp, end = 15.dp).semantics { contentDescription = label }.graphicsLayer { alpha = shown.value },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = ink.text)
        Text(text, Modifier.padding(start = 6.dp).clearAndSetSemantics {}, color = ink.text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1)
    }
}

private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
