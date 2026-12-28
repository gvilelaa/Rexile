package dev.rexile.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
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
    HostIcon.Desktop -> Glyphs.Desktop
    HostIcon.Laptop -> Glyphs.Laptop
    HostIcon.Server -> Glyphs.Server
    HostIcon.Cloud -> Glyphs.Cloud
    HostIcon.Terminal -> Glyphs.Terminal
}

internal val generatedLabel = Regex("Window [0-9a-f]{8}")

private enum class Show(val label: String) { All("All"), Waiting("Waiting on you"), Working("Working"), Done("Done") }

/** What one row of the list shows: a tab, summed up by the pane that matters most. */
@androidx.compose.runtime.Immutable
class TabRow(val tab: Tab, st: HostState, private val generated: Boolean, private val onlyPane: String? = null) {
    private val infos = tab.panes.filter { onlyPane == null || onlyPane == it.blockId }.map { it to st.blocks[it.blockId] }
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
    private val named = tab.label.takeIf { it.isNotBlank() && !generatedLabel.matches(it) }
    val title: String = (if (onlyPane != null && tab.panes.size > 1) status?.title else named) ?: pane?.displayName ?: info?.title?.takeIf { !generated && it.isNotBlank() } ?: program.name.ifEmpty { "Terminal" }
    val detail: String = info?.cwd.orEmpty()

    override fun equals(other: Any?) = other is TabRow && other.tab == tab && other.infos == infos && other.generated == generated
    override fun hashCode() = tab.hashCode() * 31 + infos.hashCode()

    fun matches(q: String, session: String) = q.isBlank() || listOf(title, detail, session, status?.message.orEmpty(), status?.title.orEmpty(), status?.app.orEmpty(), info?.title.orEmpty(), pane?.label.orEmpty()).any { it.contains(q.trim(), ignoreCase = true) }
}

@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    VisibleEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000)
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
    val list = rememberLazyListState()
    val drag = remember { NewDrag() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var asked by remember { mutableStateOf(c.filterAsked) }
    LaunchedEffect(c.filterAsked) { if (c.filterAsked != asked) { asked = c.filterAsked; searching = true } }

    // Carried near either end, the new tab scrolls the list to bring more sessions within reach.
    val density = LocalDensity.current
    var tall by remember { mutableIntStateOf(0) }
    LaunchedEffect(drag.at != null) {
        while (drag.at != null) {
            val y = (drag.at ?: break).y - origin.y
            with(density) {
                if (y < 90.dp.toPx()) list.scrollBy(-7.dp.toPx()) else if (y > tall - 170.dp.toPx() && y < tall - 90.dp.toPx()) list.scrollBy(7.dp.toPx())
            }
            delay(16)
        }
    }

    Box(modifier.fillMaxSize().background(rx.page).onGloballyPositioned { origin = it.positionInRoot(); tall = it.size.height }) {
        if (hubs.isEmpty()) {
            NoHosts(c)
            return@Box
        }
        val now = rememberNow()
        val states = hubs.map { hub ->
            val state by hub.state.collectAsStateWithLifecycle()
            // Rows that still say the same stay the same objects, so that Compose passes over them.
            val before = remember(hub, settings.generatedTitles) { HashMap<String, List<TabRow>>() }
            remember(hub, state, settings.generatedTitles) {
                SessionRows(hub, state, state.sessions.map { session ->
                    val rows = session.tabs.map { TabRow(it, state, settings.generatedTitles) }
                    session to (before[session.id]?.takeIf { it == rows } ?: rows.also { before[session.id] = it })
                }).also { before.keys.retainAll(state.views.keys) }
            }
        }
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val end = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val unread = states.any { (_, st) -> st.blocks.values.any { it.unread } }
        val waiting = unread || states.any { (_, st) -> st.blocks.values.any { it.status?.state == ActivityState.Blocked } }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top + 8.dp, bottom = end + 110.dp)) {
            var any = false
            if (settings.activityView) {
                // Two agents in a split may be asking two different questions.
                val agents = states.filter { (hub, _) -> onlyHost == null || hub.host.id == onlyHost }.flatMap { (hub, state, sessions) ->
                    sessions.flatMap { (s, tabs) ->
                        tabs.filter { it.status != null }.flatMap { row ->
                            row.tab.panes.mapNotNull { pane ->
                                if (state.blocks[pane.blockId]?.status == null) return@mapNotNull null
                                val agent = if (row.tab.panes.size == 1) row else TabRow(row.tab, state, settings.generatedTitles, pane.blockId)
                                if (agent.matches(query, s.label)) Agent(hub, s, agent) else null
                            }
                        }
                    }
                }.sortedByDescending { it.row.status?.updatedAt }
                for (group in listOf(Show.Waiting, Show.Working, Show.Done)) {
                    if (show != Show.All && show != group) continue
                    val rows = agents.filter { groupOf(it.row.state) == group }
                    if (rows.isEmpty()) continue
                    any = true
                    item(key = "g:${group.name}") { ActivityBlock(c, group.label, rows, settings, now, selected, hubs.size > 1, Modifier.animateItem()) }
                }
                if (!any) item(key = "none") {
                    Text(if (query.isNotBlank()) "Nothing matches “$query”." else "No agent has anything to report.", Modifier.fillMaxWidth().padding(40.dp), color = rx.tertiary, textAlign = TextAlign.Center)
                }
            } else {
                for ((hub, st, sessions) in states) {
                    if (onlyHost != null && hub.host.id != onlyHost) continue
                    item(key = "h:${hub.host.id}") {
                        HostHeader(c, hub, st, Modifier.animateItem().then(if (st.link == LinkState.Online) Modifier.dropTarget(drag, "h:${hub.host.id}") { c.newSessionOn = hub } else Modifier), drag.over == "h:${hub.host.id}")
                    }
                    if (st.views.isEmpty()) item(key = "e:${hub.host.id}") { EmptyHost(c, hub, st, settings, Modifier.animateItem()) }
                    for ((s, tabs) in sessions) {
                        val rows = if (query.isBlank() && show == Show.All) tabs else tabs.filter {
                            it.matches(query, s.label) && (show == Show.All || it.status != null && groupOf(it.state) == show)
                        }
                        if (rows.isEmpty() && (query.isNotBlank() || show != Show.All)) continue
                        any = true
                        // Two hosts can lead to the same server, so a session's ID alone may repeat.
                        val key = "s:${hub.host.id}:${s.id}"
                        item(key = key) {
                            val target = Modifier.animateItem().dropTarget(drag, key) { c.newTab(hub, s.id, rows.firstOrNull()?.info?.process?.cwd) }
                            SessionBlock(c, hub, st, s, rows, settings, now, selected, forceOpen = query.isNotBlank(), drag.over == key, target)
                        }
                    }
                }
                if (!any && (query.isNotBlank() || show != Show.All)) item(key = "none") {
                    Text(if (query.isNotBlank()) "Nothing matches “$query”." else "Nothing here right now.", Modifier.fillMaxWidth().padding(40.dp), color = rx.tertiary, textAlign = TextAlign.Center)
                }
            }
        }
        Fade(top + 10.dp, Modifier.align(Alignment.TopCenter), down = false)
        Fade(end + 96.dp, Modifier.align(Alignment.BottomCenter))
        BottomBar(
            c, settings, drag, searching, query, show, onlyHost, hubs, waiting, unread,
            onSearch = { searching = it; if (!it) query = "" }, onQuery = { query = it }, onShow = { show = it }, onHost = { onlyHost = it },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        Carried(drag, origin)
    }
}

private data class SessionRows(val hub: HostHub, val state: HostState, val sessions: List<Pair<SessionView, List<TabRow>>>)

private class Agent(val hub: HostHub, val session: SessionView, val row: TabRow)

private fun groupOf(state: ActivityState) = when (state) {
    ActivityState.Blocked, ActivityState.Error -> Show.Waiting
    ActivityState.Working -> Show.Working
    else -> Show.Done
}

@Composable
private fun ActivityBlock(c: Controller, title: String, rows: List<Agent>, settings: Settings, now: Long, selected: String?, severalHosts: Boolean, modifier: Modifier) {
    val key = "group:$title"
    val collapsed = key in settings.collapsed
    fun toggle() = c.graph.store.updateSettings { it.copy(collapsed = if (key in it.collapsed) it.collapsed - key else it.collapsed + key) }
    val turn = animateFloatAsState(if (collapsed) -90f else 0f, label = "chevron")
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(MaterialTheme.shapes.small).clickable(onClick = ::toggle).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = rx.secondary)
            IconTap(Glyphs.ChevronDown, if (collapsed) "Expand" else "Collapse", ::toggle, Modifier.graphicsLayer { rotationZ = turn.value }, size = 18.dp, reach = 42.dp)
        }
        AnimatedVisibility(!collapsed, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(MaterialTheme.shapes.large).background(rx.card)) {
                rows.forEachIndexed { i, a ->
                    if (i > 0) RowDivider(62.dp)
                    androidx.compose.runtime.key(a.hub.host.id, a.row.pane?.blockId) {
                        val under = listOfNotNull(a.session.label.ifEmpty { "Session" }, a.hub.host.name.takeIf { severalHosts }).joinToString(" · ")
                        SwipeRow({
                            if (a.row.tab.panes.size == 1) c.closeTab(a.hub, a.session, a.row.tab)
                            else a.row.pane?.let { c.closePane(a.hub, a.session.id, it.blockId) }
                        }) { TabRowView(c, a.hub, a.session, a.row, under, now, a.row.pane?.blockId == selected) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HostHeader(c: Controller, hub: HostHub, st: HostState, modifier: Modifier, targeted: Boolean) {
    var menu by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().padding(top = 14.dp).clip(MaterialTheme.shapes.small).background(if (targeted) rx.accentSoft else Color.Transparent), verticalAlignment = Alignment.CenterVertically) {
        Icon(hub.host.icon.vector(), null, Modifier.padding(start = 14.dp).size(23.dp), tint = rx.secondary)
        Text(hub.host.name, Modifier.padding(start = 16.dp).widthIn(max = 220.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.padding(start = 10.dp)) {
            when (st.link) {
                LinkState.Connecting, LinkState.Reconnecting -> Spinner(Modifier.size(13.dp), rx.tertiary, 1.8.dp)
                LinkState.Failed -> Pill("Offline", rx.danger, rx.dangerSoft)
                LinkState.Off -> Pill(if (hub.host.enabled) "Paused" else "Off", rx.secondary)
                LinkState.Online -> {}
            }
        }
        Spacer(Modifier.weight(1f))
        Box {
            IconTap(Glyphs.More, "Options for ${hub.host.name}", { menu = true })
            Menu(menu, { menu = false }) {
                item("New session…", Glyphs.Plus, enabled = st.link == LinkState.Online) { c.newSessionOn = hub }
                item("Edit host…", Glyphs.Pencil) { c.push(Screen.HostEditor(hub.host.id)) }
                item("Reconnect", Glyphs.Refresh, enabled = hub.host.enabled) { hub.restart() }
                line()
                item(if (hub.host.enabled) "Turn off" else "Turn on", Glyphs.Power) { c.graph.store.putHost(hub.host.copy(enabled = !hub.host.enabled)) }
            }
        }
    }
}

/** What's left when the setup was put off, or the last host removed. */
@Composable
private fun NoHosts(c: Controller) = Box(Modifier.fillMaxSize().safeDrawingPadding()) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 72.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Mascot(132.dp, lively = true)
        Text("No computers yet", Modifier.padding(top = 22.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text("Connect one that runs Rex, and its sessions show up here.", Modifier.padding(top = 6.dp).widthIn(max = 320.dp), color = rx.secondary, textAlign = TextAlign.Center)
        BigButton("Connect a computer", { c.openSetup(SetupStep.Connect) }, Modifier.padding(top = 24.dp))
    }
    RoundButton(Glyphs.Settings, "Settings", { c.push(Screen.Settings()) }, Modifier.align(Alignment.BottomStart).padding(16.dp), size = 50.dp, elevation = 6.dp)
}

@Composable
private fun EmptyHost(c: Controller, hub: HostHub, st: HostState, settings: Settings, modifier: Modifier) = Column(
    modifier.fillMaxWidth().padding(top = 6.dp).clip(MaterialTheme.shapes.large).background(rx.card).padding(18.dp),
) {
    val failed = st.link == LinkState.Failed || st.error != null
    when {
        !hub.host.enabled -> Text("This host is off.", color = rx.secondary)
        st.link == LinkState.Online -> Row(verticalAlignment = Alignment.CenterVertically) {
            Mascot(58.dp)
            Column(Modifier.padding(horizontal = 16.dp).weight(1f)) {
                Text("No sessions yet", style = MaterialTheme.typography.titleSmall)
                Text("Start one and it keeps running here", style = MaterialTheme.typography.bodySmall, color = rx.secondary)
            }
            BigButton("Start", { c.newSessionOn = hub }, height = 40.dp)
        }
        failed -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Mascot(48.dp, mood = Mood.Asleep)
                Column(Modifier.padding(start = 14.dp)) {
                    val network by c.graph.network.collectAsStateWithLifecycle()
                    Text(if (network) "Can't connect" else "No internet connection", style = MaterialTheme.typography.titleSmall)
                    Text(st.error.orEmpty(), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                }
            }
            Row(Modifier.padding(top = 14.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Try again", { hub.restart() }, height = 40.dp)
                // Only Tailscale's own control server has this page.
                if (st.blockedByRules && settings.tailscaleControlUrl.isBlank()) BigButton("Access rules", { c.visit("https://login.tailscale.com/admin/acls") }, main = false, height = 40.dp)
                BigButton("Edit host", { c.push(Screen.HostEditor(hub.host.id)) }, main = false, height = 40.dp)
                if (hub.host.addresses.any(c.graph::needsTailscale) && !settings.tailscaleEnabled) BigButton("Tailscale", { c.push(Screen.Settings("tailscale")) }, main = false, height = 40.dp)
            }
        }
        else -> Text("Connecting…", color = rx.secondary)
    }
}

@Composable
private fun SessionBlock(c: Controller, hub: HostHub, st: HostState, s: SessionView, rows: List<TabRow>, settings: Settings, now: Long, selected: String?, forceOpen: Boolean, targeted: Boolean, modifier: Modifier) {
    val collapsed = s.id in settings.collapsed && !forceOpen
    var menu by remember { mutableStateOf(false) }
    fun toggle() = c.graph.store.updateSettings { it.copy(collapsed = if (s.id in it.collapsed) it.collapsed - s.id else it.collapsed + s.id) }
    val turn = animateFloatAsState(if (collapsed) -90f else 0f, label = "chevron")
    Box(modifier.fillMaxWidth()) {
    Column(
        // The session under a carried tab lights up as a whole.
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(if (targeted) rx.accentSoft else Color.Transparent)
            .border(1.5.dp, if (targeted) rx.accent else Color.Transparent, MaterialTheme.shapes.large),
    ) {
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).combinedClickable(onLongClick = { menu = true }, onClick = ::toggle).padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.label.ifEmpty { "Session" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (collapsed && rows.any { it.unread || it.state == ActivityState.Blocked }) Box(Modifier.size(8.dp).clip(CircleShape).background(rx.accent))
            IconTap(Glyphs.PlusCircle, "New tab in ${s.label}", { c.newTab(hub, s.id, rows.firstOrNull()?.info?.process?.cwd) }, size = 19.dp, reach = 42.dp)
            IconTap(Glyphs.ChevronDown, if (collapsed) "Expand" else "Collapse", ::toggle, Modifier.graphicsLayer { rotationZ = turn.value }, size = 18.dp, reach = 42.dp)
            Menu(menu, { menu = false }) {
                val all = st.order
                val i = all.indexOf(s.id)
                item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(hub, LabelKind.Session, s.id, s.id, s.label) }
                item("Move up", Glyphs.ArrowUp, enabled = i > 0) { c.attempt { hub.moveSession(s.id, all[i - 1]) } }
                item("Move down", Glyphs.ArrowDown, enabled = i in 0 until all.lastIndex) { c.attempt { hub.moveSession(s.id, all.getOrNull(i + 2)) } }
                item("Copy session link", Glyphs.Link) { c.copy("rex://session?session=${s.id}") }
                line()
                item("Close session", Glyphs.Close, danger = true) { c.confirmClose(hub, s) }
            }
        }
        if (!collapsed && s.tabs.isEmpty()) Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(MaterialTheme.shapes.large).background(rx.card).padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("No tabs", Modifier.weight(1f), color = rx.secondary)
            BigButton("New tab", { c.newTab(hub, s.id) }, height = 38.dp, main = false)
        }
        AnimatedVisibility(!collapsed && rows.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(MaterialTheme.shapes.large).background(rx.card)) {
                rows.forEachIndexed { i, r ->
                    if (i > 0) RowDivider(62.dp)
                    androidx.compose.runtime.key(r.tab.id) {
                        SwipeRow({ c.closeTab(hub, s, r.tab) }) { TabRowView(c, hub, s, r, null, now, r.tab.panes.any { it.blockId == selected }) }
                    }
                }
            }
        }
    }
    if (targeted) Box(Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 14.dp).size(30.dp).clip(CircleShape).background(rx.accent), contentAlignment = Alignment.Center) {
        Icon(Glyphs.Plus, null, Modifier.size(18.dp), tint = rx.onAccent)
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
    val haptics = androidx.compose.ui.platform.LocalView.current
    val armed = state.targetValue == SwipeToDismissBoxValue.EndToStart
    LaunchedEffect(armed) { if (armed) haptics.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
    val grow = animateFloatAsState(if (armed) 1.15f else 0.85f, label = "arm")
    SwipeToDismissBox(
        state, enableDismissFromStartToEnd = false,
        backgroundContent = {
            Row(Modifier.fillMaxSize().background(if (armed) rx.danger else rx.dangerSoft).padding(horizontal = 22.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyphs.Close, "Close", Modifier.size(20.dp).graphicsLayer { scaleX = grow.value; scaleY = grow.value }, tint = if (armed) rx.page else rx.danger)
            }
        },
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
/** [under] names the session, in the activity view, where rows aren't grouped by it. */
@Composable
private fun TabRowView(c: Controller, hub: HostHub, s: SessionView, r: TabRow, under: String?, now: Long, selected: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val back = if (selected) rx.accentSoft else rx.card
    Box {
        Row(
            Modifier.fillMaxWidth().background(back).combinedClickable(onLongClick = { menu = true }) { r.pane?.let { c.open(hub, s.id, it.blockId) } }
                .heightIn(min = 54.dp).padding(start = 16.dp, end = 14.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProgramTile(r.program, 31.dp, r.others, r.unread || r.state == ActivityState.Blocked, behind = back)
            // What it's asking for matters more than where it is.
            val asking = r.status?.takeIf { r.state == ActivityState.Blocked || r.state == ActivityState.Error }?.let { it.message ?: it.title ?: activityLabel(it.state, it.kind) }
            Column(Modifier.padding(start = 15.dp).weight(1f)) {
                Text(
                    buildAnnotatedString {
                        append(r.title)
                        if (under == null && r.detail.isNotEmpty()) withStyle(SpanStyle(color = rx.secondary)) { append(" ${r.detail}") }
                    },
                    style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (under != null) Text(
                    asking ?: under, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = when (r.state) {
                        ActivityState.Blocked -> rx.warning
                        ActivityState.Error -> rx.danger
                        else -> rx.secondary
                    },
                )
            }
            Column(Modifier.padding(start = 10.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (r.state) {
                    ActivityState.Blocked -> Pill("Needs you", rx.warning, rx.warningSoft)
                    ActivityState.Error -> Pill("Failed", rx.danger, rx.dangerSoft)
                    ActivityState.Working -> r.status?.progress?.let { Pill("$it%") } ?: WorkingDots()
                    else -> {}
                }
                if (under != null && r.status != null && r.state != ActivityState.Blocked) Text(ago(r.status.updatedAt, now), style = MaterialTheme.typography.labelSmall, color = rx.tertiary)
            }
            Icon(Glyphs.ChevronRight, null, Modifier.padding(start = 8.dp).size(17.dp), tint = rx.tertiary)
        }
        Menu(menu, { menu = false }) {
            val live by hub.state.collectAsStateWithLifecycle()
            val i = s.tabs.indexOfFirst { it.id == r.tab.id }
            r.tab.panes.filter { r.tab.panes.size > 1 && it.isTerminal }.forEach { p ->
                val program = Programs.find(live.blocks[p.blockId])
                item(program.name.ifEmpty { p.label }, leading = { ProgramTile(program, 20.dp, behind = rx.raised) }) { c.open(hub, s.id, p.blockId) }
            }
            if (r.tab.panes.size > 1) line()
            item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(hub, LabelKind.Tab, s.id, r.tab.id, r.tab.label) }
            item("Move up", Glyphs.ArrowUp, enabled = i > 0) { c.attempt { hub.moveTab(s.id, r.tab.id, s.tabs[i - 1].id) } }
            item("Move down", Glyphs.ArrowDown, enabled = i < s.tabs.lastIndex) { c.attempt { hub.moveTab(s.id, r.tab.id, s.tabs.getOrNull(i + 2)?.id) } }
            live.sessions.filter { it.id != s.id }.take(6).forEach { o ->
                item("Move to ${o.label}", Glyphs.ArrowRight) { c.attempt { hub.transferTab(s.id, r.tab.id, o.id) } }
            }
            r.pane?.let { p ->
                item("Copy tab link", Glyphs.Link) { c.copy(c.tabLink(s.id, p.blockId)) }
                if (r.unread) item("Mark as read", Glyphs.Check) { r.tab.panes.forEach { hub.markRead(it.blockId) } }
                else item("Mark as unread", Glyphs.Eye) { hub.markUnread(p.blockId) }
            }
            line()
            item("Close tab", Glyphs.Close, danger = true) { c.closeTab(hub, s, r.tab) }
        }
    }
}

@Composable
private fun BottomBar(
    c: Controller, settings: Settings, drag: NewDrag, searching: Boolean, query: String, show: Show, onlyHost: String?, hubs: List<HostHub>, waiting: Boolean, unread: Boolean,
    onSearch: (Boolean) -> Unit, onQuery: (String) -> Unit, onShow: (Show) -> Unit, onHost: (String?) -> Unit, modifier: Modifier,
) {
    var filters by rememberSaveable { mutableStateOf(false) }
    val filtered = show != Show.All || onlyHost != null
    Column(modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AnimatedVisibility(filters, enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(), exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()) {
            Floating(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, elevation = 10.dp) {
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Show.entries.forEach { Chip(it.label, show == it, { onShow(it) }) }
                    }
                    if (hubs.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Chip("Every host", onlyHost == null, { onHost(null) })
                        hubs.forEach { h -> Chip(h.host.name, onlyHost == h.host.id, { onHost(h.host.id) }, h.host.icon.vector()) }
                    }
                }
            }
        }
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Floating(Modifier.fillMaxWidth(), elevation = 10.dp) {
                Row(Modifier.height(52.dp).padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Search, null, Modifier.size(19.dp), tint = rx.secondary)
                    BasicTextField(
                        query, onQuery, Modifier.weight(1f).padding(horizontal = 12.dp).focusRequester(focus), singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content), cursorBrush = SolidColor(rx.accent),
                        decorationBox = { inner -> if (query.isEmpty()) Text("Search tabs and folders", color = rx.tertiary); inner() },
                    )
                    IconTap(Glyphs.Close, "Stop searching", { onSearch(false) }, size = 18.dp)
                }
            }
        } else {
            var adding by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // While a tab is being carried, this end takes it for a session of its own.
                val carrying = drag.at != null
                val target = hubs.map { it to it.watch { s -> s.link }.value }.filter { it.second == LinkState.Online }.map { it.first }.let { up -> up.singleOrNull { it.host.id == onlyHost } ?: up.firstOrNull() }
                RoundButton(
                    if (carrying) Glyphs.NewTab else Glyphs.Settings, if (carrying) "New session" else "Settings", { c.push(Screen.Settings()) },
                    Modifier.dropTarget(drag, NewDrag.GEAR) { target?.let { c.newSessionOn = it } }, size = 50.dp, elevation = 6.dp,
                    container = if (drag.over == NewDrag.GEAR) rx.accent else rx.raised, tint = if (drag.over == NewDrag.GEAR) rx.onAccent else rx.content,
                )
                Spacer(Modifier.weight(1f))
                Floating {
                    Row {
                        IconTap(Glyphs.Search, "Search", { onSearch(true) }, tint = rx.content, size = 21.dp, reach = 50.dp)
                        IconTap(Glyphs.Filter, "Filter", { filters = !filters }, tint = if (filtered || filters) rx.accent else rx.content, size = 21.dp, reach = 50.dp)
                    }
                }
                Spacer(Modifier.width(10.dp))
                val on = settings.activityView
                Box {
                    var options by remember { mutableStateOf(false) }
                    RoundButton(
                        Glyphs.Eye, if (on) "Show by session. Hold for options" else "Show agent activity. Hold for options", { c.graph.store.updateSettings { it.copy(activityView = !on) } }, size = 50.dp, elevation = 6.dp,
                        container = if (on) rx.accent else rx.raised, tint = if (on) rx.onAccent else rx.content, onLongClick = { options = true }, badge = waiting && !on,
                    )
                    Menu(options, { options = false }) {
                        item("Next waiting agent", Glyphs.Hand) { c.run("client.activity.next") }
                        item("Mark all as read", Glyphs.Check, enabled = unread) { hubs.forEach { h -> h.state.value.blocks.forEach { (id, b) -> if (b.unread) h.markRead(id) } } }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Box {
                    AddButton(drag) { adding = true }
                    NewMenu(c, hubs, onlyHost, adding) { adding = false }
                }
            }
        }
    }
}
