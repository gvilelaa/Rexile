package dev.rexile.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.Program
import dev.rexile.core.Side
import dev.rexile.core.activityLabel
import dev.rexile.term.TermTheme

/** One line of the palette. With [stay], choosing it leaves the palette open, as when stepping into a folder. */
private class Entry(
    val title: String, val detail: String = "", val search: String = title, val section: String = "", val program: Program? = null, val icon: ImageVector? = null, val theme: TermTheme? = null,
    val keys: List<String>? = null, val chosen: Boolean = false, val note: String? = null, val stay: Boolean = false, val run: () -> Unit,
)

/** Scores a fuzzy match: 0 for none, more for runs and word starts. */
fun fuzzy(query: String, text: String): Int {
    if (query.isBlank()) return 1
    val q = query.trim().lowercase()
    val t = text.lowercase()
    val at = t.indexOf(q)
    if (at >= 0) return 1000 - minOf(at, 400) + if (at == 0 || !t[at - 1].isLetterOrDigit()) 300 else 0
    var score = 1
    var i = 0
    var last = -2
    for (ch in q) {
        if (ch == ' ') continue
        val n = t.indexOf(ch, i)
        if (n < 0) return 0
        score += if (n == last + 1) 12 else if (n == 0 || !t[n - 1].isLetterOrDigit()) 8 else 1
        last = n
        i = n + 1
    }
    return score
}

/** An icon for each kind of command, and for the ones people look for most. */
private fun iconFor(a: Action): ImageVector = when (a.name) {
    "client.tab.new", "pane.move_to_new_tab" -> Glyphs.NewTab
    "pane.split.right", "pane.split.left" -> Glyphs.SplitRight
    "pane.split.down", "pane.split.up" -> Glyphs.SplitDown
    "pane.split.auto", "client.pane.arrange" -> Glyphs.Panels
    "pane.float", "pane.new_floating" -> Glyphs.Float
    "pane.zoom" -> Glyphs.Zoom
    "pane.balance" -> Glyphs.Balance
    "client.tab.overview" -> Glyphs.Grid
    "client.find.open" -> Glyphs.Search
    "client.composer.open" -> Glyphs.Compose
    "pane.go_to_directory" -> Glyphs.Folder
    "pane.insert_path" -> Glyphs.File
    "pane.paste" -> Glyphs.Paste
    "pane.copy", "pane.copy_id", "client.version.copy" -> Glyphs.Copy
    "session.copy_link" -> Glyphs.Link
    "session.undo_close" -> Glyphs.Undo
    "session.refresh" -> Glyphs.Refresh
    "pane.handoff" -> Glyphs.Handoff
    "client.theme.change" -> Glyphs.Palette
    "client.appearance.switch_mode" -> Glyphs.Contrast
    "client.sidebar.activity.toggle", "pane.view_activity" -> Glyphs.Eye
    "client.activity.next" -> Glyphs.Hand
    "client.keyboard.show", "client.settings.keyboard", "client.settings.shortcuts" -> Glyphs.Keyboard
    "client.keyboard.hide" -> Glyphs.KeyboardHide
    "client.navigate.back" -> Glyphs.ArrowLeft
    "client.navigate.forward" -> Glyphs.ArrowRight
    "client.host.add" -> Glyphs.Scan
    "client.host.forward_port", "client.host.close_port_forward" -> Glyphs.Network
    "client.host.remove" -> Glyphs.Trash
    "pane.insert_photo" -> Glyphs.Image
    "pane.insert_file" -> Glyphs.Clip
    "client.agents.setup" -> Glyphs.Zap
    "client.diagnostics", "client.debug.copy" -> Glyphs.Wrench
    "client.config.copy_path" -> Glyphs.File
    else -> when {
        "rename" in a.name -> Glyphs.Pencil
        "close" in a.name -> Glyphs.Close
        "clear" in a.name || "reset" in a.name && a.category == "Terminal" -> Glyphs.Eraser
        "font" in a.name -> Glyphs.Type
        "scroll" in a.name || "prompt" in a.name -> Glyphs.UpDown
        "focus" in a.name || "move" in a.name -> Glyphs.Swap
        a.category == "Session" -> Glyphs.Terminal
        a.category == "App" || a.category == "Settings" -> Glyphs.Settings
        a.category == "Go to" -> Glyphs.ArrowRight
        else -> Glyphs.Command
    }
}

private fun quote(path: String) = if (path.all { it.isLetterOrDigit() || it in "/._-~+@%:=," }) path else "'" + path.replace("'", "'\\''") + "'"

@Composable
fun CommandPalette(c: Controller, page: PalettePage) {
    var field by remember(page) { mutableStateOf(TextFieldValue()) }
    val query = field.text
    var index by remember(page) { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    fun close() { c.palette = null }

    // ---- What each page offers ----
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val place = remember { c.place() }
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()

    fun tabs(filter: (TabRow) -> Boolean = { true }): List<Entry> = hubs.flatMap { h ->
        val st = h.state.value
        st.sessions.flatMap { s ->
            s.tabs.map { TabRow(it, st, settings.generatedTitles) }.filter(filter).mapNotNull { r ->
                val pane = r.pane ?: return@mapNotNull null
                val where = listOfNotNull(s.label, h.host.name.takeIf { hubs.size > 1 }).joinToString(" · ")
                Entry(
                    r.title, r.detail, "${r.title} ${r.detail} $where", where, r.program, chosen = pane.blockId == place?.pane?.blockId,
                    note = r.status?.takeIf { it.state != ActivityState.Idle }?.let { it.message ?: activityLabel(it.state, it.kind) },
                ) { c.open(h, s.id, pane.blockId) }
            }
        }
    }

    val entries: List<Entry> = when (page) {
        PalettePage.Commands -> remember(settings.recentActions, hubs) {
            val map = c.keymap()
            fun of(a: Action, section: String) = Entry(a.title, a.now?.invoke().orEmpty(), "${a.title} ${a.category} ${a.keywords}", section, icon = iconFor(a), keys = map.keyFor[a.name]) {
                c.graph.store.updateSettings { it.copy(recentActions = (listOf(a.name) + (it.recentActions - a.name)).take(6)) }
                c.run(a.name)
            }
            val usable = c.actions.filter { !it.hidden && it.enabled() }
            val recent = settings.recentActions.mapNotNull { n -> usable.firstOrNull { it.name == n } }
            // What a block offers only works on a block of its kind, and this app has its own names for the terminal's.
            val kind = place?.pane?.creator?.takeIf { it != dev.rexile.core.TERMINAL }
            val config = map.actions.filter { a -> a.required.isEmpty() && (a.fromConfig || a.title != null && kind != null && a.name.startsWith("$kind.")) }.map { a ->
                Entry(a.title ?: a.name, search = "${a.title} ${a.name} ${a.keywords} ${a.description.orEmpty()}", note = a.description, section = a.category ?: "Actions", icon = Glyphs.Zap, keys = map.keyFor[a.name]) { c.run(a.name) }
            }
            recent.map { of(it, "Recent") } + config + (usable - recent.toSet()).map { of(it, it.category) } + tabs()
        }
        PalettePage.Anywhere -> remember(hubs) { tabs() }
        PalettePage.Activity -> remember(hubs) {
            val rank = listOf(ActivityState.Blocked, ActivityState.Error, ActivityState.Done, ActivityState.Working)
            rank.flatMap { state -> tabs { it.state == state }.map { Entry(it.title, it.detail, it.search, activityLabel(state), it.program, note = it.note, run = it.run) } }
        }
        PalettePage.Sessions -> remember(hubs) {
            hubs.flatMap { h ->
                h.state.value.sessions.map { s ->
                    val tab = s.tabs.firstOrNull { it.id == s.activeTab } ?: s.tabs.firstOrNull()
                    Entry(s.label.ifEmpty { "Session" }, if (s.tabs.size == 1) "1 tab" else "${s.tabs.size} tabs", "${s.label} ${h.host.name}", h.host.name, icon = Glyphs.Terminal, chosen = s.id == place?.session?.id) {
                        tab?.primary?.let { c.open(h, s.id, it.blockId) }
                    }
                }
            } + Entry("New session…", section = "", icon = Glyphs.Plus) { c.run("session.new") }
        }
        PalettePage.Themes -> remember(settings.darkTheme, settings.lightTheme) {
            val dark = c.graph.isDark()
            val now = c.graph.theme().name
            c.graph.themes().filter { it.isDark == dark }.map { t ->
                Entry(t.name, section = if (dark) "Dark themes" else "Light themes", theme = t, chosen = t.name == now, stay = true) {
                    c.graph.store.updateSettings { if (dark) it.copy(darkTheme = t.name) else it.copy(lightTheme = t.name) }
                }
            }
        }
        PalettePage.MoveToTab -> remember {
            val p = place
            if (p == null) emptyList() else p.session.tabs.filter { it.id != p.tab.id }.mapNotNull { t ->
                val r = TabRow(t, p.hub.state.value, settings.generatedTitles)
                val anchor = t.primary ?: return@mapNotNull null
                Entry(r.title, r.detail, section = "Beside the panes of", program = r.program) { c.attempt { p.hub.moveBlock(p.session.id, p.pane.blockId, anchor.blockId, Side.Right) } }
            }
        }
        PalettePage.RemoveHost -> remember(hubs) {
            hubs.map { h ->
                Entry(h.host.name, search = "${h.host.name} ${h.host.addresses.joinToString(" ")}", section = "Remove a host", note = h.host.addresses.firstOrNull(), icon = h.host.icon.vector()) {
                    c.confirm = Confirm("Remove ${h.host.name}?", "Its sessions keep running on the server. Only this phone forgets it.", "Remove") { c.graph.store.removeHost(h.host.id) }
                }
            }
        }
        PalettePage.Forwards -> remember {
            val all = c.graph.forwards()
            val each = all.map { f -> Entry("${f.remote}", "on ${f.host}", "${f.remote} ${f.host} ${f.local}", "Close a port forward", icon = Glyphs.Network, note = "localhost:${f.local} on this phone") { c.graph.closeForward(f.key) } }
            if (all.size > 1) each + Entry("Close all of them", section = "", icon = Glyphs.Close) { all.forEach { c.graph.closeForward(it.key) } } else each
        }
        is PalettePage.Folder -> folderEntries(c, place, page, query) { field = TextFieldValue(it, TextRange(it.length)); index = 0 }
    }
    val filter = if (page is PalettePage.Folder) query.substringAfterLast('/') else query
    val hits = remember(filter, entries) {
        if (filter.isBlank()) entries
        else entries.map { it to fuzzy(filter, it.search) }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }
    fun run(e: Entry) {
        if (!e.stay) close()
        e.run()
    }

    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(index) { if (hits.isNotEmpty() && list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.animateScrollToItem(index) }

    // ---- The panel ----
    Dialog(::close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val rise = remember { Animatable(0f) }
        LaunchedEffect(Unit) { rise.animateTo(1f, spring(0.78f, Spring.StiffnessMedium)) }
        Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = ::close).statusBarsPadding().imePadding().navigationBarsPadding().padding(12.dp), contentAlignment = Alignment.TopCenter) {
            Floating(
                Modifier.widthIn(max = 620.dp).fillMaxWidth().graphicsLayer { val k = 0.95f + 0.05f * rise.value; scaleX = k; scaleY = k; alpha = rise.value.coerceIn(0f, 1f); transformOrigin = TransformOrigin(0.5f, 0f) }
                    .clickable(interactionSource = null, indication = null) {},
                RoundedCornerShape(26.dp), elevation = 24.dp,
            ) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            when (page) {
                                PalettePage.Commands -> Glyphs.Command
                                PalettePage.Themes -> Glyphs.Palette
                                PalettePage.Activity -> Glyphs.Activity
                                PalettePage.Forwards -> Glyphs.Network
                                PalettePage.RemoveHost -> Glyphs.Trash
                                is PalettePage.Folder -> Glyphs.Folder
                                else -> Glyphs.Search
                            }, null, Modifier.size(19.dp), tint = rx.secondary,
                        )
                        BasicTextField(
                            field, { field = it; index = 0 }, singleLine = true, cursorBrush = SolidColor(rx.accent), textStyle = MaterialTheme.typography.titleMedium.copy(color = rx.content),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onGo = { hits.getOrNull(index)?.let(::run) }),
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 12.dp).focusRequester(focus).onPreviewKeyEvent {
                                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (it.key) {
                                    Key.DirectionDown -> { index = (index + 1).coerceAtMost(hits.lastIndex.coerceAtLeast(0)); true }
                                    Key.DirectionUp -> { index = (index - 1).coerceAtLeast(0); true }
                                    Key.Enter, Key.Tab -> { hits.getOrNull(index)?.let(::run); true }
                                    Key.Escape -> { close(); true }
                                    else -> false
                                }
                            },
                            decorationBox = { inner ->
                                if (query.isEmpty()) Text(
                                    when (page) {
                                        PalettePage.Commands -> "Run a command or go to a tab"
                                        PalettePage.Anywhere -> "Go to a tab, program or folder"
                                        PalettePage.Activity -> "Filter activity"
                                        PalettePage.Sessions -> "Go to a session"
                                        PalettePage.Themes -> "Try a theme"
                                        PalettePage.MoveToTab -> "Move this pane beside…"
                                        PalettePage.RemoveHost -> "Remove a host"
                                        PalettePage.Forwards -> "Close a port forward"
                                        is PalettePage.Folder -> if (page.insert) "Insert a path" else "Open a folder in a new tab"
                                    },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                inner()
                            },
                        )
                        IconTap(Glyphs.Close, "Close", ::close, size = 17.dp, reach = 42.dp)
                    }
                    HorizontalDivider(thickness = 0.75.dp, color = rx.strokeSubtle)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), list, contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
                        itemsIndexed(hits) { i, e ->
                            val lead = filter.isBlank() && e.section.isNotEmpty() && (i == 0 || hits[i - 1].section != e.section)
                            Column {
                                if (lead) Text(e.section, Modifier.padding(start = 12.dp, top = if (i == 0) 6.dp else 14.dp, bottom = 5.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary)
                                EntryRow(e, i == index, grouped = filter.isBlank()) { run(e) }
                            }
                        }
                        if (hits.isEmpty()) item {
                            Text(if (query.isBlank()) "Nothing here right now." else "Nothing matches “$filter”.", Modifier.padding(16.dp), color = rx.secondary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryRow(e: Entry, on: Boolean, grouped: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) rx.control else Color.Transparent).clickable(onClick = onClick).heightIn(min = 46.dp).padding(horizontal = 12.dp, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.padding(end = 13.dp).size(26.dp), contentAlignment = Alignment.Center) {
        when {
            e.program != null -> ProgramTile(e.program, 25.dp, behind = rx.raised)
            e.theme != null -> Row(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Color(e.theme.background)), verticalAlignment = Alignment.CenterVertically) {
                listOf(1, 2, 4).forEach { Box(Modifier.weight(1f).padding(1.5.dp).size(6.dp).clip(CircleShape).background(Color(e.theme.ansi[it]))) }
            }
            e.icon != null -> Icon(e.icon, null, Modifier.size(18.dp), tint = rx.secondary)
        }
    }
    Column(Modifier.weight(1f)) {
        Row {
            Text(e.title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp()), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.detail.isNotEmpty()) Text(e.detail, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp()), color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val under = e.note ?: e.section.takeIf { !grouped && it.isNotEmpty() }
        if (under != null) Text(under, style = MaterialTheme.typography.labelMedium, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (e.keys != null) Keycaps(e.keys, Modifier.padding(start = 10.dp))
    if (e.chosen) Icon(Glyphs.Check, "Current", Modifier.padding(start = 10.dp).size(17.dp), tint = rx.accent)
}

private fun Int.sp() = androidx.compose.ui.unit.TextUnit(toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

/** Walks the folders on the host. What's typed up to the last slash is the folder, and the rest filters it. */
@Composable
private fun folderEntries(c: Controller, p: Controller.Place?, page: PalettePage.Folder, query: String, onEnter: (String) -> Unit): List<Entry> {
    var listing by remember { mutableStateOf<HostHub.Listing?>(null) }
    val folder = if ('/' in query) query.substringBeforeLast('/') + "/" else if (query.startsWith("~")) "~/" else ""
    LaunchedEffect(folder) { if (p != null) runCatching { p.hub.listDir(p.session.id, p.pane.blockId, folder, files = page.insert) }.onSuccess { listing = it } }
    val l = listing ?: return emptyList()
    if (p == null) return emptyList()
    fun use(path: String) = if (page.insert) c.terminal?.send(quote(path)) ?: Unit else { c.newTab(p.hub, p.session.id, path); Unit }
    val hidden = query.substringAfterLast('/').startsWith('.')
    val here = l.path.trimEnd('/').ifEmpty { "/" }
    val section = if (l.status == "ok") dev.rexile.core.shortenHome(here, l.home) else "Can't read $here"
    return listOf(Entry(if (page.insert) "Insert this folder" else "Open this folder", section = section, icon = Glyphs.Return) { use(here) }) +
        l.entries.filter { hidden || !it.name.startsWith('.') }.sortedWith(compareBy({ it.file }, { it.name.lowercase() })).map { e ->
            val path = here.trimEnd('/') + "/" + e.name
            // A folder opens in place, so its own line comes first there.
            if (e.file) Entry(e.name, section = section, icon = Glyphs.File) { use(path) } else Entry(e.name + "/", search = e.name, section = section, icon = Glyphs.Folder, stay = true) { onEnter("$path/") }
        }
}
