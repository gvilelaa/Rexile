package dev.rexile.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.HostState
import dev.rexile.core.LabelKind
import dev.rexile.core.LinkState
import dev.rexile.core.Programs
import dev.rexile.core.SessionView
import dev.rexile.core.Tab
import dev.rexile.core.activityLabel
import dev.rexile.core.ago
import dev.rexile.data.HostIcon
import dev.rexile.data.Settings
import kotlinx.coroutines.delay

fun HostIcon.vector(): ImageVector = when (this) {
    HostIcon.Desktop -> Icons.Rounded.Computer
    HostIcon.Laptop -> Icons.Rounded.LaptopMac
    HostIcon.Server -> Icons.Rounded.Dns
    HostIcon.Cloud -> Icons.Rounded.Cloud
    HostIcon.Terminal -> Icons.Rounded.Terminal
}

private enum class Show(val label: String) { All("All"), Waiting("Waiting on you"), Working("Working"), Done("Done") }

/** What one row of the list shows: a tab, summed up by the pane that matters most. */
class TabRow(val tab: Tab, val st: HostState, generated: Boolean) {
    private val infos = tab.panes.map { it to st.blocks[it.blockId] }
    private val lead = infos.filter { it.second?.status != null }.maxByOrNull { (_, i) ->
        when (i?.status?.state) {
            ActivityState.Blocked -> 4
            ActivityState.Error -> 3
            ActivityState.Working -> 2
            else -> 1
        }
    } ?: infos.firstOrNull { it.first.blockId == tab.focusedBlock } ?: infos.firstOrNull()
    val pane = lead?.first
    val info = lead?.second
    val program = Programs.find(info)
    val others = infos.filter { it.first !== pane }.map { Programs.find(it.second) }
    val status = info?.status
    val unread = infos.any { it.second?.unread == true }
    val state get() = status?.state ?: ActivityState.Idle

    /** Rex labels an unnamed tab "Window 1a2b3c4d", which says nothing to a person. */
    private val named = tab.label.takeIf { it.isNotBlank() && !Regex("Window [0-9a-f]{8}").matches(it) }
    val title: String = named ?: info?.title?.takeIf { !generated && it.isNotBlank() } ?: program.name.ifEmpty { "Terminal" }
    val detail: String = info?.cwd.orEmpty()

    fun matches(q: String, session: String) = q.isBlank() || listOf(title, detail, session, status?.message.orEmpty(), info?.title.orEmpty()).any { it.contains(q.trim(), ignoreCase = true) }
}

@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

@Composable
fun SessionsScreen(c: Controller, selected: String? = null, modifier: Modifier = Modifier) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf(Show.All) }
    var onlyHost by rememberSaveable { mutableStateOf<String?>(null) }
    val now = rememberNow()

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (hubs.isEmpty()) Welcome(c) else {
            val states = hubs.map { it to it.state.collectAsStateWithLifecycle().value }
            LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 120.dp)) {
                for ((hub, st) in states) {
                    if (onlyHost != null && hub.host.id != onlyHost) continue
                    item(key = "h:${hub.host.id}") { HostHeader(c, hub, st) }
                    if (st.views.isEmpty()) item(key = "e:${hub.host.id}") { EmptyHost(c, hub, st, settings) }
                    for (s in st.sessions) {
                        val rows = s.tabs.map { TabRow(it, st, settings.generatedTitles) }.filter {
                            it.matches(query, s.label) && when (show) {
                                Show.All -> true
                                Show.Waiting -> it.state == ActivityState.Blocked || it.state == ActivityState.Error
                                Show.Working -> it.state == ActivityState.Working
                                Show.Done -> it.state == ActivityState.Done
                            }
                        }
                        if (rows.isEmpty() && (query.isNotBlank() || show != Show.All)) continue
                        // Two hosts can lead to the same server, so a session's ID alone may repeat.
                        item(key = "s:${hub.host.id}:${s.id}") { SessionBlock(c, hub, st, s, rows, settings, now, selected, forceOpen = query.isNotBlank()) }
                    }
                }
            }
            BottomBar(
                c, settings, searching, query, show, onlyHost, hubs,
                onSearch = { searching = it; if (!it) query = "" }, onQuery = { query = it }, onShow = { show = it }, onHost = { onlyHost = it },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun Welcome(c: Controller) = Column(
    Modifier.fillMaxSize().padding(32.dp).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
) {
    Mascot(176.dp, lively = true)
    Text("Your terminals, still running.", Modifier.padding(top = 26.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    Text(
        "Connect to a Rex server on your Mac, PC or a machine in the cloud. Sessions live there, so you can leave and come back whenever you like.",
        Modifier.padding(top = 10.dp, bottom = 30.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
    )
    Button({ c.push(Screen.Scanner) }, Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
        Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(20.dp))
        Text("Scan a QR code", Modifier.padding(start = 10.dp))
    }
    OutlinedButton({ c.push(Screen.HostEditor(null)) }, Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(min = 54.dp)) { Text("Enter an address") }
    TextButton({ c.push(Screen.Settings("tailscale")) }, Modifier.padding(top = 6.dp)) { Text("Set up Tailscale first") }
}

@Composable
private fun HostHeader(c: Controller, hub: HostHub, st: HostState) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(hub.host.icon.vector(), null, Modifier.padding(start = 8.dp).size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
        Text(hub.host.name, Modifier.padding(start = 14.dp).widthIn(max = 230.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.padding(start = 10.dp)) {
            when (st.link) {
                LinkState.Connecting, LinkState.Reconnecting -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                LinkState.Failed -> Pill("Offline", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.error.copy(alpha = 0.14f))
                LinkState.Off -> Pill(if (hub.host.enabled) "Paused" else "Off")
                LinkState.Online -> {}
            }
        }
        Spacer(Modifier.weight(1f))
        Box {
            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreHoriz, "Options for ${hub.host.name}") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("New session…") }, { menu = false; c.newSessionOn = hub }, enabled = st.link == LinkState.Online)
                DropdownMenuItem({ Text("Edit host…") }, { menu = false; c.push(Screen.HostEditor(hub.host.id)) })
                DropdownMenuItem({ Text("Reconnect") }, { menu = false; hub.restart() }, enabled = hub.host.enabled)
                DropdownMenuItem({ Text(if (hub.host.enabled) "Turn off" else "Turn on") }, { menu = false; c.graph.store.putHost(hub.host.copy(enabled = !hub.host.enabled)) })
            }
        }
    }
}

@Composable
private fun EmptyHost(c: Controller, hub: HostHub, st: HostState, settings: Settings) = Column(
    Modifier.fillMaxWidth().padding(top = 6.dp).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(18.dp),
) {
    val failed = st.link == LinkState.Failed || st.error != null
    when {
        !hub.host.enabled -> Text("This host is off.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        st.link == LinkState.Online -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Mascot(64.dp)
                Column(Modifier.padding(start = 16.dp)) {
                    Text("No sessions yet", style = MaterialTheme.typography.titleSmall)
                    TextButton({ c.newSessionOn = hub }, contentPadding = PaddingValues(0.dp)) { Text("Start one") }
                }
            }
        }
        failed -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Mascot(48.dp, asleep = true)
                Text("Can't connect", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleSmall)
            }
            Text(st.error.orEmpty(), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TextButton({ hub.restart() }, contentPadding = PaddingValues(0.dp)) { Text("Try again") }
                TextButton({ c.push(Screen.HostEditor(hub.host.id)) }, contentPadding = PaddingValues(0.dp)) { Text("Edit host") }
                if (hub.host.addresses.any(c.graph::needsTailscale) && !settings.tailscaleEnabled) {
                    TextButton({ c.push(Screen.Settings("tailscale")) }, contentPadding = PaddingValues(0.dp)) { Text("Tailscale") }
                }
            }
        }
        else -> Text("Connecting…", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SessionBlock(c: Controller, hub: HostHub, st: HostState, s: SessionView, rows: List<TabRow>, settings: Settings, now: Long, selected: String?, forceOpen: Boolean) {
    val collapsed = s.id in settings.collapsed && !forceOpen
    var menu by remember { mutableStateOf(false) }
    fun toggle() = c.graph.store.updateSettings { it.copy(collapsed = if (s.id in it.collapsed) it.collapsed - s.id else it.collapsed + s.id) }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).combinedClickable(onLongClick = { menu = true }, onClick = ::toggle).padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.label.ifEmpty { "Session" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (collapsed && rows.any { it.unread }) Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            IconButton({ c.newTab(hub, s.id, rows.firstOrNull()?.info?.process?.cwd) }) {
                Icon(Icons.Rounded.AddCircleOutline, "New tab in ${s.label}", Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(::toggle) { Icon(Icons.Rounded.ExpandMore, if (collapsed) "Expand" else "Collapse", Modifier.size(22.dp).rotate(if (collapsed) -90f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(menu, { menu = false }) {
                val all = st.order
                val i = all.indexOf(s.id)
                DropdownMenuItem({ Text("Rename…") }, { menu = false; c.rename = RenameRequest(hub, LabelKind.Session, s.id, s.id, s.label) })
                if (i > 0) DropdownMenuItem({ Text("Move up") }, { menu = false; c.attempt { hub.moveSession(s.id, all[i - 1]) } })
                if (i in 0 until all.lastIndex) DropdownMenuItem({ Text("Move down") }, { menu = false; c.attempt { hub.moveSession(s.id, all.getOrNull(i + 2)) } })
                DropdownMenuItem({ Text("Copy link") }, { menu = false; c.copy("rex://session?session=${s.id}") })
                HorizontalDivider()
                DropdownMenuItem({ Text("Close session", color = MaterialTheme.colorScheme.error) }, { menu = false; c.closeSession(hub, s) })
            }
        }
        AnimatedVisibility(!collapsed && rows.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                rows.forEachIndexed { i, r ->
                    if (i > 0) RowDivider(58.dp)
                    SwipeRow({ c.closeTab(hub, s, r.tab) }) { TabRowView(c, hub, s, r, settings.activityMode, now, r.tab.panes.any { it.blockId == selected }) }
                }
            }
        }
    }
}

@Composable
private fun SwipeRow(onClose: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.42f })
    LaunchedEffect(state.currentValue) {
        if (state.currentValue == SwipeToDismissBoxValue.EndToStart) {
            onClose()
            // The row leaves when the server says the tab closed. If it refuses, slide back.
            delay(1_200)
            state.reset()
        }
    }
    SwipeToDismissBox(
        state, enableDismissFromStartToEnd = false,
        backgroundContent = {
            Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Close, "Close", tint = MaterialTheme.colorScheme.onError)
            }
        },
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabRowView(c: Controller, hub: HostHub, s: SessionView, r: TabRow, activity: Boolean, now: Long, selected: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    Box {
        Row(
            Modifier.fillMaxWidth().background(color)
                .combinedClickable(onLongClick = { menu = true }) { r.pane?.let { c.open(hub, s.id, it.blockId) } }
                .heightIn(min = 54.dp).padding(start = 14.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProgramTile(r.program, 30.dp, r.others, r.unread)
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Text(
                    buildAnnotatedString {
                        append(r.title)
                        if (r.detail.isNotEmpty()) withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append("  ${r.detail}") }
                    },
                    style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val sub = r.status?.let { it.message ?: it.title ?: activityLabel(it.state, it.kind) }
                if (activity && sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.padding(start = 8.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                when (r.state) {
                    ActivityState.Blocked -> Pill("Blocked", MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer)
                    ActivityState.Error -> Pill("Failed", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.error.copy(alpha = 0.14f))
                    ActivityState.Working -> r.status?.progress?.let { Pill("$it%") } ?: WorkingDots()
                    else -> {}
                }
                if (activity && r.status != null) Text(ago(r.status.updatedAt, now), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.padding(start = 4.dp).size(20.dp), tint = MaterialTheme.colorScheme.outline)
        }
        DropdownMenu(menu, { menu = false }) {
            val i = s.tabs.indexOfFirst { it.id == r.tab.id }
            r.tab.panes.filter { r.tab.panes.size > 1 && it.isTerminal }.forEach { p ->
                val info = r.st.blocks[p.blockId]
                DropdownMenuItem({ Text(Programs.find(info).name.ifEmpty { p.label }) }, { menu = false; c.open(hub, s.id, p.blockId) }, leadingIcon = { ProgramTile(Programs.find(info), 22.dp) })
            }
            if (r.tab.panes.size > 1) HorizontalDivider()
            DropdownMenuItem({ Text("Rename…") }, { menu = false; c.rename = RenameRequest(hub, LabelKind.Tab, s.id, r.tab.id, r.tab.label) })
            if (i > 0) DropdownMenuItem({ Text("Move up") }, { menu = false; c.attempt { hub.moveTab(s.id, r.tab.id, s.tabs[i - 1].id) } })
            if (i < s.tabs.lastIndex) DropdownMenuItem({ Text("Move down") }, { menu = false; c.attempt { hub.moveTab(s.id, r.tab.id, s.tabs.getOrNull(i + 2)?.id) } })
            r.st.sessions.filter { it.id != s.id }.take(6).forEach { o ->
                DropdownMenuItem({ Text("Move to ${o.label}") }, { menu = false; c.attempt { hub.transferTab(s.id, r.tab.id, o.id) } })
            }
            HorizontalDivider()
            DropdownMenuItem({ Text("Close tab", color = MaterialTheme.colorScheme.error) }, { menu = false; c.closeTab(hub, s, r.tab) })
        }
    }
}

@Composable
private fun BottomBar(
    c: Controller, settings: Settings, searching: Boolean, query: String, show: Show, onlyHost: String?, hubs: List<HostHub>,
    onSearch: (Boolean) -> Unit, onQuery: (String) -> Unit, onShow: (Show) -> Unit, onHost: (String?) -> Unit, modifier: Modifier,
) {
    var filters by rememberSaveable { mutableStateOf(false) }
    val filtered = show != Show.All || onlyHost != null
    Column(modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AnimatedVisibility(filters) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 4.dp) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Show.entries.forEach { FilterChip(show == it, { onShow(it) }, { Text(it.label) }) }
                    }
                    if (hubs.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(onlyHost == null, { onHost(null) }, { Text("Every host") })
                        hubs.forEach { h -> FilterChip(onlyHost == h.host.id, { onHost(h.host.id) }, { Text(h.host.name) }) }
                    }
                }
            }
        }
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    BasicTextField(
                        query, onQuery, Modifier.weight(1f).padding(horizontal = 12.dp).focusRequester(focus), singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { inner -> if (query.isEmpty()) Text("Search sessions", color = MaterialTheme.colorScheme.outline); inner() },
                    )
                    IconButton({ onSearch(false) }) { Icon(Icons.Rounded.Close, "Stop searching") }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Icons.Rounded.Settings, "Settings", { c.push(Screen.Settings()) }, size = 50.dp)
                Spacer(Modifier.width(10.dp))
                RoundButton(Icons.Rounded.QrCodeScanner, "Connect to a host", { c.pairing = true }, size = 50.dp)
                Spacer(Modifier.weight(1f))
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 1.dp) {
                    Row {
                        IconButton({ onSearch(true) }, Modifier.size(50.dp)) { Icon(Icons.Rounded.Search, "Search") }
                        IconButton({ filters = !filters }, Modifier.size(50.dp)) { Icon(Icons.Rounded.FilterList, "Filter", tint = if (filtered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) }
                    }
                }
                Spacer(Modifier.width(10.dp))
                val on = settings.activityMode
                RoundButton(
                    if (on) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, if (on) "Hide activity" else "Show activity",
                    { c.graph.store.updateSettings { it.copy(activityMode = !on) } }, size = 50.dp,
                    container = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                    tint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
