package dev.rexile.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.KeyInput
import dev.rexile.data.Settings
import dev.rexile.data.ShortcutItem
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The keys that the bar can hold. */
enum class BarKey(val id: String, val title: String, val label: String, val symbol: String, val key: String? = null, val repeats: Boolean = false) {
    Esc("esc", "Escape", "esc", "⎋", "escape"),
    Tab("tab", "Tab", "tab", "⇥", "tab"),
    ShiftTab("shift-tab", "Shift Tab", "⇤", "⇤", "shift+tab"),
    Ctrl("ctrl", "Control", "ctrl", "⌃"),
    Alt("alt", "Alt", "alt", "⌥"),
    Shift("shift", "Shift", "shift", "⇧"),
    Joystick("joystick", "Arrow joystick", "", ""),
    Up("up", "Up", "↑", "↑", "up", true),
    Down("down", "Down", "↓", "↓", "down", true),
    Left("left", "Left", "←", "←", "left", true),
    Right("right", "Right", "→", "→", "right", true),
    Paste("paste", "Paste", "paste", "⎘"),
    Shortcuts("shortcuts", "Shortcut groups", "⌘⋯", "⌘⋯"),
    Characters("characters", "Characters", "#+=", "#+="),
    Home("home", "Home", "home", "⇱", "home"),
    End("end", "End", "end", "⇲", "end"),
    PageUp("pgup", "Page Up", "pgup", "⇞", "page_up", true),
    PageDown("pgdn", "Page Down", "pgdn", "⇟", "page_down", true),
    Delete("delete", "Forward delete", "del", "⌦", "delete", true),
    Backspace("backspace", "Backspace", "⌫", "⌫", "backspace", true),
    Enter("enter", "Return", "⏎", "⏎", "enter"),
    Palette("palette", "Command Palette", "cmd", "⌘"),
    ;

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyBar(view: TerminalView?, settings: Settings, keyboardUp: Boolean, onComposer: () -> Unit, onPalette: () -> Unit) {
    var panel by remember { mutableStateOf<BarKey?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        view?.mods?.onChange = { tick++ }
        onDispose { view?.mods?.onChange = null }
    }
    val host = LocalView.current
    fun tap() {
        if (settings.haptics) host.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }
    fun send(item: ShortcutItem) {
        val v = view ?: return
        if (item.text) v.session()?.type(item.send) else KeyInput.parse(item.send)?.let(v::send)
        if (item.enter) v.send(KeyInput("enter"))
    }

    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) {
        AnimatedVisibility(panel != null) {
            Column(Modifier.fillMaxWidth().heightIn(max = 210.dp).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp)) {
                if (panel == BarKey.Characters) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        settings.characters.forEach { ch -> Key(ch.toString(), "Type $ch", onTap = { tap(); view?.send(KeyInput.text(ch.toString())) }) }
                    }
                } else if (panel == BarKey.Shortcuts) {
                    var group by remember { mutableStateOf(settings.shortcutGroups.firstOrNull()?.id) }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        settings.shortcutGroups.forEach { g -> FilterChip(g.id == group, { group = g.id }, { Text(g.name) }) }
                    }
                    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        settings.shortcutGroups.firstOrNull { it.id == group }?.items?.forEach { i -> Key(i.label, i.label, onTap = { tap(); send(i) }) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                // Reading tick redraws the latches after a key uses them up.
                @Suppress("UNUSED_EXPRESSION") tick
                settings.barKeys.mapNotNull(BarKey::of).forEach { k ->
                    val label = if (settings.useSymbols) k.symbol else k.label
                    when (k) {
                        BarKey.Joystick -> Joystick(settings) { dir -> tap(); view?.send(KeyInput(dir)) }
                        BarKey.Ctrl, BarKey.Alt, BarKey.Shift -> {
                            val m = view?.mods
                            val on = when (k) {
                                BarKey.Ctrl -> m?.ctrl
                                BarKey.Alt -> m?.alt
                                else -> m?.shift
                            } == true
                            Key(label, k.title, active = on, onTap = {
                                tap()
                                when (k) {
                                    BarKey.Ctrl -> m?.ctrl = !on
                                    BarKey.Alt -> m?.alt = !on
                                    else -> m?.shift = !on
                                }
                                tick++
                            })
                        }
                        BarKey.Shortcuts, BarKey.Characters -> Key(label, k.title, active = panel == k, onTap = { tap(); panel = if (panel == k) null else k })
                        BarKey.Paste -> Key(label, k.title, onTap = { tap(); view?.pasteClipboard() })
                        BarKey.Palette -> Key(label, k.title, onTap = { tap(); onPalette() })
                        else -> Key(label, k.title, repeats = k.repeats, onTap = { tap(); KeyInput.parse(k.key!!)?.let { view?.send(it) } })
                    }
                }
            }
            Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Key("", "Composer", icon = Icons.Rounded.EditNote, onTap = { tap(); onComposer() })
                Key("", if (keyboardUp) "Hide keyboard" else "Show keyboard", icon = if (keyboardUp) Icons.Rounded.KeyboardHide else Icons.Rounded.Keyboard, onTap = { if (keyboardUp) view?.hideKeyboard() else view?.showKeyboard() })
            }
        }
    }
}

@Composable
private fun Key(label: String, description: String, active: Boolean = false, repeats: Boolean = false, icon: ImageVector? = null, onTap: () -> Unit) {
    val scope = rememberCoroutineScope()
    val act by rememberUpdatedState(onTap)
    var down by remember { mutableStateOf(false) }
    val color = when {
        active -> MaterialTheme.colorScheme.primary
        down -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val ink = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.defaultMinSize(minWidth = 42.dp, minHeight = 38.dp).clip(RoundedCornerShape(11.dp)).background(color)
            .semantics { contentDescription = description; onClick { act(); true } }
            .pointerInput(repeats) {
                detectTapGestures(
                    onPress = {
                        down = true
                        val job = if (repeats) scope.launch {
                            delay(380)
                            while (true) {
                                act()
                                delay(55)
                            }
                        } else null
                        tryAwaitRelease()
                        job?.cancel()
                        down = false
                    },
                    onTap = { act() },
                    // Holding a plain key counts as one press, so it isn't lost.
                    onLongPress = if (repeats) ({}) else null,
                )
            }.padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(21.dp), tint = ink)
        else Text(label, color = ink, fontSize = if (label.length > 2) 13.sp else 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** A knob that sends arrows. Drag for a direction, and hold there to repeat. */
@Composable
private fun Joystick(settings: Settings, onArrow: (String) -> Unit) {
    val send by rememberUpdatedState(onArrow)
    var knob by remember { mutableStateOf(Offset.Zero) }
    var dir by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(dir) {
        val d = dir ?: return@LaunchedEffect
        send(d)
        delay(settings.joystickDelay.toLong())
        val every = if (d == "arrow_up" || d == "arrow_down") settings.joystickVertical else settings.joystickHorizontal
        while (true) {
            send(d)
            delay(every.toLong())
        }
    }
    Box(
        Modifier.size(width = 64.dp, height = 38.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .semantics { contentDescription = "Arrow joystick. Drag to move the cursor." }
            .pointerInput(Unit) {
                val reach = 13.dp.toPx()
                val trigger = 9.dp.toPx()
                awaitEachGesture {
                    awaitFirstDown().consume()
                    var at = Offset.Zero
                    while (true) {
                        val e = awaitPointerEvent().changes.first()
                        if (!e.pressed) break
                        at += e.positionChange()
                        e.consume()
                        val len = hypot(at.x, at.y)
                        knob = if (len > reach) at * (reach / len) else at
                        dir = when {
                            len < trigger -> null
                            abs(at.x) > abs(at.y) -> if (at.x > 0) "arrow_right" else "arrow_left"
                            else -> if (at.y > 0) "arrow_down" else "arrow_up"
                        }
                    }
                    dir = null
                    knob = Offset.Zero
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text("‹", Modifier.align(Alignment.CenterStart).padding(start = 7.dp), color = MaterialTheme.colorScheme.outline)
        Text("›", Modifier.align(Alignment.CenterEnd).padding(end = 7.dp), color = MaterialTheme.colorScheme.outline)
        Box(
            Modifier.offset { IntOffset(knob.x.roundToInt(), knob.y.roundToInt()) }.size(25.dp).clip(CircleShape)
                .background(if (dir != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant),
        )
    }
}
