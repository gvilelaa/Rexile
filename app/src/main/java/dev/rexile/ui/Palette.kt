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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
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
import dev.rexile.core.arr
import dev.rexile.core.bool
import dev.rexile.core.obj
import dev.rexile.core.objects
import dev.rexile.core.plainText
import dev.rexile.core.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import dev.rexile.term.TermTheme

/** One line of the palette. With [stay], choosing it leaves the palette open, as when stepping into a folder. */
private class Entry(
    val title: String, val detail: String = "", val search: String = title, val section: String = "", val program: Program? = null, val icon: ImageVector? = null, val theme: TermTheme? = null,
    val keys: List<String>? = null, val chosen: Boolean = false, val note: String? = null, val stay: Boolean = false,
    val menu: (@Composable MenuScope.() -> Unit)? = null, val run: () -> Unit,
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
    "client.files.browse", "pane.go_to_directory" -> Glyphs.Folder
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

internal fun quote(path: String) = if (path.all { it.isLetterOrDigit() || it in "/._-~+@%:=," }) path else "'" + path.replace("'", "'\\''") + "'"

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
    val place = remember(c.current) { c.place() }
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
                    c.graph.store.updateSettings { it.withTheme(t) }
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
        PalettePage.BlockActions -> blockEntries(c, place)
        PalettePage.Ports -> if (place == null) emptyList() else {
            val state by place.hub.state.collectAsStateWithLifecycle()
            val id = place.pane.blockId
            var message by remember { mutableStateOf("Checking for listening ports…") }
            LaunchedEffect(place, state.link) {
                message = try {
                    place.hub.refreshPorts(place.session.id, id)
                    "No listening ports found"
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    "Couldn’t check ports"
                }
            }
            state.blocks[id]?.ports.orEmpty().map { port ->
                Entry("localhost:$port", section = place.hub.host.name, icon = Glyphs.External, menu = {
                    item("Forward port", Glyphs.Network) { close(); c.forward(place.hub, port) }
                    item("Open with HTTPS", Glyphs.External) { close(); c.openLink(place.hub, "https://localhost:$port") }
                }) { c.openLink(place.hub, "http://localhost:$port") }
            }.ifEmpty { listOf(Entry(message, icon = Glyphs.Network, stay = true) {}) }
        }
        PalettePage.Forwards -> remember {
            val all = c.graph.forwards()
            val each = all.map { f -> Entry("${f.remote}", "on ${f.host}", "${f.remote} ${f.host} ${f.local}", "Close a port forward", icon = Glyphs.Network, note = "localhost:${f.local} on this phone") { c.graph.closeForward(f.key) } }
            if (all.size > 1) each + Entry("Close all of them", section = "", icon = Glyphs.Close) { all.forEach { c.graph.closeForward(it.key) } } else each
        }
        is PalettePage.Folder -> folderEntries(c, place, page, query) { field = TextFieldValue(it, TextRange(it.length)); index = 0 }
    }
    // Folder results have already applied the filename filter, leaving navigation and error rows intact.
    val filter = if (page is PalettePage.Folder) "" else query
    val hits = remember(filter, entries) {
        if (filter.isBlank()) entries
        else entries.map { it to fuzzy(filter, it.search) }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }
    fun run(e: Entry) {
        if (!e.stay) close()
        e.run()
    }

    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(page, query) { if (page is PalettePage.Folder) list.scrollToItem(0) }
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
                                PalettePage.BlockActions -> Glyphs.Keyboard
                                PalettePage.Commands -> Glyphs.Command
                                PalettePage.Themes -> Glyphs.Palette
                                PalettePage.Activity -> Glyphs.Activity
                                PalettePage.Ports, PalettePage.Forwards -> Glyphs.Network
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
                                        PalettePage.BlockActions -> "Find a block shortcut"
                                        PalettePage.Commands -> "Run a command or go to a tab"
                                        PalettePage.Anywhere -> "Go to a tab, program or folder"
                                        PalettePage.Activity -> "Filter activity"
                                        PalettePage.Sessions -> "Go to a session"
                                        PalettePage.Themes -> "Try a theme"
                                        PalettePage.MoveToTab -> "Move this pane beside…"
                                        PalettePage.RemoveHost -> "Remove a host"
                                        PalettePage.Forwards -> "Close a port forward"
                                        PalettePage.Ports -> "Open a listening port"
                                        is PalettePage.Folder -> if (page.browse) "Browse files on this host" else if (page.insert) "Insert a path" else "Open a folder in a new tab"
                                    },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                inner()
                            },
                        )
                        IconTap(Glyphs.Close, "Close", ::close, size = 17.dp, reach = 42.dp)
                    }
                    HorizontalDivider(thickness = 0.75.dp, color = rx.strokeSubtle)
                    val background = rx.raised
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 520.dp).drawWithCache {
                            val fade = Brush.verticalGradient(
                                listOf(background.copy(alpha = 0f), background),
                                startY = (size.height - 20.dp.toPx()).coerceAtLeast(0f), endY = size.height,
                            )
                            onDrawWithContent {
                                drawContent()
                                if (list.canScrollForward) drawRect(fade)
                            }
                        },
                        list, contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp),
                    ) {
                        itemsIndexed(hits) { i, e ->
                            val lead = filter.isBlank() && e.section.isNotEmpty() && (i == 0 || hits[i - 1].section != e.section)
                            Column {
                                if (lead) Text(e.section, Modifier.padding(start = 12.dp, end = 12.dp, top = if (i == 0) 6.dp else 14.dp, bottom = 5.dp),
                                    style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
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
    if (e.menu != null) Box {
        var open by remember(e) { mutableStateOf(false) }
        IconTap(Glyphs.More, "Actions for ${e.title}", { open = true })
        Menu(open, { open = false }, content = e.menu)
    }
    if (e.chosen) Icon(Glyphs.Check, "Current", Modifier.padding(start = 10.dp).size(17.dp), tint = rx.accent)
}

private fun Int.sp() = androidx.compose.ui.unit.TextUnit(toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

/** The active file, view and selection determine which shortcuts the block offers. */
@Composable
private fun blockEntries(c: Controller, p: Controller.Place?): List<Entry> {
    if (p == null) return emptyList()
    val id = p.pane.blockId
    var actions by remember(p) { mutableStateOf<List<JsonObject>?>(null) }
    var retry by remember(p) { mutableIntStateOf(0) }
    var failure by remember(p) { mutableStateOf<String?>(null) }
    LaunchedEffect(p, retry) {
        failure = null
        try {
            actions = p.hub.terminal(p.session.id, id, "shortcuts").arr("actions").objects()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failure = e.message ?: "Couldn’t read shortcuts"
        }
    }
    val list = actions ?: return listOf(Entry(if (failure == null) "Reading shortcuts…" else "Try again",
        note = failure, icon = Glyphs.Refresh, stay = true) { if (failure != null) retry++ })
    return remember(p, list) {
        list.mapNotNull { a ->
            val name = shortcutMethod(p.pane.creator, a) ?: return@mapNotNull null
            val title = a.str("title")?.let(::plainText) ?: return@mapNotNull null
            val group = plainText(a.str("category") ?: p.pane.displayName.orEmpty())
            val key = (a.arr("keys").firstOrNull() as? JsonPrimitive)?.content?.takeIf { it.length in 1..30 }
            fun invoke(text: String? = null) = c.attempt {
                p.hub.terminal(p.session.id, id, name) {
                    if (text != null) put("text", text)
                    if (name == "show_view") a.obj("args")?.str("view")?.let { put("view", it) }
                }
            }
            Entry(title, section = group, search = "$title $group $name", chosen = a.bool("checked"),
                keys = key?.let { listOf(it) }, icon = if (p.pane.flavor == dev.rexile.core.BROWSER_FLAVOR) Glyphs.Folder else Glyphs.File) {
                if (name == "filter") c.ask = TextAsk("Filter files", "Part of a name", "Filter") { invoke(it) }
                else invoke()
            }
        }
    }
}

/** Only expose navigation and presentation controls, scoped to this block. */
private val shortcutMethods = setOf(
    "go_parent", "go_home", "open_entry", "toggle_hidden", "copy_path", "copy_folder_path", "filter", "clear_filter",
    "select_first", "select_last", "select_next", "select_previous", "reload", "page_down", "page_up", "next_view",
    "previous_view", "show_view", "toggle_header", "toggle_hex", "toggle_inspector", "toggle_line_numbers", "toggle_navigator",
    "toggle_wrap", "half_page_down", "half_page_up", "scroll_down", "scroll_left", "scroll_right", "scroll_up",
    "scroll_to_bottom", "scroll_to_top",
)

internal fun shortcutMethod(creator: String, action: JsonObject): String? {
    if (action.str("disabled_reason") != null) return null
    val name = action.str("method")?.removePrefix("$creator.") ?: return null
    if (name == "show_view" && action.obj("args")?.str("view").isNullOrBlank()) return null
    return name.takeIf { it in shortcutMethods }
}

/** A Windows server also accepts forward slashes, but a backslash on Unix is a legal filename. */
internal fun browserPath(path: String): String =
    if (path.getOrNull(1) == ':' || path.startsWith("\\\\")) path.replace('\\', '/') else path

internal fun parentPath(path: String): String? {
    val clean = path.trimEnd('/')
    if (clean.isEmpty() || clean.endsWith(':') && clean.length == 2) return null
    if (clean.startsWith("//") && clean.count { it == '/' } <= 3) return null
    return clean.substringBeforeLast('/', "") + "/"
}

// Never type a filename containing a terminal command separator, escape or invisible override.
internal fun insertable(path: String) = path.isNotEmpty() && dev.rexile.core.plainText(path) == path && path.none { it.isISOControl() }

@Composable
private fun folderEntries(c: Controller, p: Controller.Place?, page: PalettePage.Folder, query: String, onEnter: (String) -> Unit): List<Entry> {
    if (p == null) return emptyList()
    val input = browserPath(query)
    val folder = if (input == "~") "~/" else input.substringBeforeLast('/', "").let { if ('/' in input) "$it/" else "" }
    val filter = if (input == "~") "" else input.substringAfterLast('/')
    var refresh by remember { mutableIntStateOf(0) }
    var hidden by remember { mutableStateOf(false) }
    var base by remember(p, page, folder, refresh) { mutableStateOf<HostHub.Listing?>(null) }
    var failed by remember(p, page, folder, refresh) { mutableStateOf(false) }
    LaunchedEffect(p, page, folder, refresh) {
        try {
            base = p.hub.listDir(p.session.id, p.pane.blockId, folder, page.insert)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failed = true
        }
    }
    val dir = base
    val prefix = if (dir?.truncated == true) filter else ""
    var narrower by remember(dir, prefix) { mutableStateOf<HostHub.Listing?>(null) }
    var prefixFailed by remember(dir, prefix) { mutableStateOf(false) }
    LaunchedEffect(dir, prefix) {
        if (dir != null && prefix.isNotEmpty()) {
            kotlinx.coroutines.delay(140)
            try {
                narrower = p.hub.listDir(p.session.id, p.pane.blockId, dir.path, page.insert, prefix)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                prefixFailed = true
            }
        }
    }
    val l = if (prefix.isEmpty()) dir else narrower
    val problem = when {
        failed || prefixFailed -> "Couldn’t read this folder"
        l == null -> return listOf(Entry("Reading folder…", icon = Glyphs.Folder, stay = true) {})
        l.status == "missing" -> "Folder no longer exists"
        l.status == "denied" -> "Access denied"
        l.status == "not_dir" -> "This isn’t a folder"
        l.status != "ok" || l.path.isEmpty() -> "Folder unavailable"
        else -> null
    }
    if (problem != null || l == null) return listOf(
        Entry(problem.orEmpty(), note = "Tap to retry", icon = Glyphs.Refresh, stay = true) { refresh++ },
        Entry("Working directory", icon = Glyphs.Terminal, stay = true) { onEnter(""); refresh++ },
        Entry("Home folder", icon = Glyphs.Folder, stay = true) { onEnter("~/") },
    )
    val here = browserPath(l.path)
    val section = dev.rexile.core.plainText(dev.rexile.core.shortenHome(here, browserPath(l.home)))
    fun insert(path: String) {
        if (c.terminal?.target?.blockId != p.pane.blockId || c.place()?.hub !== p.hub) return c.toast("The active pane changed.")
        if (!insertable(path)) return c.toast("This name contains characters that can’t be typed safely.")
        c.terminal?.send(quote(path))
    }
    fun download(path: String) {
        c.palette = null
        c.downloadFile(p.hub, p.session.id, p.pane.blockId, path)
    }
    fun actions(path: String, file: Boolean): @Composable MenuScope.() -> Unit = {
        if (p.hub.state.value.canOpenItems(p.pane)) item(if (file) "View in split" else "Browse in split", Glyphs.SplitRight) {
            c.palette = null
            c.openItem(p, path, file)
        }
        if (file) {
            item("Download and open…", Glyphs.External) { download(path) }
            item("Save to Downloads", Glyphs.ArrowDown) {
                c.palette = null
                c.downloadFile(p.hub, p.session.id, p.pane.blockId, path, save = true)
            }
        } else item("Open in new tab", Glyphs.NewTab) { c.palette = null; c.newTab(p.hub, p.session.id, path) }
        if (!file && p.pane.hostId == p.hub.state.value.serverHostId && dev.rexile.core.canArchive(path)) {
            item("Download folder as .tar…", Glyphs.Folder) {
                c.palette = null
                c.confirm = Confirm("Download this folder?", "${plainText(path)} and all its contents, including hidden files, will be saved in one archive in Downloads.", "Download", danger = false) {
                    c.downloadFile(p.hub, p.session.id, p.pane.blockId, path, archive = true)
                }
            }
        }
        item("Insert path", Glyphs.Return, enabled = insertable(path)) { c.palette = null; insert(path) }
        item("Copy path", Glyphs.Copy) { c.copy(path) }
        if (path == here) {
            line()
            item(if (hidden) "Hide dotfiles" else "Show dotfiles", if (hidden) Glyphs.EyeOff else Glyphs.Eye) { hidden = !hidden }
            item("Refresh", Glyphs.Refresh) { refresh++ }
            item("Home folder", Glyphs.Folder) { onEnter("~/") }
            item("Working directory", Glyphs.Terminal) { onEnter("") }
        }
    }
    val matches = remember(l, filter, hidden) {
        l.entries.filter { hidden || filter.startsWith('.') || !it.name.startsWith('.') }
            .map { it to fuzzy(filter, it.name) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<HostHub.DirEntry, Int>> { it.second }.thenBy { it.first.file }.thenBy { it.first.name.lowercase() })
            .map { it.first }
    }
    return buildList {
        if (filter.isEmpty()) {
            add(Entry(if (page.insert && !page.browse) "Insert this folder" else "Open folder in new tab",
                section = section, icon = if (page.browse) Glyphs.NewTab else Glyphs.Return, menu = actions(here, false)) {
                if (page.insert && !page.browse) insert(here) else c.newTab(p.hub, p.session.id, here)
            })
            parentPath(here)?.let { parent ->
                add(Entry("Parent folder", section = section, icon = Glyphs.ArrowUp, stay = true) { onEnter(parent) })
            }
        }
        for (e in matches) {
            val path = here.trimEnd('/') + "/" + e.name
            val name = dev.rexile.core.plainText(e.name).ifEmpty { "Unnamed" }
            add(Entry(if (e.file) name else "$name/", section = section, icon = if (e.file) Glyphs.File else Glyphs.Folder,
                detail = if (e.symlink) "↗" else "", stay = !e.file, menu = actions(path, e.file)) {
                if (!e.file) onEnter("$path/") else if (page.browse) download(path) else insert(path)
            })
        }
        if (l.truncated || matches.isEmpty()) {
            val title = when {
                l.truncated -> "More items · type a longer prefix"
                filter.isNotEmpty() -> "No matches · clear filter"
                !hidden && l.entries.isNotEmpty() -> "Show hidden items"
                else -> "No items · refresh"
            }
            add(Entry(title, section = section, icon = Glyphs.Search, stay = true) {
                if (filter.isNotEmpty()) onEnter(folder) else if (!hidden) hidden = true else refresh++
            })
        }
    }
}
