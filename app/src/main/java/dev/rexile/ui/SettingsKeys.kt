package dev.rexile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.Binding
import dev.rexile.core.KeySpec
import dev.rexile.core.ServerOs
import dev.rexile.core.count
import dev.rexile.data.Settings
import dev.rexile.data.ShortcutGroup
import dev.rexile.data.ShortcutItem
import dev.rexile.data.TextInput

@Composable
internal fun KeyboardPage(s: Settings, set: ((Settings) -> Settings) -> Unit, go: (String) -> Unit) {
    Group("Key bar") {
        BarPreview(s)
        SettingRow("Key Bar Layout", "Add, remove or reorder keys", value = count(s.barKeys.count { it != BarKey.Palette.id }, "key"), onClick = { go("keybar") })
        RowDivider()
        SettingRow("Shortcut Groups", s.shortcutGroups.joinToString(", ", limit = 3, truncated = "…") { it.name }.ifEmpty { "Create your first group" }, onClick = { go("groups") })
        RowDivider()
        ToggleRow("Suggested Keys", s.suggestedKeys, "A second row that fits the program on screen") { v -> set { it.copy(suggestedKeys = v) } }
        RowDivider()
        ToggleRow("Use Symbols", s.keySymbols, "⎋ instead of esc") { v -> set { it.copy(keySymbols = v) } }
        RowDivider()
        ToggleRow("Haptic Feedback", s.haptics) { v -> set { it.copy(haptics = v) } }
        RowDivider()
        ToggleRow("Hold to Send Ctrl+C", s.holdToInterrupt, "Where it could clear what you’re writing. Running programs still stop at once.") { v -> set { it.copy(holdToInterrupt = v) } }
    }
    Column(Modifier.cascade().fillMaxWidth().spotted("Characters").padding(bottom = 24.dp)) {
        RexField("Characters", s.characters, { v -> set { it.copy(characters = v.filterNot(Char::isWhitespace)) } }, mono = true)
        Text("What the ${BarKey.Characters.label} key opens, in this order.", Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp), style = MaterialTheme.typography.bodySmall, color = rx.tertiary)
    }
    Group("Joystick", "Hold it to one side to repeat.") {
        StickTry(s)
        SliderRow("Repeat Delay", s.joystickDelay.toFloat(), 100f..800f, 13, { "${it.toInt()} ms" }) { v -> set { it.copy(joystickDelay = v.toInt()) } }
        SliderRow("Up and Down Interval", s.joystickVertical.toFloat(), 30f..300f, 26, { "${it.toInt()} ms" }) { v -> set { it.copy(joystickVertical = v.toInt()) } }
        SliderRow("Left and Right Interval", s.joystickHorizontal.toFloat(), 20f..300f, 27, { "${it.toInt()} ms" }) { v -> set { it.copy(joystickHorizontal = v.toInt()) } }
    }
    Group("On-screen keyboard") {
        MenuRow(
            "Autocorrect", TextInput.entries.map { it to it.title }, s.textInput,
            when (s.textInput) {
                TextInput.Autocorrect -> "Lets the keyboard suggest and correct words"
                TextInput.NoSuggestions -> "Asks for no suggestions. Some keyboards still turn two spaces into a full stop."
                TextInput.Literal -> "Types exactly the keys you press. Keyboards may leave out swiping, dictation, emoji and Chinese, Japanese or Korean."
            },
        ) { v -> set { it.withTextInput(v) } }
        RowDivider()
        ToggleRow("Incognito Keyboard", s.incognito, "Asks the keyboard not to learn from what you type here") { v -> set { it.copy(incognito = v) } }
        RowDivider()
        ToggleRow("Keep Keyboard Open", s.keepKeyboardOpen, "Open it again after the composer") { v -> set { it.copy(keepKeyboardOpen = v) } }
        RowDivider()
        ToggleRow("Open Keyboard Manually", s.manualKeyboard, "Tapping a terminal leaves the keyboard closed") { v -> set { it.copy(manualKeyboard = v) } }
        RowDivider()
        ToggleRow("Hide Keyboard After Sending", s.hideKeyboardAfterSend, "When you send a message or run a command") { v -> set { it.copy(hideKeyboardAfterSend = v) } }
        RowDivider()
        ToggleRow("Return Starts a New Line", s.returnStartsLine, "In Codex, Claude Code, OpenCode and Pi. The key bar gets a key that sends.") { v -> set { it.copy(returnStartsLine = v) } }
    }
    Group("Hardware keyboard") {
        SettingRow("Keyboard Shortcuts", "Find actions and key combinations from Rex and init.lua", onClick = { go("shortcuts") })
        RowDivider()
        ToggleRow("Hide Key Bar", s.hideKeyBar, "When a keyboard is connected and the on-screen one is closed. A button brings it back.") { v -> set { it.copy(hideKeyBar = v) } }
        RowDivider()
        ToggleRow("Key Repeat", s.keyRepeat) { v -> set { it.copy(keyRepeat = v) } }
        SearchHint(s.keyRepeat, "Key Repeat", "Delay Until Repeat", "Key Repeat Interval", "Repeat Held Letters")
        Reveal(s.keyRepeat) {
            SliderRow("Delay Until Repeat", s.keyRepeatDelay.toFloat(), 150f..1000f, 16, { "${it.toInt()} ms" }) { v -> set { it.copy(keyRepeatDelay = v.toInt()) } }
            SliderRow("Key Repeat Interval", s.keyRepeatInterval.toFloat(), 15f..200f, 36, { "${it.toInt()} ms" }) { v -> set { it.copy(keyRepeatInterval = v.toInt()) } }
            RowDivider()
            ToggleRow("Repeat Held Letters", s.repeatLetters, "When off, only keys such as arrows and Delete repeat") { v -> set { it.copy(repeatLetters = v) } }
        }
    }
}

/** The bar itself, which presses nothing here. */
@Composable
private fun BarPreview(s: Settings, modifier: Modifier = Modifier) {
    val back = Color(LocalTermTheme.current.background)
    val ink = remember(back) { Ink(back) }
    Box(modifier.fillMaxWidth().background(back).padding(vertical = 8.dp)) {
        KeyBar(null, s.copy(suggestedKeys = false), true, ink, emptyList(), null, composing = false, blockActions = false, {}, {}, {}, {}, dock = null)
    }
}

private const val COLS = 13
private const val ROWS = 5

/** The real joystick, and a cursor for it to move about. */
@Composable
private fun StickTry(s: Settings) {
    val t = LocalTermTheme.current
    val back = Color(t.background)
    val ink = remember(back) { Ink(back) }
    val feel = LocalFeel.current
    var x by remember { mutableIntStateOf(COLS / 2) }
    var y by remember { mutableIntStateOf(ROWS / 2) }
    val at = animateOffsetAsState(Offset(x.toFloat(), y.toFloat()), moving(spring(0.9f, 1_800f)), label = "cursor")
    val dot = Color(t.foreground).copy(alpha = 0.22f)
    val cursor = Color(t.cursor)
    Row(Modifier.fillMaxWidth().background(back).padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.weight(1f).height(92.dp).semantics { contentDescription = "Try the joystick. The cursor is at column ${x + 1}, row ${y + 1}." }) {
            val w = size.width / COLS
            val h = size.height / ROWS
            repeat(COLS * ROWS) { i -> drawCircle(dot, 1.5.dp.toPx(), Offset((i % COLS + 0.5f) * w, (i / COLS + 0.5f) * h)) }
            val wide = 9.dp.toPx()
            val tall = 17.dp.toPx()
            drawRoundRect(cursor, Offset((at.value.x + 0.5f) * w - wide / 2, (at.value.y + 0.5f) * h - tall / 2), Size(wide, tall), CornerRadius(1.5.dp.toPx()))
        }
        Column(Modifier.padding(start = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.clip(CircleShape).background(ink.chip).padding(9.dp)) {
                Joystick(s, ink, remember { KeyEcho() }) { d, _ ->
                    val nx = (x + if (d == "arrow_left") -1 else if (d == "arrow_right") 1 else 0)
                    val ny = (y + if (d == "arrow_up") -1 else if (d == "arrow_down") 1 else 0)
                    val stuck = nx !in 0 until COLS || ny !in 0 until ROWS
                    if (!stuck) { x = nx; y = ny; feel(Feel.Key) }
                }
            }
            Text("Try it", Modifier.padding(top = 7.dp), style = MaterialTheme.typography.labelMedium, color = ink.soft)
        }
    }
}

// ---- Key Bar Layout ----

@Composable
internal fun KeyBarPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) = Leaf(c, "keybar", "Key Bar Layout") {
    val os = LocalServerOs.current
    fun known(id: String) = BarKey.of(id)?.takeIf { it != BarKey.Palette }
    val on = remember(s.barKeys) { s.barKeys.mapNotNull(::known) }
    // Whatever this version doesn't know stays where it can be found again.
    fun save(keys: List<BarKey>) = set { o -> o.copy(barKeys = keys.map { it.id } + o.barKeys.filter { known(it) == null }) }
    Column(Modifier.cascade().padding(bottom = 24.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).border(0.75.dp, rx.strokeSubtle, MaterialTheme.shapes.large)) { BarPreview(s) }
    Group("On the bar", "Double-tap Control, Alt or Shift on the bar to lock it, and slide up on a key for what’s written over it. The joystick keeps its place at the end.") {
        Text("Hold a key and drag it to its place. Tap it to take it off.", Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        KeyBoard(on, { it.id }, { it.title }, "Remove", { k -> save(on - k) }, ::save, Modifier.padding(horizontal = 8.dp)) { k, lifted ->
            Cap(if (s.keySymbols) k.symbolOn(os) else k.labelOn(os), k.title, if (k == BarKey.Joystick) Glyphs.Pad else k.icon(s, os), Glyphs.Minus, lifted)
        }
        Spacer(Modifier.height(8.dp))
    }
    val more = BarKey.entries.filter { it !in on && it != BarKey.Palette }
    if (more.isNotEmpty()) Group("More keys") {
        KeyBoard(more, { it.id }, { it.title }, "Add", { k -> save(on + k) }, null, Modifier.padding(horizontal = 8.dp).padding(top = 12.dp, bottom = 8.dp)) { k, _ ->
            Cap(if (s.keySymbols) k.symbolOn(os) else k.labelOn(os), k.title, if (k == BarKey.Joystick) Glyphs.Pad else k.icon(s, os), Glyphs.Plus, false)
        }
    }
    Reveal(s.barKeys != Settings.defaultBarKeys) { Group { SettingRow("Reset to default", icon = { Icon(Glyphs.RotateCcw, null, Modifier.size(20.dp), tint = rx.secondary) }, chevron = false, onClick = { set { it.copy(barKeys = Settings.defaultBarKeys) } }) } }
}

/** A key as it sits on a keyboard, with its name under it. [badge] says what a tap does. */
@Composable
private fun Cap(label: String, name: String?, icon: ImageVector?, badge: ImageVector?, lifted: Boolean) {
    val lift = animateFloatAsState(if (lifted) 1f else 0f, moving(spring(0.8f, 600f)), label = "lift")
    val side = rx.stroke
    val shape = RoundedCornerShape(13.dp)
    val back by animateColorAsState(if (lifted) rx.pressed else rx.control, moving(Motion.tint()), label = "cap")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(66.dp, 48.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(58.dp, 42.dp).shadow((10 * lift.value.coerceIn(0f, 1f)).dp, shape, clip = false).drawBehind { drawRoundRect(side, Offset(0f, 2.dp.toPx()), size, CornerRadius(13.dp.toPx())) }.clip(shape).background(back).border(0.75.dp, rx.sheen, shape),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) Icon(icon, null, Modifier.size(19.dp)) else Text(label, Modifier.padding(horizontal = 5.dp), fontSize = if (label.length > 5) 11.sp else if (label.length > 2) 13.sp else 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (badge != null && !lifted) Box(Modifier.align(Alignment.TopEnd).size(18.dp).clip(CircleShape).background(rx.card).padding(1.5.dp).clip(CircleShape).background(if (badge === Glyphs.Plus) rx.accent else rx.tertiary), Alignment.Center) {
                Icon(badge, null, Modifier.size(11.dp), tint = if (badge === Glyphs.Plus) rx.onAccent else rx.card)
            }
        }
        if (name != null) Text(name, Modifier.padding(top = 2.dp).widthIn(max = 78.dp), style = MaterialTheme.typography.labelSmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

// ---- Shortcut Groups ----

/** What someone would write to get this item again. */
private fun ShortcutItem.written() = if (!text) send else if (send.startsWith("/") && enter) send else "“$send”${if (enter) "⏎" else ""}"

@Composable
internal fun GroupsPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    // The group, and the place in it of the shortcut that's open. Past its end is a new one.
    var open by remember { mutableStateOf<Pair<String, Int>?>(null) }
    fun edit(id: String, f: (ShortcutGroup) -> ShortcutGroup) = set { o -> o.copy(shortcutGroups = o.shortcutGroups.map { if (it.id == id) f(it) else it }) }
    fun rename(g: ShortcutGroup) { c.ask = TextAsk("Rename group", "Name", "Rename", g.name) { n -> if (n.isNotBlank()) edit(g.id) { it.copy(name = n) } } }
    if (s.shortcutGroups.isEmpty()) EmptyState("No groups", "A group holds the shortcuts and commands you use together.")
    ReorderColumn(s.shortcutGroups, { it.id }, { it.name }, { l -> set { it.copy(shortcutGroups = l) } }, Modifier.cascade().padding(bottom = 18.dp), 12.dp) { g, _, handle, lifted ->
        val back by animateColorAsState(if (lifted) rx.raised else rx.card, moving(Motion.tint()), label = "group")
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(back)) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Grip(handle)
                Column(Modifier.weight(1f)) {
                    Text(g.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (g.items.isEmpty()) "Nothing in it yet" else count(g.items.size, "shortcut"), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                }
                Box {
                    var menu by remember { mutableStateOf(false) }
                    IconTap(Glyphs.More, "Options for ${g.name}", { menu = true })
                    Menu(menu, { menu = false }) {
                        item("Rename…", Glyphs.Pencil) { rename(g) }
                        item("Delete group", Glyphs.Trash, danger = true) { c.confirm = Confirm("Delete ${g.name}?", "Its ${count(g.items.size, "shortcut")} ${if (g.items.size == 1) "goes" else "go"} with it.", "Delete") { set { o -> o.copy(shortcutGroups = o.shortcutGroups.filterNot { it.id == g.id }) } } }
                    }
                }
            }
            // The same shortcut can be there twice.
            val seen = HashMap<ShortcutItem, Int>()
            val items = g.items.map { i -> "${i.label} ${i.send} ${seen.merge(i, 1, Int::plus)}" to i }
            KeyBoard(items, { it.first }, { it.second.label }, "Edit", { i -> open = g.id to items.indexOf(i) }, { l -> edit(g.id) { it.copy(items = l.map { p -> p.second }) } }, Modifier.padding(horizontal = 8.dp).padding(top = 6.dp), tall = 56.dp) { (_, i), up -> Cap(i.label, null, null, null, up) }
            SettingRow("Add a shortcut", icon = { Icon(Glyphs.Plus, null, Modifier.size(20.dp), tint = rx.accent) }, chevron = false, onClick = { open = g.id to Int.MAX_VALUE })
        }
    }
    Group {
        SettingRow("New group", icon = { Icon(Glyphs.Plus, null, Modifier.size(20.dp), tint = rx.accent) }, chevron = false, onClick = {
            c.ask = TextAsk("New group", "Name, such as Git", "Add") { n -> if (n.isNotBlank()) set { it.copy(shortcutGroups = it.shortcutGroups + ShortcutGroup(name = n, items = emptyList())) } }
        })
        if (s.shortcutGroups != Settings.defaultGroups) {
            RowDivider()
            SettingRow("Reset to default", icon = { Icon(Glyphs.RotateCcw, null, Modifier.size(20.dp), tint = rx.secondary) }, chevron = false, onClick = {
                c.confirm = Confirm("Reset the groups?", "Control, Agents and Function come back as they were, and yours go.", "Reset") { set { it.copy(shortcutGroups = Settings.defaultGroups) } }
            })
        }
    }
    open?.let { (id, i) ->
        val g = s.shortcutGroups.firstOrNull { it.id == id } ?: return@let
        val old = g.items.getOrNull(i)
        ShortcutEditor(old, { open = null }, if (old == null) null else { { edit(id) { it.copy(items = it.items.filterIndexed { n, _ -> n != i }) }; open = null } }) { new ->
            edit(id) { if (old == null) it.copy(items = it.items + new) else it.copy(items = it.items.mapIndexed { n, was -> if (n == i) new else was }) }
            open = null
        }
    }
}

/** Reads what someone writes as they write it, and shows what it would do. */
@Composable
private fun ShortcutEditor(old: ShortcutItem?, onClose: () -> Unit, onRemove: (() -> Unit)?, onDone: (ShortcutItem) -> Unit) {
    var written by remember { mutableStateOf(old?.written().orEmpty()) }
    var name by remember { mutableStateOf(old?.label?.takeIf { it != old.send }.orEmpty()) }
    val item = ShortcutItem.parse(written, name.trim())
    RexDialog(onClose, if (old == null) "Add a shortcut" else "Edit shortcut", confirm = if (old == null) "Add" else "Save", enabled = item != null, onConfirm = { item?.let(onDone) }) {
        RexField("Key or text", written, { written = it }, hint = "ctrl+x, f5, /review or “yes⏎”", mono = true, container = rx.control, error = "Rexile doesn’t know that key".takeIf { written.isNotBlank() && item == null })
        RexField("Name (optional)", name, { name = it.take(24) }, Modifier.padding(top = 10.dp), container = rx.control)
        RevealOf(item) { i ->
            Row(Modifier.padding(start = 4.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (i.text) "Types “${i.send}”${if (i.enter) " and presses Enter" else ""}" else "Presses", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                if (!i.text) Keycaps(i.send.split(' '))
            }
        }
        if (onRemove != null) BigButton("Remove it", onRemove, Modifier.padding(top = 16.dp).fillMaxWidth(), Glyphs.Trash, danger = true, height = 46.dp)
    }
}

// ---- Keyboard Shortcuts ----

/** Accept a sequence as written in init.lua and the names shown on physical keycaps. */
internal class ShortcutQuery(input: String) {
    private val text = input.trim().lowercase()
    private val sequence = text.split('>').map { chord ->
        val spec = chord.trim().replace(Regex("""\s*\+\s*"""), "+").replace(Regex("""\s+"""), "+")
        KeySpec.normalize(spec)
    }

    fun matches(keys: List<String>, os: ServerOs): Boolean {
        if (keys == sequence || keys.joinToString(" ").contains(text, ignoreCase = true)) return true
        return keys.joinToString(" ") { KeySpec.label(it, os).joinToString(" ") }.contains(text, ignoreCase = true)
    }
}

private class ShortcutRow(val title: String, val action: String, val section: String, val bindings: List<Binding>)

/** Every key binding as the server resolved it, with the ones from its config file marked. */
@Composable
internal fun ShortcutsPage(c: Controller) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val os = LocalServerOs.current
    val map = (hubs.firstNotNullOfOrNull { it.keymap.collectAsStateWithLifecycle().value } ?: Shortcuts.keymap).on(os)
    var q by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    fun change(value: String) {
        q = value
        list.requestScrollToItem(0)
    }
    fun back() {
        if (q.isEmpty()) c.back() else { change(""); focus.clearFocus() }
    }
    BackHandler(q.isNotEmpty() && (c.current as? Screen.Settings)?.page == "shortcuts", ::back)
    val shortcuts = remember(map) {
        map.bindings.groupBy { Triple(it.mode, it.action, it.args) }.map { (k, bindings) ->
            val action = c.action(k.second)
            val name = action?.title?.trimEnd('…') ?: map.actions.firstOrNull { it.name == k.second }?.title ?: k.second
            val args = k.third?.values?.joinToString(" ") { it.toString().trim('"') }.orEmpty()
            val section = k.first?.let { "$it mode" } ?: action?.category ?: "Actions"
            ShortcutRow("$name $args".trim(), k.second, section, bindings)
        }
    }
    val sections = remember(shortcuts, q, os) {
        val query = ShortcutQuery(q)
        shortcuts.filter { row ->
            q.isBlank() || row.bindings.any { query.matches(it.keys, os) } ||
                fuzzy(q, "${row.title} ${row.action} ${row.section}") > 0
        }.groupBy { it.section }
    }
    val inline = LocalConfiguration.current.run { screenHeightDp < 480 && screenWidthDp >= 520 } && !LocalBeside.current
    @Composable fun search(modifier: Modifier) = SearchField(q, ::change, "Search actions or keys", modifier)
    Leaf(c, "shortcuts", "Keyboard Shortcuts", scroll = false, onBack = ::back, actions = {
        if (inline) search(Modifier.widthIn(max = 320.dp))
    }) {
        if (!inline) search(Modifier.padding(top = 4.dp, bottom = 12.dp))
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val compact = maxWidth < 460.dp * LocalDensity.current.fontScale
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp
            LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = bottom)) {
                if (q.isBlank()) item("head") {
                    Text("Edit shortcuts in your server’s init.lua with rex.bind, then run rex config reload.",
                        Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                    if (map.problems.isNotEmpty()) Group("Problems in init.lua") {
                        map.problems.forEachIndexed { i, p ->
                            if (i > 0) RowDivider()
                            Note(Glyphs.TriangleAlert, p, Modifier.padding(vertical = 8.dp), rx.warning)
                        }
                    }
                }
                sections.forEach { (section, rows) ->
                    item("title $section") {
                        Text(section, Modifier.padding(start = 16.dp, top = 6.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp), color = rx.secondary)
                    }
                    itemsIndexed(rows, key = { i, _ -> "row $section $i" }) { i, row ->
                        val top = if (i == 0) 22.dp else 0.dp
                        val end = if (i == rows.lastIndex) 22.dp else 0.dp
                        Column(Modifier.padding(bottom = if (i == rows.lastIndex) 18.dp else 0.dp).clip(RoundedCornerShape(top, top, end, end)).background(rx.card)) {
                            if (i > 0) RowDivider()
                            ShortcutDetails(row, compact)
                        }
                    }
                }
                if (sections.isEmpty()) item("none") {
                    if (q.isBlank()) EmptyState("No shortcuts", "Add bindings to init.lua on your server.")
                    else EmptyState("No matching shortcuts", "Try an action name or a key combination like Ctrl+Shift+P.", size = 72.dp) {
                        BigButton("Clear search", ::back, main = false, quiet = rx.card)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutDetails(row: ShortcutRow, compact: Boolean) {
    val body = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp)
    @Composable fun name(modifier: Modifier = Modifier) = Column(modifier) {
        Text(row.title, style = MaterialTheme.typography.bodyLarge)
        val files = row.bindings.mapNotNull { it.source }.filterNot { it == "default" }.distinct()
        if (files.isNotEmpty()) Text(files.joinToString(), style = MaterialTheme.typography.labelMedium, color = rx.accent)
    }
    @Composable fun keys(modifier: Modifier = Modifier) = Column(modifier, horizontalAlignment = if (compact) Alignment.Start else Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        row.bindings.forEach { binding ->
            Keycaps(binding.keys, Modifier.horizontalScroll(rememberScrollState()))
        }
    }
    if (compact) Column(body, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        name()
        keys()
    } else Row(body, verticalAlignment = Alignment.CenterVertically) {
        name(Modifier.weight(1f))
        keys(Modifier.fillMaxWidth(0.5f).padding(start = 12.dp))
    }
}
