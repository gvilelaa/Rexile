package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.KeyInput
import dev.rexile.core.KeySpec
import dev.rexile.core.ServerOs
import dev.rexile.data.Settings
import dev.rexile.data.ShortcutItem
import dev.rexile.term.StickyMods
import dev.rexile.term.TerminalView

/** The keys that the bar can hold. Sliding up on one sends [up], which its corner names as [hint]. */
enum class BarKey(val id: String, val title: String, val label: String, val symbol: String, val key: String? = null, val repeats: Boolean = false, val up: String? = null, val hint: String? = null) {
    Esc("esc", "Escape", "esc", "esc", "escape", up = "ctrl+c", hint = "^C"),
    Tab("tab", "Tab", "tab", "⇥", "tab", up = "shift+tab", hint = "⇧⇥"),
    ShiftTab("shift-tab", "Shift Tab", "⇤", "⇤", "shift+tab"),
    Ctrl("ctrl", "Control", "ctrl", "⌃"),
    Alt("alt", "Alt", "alt", "⌥"),
    Shift("shift", "Shift", "shift", "⇧"),
    Joystick("joystick", "Arrow joystick", "", ""),
    Up("up", "Up", "↑", "↑", "up", true, "page_up", "PgUp"),
    Down("down", "Down", "↓", "↓", "down", true, "page_down", "PgDn"),
    Left("left", "Left", "←", "←", "left", true, "alt+b", "word"),
    Right("right", "Right", "→", "→", "right", true, "alt+f", "word"),
    Paste("paste", "Paste", "paste", "⎘"),
    Shortcuts("shortcuts", "Shortcut groups", "⌘⋯", "⌘⋯"),
    Characters("characters", "Characters", "#+=", "#+="),
    Home("home", "Home", "home", "home", "home"),
    End("end", "End", "end", "end", "end"),
    PageUp("pgup", "Page Up", "pgup", "pgup", "page_up", true),
    PageDown("pgdn", "Page Down", "pgdn", "pgdn", "page_down", true),
    Delete("delete", "Forward delete", "del", "del", "delete", true, "alt+d", "⌥D"),
    Backspace("backspace", "Backspace", "⌫", "⌫", "backspace", true, "ctrl+w", "^W"),
    Enter("enter", "Return", "⏎", "⏎", "enter", up = "alt+enter", hint = "⌥"),
    Palette("palette", "Command Palette", "cmd", "⌘"),
    ;

    /** [label], [symbol], [up] and [hint] as they are for a server on [os]. */
    fun labelOn(os: ServerOs) = if (os.pc && this == Shortcuts) "^⋯" else label

    fun symbolOn(os: ServerOs) = when {
        !os.pc -> symbol
        this == Ctrl || this == Alt || this == Shortcuts -> labelOn(os)
        else -> symbol
    }

    /** PowerShell, the usual shell on Windows, jumps words with Ctrl and the arrows and ignores Alt+B and Alt+F. */
    fun upOn(os: ServerOs) = when {
        os == ServerOs.Windows && this == Left -> "ctrl+left"
        os == ServerOs.Windows && this == Right -> "ctrl+right"
        else -> up
    }

    fun hintOn(os: ServerOs) = when {
        os.pc && this == Delete -> "Alt D"
        os.pc && this == Enter -> "Alt"
        else -> hint
    }

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** What stands over the keys. */
private sealed interface Above {
    data object Nothing : Above
    data object Dock : Above
    data object Keys : Above
    data class Panel(val key: BarKey) : Above
}

/**
 * The keys under the terminal, and over them the [dock], the keys that suit the program, or a panel that one of the keys
 * opened. The dock and the program's keys are as tall as each other, so the terminal has one size with the keyboard
 * and one without. [stop] interrupts an agent that works. In a [low] window there's one row for everything. When Return
 * [startsLine], a key that sends stands by itself, where it shows with the keyboard down too. While a hardware keyboard
 * has the place of the keys they're [hidden], and the dock stays.
 */
@Composable
internal fun KeyBar(
    view: TerminalView?, settings: Settings, keyboardUp: Boolean, ink: Ink, suggestions: List<Suggestion>, stop: Suggestion?, composing: Boolean,
    blockActions: Boolean, onBlockActions: () -> Unit, onComposer: () -> Unit, onPalette: () -> Unit, onOwnKeys: () -> Unit, low: Boolean = false, dock: (@Composable () -> Unit)?, hasDraft: Boolean = false,
    shortcuts: Boolean = true, startsLine: Boolean = false, hidden: Boolean = false, onTell: (String) -> Unit = {}, onSend: (Suggestion) -> Unit = {},
) = CompositionLocalProvider(LocalInterruptGuard provides guardOf(view.takeIf { settings.holdToInterrupt }, onTell)) {
    var panel by remember(view, shortcuts) { mutableStateOf<BarKey?>(null) }
    androidx.activity.compose.BackHandler(enabled = panel != null && view != null) { panel = null }
    // Whoever pressed a key here with a mouse or the Tab key goes on typing in the terminal.
    val focused = remember { booleanArrayOf(false) }
    val loses = remember(hidden) { hidden && focused[0] }
    LaunchedEffect(hidden) {
        if (hidden) panel = null
        if (loses) view?.requestFocus()
    }
    fun toggle(key: BarKey) { if (!hidden) panel = if (panel == key) null else key }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        view?.mods?.onChange = { tick++ }
        onDispose { view?.mods?.onChange = null }
    }
    val feel = LocalFeel.current
    val guard = LocalInterruptGuard.current
    val echo = remember { KeyEcho() }
    fun send(s: Suggestion) {
        if (!shortcuts) return
        feel(if (s == stop) Feel.Confirm else if (s.interrupts && guard?.needed() == true) Feel.Lift else Feel.Key)
        onSend(s)
    }
    val above = panel?.takeUnless { hidden }?.let(Above::Panel) ?: when {
        keyboardUp && (!settings.suggestedKeys || low) -> Above.Nothing
        keyboardUp && suggestions.isNotEmpty() -> Above.Keys
        dock != null -> Above.Dock
        else -> Above.Nothing
    }
    Box(Modifier.fillMaxWidth().onPlaced { echo.within(it) }) {
        Column(Modifier.fillMaxWidth()) {
            val still = !animated()
            AnimatedContent(
                above, Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter, label = "above the keys", transitionSpec = {
                    if (still) EnterTransition.None togetherWith ExitTransition.None using SizeTransform(false) { _, _ -> snap() }
                    // A panel comes up out of the keys. The other two change places.
                    else if (targetState is Above.Panel || initialState is Above.Panel) (slideInVertically(tween(240, easing = swift)) { it / 4 } + fadeIn(tween(160, 40))) togetherWith (slideOutVertically(tween(200, easing = swift)) { it / 4 } + fadeOut(tween(90))) using SizeTransform(false) { _, _ -> Motion.size() }
                    else (slideInVertically(tween(260, easing = swift)) { if (targetState == Above.Keys) it / 2 else -it / 2 } + fadeIn(tween(170, 50))) togetherWith (slideOutVertically(tween(220, easing = swift)) { if (targetState == Above.Keys) -it / 2 else it / 2 } + fadeOut(tween(90))) using SizeTransform(false) { _, _ -> Motion.size() }
                },
            ) { what ->
                when (what) {
                    Above.Nothing -> Spacer(Modifier.fillMaxWidth())
                    Above.Dock -> Box(Modifier.fillMaxWidth().height(SLOT.dp)) { dock?.invoke() }
                    Above.Keys -> if (shortcuts) key(view) { ProgramKeys(suggestions, stop, ink, echo, onOwnKeys, ::send) }
                    is Above.Panel -> if (shortcuts || what.key != BarKey.Shortcuts) key(view) {
                        val target = view.takeIf { what == above }
                        KeyPanel(what.key, settings, ink, echo, target, startsLine, { feel(Feel.Key); target?.send(KeyInput.text(it)) }) { i ->
                            if (target != null) {
                                target.commitTyping()
                                send(Suggestion.of(i))
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                !hidden, Modifier.fillMaxWidth().onFocusChanged { focused[0] = it.hasFocus }, label = "keys",
                enter = if (still) EnterTransition.None else expandVertically(Motion.size(), Alignment.Top) + fadeIn(tween(160, 40)),
                exit = if (still) ExitTransition.None else shrinkVertically(Motion.size(), Alignment.Top) + fadeOut(tween(90)),
            ) {
                // On its way out it presses nothing, so it can't leave a modifier behind.
                val target = view.takeUnless { hidden }
                BoxWithConstraints(Modifier.fillMaxWidth().height(KEY_ROW.dp).padding(horizontal = 8.dp).padding(top = 5.dp), contentAlignment = Alignment.TopCenter) {
                    val wide = maxWidth >= 640.dp
                    // Three groups, as on the desktop's phone app: actions, keys, then the arrows and the keyboard.
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        KeyGroup(ink) {
                            Key("", "Command Palette", ink, null, icon = commandGlyph, onTap = { feel(Feel.Key); onPalette() })
                            if (blockActions) Key("", "Block shortcuts", ink, null, icon = Glyphs.Keyboard, onTap = { feel(Feel.Key); onBlockActions() })
                            else Key("", if (hasDraft) "Composer, resume draft" else "Composer", ink, null, icon = Glyphs.Compose, held = if (composing) Held.Open else Held.No, badge = hasDraft, onTap = { feel(Feel.Key); onComposer() })
                        }
                        val scroll = rememberScrollState()
                        Box(Modifier.weight(1f, fill = !wide).clip(CircleShape).background(ink.chip)) {
                            Row(Modifier.fadeOverflow(scroll).horizontalScroll(scroll).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                // A key held across a pane switch must never repeat into the next pane.
                                key(target) { BarKeys(target, settings, ink, echo, panel, tick, shortcuts, startsLine, ::toggle) }
                                // In a window with no height to spare, they go on in the same line.
                                if (low && keyboardUp && settings.suggestedKeys && suggestions.isNotEmpty()) key(target, suggestions) {
                                    Box(Modifier.padding(horizontal = 6.dp).size(1.dp, 18.dp).background(ink.line))
                                    Row(Modifier.padding(end = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) { suggestions.forEach { s -> SmallKey(s, ink, echo, guard = guard.takeIf { s.interrupts }) { send(s) } } }
                                }
                            }
                        }
                        if (startsLine) key(target) { Key("", "Send", ink, echo, icon = Glyphs.SendHorizontal, tone = ink.tone(rx.accent), onTap = { feel(Feel.Key); target?.send(KeyInput("enter")) }) }
                        key(target) { KeyGroup(ink) {
                            // A tablet has the room for arrows that need no dragging.
                            if (wide) listOf(BarKey.Left, BarKey.Down, BarKey.Up, BarKey.Right).filter { it.id !in settings.barKeys }.forEach { PlainKey(it, target, settings, ink, echo) }
                            if (BarKey.Joystick.id in settings.barKeys) Joystick(settings, ink, echo, panel == BarKey.Joystick, { feel(Feel.Key); toggle(BarKey.Joystick) }) { dir, again -> feel(if (again) Feel.Tick else Feel.Key); target?.send(KeyInput(dir)) }
                            Key("", if (keyboardUp) "Hide keyboard" else "Show keyboard", ink, null, icon = if (keyboardUp) Glyphs.KeyboardHide else Glyphs.Keyboard, onTap = { feel(Feel.Key); if (keyboardUp) target?.hideKeyboard() else target?.showKeyboard() })
                        } }
                    }
                }
            }
        }
        echo.Draw()
    }
}

/** The keys that someone chose for the bar, in their order. A new [tick] redraws the latches after a key used them up. */
@Composable
private fun BarKeys(view: TerminalView?, settings: Settings, ink: Ink, echo: KeyEcho, panel: BarKey?, tick: Int, shortcuts: Boolean, startsLine: Boolean, onPanel: (BarKey) -> Unit) {
    val os = LocalServerOs.current
    val feel = LocalFeel.current
    settings.barKeys.mapNotNull(BarKey::of).forEach { k -> if (shortcuts || k != BarKey.Shortcuts) key(k) {
        val label = if (settings.keySymbols) k.symbolOn(os) else k.labelOn(os)
        val icon = k.icon(settings, os)
        when (k) {
            // These two have fixed places in the groups at either end.
            BarKey.Joystick, BarKey.Palette -> {}
            BarKey.Ctrl, BarKey.Alt, BarKey.Shift -> {
                val which = when (k) {
                    BarKey.Ctrl -> StickyMods.CTRL
                    BarKey.Alt -> StickyMods.ALT
                    else -> StickyMods.SHIFT
                }
                val hold = remember(view, tick) { view?.mods?.get(which) ?: StickyMods.Hold.Off }
                var last by remember { mutableLongStateOf(0L) }
                Key(label, k.title, ink, echo, icon = icon, held = when (hold) { StickyMods.Hold.Off -> Held.No; StickyMods.Hold.Once -> Held.Once; StickyMods.Hold.Locked -> Held.Locked }, onTap = {
                    val now = android.os.SystemClock.uptimeMillis()
                    val quick = last != 0L && now - last < 350
                    last = now
                    val next = when (hold) {
                        StickyMods.Hold.Off -> StickyMods.Hold.Once
                        // A second tap right after the first one locks the key.
                        StickyMods.Hold.Once -> if (quick) StickyMods.Hold.Locked else StickyMods.Hold.Off
                        StickyMods.Hold.Locked -> StickyMods.Hold.Off
                    }
                    feel(when (next) { StickyMods.Hold.Off -> Feel.Off; StickyMods.Hold.Once -> Feel.On; StickyMods.Hold.Locked -> Feel.Lift })
                    view?.commitTyping()
                    view?.mods?.set(which, next)
                })
            }
            BarKey.Shortcuts, BarKey.Characters -> Key(label, k.title, ink, null, icon = icon, held = if (panel == k) Held.Open else Held.No, onTap = { feel(Feel.Key); onPanel(k) })
            BarKey.Paste -> Key(label, k.title, ink, echo, icon = icon, onTap = { feel(Feel.Key); view?.pasteClipboard() })
            else -> PlainKey(k, view, settings, ink, echo, startsLine = startsLine)
        }
    } }
}

@Composable
private fun guardOf(view: TerminalView?, onTell: (String) -> Unit): InterruptGuard? {
    val feel = LocalFeel.current
    val tell by rememberUpdatedState(onTell)
    return remember(view, feel) { view?.let { InterruptGuard(it, feel) { s -> tell(s) } } }
}

@Composable
private fun PlainKey(k: BarKey, view: TerminalView?, settings: Settings, ink: Ink, echo: KeyEcho, modifier: Modifier = Modifier, cap: Boolean = false, startsLine: Boolean = false) {
    val os = LocalServerOs.current
    val feel = LocalFeel.current
    if (k == BarKey.Enter) {
        // The two actions change places, and each is drawn as what it does.
        val symbol = if (startsLine) Glyphs.WrapText else Glyphs.Return
        Key(
            if (startsLine) "line" else k.labelOn(os), if (startsLine) "Return, new line" else k.title, ink, echo, modifier, icon = symbol.takeIf { settings.keySymbols }, hint = if (startsLine) "send" else k.hintOn(os), cap = cap,
            upName = if (startsLine) "Send" else "Send ${KeySpec.spoken(k.upOn(os)!!, os)}",
            onUp = { feel(Feel.Lift); view?.send(if (startsLine) KeyInput("enter") else KeyInput.parse(k.up!!)!!) },
            onTap = { feel(Feel.Key); view?.pressReturn() },
        )
        return
    }
    val guard = LocalInterruptGuard.current.takeIf { view != null && k == BarKey.Esc }
    Key(
        if (settings.keySymbols) k.symbolOn(os) else k.labelOn(os), k.title, ink, echo, modifier, icon = k.icon(settings, os), repeats = k.repeats, hint = k.hintOn(os), cap = cap, guard = guard,
        upName = when (k) {
            BarKey.Left -> "Back one word"
            BarKey.Right -> "Forward one word"
            else -> k.upOn(os)?.let { "Send ${KeySpec.spoken(it, os)}" }
        },
        onUp = k.upOn(os)?.let { up -> { feel(Feel.Lift); KeyInput.parse(up)?.let { if (guard != null) guard.send(it) else view?.send(it) } } },
        onTap = { feel(Feel.Key); KeyInput.parse(k.key!!)?.let { view?.send(it) } },
    )
}

/** A drawn symbol stands for the text only where the text is a symbol too. */
internal fun BarKey.icon(settings: Settings, os: ServerOs): ImageVector? = if (!settings.keySymbols || this != BarKey.Shortcuts && symbolOn(os) != symbol) null else when (this) {
    BarKey.Ctrl -> Glyphs.Control
    BarKey.Alt -> Glyphs.Option
    BarKey.Shift -> Glyphs.Shift
    BarKey.Tab -> Glyphs.TabKey
    BarKey.Paste -> Glyphs.Paste
    BarKey.Shortcuts -> Glyphs.Zap
    BarKey.Up -> Glyphs.ArrowUp
    BarKey.Down -> Glyphs.ArrowDown
    BarKey.Left -> Glyphs.ArrowLeft
    BarKey.Right -> Glyphs.ArrowRight
    BarKey.Enter -> Glyphs.Return
    else -> null
}

// ---- Over the keys ----

/** The keys that suit what's on screen. The one that stops an agent stays put while the others scroll. */
@Composable
private fun ProgramKeys(all: List<Suggestion>, stop: Suggestion?, ink: Ink, echo: KeyEcho, onOwnKeys: () -> Unit, send: (Suggestion) -> Unit) {
    val still = !animated()
    val current = all to stop
    AnimatedContent(
        current, Modifier.fillMaxWidth(), label = "suggestions", transitionSpec = {
            if (still) EnterTransition.None togetherWith ExitTransition.None using null
            else (slideInVertically(tween(240, easing = swift)) { it / 2 } + fadeIn(tween(170, 40))) togetherWith (slideOutVertically(tween(200, easing = swift)) { -it / 2 } + fadeOut(tween(90))) using null
        },
    ) { (all, stop) ->
        // The outgoing row remains visible for a few frames. Its actions no longer belong to the program.
        val enabled = current.first == all && current.second == stop
        // Another program's row starts from its first key.
        val row = remember(all) { ScrollState(0) }
        Row(Modifier.fillMaxWidth().height(SLOT.dp), Arrangement.Center, Alignment.CenterVertically) {
            if (stop != null) {
                Box(Modifier.padding(start = 10.dp, end = 2.dp)) { SmallKey(stop.copy(label = "Stop", note = null), ink, null, "Stop, ${stop.spoken(LocalServerOs.current)}", Glyphs.CircleStop, ink.tone(rx.danger)) { if (enabled) send(stop) } }
            }
            Row(
                Modifier.weight(1f, fill = false).fadeOverflow(row).horizontalScroll(row).padding(start = if (stop != null) 6.dp else 10.dp, end = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                val guard = LocalInterruptGuard.current
                all.forEach { s -> if (s != stop) SmallKey(s, ink, echo, guard = guard.takeIf { s.interrupts }) { if (enabled) send(s) } }
                Box(Modifier.padding(horizontal = 2.dp).size(1.dp, 18.dp).background(ink.line))
                SmallKey(Suggestion("Yours", emptyList()), ink, null, "Your keys", Glyphs.Plus, onTap = onOwnKeys)
            }
        }
    }
}

private val navigationKeys = listOf(
    BarKey.Home, BarKey.Left, BarKey.Down, BarKey.Up, BarKey.Right, BarKey.End,
    BarKey.PageUp, BarKey.PageDown, BarKey.Tab, BarKey.Delete, BarKey.Backspace, BarKey.Enter,
)

/** A tap on the joystick shows full-size keys. Even with the keyboard up the terminal keeps a few lines. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyPanel(which: BarKey, settings: Settings, ink: Ink, echo: KeyEcho, view: TerminalView?, startsLine: Boolean, onType: (String) -> Unit, onSend: (ShortcutItem) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
    val width = maxWidth.coerceAtMost(760.dp)
    val available = with(LocalDensity.current) {
        (room().height - WindowInsets.imeAnimationTarget.getBottom(this) - WindowInsets.statusBars.getTop(this)).toDp()
    }
    val height = (available - 160.dp).coerceIn(54.dp, 236.dp)
    val across = ((width - 11.dp) / 49.dp).toInt().coerceIn(1, 16)
    if (which == BarKey.Joystick && across < 12 && available < 310.dp) {
        // On a short screen the second row would leave only the prompt visible.
        val row = rememberScrollState()
        val cell = ((width - 41.dp) / 6).coerceIn(44.dp, 64.dp)
        Row(Modifier.width(width).padding(horizontal = 8.dp, vertical = 2.dp).fadeOverflow(row).horizontalScroll(row), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            navigationKeys.forEach { PlainKey(it, view, settings, ink, echo, Modifier.width(cell), cap = true, startsLine = startsLine) }
        }
        return@BoxWithConstraints
    }
    Column(Modifier.width(width).heightIn(max = height).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(top = 6.dp, bottom = 4.dp)) {
        if (which == BarKey.Joystick) {
            val columns = when {
                across >= 12 -> 12
                across >= 6 -> 6
                else -> minOf(across, 4)
            }
            KeyGrid(navigationKeys, columns) { k, m -> PlainKey(k, view, settings, ink, echo, m, cap = true, startsLine = startsLine) }
        } else if (which == BarKey.Characters) {
            val characters = remember(settings.characters) { settings.characters.codePoints().toArray().map { String(Character.toChars(it)) } }
            KeyGrid(characters, across) { ch, m -> Key(ch, "Type $ch", ink, echo, m, cap = true, onTap = { onType(ch) }) }
        } else {
            var group by remember { mutableStateOf(settings.shortcutGroups.firstOrNull()?.id) }
            if (settings.shortcutGroups.size > 1) Row(Modifier.padding(bottom = 7.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                settings.shortcutGroups.forEach { g -> InkChip(g.name, g.id == group, ink) { group = g.id } }
            }
            val items = settings.shortcutGroups.firstOrNull { it.id == group }?.items.orEmpty()
            // Long names need wide keys, and there are fewer of them on a line.
            val longest = items.maxOfOrNull { it.label.length } ?: 1
            val guard = LocalInterruptGuard.current.takeIf { view != null }
            key(group) { KeyGrid(items, (width / (if (longest <= 3) 60 else 92).dp).toInt().coerceIn(1, 12)) { i, m -> Key(i.label, Suggestion.of(i).spoken(LocalServerOs.current), ink, echo, m, cap = true, guard = guard.takeIf { Suggestion.of(i).interrupts }, onTap = { onSend(i) }) } }
            if (items.isEmpty()) Text("This group is empty. Fill it in Settings, under Keyboard.", Modifier.padding(horizontal = 8.dp, vertical = 14.dp), color = ink.soft, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Keys of one width in lines, and the lines come up one after another. */
@Composable
private fun <T> KeyGrid(all: List<T>, columns: Int, key: @Composable (T, Modifier) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
    all.chunked(columns).forEachIndexed { i, line ->
        Row(Modifier.fillMaxWidth().arrive(i), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            line.forEach { key(it, Modifier.weight(1f)) }
            repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun InkChip(text: String, on: Boolean, ink: Ink, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    val back by animateColorAsState(if (on) ink.text else ink.chip, moving(Motion.tint()), label = "chip")
    val color by animateColorAsState(if (on) ink.back else ink.text, moving(Motion.tint()), label = "chip ink")
    Box(Modifier.springy(source, 0.94f).height(36.dp).clip(CircleShape).background(back).selectable(on, source, null, role = Role.Tab) { if (!on) feel(Feel.Tick); onClick() }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(text, color = color, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1)
    }
}
