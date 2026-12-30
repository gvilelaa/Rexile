package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.*
import dev.rexile.term.TermTheme

/** An icon, which may be turned over for the other side of the same thing. */
internal class PaletteSign(val glyph: ImageVector, val flipY: Boolean = false)

/** Something else that can be done with an entry. */
internal class PaletteExtra(val title: String, val icon: ImageVector, val enabled: Boolean = true, val danger: Boolean = false, val run: () -> Unit)

/**
 * One thing that the palette offers. With [stay], choosing it leaves the palette open, as when stepping into a folder.
 * [words] are what it's also found by, and [value] is what a setting is now.
 */
internal class PaletteEntry(
    val key: String, val title: String, val detail: String = "", val words: String = "", val section: String = "", val note: String? = null,
    val program: Program? = null, val others: List<Program> = emptyList(), val icon: PaletteSign? = null, val tint: Color? = null, val theme: TermTheme? = null, val state: ActivityState? = null, val progress: Int? = null,
    val value: String? = null, val keys: List<String>? = null, val chosen: Boolean = false, val danger: Boolean = false, val leads: Boolean = false, val stay: Boolean = false, val short: String = title,
    val boost: Int = 0, val extras: List<PaletteExtra> = emptyList(),
    val bindings: List<List<String>> = emptyList(), val run: () -> Unit,
)

/** An entry that fits a search, with the letters to point out. */
internal class PaletteHit(val entry: PaletteEntry, val score: Int, val title: IntArray, val detail: IntArray, val shortcut: List<String>? = null)

private val nowhere = IntArray(0)

/** A trailing separator asks for completions. A finished key such as Ctrl+D must not suggest Ctrl+Down. */
private class PaletteShortcut(val spec: String, val prefix: Boolean) {
    fun matches(keys: List<String>): Boolean {
        val binding = keys.joinToString(">")
        return if (prefix) binding.startsWith(spec, ignoreCase = true) else binding.equals(spec, ignoreCase = true)
    }
}

/** Accept Rex sequences like ctrl+b>c and the way keycaps read, as in Ctrl Shift T. */
private fun SearchQuery.shortcut(): PaletteShortcut? {
    val spec = when {
        text.startsWith('⌘') -> "cmd+" + text.drop(1).trimStart()
        '+' in text || '>' in text -> text
        words.size > 1 -> words.joinToString("+")
        else -> return null
    }
    if (spec.endsWith('>') || spec.endsWith('+') && !spec.endsWith("++")) return PaletteShortcut(spec.replace(" ", ""), true)
    val chords = spec.split('>').map { KeySpec.normalize(it) ?: return null }
    return PaletteShortcut(chords.joinToString(">"), false)
}

/** What's in the name counts most, then what's beside it, then the words that it's also found by. */
private fun PaletteEntry.hit(query: SearchQuery, shortcut: PaletteShortcut?): PaletteHit? {
    if (shortcut != null) {
        val found = keys?.takeIf(shortcut::matches) ?: bindings.firstOrNull(shortcut::matches)
        if (found != null) return PaletteHit(this, (if (shortcut.prefix) 2400 else 3600) + boost, nowhere, nowhere, found)
    }
    val name = query.find(title)
    if (name != null) return PaletteHit(this, name.score * 2 + boost - title.length / 10, name.at, nowhere)
    if (query.words.size == 1) {
        val w = query.words.first()
        val side = if (detail.isEmpty()) null else matchWord(w, detail)
        val alias = maxOf(prefixScore(w, words), prefixScore(w, section)) * 3 / 4
        val score = maxOf(side?.score ?: 0, alias)
        return if (score == 0) null else PaletteHit(this, score + boost - title.length / 10, nowhere, side?.at ?: nowhere)
    }
    var score = 0
    val inTitle = mutableSetOf<Int>()
    val inDetail = mutableSetOf<Int>()
    for (w in query.words) {
        val part = matchWord(w, title)
        if (part != null) { score += part.score * 2; inTitle += part.at.asList(); continue }
        val side = if (detail.isEmpty()) null else matchWord(w, detail)
        if (side != null) { score += side.score; inDetail += side.at.asList(); continue }
        val other = maxOf(prefixScore(w, words), prefixScore(w, section))
        if (other == 0) return null
        score += other * 3 / 4
    }
    return PaletteHit(this, score / query.words.size + boost - title.length / 10, inTitle.sorted().toIntArray(), inDetail.sorted().toIntArray())
}

/** The entries that fit, the best first. When some fit well, those that hardly do would only be in the way. */
internal fun List<PaletteEntry>.search(query: String): List<PaletteHit> {
    if (query.isBlank()) return map { PaletteHit(it, 1, nowhere, nowhere) }
    val q = SearchQuery(query)
    val shortcut = q.shortcut()
    val hits = mapNotNull { it.hit(q, shortcut) }.sortedByDescending { it.score }
    val least = (hits.firstOrNull()?.score ?: 0) * 2 / 5
    return hits.filter { it.score >= least }
}

private fun sign(g: ImageVector) = PaletteSign(g)

/** Each command has an icon of its own, so that a list of them can be told apart without reading it. */
internal fun iconFor(name: String, category: String, command: ImageVector): PaletteSign = when (name) {
    "pane.go_to" -> sign(Glyphs.Layers)
    "session.switch" -> sign(Glyphs.Terminal)
    "pane.view_activity" -> sign(Glyphs.Activity)
    "client.activity.next" -> sign(Glyphs.Hand)
    "client.navigate.back" -> sign(Glyphs.ArrowLeft)
    "client.navigate.forward" -> sign(Glyphs.ArrowRight)
    "client.home" -> sign(Glyphs.Rows3)
    "client.window.new" -> sign(Glyphs.ArrowUpRight)
    "client.window.close" -> sign(Glyphs.CircleX)
    "client.tab.move_to_new_window" -> sign(Glyphs.External)
    "client.tab.new" -> sign(Glyphs.NewTab)
    "client.tab.overview" -> sign(Glyphs.Grid)
    "client.tab.next", "pane.focus_next", "session.next" -> sign(Glyphs.ChevronRight)
    "client.tab.previous", "pane.focus_previous", "session.previous" -> sign(Glyphs.ChevronLeft)
    "client.tab.move.backward" -> sign(Glyphs.CornerDownLeft)
    "client.tab.move.forward" -> sign(Glyphs.CornerDownRight)
    "client.tab.close_others", "pane.close_others" -> sign(Glyphs.Eraser)
    "pane.split.right" -> sign(Glyphs.SplitRight)
    "pane.split.left" -> sign(Glyphs.PanelLeft)
    "pane.split.down" -> sign(Glyphs.SplitDown)
    "pane.split.up" -> PaletteSign(Glyphs.SplitDown, flipY = true)
    "pane.split.auto" -> sign(Glyphs.SquareSplitHorizontal)
    "client.pane.arrange" -> sign(Glyphs.Panels)
    "pane.new_floating" -> sign(Glyphs.Float)
    "pane.float" -> sign(Glyphs.Layers)
    "pane.minimize_floating" -> sign(Glyphs.Minus)
    "pane.minimize_all_floating" -> sign(Glyphs.ChevronsDown)
    "pane.zoom" -> sign(Glyphs.Zoom)
    "pane.balance" -> sign(Glyphs.Balance)
    "pane.focus.left" -> sign(Glyphs.ArrowLeft)
    "pane.focus.right" -> sign(Glyphs.ArrowRight)
    "pane.focus.up" -> sign(Glyphs.ArrowUp)
    "pane.focus.down" -> sign(Glyphs.ArrowDown)
    "pane.move.left", "pane.move.right" -> sign(Glyphs.Swap)
    "pane.move.up", "pane.move.down" -> sign(Glyphs.UpDown)
    "pane.move_to_new_tab" -> sign(Glyphs.ArrowUpRight)
    "pane.move_to_tab" -> sign(Glyphs.CornerDownRight)
    "client.pane.details" -> sign(Glyphs.Info)
    "pane.handoff" -> sign(Glyphs.Handoff)
    "pane.copy_id" -> sign(Glyphs.Tag)
    "client.find.open", "client.sidebar.filter.focus" -> sign(if (name == "client.find.open") Glyphs.Search else Glyphs.Filter)
    "client.composer.open" -> sign(Glyphs.Compose)
    "pane.insert_photo" -> sign(Glyphs.Image)
    "pane.insert_file" -> sign(Glyphs.Clip)
    "pane.go_to_directory" -> sign(Glyphs.FolderOpen)
    "client.files.browse" -> sign(Glyphs.Folder)
    "pane.insert_path" -> sign(Glyphs.FileText)
    "pane.paste" -> sign(Glyphs.Paste)
    "pane.copy", "client.version.copy" -> sign(Glyphs.Copy)
    "pane.select_all" -> sign(Glyphs.TextCursor)
    "client.prompt.previous" -> sign(Glyphs.ChevronUp)
    "client.prompt.next" -> sign(Glyphs.ChevronDown)
    "client.scroll.top" -> PaletteSign(Glyphs.ToEnd, flipY = true)
    "client.scroll.bottom" -> sign(Glyphs.ToEnd)
    "$TERMINAL.clear" -> sign(Glyphs.Eraser)
    "$TERMINAL.reset", "client.font.reset" -> sign(Glyphs.RotateCcw)
    "client.keyboard.show", "client.key_bar.show", "client.key_bar.hide", "client.settings.keyboard", "client.block.shortcuts" -> sign(Glyphs.Keyboard)
    "client.settings.shortcuts" -> sign(Glyphs.Command)
    "client.agent.model" -> sign(Glyphs.SlidersHorizontal)
    "client.keyboard.hide" -> sign(Glyphs.KeyboardHide)
    "session.new" -> sign(Glyphs.PlusCircle)
    "session.copy_link" -> sign(Glyphs.Link)
    "session.undo_close" -> sign(Glyphs.Undo)
    "session.refresh" -> sign(Glyphs.Refresh)
    "client.sidebar.toggle" -> sign(Glyphs.PanelLeftClose)
    "client.sidebar.activity.toggle" -> sign(Glyphs.Eye)
    "client.font.increase", "client.font.decrease" -> sign(Glyphs.ALargeSmall)
    "client.theme.change" -> sign(Glyphs.Palette)
    "client.appearance.switch_mode" -> sign(Glyphs.Contrast)
    "client.host.add" -> sign(Glyphs.Scan)
    "client.host.remove" -> sign(Glyphs.Trash)
    "client.ports.list" -> sign(Glyphs.Globe)
    "client.host.forward_port" -> sign(Glyphs.Plug)
    "client.host.close_port_forward" -> sign(Glyphs.Unplug)
    "client.agents.setup" -> sign(Glyphs.Bot)
    "client.diagnostics" -> sign(Glyphs.Gauge)
    "client.debug.copy" -> sign(Glyphs.Wrench)
    "client.config.copy_path" -> sign(Glyphs.FileCode)
    else -> sign(when {
        name.startsWith("client.setting.") -> settingIcon(name.removePrefix("client.setting."))
        "rename" in name -> Glyphs.Pencil
        "close" in name -> Glyphs.Close
        category == "Session" -> Glyphs.Terminal
        category == "App" -> Glyphs.Settings
        else -> command
    })
}

private fun settingIcon(name: String): ImageVector = when {
    name == "interface.appearance.scheme" || name == "terminal.colors.contrast" -> Glyphs.Contrast
    "tint" in name || "palette" in name -> Glyphs.Palette
    "last_tab" in name -> Glyphs.Close
    "active_panes" in name -> Glyphs.SquareSplitHorizontal
    "autobalance" in name -> Glyphs.Balance
    "animation" in name -> Glyphs.WandSparkles
    "shader" in name -> Glyphs.Sparkles
    "cursor" in name -> Glyphs.TextCursor
    "bold" in name -> Glyphs.ALargeSmall
    "typography" in name -> Glyphs.Type
    "resizing" in name -> Glyphs.Zoom
    "scrolling" in name -> Glyphs.UpDown
    "titles" in name -> Glyphs.Tag
    "following" in name -> Glyphs.Eye
    "developer" in name -> Glyphs.Code
    "haptics" in name -> Glyphs.Vibrate
    "repeat" in name -> Glyphs.RotateCcw
    "keyboard" in name -> Glyphs.Keyboard
    else -> Glyphs.SlidersHorizontal
}

/** An icon for each page of the settings. */
internal fun pageIcon(page: String): ImageVector = when (page) {
    "general" -> Glyphs.SlidersHorizontal
    "guide" -> Glyphs.Lightbulb
    "notifications" -> Glyphs.Bell
    "interface" -> Glyphs.PanelLeft
    "themes" -> Glyphs.Palette
    "terminal" -> Glyphs.Terminal
    "keyboard", "keybar" -> Glyphs.Keyboard
    "shortcuts" -> Glyphs.Command
    "groups" -> Glyphs.Grid
    "hosts" -> Glyphs.Server
    "ssh" -> Glyphs.KeyRound
    "tailscale" -> Glyphs.Network
    "developer" -> Glyphs.Code
    "diagnostics" -> Glyphs.Gauge
    "about" -> Glyphs.Info
    else -> Glyphs.Settings
}

/** [text] with the letters that a search found standing out. */
internal fun marked(text: String, at: IntArray, tone: Color): AnnotatedString = if (at.isEmpty()) AnnotatedString(text) else buildAnnotatedString {
    var i = 0
    var k = 0
    while (i < text.length) {
        val on = k < at.size && at[k] == i
        var end = i
        if (on) while (k < at.size && at[k] == end) { end++; k++ } else end = if (k < at.size) at[k] else text.length
        if (on) withStyle(SpanStyle(tone, fontWeight = FontWeight.SemiBold)) { append(text.substring(i, end)) } else append(text.substring(i, end))
        i = end
    }
}

@Composable
internal fun SignIcon(s: PaletteSign, tint: Color, size: Dp, modifier: Modifier = Modifier) =
    Icon(s.glyph, null, modifier.size(size).then(if (s.flipY) Modifier.graphicsLayer { scaleY = -1f } else Modifier), tint = tint)

/** What stands at the head of a row: a program's tile, or an icon in a quiet patch as large as one. */
@Composable
private fun Lead(e: PaletteEntry, on: Boolean, source: MutableInteractionSource) = Box(Modifier.springy(source, 0.86f).size(34.dp), contentAlignment = Alignment.Center) {
    when {
        e.program != null -> ProgramTile(e.program, 32.dp, e.others, behind = rx.raised)
        e.icon != null -> {
            val back by animateColorAsState(if (e.danger) rx.dangerSoft else if (on) rx.pressed else rx.control, moving(Motion.tint()), label = "patch")
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(back), contentAlignment = Alignment.Center) { SignIcon(e.icon, e.tint ?: if (e.danger) rx.danger else if (on) rx.content else rx.secondary, 18.dp) }
        }
    }
}

/** One line of the palette. What else can be done with it opens under it, by its button or by holding it. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun EntryRow(e: PaletteEntry, hit: PaletteHit?, on: Boolean, caps: Boolean, roomy: Boolean, opened: Boolean, onOpen: (() -> Unit)?, onExtra: (PaletteExtra) -> Unit, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    val back by animateColorAsState(when {
        on -> rx.accentSoft
        opened -> rx.control
        else -> rx.control.copy(alpha = 0f)
    }, moving(Motion.tint()), label = "row")
    val keys = hit?.shortcut ?: e.keys?.takeIf { caps }
    val stacked = !roomy || (keys?.size ?: 0) > 1
    val name = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(back)) {
        Row(
            Modifier.fillMaxWidth().combinedClickable(
                source, LocalIndication.current, role = Role.Button, onLongClickLabel = if (onOpen != null) "More actions" else null, onLongClick = onOpen?.let { { feel(Feel.Lift); it() } }, onClick = onClick,
            ).semantics { if (on) selected = true; if (e.extras.isNotEmpty()) customActions = e.extras.filter { it.enabled }.map { x -> CustomAccessibilityAction(x.title) { onExtra(x); true } } }
                .heightIn(min = 50.dp).padding(start = 9.dp, end = if (onOpen != null) 2.dp else 12.dp).padding(vertical = if (onOpen != null && e.note == null) 3.dp else 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Lead(e, on, source)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(marked(e.title, hit?.title ?: nowhere, rx.accent), Modifier.weight(1f, fill = false), style = name, color = if (e.danger) rx.danger else rx.content, maxLines = if (roomy) 1 else 2, overflow = TextOverflow.Ellipsis)
                    if (roomy && e.detail.isNotEmpty()) Text(marked(e.detail, hit?.detail ?: nowhere, rx.accent), Modifier.weight(0.6f, fill = false).padding(start = 7.dp), style = name.copy(fontSize = 14.sp), color = rx.secondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
                if (!roomy && e.detail.isNotEmpty()) Text(marked(e.detail, hit?.detail ?: nowhere, rx.accent), style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                // Among results, where something belongs has to be said for each of them.
                val under = e.note ?: e.section.takeIf { hit != null && it.isNotEmpty() }
                if (under != null) Text(under, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal), color = if (e.state == ActivityState.Blocked && e.key.startsWith("tab:")) rx.warning else rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (stacked && keys != null) Keycaps(keys, Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()))
                if (stacked && e.value != null) SettingValue(e.value, Modifier.padding(top = 2.dp))
            }
            if (!stacked && e.value != null) SettingValue(e.value, Modifier.padding(start = 10.dp).widthIn(max = 160.dp))
            if (!stacked && keys != null) Keycaps(keys, Modifier.padding(start = 10.dp).widthIn(max = 220.dp).horizontalScroll(rememberScrollState()))
            if (e.state != null && e.state != ActivityState.Idle) StatusMark(e.state, Modifier.padding(start = 10.dp), e.progress)
            if (e.chosen) Tick(true, 18.dp, modifier = Modifier.padding(start = 10.dp))
            if (e.leads) Icon(Glyphs.ChevronRight, null, Modifier.leaning(source).padding(start = 8.dp).size(16.dp), tint = rx.tertiary)
            if (onOpen != null) IconTap(if (opened) Glyphs.ChevronUp else Glyphs.More, if (opened) "Fewer actions" else "Actions for ${e.title}", onOpen, size = 18.dp, reach = 44.dp)
        }
        if (onOpen != null) Reveal(opened) { ExtraTiles(e.extras, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp), onExtra) }
    }
}

@Composable
private fun SettingValue(value: String, modifier: Modifier) = Swap(value, modifier, 0.9f) {
    Text(it, style = MaterialTheme.typography.bodyMedium, color = if (it == "On") rx.accent else rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ExtraTiles(extras: List<PaletteExtra>, modifier: Modifier, onExtra: (PaletteExtra) -> Unit) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val width = maxWidth.value / LocalDensity.current.fontScale.coerceAtLeast(1f)
    val across = (width / 138).toInt().coerceIn(1, if (extras.size == 4) 2 else 3)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        extras.chunked(across).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                line.forEach { x -> ExtraTile(x, Modifier.weight(1f)) { onExtra(x) } }
            }
        }
    }
}

@Composable
private fun ExtraTile(x: PaletteExtra, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val ink = if (x.danger) rx.danger else rx.content
    Row(
        modifier.springy(source, 0.95f).clip(RoundedCornerShape(13.dp)).background(if (x.danger) rx.dangerSoft else rx.pressed).clickable(source, LocalIndication.current, x.enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer { alpha = if (x.enabled) 1f else 0.4f }.heightIn(min = 48.dp).padding(horizontal = 11.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(x.icon, null, Modifier.padding(end = 9.dp).size(16.dp), tint = ink)
        Text(x.title, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A tab as a card, to go back to with one tap. */
@Composable
internal fun TabTile(e: PaletteEntry, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val waits = e.state == ActivityState.Blocked
    val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "card")
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.width(148.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)).springy(source, 0.95f).clip(shape).background(if (waits) rx.warningSoft else rx.control).border(1.5.dp, edge, shape)
            .clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick).semantics { if (on) selected = true }.padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            e.program?.let { ProgramTile(it, 28.dp, e.others, behind = rx.control) }
            Spacer(Modifier.weight(1f))
            if (e.state != null && e.state != ActivityState.Idle) StatusMark(e.state, progress = e.progress, size = 18.dp)
        }
        Text(e.title, Modifier.padding(top = 9.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(e.note ?: e.section, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal), color = if (waits) rx.warning else rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** An action as a square with its icon, for the few that suit what's on screen. */
@Composable
internal fun ActionSquare(e: PaletteEntry, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val back by animateColorAsState(if (on) rx.accentSoft else rx.control, moving(Motion.tint()), label = "square")
    val ink by animateColorAsState(if (on) rx.accent else rx.content, moving(Motion.tint()), label = "square ink")
    Column(
        modifier.springy(source, 0.92f).clip(RoundedCornerShape(18.dp)).background(back).clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { if (on) selected = true; contentDescription = e.title }.heightIn(min = 68.dp).padding(horizontal = 4.dp, vertical = 11.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        e.icon?.let { SignIcon(it, ink, 20.dp) }
        Text(e.short, Modifier.padding(top = 7.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium, color = ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A theme as the terminal that it would make. */
@Composable
internal fun ThemeCard(e: PaletteEntry, hit: PaletteHit?, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val t = e.theme ?: return
    val source = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (e.chosen || on) rx.accent else rx.strokeSubtle, moving(Motion.tint()), label = "theme")
    Column(modifier.springy(source, 0.96f).clip(RoundedCornerShape(18.dp)).clickable(source, null, role = Role.RadioButton, onClick = onClick).semantics { selected = e.chosen }.padding(4.dp)) {
        MiniTerminal(t, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(if (e.chosen || on) 2.dp else 1.dp, edge, RoundedCornerShape(14.dp)))
        Row(Modifier.padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(marked(e.title, hit?.title ?: nowhere, rx.accent), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = if (e.chosen) rx.accent else rx.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.chosen) Tick(true, 15.dp)
        }
    }
}

/** A few lines of a terminal in a theme's own colors, with the ones that programs use most. */
@Composable
private fun MiniTerminal(t: TermTheme, modifier: Modifier = Modifier) {
    val words = remember(t) {
        fun c(i: Int) = Color(t.ansi[i])
        buildAnnotatedString {
            withStyle(SpanStyle(c(2), fontWeight = FontWeight.Bold)) { append("❯ ") }
            withStyle(SpanStyle(c(4))) { append("git") }
            append(" diff\n")
            withStyle(SpanStyle(c(1))) { append("- return ") }
            withStyle(SpanStyle(c(3))) { append("0\n") }
            withStyle(SpanStyle(c(2))) { append("+ ") }
            withStyle(SpanStyle(c(5))) { append("return ") }
            withStyle(SpanStyle(c(6))) { append("total\n") }
            withStyle(SpanStyle(c(2), fontWeight = FontWeight.Bold)) { append("❯ ") }
            withStyle(SpanStyle(Color(t.cursor), background = Color(t.cursor))) { append(" ") }
        }
    }
    Text(
        words, modifier.background(Color(t.background)).padding(horizontal = 11.dp, vertical = 9.dp).clearAndSetSemantics {}, color = Color(t.foreground), maxLines = 4, softWrap = false,
        style = TextStyle(fontFamily = LocalMono.current, fontSize = 9.5.sp, lineHeight = 13.sp),
    )
}
