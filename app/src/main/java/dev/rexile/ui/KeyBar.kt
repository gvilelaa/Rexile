package dev.rexile.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import dev.rexile.core.KeyInput
import dev.rexile.core.ProgramStatus
import dev.rexile.data.Settings
import dev.rexile.data.ShortcutItem
import dev.rexile.term.StickyMods
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The keys that the bar can hold. Sliding up on one sends [up], which its corner names as [hint]. */
enum class BarKey(val id: String, val title: String, val label: String, val symbol: String, val key: String? = null, val repeats: Boolean = false, val up: String? = null, val hint: String? = null) {
    Esc("esc", "Escape", "esc", "⎋", "escape", up = "ctrl+c", hint = "^C"),
    Tab("tab", "Tab", "tab", "⇥", "tab", up = "shift+tab", hint = "⇤"),
    ShiftTab("shift-tab", "Shift Tab", "⇤", "⇤", "shift+tab"),
    Ctrl("ctrl", "Control", "ctrl", "⌃"),
    Alt("alt", "Alt", "alt", "⌥"),
    Shift("shift", "Shift", "shift", "⇧"),
    Joystick("joystick", "Arrow joystick", "", ""),
    Up("up", "Up", "↑", "↑", "up", true, "page_up", "⇞"),
    Down("down", "Down", "↓", "↓", "down", true, "page_down", "⇟"),
    Left("left", "Left", "←", "←", "left", true, "alt+b", "⇠"),
    Right("right", "Right", "→", "→", "right", true, "alt+f", "⇢"),
    Paste("paste", "Paste", "paste", "⎘"),
    Shortcuts("shortcuts", "Shortcut groups", "⌘⋯", "⌘⋯"),
    Characters("characters", "Characters", "#+=", "#+="),
    Home("home", "Home", "home", "⇱", "home"),
    End("end", "End", "end", "⇲", "end"),
    PageUp("pgup", "Page Up", "pgup", "⇞", "page_up", true),
    PageDown("pgdn", "Page Down", "pgdn", "⇟", "page_down", true),
    Delete("delete", "Forward delete", "del", "⌦", "delete", true, "alt+d", "⌥D"),
    Backspace("backspace", "Backspace", "⌫", "⌫", "backspace", true, "ctrl+w", "^W"),
    Enter("enter", "Return", "⏎", "⏎", "enter", up = "alt+enter", hint = "⌥"),
    Palette("palette", "Command Palette", "cmd", "⌘"),
    ;

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyBar(
    view: TerminalView?, settings: Settings, keyboardUp: Boolean, ink: Ink, suggestions: List<Suggestion>, status: ProgramStatus?, composing: Boolean,
    blockActions: Boolean, onBlockActions: () -> Unit, onComposer: () -> Unit, onPalette: () -> Unit,
) {
    var panel by remember { mutableStateOf<BarKey?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        view?.mods?.onChange = { tick++ }
        onDispose { view?.mods?.onChange = null }
    }
    val host = LocalView.current
    fun tap(strong: Boolean = false) {
        if (settings.haptics) host.performHapticFeedback(if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP)
    }
    fun send(item: ShortcutItem) {
        val v = view ?: return
        v.commitTyping()
        if (item.text) v.session()?.type(item.send) else KeyInput.parse(item.send)?.let(v::send)
        if (item.enter) v.send(KeyInput("enter"))
    }
    val asking = blockedText(status)

    Column(Modifier.fillMaxWidth()) {
        AnimatedVisibility(settings.suggestedKeys && panel == null && (keyboardUp || asking != null), enter = expandVertically(tween(180)) + fadeIn(), exit = shrinkVertically(tween(160)) + fadeOut(tween(100))) {
            Row(Modifier.fillMaxWidth().fadeEnds(ink.back).horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp).padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (asking != null) Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Hand, "Waiting on you", Modifier.size(15.dp), tint = rx.warning)
                    Text(asking, Modifier.padding(start = 6.dp).heightIn(max = 40.dp), color = ink.text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                suggestions.forEach { s -> SmallKey(s, ink) { tap(); view?.let(s::send) } }
            }
        }
        AnimatedVisibility(panel != null, enter = expandVertically(tween(200)) + fadeIn(), exit = shrinkVertically(tween(180)) + fadeOut(tween(100))) {
            Column(Modifier.fillMaxWidth().heightIn(max = 216.dp).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp).padding(top = 8.dp, bottom = 3.dp)) {
                if (panel == BarKey.Characters) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        settings.characters.forEach { ch -> Key(ch.toString(), "Type $ch", ink, flat = false, onTap = { tap(); view?.send(KeyInput.text(ch.toString())) }) }
                    }
                } else if (panel == BarKey.Shortcuts) {
                    var group by remember { mutableStateOf(settings.shortcutGroups.firstOrNull()?.id) }
                    Row(Modifier.padding(bottom = 9.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        settings.shortcutGroups.forEach { g -> Chip(g.name, g.id == group, { group = g.id }) }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        settings.shortcutGroups.firstOrNull { it.id == group }?.items?.forEach { i -> Key(i.label, i.label, ink, flat = false, onTap = { tap(); send(i) }) }
                    }
                }
            }
        }
        // Three groups, as on the desktop's phone app: actions, keys, then the arrows and the keyboard.
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            KeyGroup(ink) {
                Key("", "Command Palette", ink, icon = Glyphs.Command, onTap = { tap(); onPalette() })
                if (blockActions) Key("", "Block shortcuts", ink, icon = Glyphs.Keyboard, onTap = { tap(); onBlockActions() })
                else Key("", "Composer", ink, icon = Glyphs.Compose, active = composing, onTap = { tap(); onComposer() })
            }
            val scroll = rememberScrollState()
            Row(Modifier.weight(1f).clip(CircleShape).background(ink.chip).padding(3.dp).fadeOverflow(scroll).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
                // Reading tick redraws the latches after a key uses them up.
                @Suppress("UNUSED_EXPRESSION") tick
                settings.barKeys.mapNotNull(BarKey::of).forEach { k ->
                    val label = if (settings.keySymbols) k.symbol else k.label
                    val icon = if (settings.keySymbols) symbolOf(k) else null
                    when (k) {
                        // These two have fixed places in the groups at either end.
                        BarKey.Joystick, BarKey.Palette -> {}
                        BarKey.Ctrl, BarKey.Alt, BarKey.Shift -> {
                            val which = when (k) {
                                BarKey.Ctrl -> StickyMods.CTRL
                                BarKey.Alt -> StickyMods.ALT
                                else -> StickyMods.SHIFT
                            }
                            val hold = view?.mods?.get(which) ?: StickyMods.Hold.Off
                            var last by remember { mutableStateOf(0L) }
                            Key(label, k.title, ink, icon = icon, active = hold != StickyMods.Hold.Off, locked = hold == StickyMods.Hold.Locked, onTap = {
                                val now = System.currentTimeMillis()
                                val quick = now - last < 350
                                last = now
                                tap(strong = quick && hold == StickyMods.Hold.Once)
                                view?.commitTyping()
                                view?.mods?.set(
                                    which,
                                    when (hold) {
                                        StickyMods.Hold.Off -> StickyMods.Hold.Once
                                        // A second tap right after the first one locks the key.
                                        StickyMods.Hold.Once -> if (quick) StickyMods.Hold.Locked else StickyMods.Hold.Off
                                        StickyMods.Hold.Locked -> StickyMods.Hold.Off
                                    },
                                )
                            })
                        }
                        BarKey.Shortcuts, BarKey.Characters -> Key(label, k.title, ink, active = panel == k, onTap = { tap(); panel = if (panel == k) null else k })
                        BarKey.Paste -> Key(label, k.title, ink, icon = icon, onTap = { tap(); view?.pasteClipboard() })
                        else -> Key(
                            label, k.title, ink, icon = icon, repeats = k.repeats, hint = k.hint, onUp = k.up?.let { up -> { tap(strong = true); KeyInput.parse(up)?.let { view?.send(it) } } },
                            onTap = { tap(); KeyInput.parse(k.key!!)?.let { view?.send(it) } },
                        )
                    }
                }
            }
            KeyGroup(ink) {
                if (BarKey.Joystick.id in settings.barKeys) Joystick(settings, ink) { dir -> tap(); view?.send(KeyInput(dir)) }
                Key("", if (keyboardUp) "Hide keyboard" else "Show keyboard", ink, icon = if (keyboardUp) Glyphs.KeyboardHide else Glyphs.Keyboard, onTap = { if (keyboardUp) view?.hideKeyboard() else view?.showKeyboard() })
            }
        }
    }
}

@Composable
private fun KeyGroup(ink: Ink, content: @Composable RowScope.() -> Unit) =
    Row(Modifier.clip(CircleShape).background(ink.chip).padding(3.dp), verticalAlignment = Alignment.CenterVertically, content = content)

private fun symbolOf(k: BarKey): ImageVector? = when (k) {
    BarKey.Esc -> Glyphs.Escape
    BarKey.Ctrl -> Glyphs.Control
    BarKey.Alt -> Glyphs.Option
    BarKey.Shift -> Glyphs.Shift
    BarKey.Tab -> Glyphs.TabKey
    BarKey.Paste -> Glyphs.Paste
    else -> null
}

/** Fades the end of a row that has more keys past it. It masks the keys, so it sits on any color. */
private fun Modifier.fadeOverflow(scroll: ScrollState) = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val w = 22.dp.toPx()
    if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, w), size = size.copy(width = w), blendMode = BlendMode.DstIn)
    if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - w, size.width), Offset(size.width - w, 0f), size.copy(width = w), blendMode = BlendMode.DstIn)
}

/** Fades both ends of a row, so that a key cut off there reads as more to come. */
private fun Modifier.fadeEnds(back: Color) = drawWithContent {
    drawContent()
    // Painted over in the bar's own color. Masking the row instead would cost an extra layer in every frame.
    val w = 14.dp.toPx()
    val clear = back.copy(alpha = 0f)
    drawRect(Brush.horizontalGradient(listOf(back, clear), 0f, w), size = size.copy(width = w))
    drawRect(Brush.horizontalGradient(listOf(clear, back), size.width - w, size.width), Offset(size.width - w, 0f), size.copy(width = w))
}

@Composable
private fun SmallKey(s: Suggestion, ink: Ink, onTap: () -> Unit) {
    val act by rememberUpdatedState(onTap)
    var down by remember { mutableStateOf(false) }
    Row(
        Modifier.height(30.dp).clip(CircleShape).background(if (down) ink.pressed else ink.chip).semantics { contentDescription = listOfNotNull(s.label, s.note).joinToString(", "); onClick { act(); true } }
            .keyPress(false, { down = it }, { act() }, null, {}).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(s.label, color = ink.text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1)
        if (s.note != null) Text(s.note, Modifier.padding(start = 5.dp), color = ink.soft, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/**
 * Waits for a tap, a hold that repeats, or a slide up. It lets go as soon as the row it's in starts to scroll.
 */
@Composable
private fun Modifier.keyPress(repeats: Boolean, onDown: (Boolean) -> Unit, onTap: () -> Unit, onUp: (() -> Unit)?, onLift: (Boolean) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val tap by rememberUpdatedState(onTap)
    val up by rememberUpdatedState(onUp)
    return pointerInput(repeats) {
        awaitEachGesture {
            awaitFirstDown()
            onDown(true)
            var held = false
            val job = if (repeats) scope.launch {
                delay(360)
                held = true
                while (true) {
                    tap()
                    delay(50)
                }
            } else null
            var at = Offset.Zero
            var lifted = false
            var lost = false
            while (true) {
                val e = awaitPointerEvent().changes.first()
                if (!e.pressed) {
                    lost = e.isConsumed
                    e.consume()
                    break
                }
                at += e.positionChange()
                val now = up != null && !held && at.y < -16.dp.toPx() && abs(at.y) > abs(at.x)
                if (now != lifted) {
                    lifted = now
                    if (now) job?.cancel()
                    onLift(now)
                }
                if (lifted) {
                    e.consume()
                } else if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) {
                    lost = true
                    break
                }
            }
            job?.cancel()
            onDown(false)
            onLift(false)
            if (!lost) if (lifted) up?.invoke() else if (!held && abs(at.y) < 40.dp.toPx()) tap()
        }
    }
}

@Composable
private fun Key(
    label: String, description: String, ink: Ink, active: Boolean = false, locked: Boolean = false, repeats: Boolean = false, icon: ImageVector? = null, hint: String? = null, onUp: (() -> Unit)? = null, flat: Boolean = true, onTap: () -> Unit,
) {
    val act by rememberUpdatedState(onTap)
    var down by remember { mutableStateOf(false) }
    var lifted by remember { mutableStateOf(false) }
    val back = when {
        active -> rx.accent
        down -> ink.pressed
        else -> if (flat) Color.Transparent else ink.chip
    }
    val color = if (active) rx.onAccent else ink.text
    val squeeze by animateFloatAsState(if (down) 0.94f else 1f, spring(0.6f, Spring.StiffnessHigh), label = "key")
    Box(
        Modifier.graphicsLayer { scaleX = squeeze; scaleY = squeeze }.defaultMinSize(minWidth = 38.dp, minHeight = 38.dp).clip(if (flat) CircleShape else RoundedCornerShape(11.dp)).background(back)
            .semantics {
                contentDescription = if (locked) "$description, locked" else description
                onClick { act(); true }
                if (onUp != null) customActions = listOf(CustomAccessibilityAction("Send $hint") { onUp(); true })
            }
            .keyPress(repeats, { down = it }, { act() }, onUp) { lifted = it },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(19.dp), tint = color)
        else Text(label, Modifier.padding(horizontal = 9.dp), color = color, fontSize = if (label.length > 2) 13.5.sp else 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        // Without symbols there is room for what a slide up sends.
        if (hint != null && !flat) Text(hint, Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 4.dp), color = ink.faint, fontSize = 8.sp, lineHeight = 11.sp)
        if (locked) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(width = 14.dp, height = 2.dp).clip(CircleShape).background(color))
        if (lifted && hint != null) Popup(Alignment.TopCenter, IntOffset(0, -150), properties = PopupProperties(clippingEnabled = false)) {
            Floating(shape = RoundedCornerShape(13.dp), color = rx.accent, elevation = 10.dp) {
                Text(hint, Modifier.padding(horizontal = 18.dp, vertical = 10.dp), color = rx.onAccent, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** A knob that sends arrows. A flick sends one, and holding it to a side repeats. */
@Composable
private fun Joystick(settings: Settings, ink: Ink, onArrow: (String) -> Unit) {
    val send by rememberUpdatedState(onArrow)
    var knob by remember { mutableStateOf(Offset.Zero) }
    var dir by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(dir) {
        val d = dir ?: return@LaunchedEffect
        delay(settings.joystickDelay.toLong())
        val every = if (d == "arrow_up" || d == "arrow_down") settings.joystickVertical else settings.joystickHorizontal
        while (true) {
            send(d)
            delay(every.toLong())
        }
    }
    val lit = rx.accent
    Box(
        Modifier.size(38.dp).clip(CircleShape)
            .semantics {
                contentDescription = "Arrow joystick. Drag to move the cursor."
                customActions = listOf("up", "down", "left", "right").map { d -> CustomAccessibilityAction("Arrow $d") { send("arrow_$d"); true } }
            }
            .pointerInput(Unit) {
                val reach = 14.dp.toPx()
                val start = 8.dp.toPx()
                awaitEachGesture {
                    awaitFirstDown().consume()
                    var at = Offset.Zero
                    while (true) {
                        val e = awaitPointerEvent().changes.first()
                        if (!e.pressed) break
                        at += e.positionChange()
                        e.consume()
                        val len = hypot(at.x, at.y)
                        // Following a finger that strays keeps the center near it, so turning back is quick.
                        if (len > reach * 2.4f) at *= reach * 2.4f / len
                        knob = if (len > reach) at * (reach / hypot(at.x, at.y)) else at
                        val sideways = dir == "arrow_left" || dir == "arrow_right"
                        // Once it has a direction, a wobble near a diagonal or toward the middle doesn't change it.
                        val lean = if (dir == null) 1f else if (sideways) 1.45f else 1 / 1.45f
                        val next = when {
                            len < if (dir == null) start else start * 0.55f -> null
                            abs(at.x) * lean > abs(at.y) -> if (at.x > 0) "arrow_right" else "arrow_left"
                            else -> if (at.y > 0) "arrow_down" else "arrow_up"
                        }
                        // The first arrow goes out here, not in an effect, so that even a quick flick sends one.
                        if (next != null && next != dir) send(next)
                        dir = next
                    }
                    dir = null
                    knob = Offset.Zero
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val on = dir
        Icon(Glyphs.Pad, null, Modifier.size(22.dp).offset { IntOffset(knob.x.roundToInt() / 2, knob.y.roundToInt() / 2) }, tint = if (on != null) lit else ink.text)
    }
}
