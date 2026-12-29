package dev.rexile.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.*
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.data.HostIcon
import dev.rexile.data.Settings
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    private val infos = (if (onlyPane == null) tab.panes else tab.panes.filter { onlyPane == it.blockId }).map { it to st.blocks[it.blockId] }
    private val lead = infos.maxByOrNull { it.second?.status?.state?.priority?.coerceAtLeast(1) ?: 0 }
        ?.takeIf { it.second?.status != null } ?: infos.firstOrNull { it.first.blockId == tab.focusedBlock } ?: infos.firstOrNull()
    val pane = lead?.first
    val info = lead?.second
    val program = Programs.find(info)
    val others = infos.mapNotNull { if (it.first !== pane) Programs.find(it.second) else null }
    val status = info?.status
    val unread = infos.any { it.second?.unread == true }
    val state get() = status?.state ?: ActivityState.Idle

    /** Rex labels an unnamed tab "Window 1a2b3c4d", which says nothing to a person. */
    private val named = tab.label.takeIf { it.isNotBlank() && !generatedLabel.matches(it) }
    /** An agent names its terminal after the task, which is no shell title, so it shows either way. */
    private val said = info?.title?.takeIf { !generated || program.agent }?.let(::withoutMark)?.ifBlank { null }
    private val split = onlyPane != null && tab.panes.size > 1

    /** The name someone or something gave this, if any did. */
    val heading: String? = (if (split) status?.title else named) ?: pane?.displayName ?: said
    val title: String = heading ?: folder(info) ?: program.name.ifEmpty { "Terminal" }
    val detail: String = info?.cwd.orEmpty()

    override fun equals(other: Any?) = other is TabRow && other.tab == tab && other.infos == infos && other.generated == generated
    override fun hashCode() = tab.hashCode() * 31 + infos.hashCode()

    fun matches(q: String, session: String) = q.isBlank() || listOf(title, detail, session, status?.message.orEmpty(), status?.title.orEmpty(), status?.app.orEmpty(), info?.title.orEmpty(), pane?.label.orEmpty()).any { it.contains(q.trim(), ignoreCase = true) }
}

/** What tells one idle shell from another. */
private fun folder(info: BlockInfo?): String? =
    info?.cwd?.takeIf { Programs.find(info) == Programs.shell }?.let { it.trimEnd('/').substringAfterLast('/').ifEmpty { "/" } }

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
            drag.look()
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
        val lines = remember(states, settings.activityView, settings.collapsed, settings.generatedTitles, query, show, onlyHost) {
            if (settings.activityView) byPriority(states, settings, query, show, onlyHost, hubs.size > 1) else bySession(states, settings, query, show, onlyHost)
        }
        // Another view or filter starts from the top. Asked before the list is laid out, so that it all moves in one go.
        val view = listOf(settings.activityView, show, onlyHost, query)
        val shown = remember { arrayOf<Any>(view) }
        SideEffect { if (shown[0] != view) { shown[0] = view; list.requestScrollToItem(0) } }
        val still = !animated()
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top + 8.dp, bottom = end + 110.dp)) {
            items(lines, { it.key }, { it::class }) { l ->
                // A tab is the same line in every view, so it goes from its session to the group that it's in.
                val motion = if (still) Modifier else Modifier.animateItem(tween(200, 50), spring(0.88f, 420f, IntOffset.VisibilityThreshold), tween(110))
                // The time only matters to a line that shows it.
                LineView(c, l, drag, if (l is Line.Row && l.under != null) now else 0, selected, motion)
            }
        }
        Fade(top + 10.dp, Modifier.align(Alignment.TopCenter), down = false)
        Fade(end + 96.dp, Modifier.align(Alignment.BottomCenter))
        BottomBar(
            c, settings, drag, searching, query, show, onlyHost, hubs, states,
            onSearch = { searching = it; if (!it) query = "" }, onQuery = { query = it }, onShow = { show = it }, onHost = { onlyHost = it },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        Carried(drag, origin)
    }
}

private data class SessionRows(val hub: HostHub, val state: HostState, val sessions: List<Pair<SessionView, List<TabRow>>>)

/** Compose passes over a line that says the same as before, so a change to one tab redraws that tab. */
@Composable
private fun LineView(c: Controller, l: Line, drag: NewDrag, now: Long, selected: String?, motion: Modifier) {
    when (l) {
        is Line.Host -> HostHeader(c, l.hub, l.st, motion.then(if (l.st.link == LinkState.Online) Modifier.dropTarget(drag, l.key) { c.newSessionOn = l.hub } else Modifier), drag.over == l.key)
        is Line.Empty -> {
            val settings by c.graph.settings.collectAsStateWithLifecycle()
            EmptyHost(c, l.hub, l.st, settings, motion)
        }
        is Line.Group -> GroupHeader(l.show.label, l.collapsed, { toggle(c, "group:${l.show.label}") }, motion)
        is Line.Session -> SessionHeader(c, l, motion.dropTarget(drag, l.key) { c.newTab(l.hub, l.s.id, l.folder) }.lit(drag.over == l.key))
        is Line.NoTabs -> NoTabs({ c.newTab(l.hub, l.s.id) }, motion.dropTarget(drag, l.key, l.home) { c.newTab(l.hub, l.s.id) }.lit(drag.over == l.home))
        is Line.Row -> {
            val home = l.home
            Place(l.first, l.last, home != null && drag.over == home, if (home == null) motion else motion.dropTarget(drag, l.key, home) { c.newTab(l.hub, l.s.id, l.folder) }) {
                SwipeRow({
                    if (l.under == null || l.row.tab.panes.size == 1) c.closeTab(l.hub, l.s, l.row.tab)
                    else l.row.pane?.let { c.closePane(l.hub, l.s.id, it.blockId) }
                }) {
                    TabRowView(c, l.hub, l.s, l.row, l.under, now, if (l.under == null) l.row.tab.panes.any { it.blockId == selected } else l.row.pane?.blockId == selected)
                }
            }
        }
        is Line.Nothing -> Text(l.text, motion.fillMaxWidth().padding(40.dp), color = rx.tertiary, textAlign = TextAlign.Center)
    }
}

/** One line of the list. Each is an item of its own, so that it can move by itself and only the ones in sight are made. */
@androidx.compose.runtime.Immutable
private sealed interface Line {
    val key: String

    data class Host(val hub: HostHub, val st: HostState) : Line { override val key get() = "h:${hub.host.id}" }
    data class Empty(val hub: HostHub, val st: HostState) : Line { override val key get() = "e:${hub.host.id}" }
    data class Group(val show: Show, val collapsed: Boolean) : Line { override val key get() = "g:${show.name}" }

    /** Two hosts can lead to the same server, so a session's ID alone may repeat. */
    data class Session(val hub: HostHub, val s: SessionView, val order: List<String>, val collapsed: Boolean, val calls: Boolean, val folder: String?) : Line { override val key get() = home(hub, s) }
    data class NoTabs(val hub: HostHub, val s: SessionView) : Line { override val key get() = "n:${hub.host.id}:${s.id}"; val home get() = home(hub, s) }

    /** With [under] it's in a group of agents and says which session it's from. Without, it has a [home] that takes new tabs. */
    data class Row(override val key: String, val hub: HostHub, val s: SessionView, val row: TabRow, val under: String?, val first: Boolean, val last: Boolean, val folder: String?) : Line {
        val home get() = if (under == null) home(hub, s) else null
    }
    data class Nothing(val text: String) : Line { override val key get() = "none" }

    companion object {
        fun home(hub: HostHub, s: SessionView) = "s:${hub.host.id}:${s.id}"
        fun tab(hub: HostHub, id: String) = "t:${hub.host.id}:$id"
    }
}

private fun toggle(c: Controller, key: String) = c.graph.store.updateSettings { it.copy(collapsed = if (key in it.collapsed) it.collapsed - key else it.collapsed + key) }

private fun bySession(states: List<SessionRows>, settings: Settings, query: String, show: Show, onlyHost: String?): List<Line> = buildList {
    val filtered = query.isNotBlank() || show != Show.All
    var any = false
    for ((hub, st, sessions) in states) {
        if (onlyHost != null && hub.host.id != onlyHost) continue
        add(Line.Host(hub, st))
        if (st.views.isEmpty()) add(Line.Empty(hub, st))
        for ((s, tabs) in sessions) {
            val rows = if (!filtered) tabs else tabs.filter { it.matches(query, s.label) && (show == Show.All || it.status != null && groupOf(it.state) == show) }
            if (rows.isEmpty() && filtered) continue
            any = true
            val folder = rows.firstOrNull()?.info?.process?.cwd
            val collapsed = s.id in settings.collapsed && query.isBlank()
            add(Line.Session(hub, s, st.order, collapsed, collapsed && rows.any { it.unread || it.state == ActivityState.Blocked }, folder))
            if (collapsed) continue
            if (s.tabs.isEmpty()) add(Line.NoTabs(hub, s))
            rows.forEachIndexed { i, r -> add(Line.Row(Line.tab(hub, r.tab.id), hub, s, r, null, i == 0, i == rows.lastIndex, folder)) }
        }
    }
    if (!any && filtered) add(Line.Nothing(if (query.isNotBlank()) "Nothing matches “$query”." else "Nothing here right now."))
}

private fun byPriority(states: List<SessionRows>, settings: Settings, query: String, show: Show, onlyHost: String?, severalHosts: Boolean): List<Line> {
    // Two agents in a split may be asking two different questions.
    val agents = states.filter { (hub, _) -> onlyHost == null || hub.host.id == onlyHost }.flatMap { (hub, state, sessions) ->
        sessions.flatMap { (s, tabs) ->
            val under = listOfNotNull(s.label.ifEmpty { "Session" }, hub.host.name.takeIf { severalHosts }).joinToString(" · ")
            tabs.filter { it.status != null }.flatMap { row ->
                row.tab.panes.mapNotNull { pane ->
                    if (state.blocks[pane.blockId]?.status == null) return@mapNotNull null
                    val agent = if (row.tab.panes.size == 1) row else TabRow(row.tab, state, settings.generatedTitles, pane.blockId)
                    // The pane that speaks for the tab goes by the tab's key, and any other has its own.
                    val key = if (pane.blockId == row.pane?.blockId) Line.tab(hub, row.tab.id) else "p:${hub.host.id}:${pane.blockId}"
                    if (agent.matches(query, s.label)) Line.Row(key, hub, s, agent, under, first = false, last = false, folder = null) else null
                }
            }
        }
    }.sortedByDescending { it.row.status?.updatedAt }
    return buildList {
        for (group in listOf(Show.Waiting, Show.Working, Show.Done)) {
            if (show != Show.All && show != group) continue
            val rows = agents.filter { groupOf(it.row.state) == group }
            if (rows.isEmpty()) continue
            val collapsed = "group:${group.label}" in settings.collapsed
            add(Line.Group(group, collapsed))
            if (!collapsed) rows.forEachIndexed { i, r -> add(r.copy(first = i == 0, last = i == rows.lastIndex)) }
        }
        if (isEmpty()) add(Line.Nothing(if (query.isNotBlank()) "Nothing matches “$query”." else "No agent has anything to report."))
    }
}

private fun groupOf(state: ActivityState) = when (state) {
    ActivityState.Blocked, ActivityState.Error -> Show.Waiting
    ActivityState.Working -> Show.Working
    else -> Show.Done
}

/** A row's part of the card that it's in. The corners come and go as it gets to an end of it, or leaves one. */
@Composable
private fun Place(first: Boolean, last: Boolean, targeted: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val spec = moving(Motion.size<Dp>())
    val top by animateDpAsState(if (first) 22.dp else 0.dp, spec, label = "top")
    val end by animateDpAsState(if (last) 22.dp else 0.dp, spec, label = "end")
    val line = rx.strokeSubtle
    val shape = remember(top, end) { RoundedCornerShape(top, top, end, end) }
    Box(
        modifier.fillMaxWidth().clip(shape).lit(targeted, 0.dp).background(rx.card).drawWithContent {
            drawContent()
            if (!first) drawLine(line, Offset(62.dp.toPx(), 0f), Offset(size.width - 16.dp.toPx(), 0f), 0.75.dp.toPx())
        },
    ) { content() }
}

/** Lights up under a new tab that's being carried. */
@Composable
private fun Modifier.lit(on: Boolean, corner: Dp = 12.dp): Modifier {
    val k = animateFloatAsState(if (on) 1f else 0f, moving(Motion.tint()), label = "target")
    val color = rx.accent
    return drawWithContent {
        drawContent()
        if (k.value > 0f) drawRoundRect(color, cornerRadius = CornerRadius(corner.toPx()), alpha = 0.16f * k.value)
    }
}

@Composable
private fun Chevron(collapsed: Boolean, onClick: () -> Unit) {
    val turn = animateFloatAsState(if (collapsed) -90f else 0f, moving(spring(0.7f, 420f)), label = "chevron")
    IconTap(Glyphs.ChevronDown, if (collapsed) "Expand" else "Collapse", onClick, Modifier.graphicsLayer { rotationZ = turn.value }, size = 18.dp, reach = 42.dp)
}

@Composable
private fun GroupHeader(title: String, collapsed: Boolean, onToggle: () -> Unit, modifier: Modifier) =
    Row(modifier.fillMaxWidth().padding(top = 14.dp).clip(MaterialTheme.shapes.small).clickable(onClick = onToggle).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = rx.secondary)
        Chevron(collapsed, onToggle)
    }

@Composable
private fun HostHeader(c: Controller, hub: HostHub, st: HostState, modifier: Modifier, targeted: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val lit = animateFloatAsState(if (targeted) 1f else 0f, moving(Motion.tint()), label = "target")
    val glow = rx.accentSoft
    // Coming online is worth a word, for someone who saw it wait.
    var arrived by remember { mutableStateOf(false) }
    val was = remember { arrayOf(st.link) }
    LaunchedEffect(st.link) {
        val waited = was[0] != LinkState.Online
        was[0] = st.link
        arrived = st.link == LinkState.Online && waited
        if (arrived) { delay(1_600); arrived = false }
    }
    Row(modifier.fillMaxWidth().padding(top = 14.dp).clip(MaterialTheme.shapes.small).drawBehind { drawRect(glow, alpha = lit.value) }, verticalAlignment = Alignment.CenterVertically) {
        Icon(hub.host.icon.vector(), null, Modifier.padding(start = 14.dp).size(23.dp), tint = rx.secondary)
        Text(hub.host.name, Modifier.padding(start = 16.dp).widthIn(max = 220.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.padding(start = 10.dp)) {
            Swap(st.link to arrived, from = 0.6f) { (link, fresh) ->
                when (link) {
                    LinkState.Connecting, LinkState.Reconnecting -> Spinner(Modifier.size(13.dp), rx.tertiary, 1.8.dp)
                    LinkState.Failed -> Pill("Offline", rx.danger, rx.dangerSoft)
                    LinkState.Off -> Pill(if (hub.host.enabled) "Paused" else "Off", rx.secondary)
                    LinkState.Online -> if (fresh) {
                        var drawn by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { drawn = true }
                        Tick(drawn, 16.dp, rx.success)
                    }
                }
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
        Pet(132.dp, Modifier.arrive(0))
        Text("No computers yet", Modifier.arrive(2).padding(top = 22.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text("Connect one that runs Rex, and its sessions show up here.", Modifier.arrive(3).padding(top = 6.dp).widthIn(max = 320.dp), color = rx.secondary, textAlign = TextAlign.Center)
        BigButton("Connect a computer", { c.openSetup(SetupStep.Connect) }, Modifier.arrive(4).padding(top = 24.dp))
    }
    Gear({ c.push(Screen.Settings()) }, Modifier.align(Alignment.BottomStart).padding(16.dp))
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
                    Text(if (network) "Can’t connect" else "No internet connection", style = MaterialTheme.typography.titleSmall)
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
private fun SessionHeader(c: Controller, l: Line.Session, modifier: Modifier) {
    val (hub, s, order) = l
    var menu by remember { mutableStateOf(false) }
    val flip = { toggle(c, s.id) }
    Row(
        modifier.fillMaxWidth().padding(top = 8.dp).clip(MaterialTheme.shapes.small).combinedClickable(onLongClick = { menu = true }, onClick = flip).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(s.label.ifEmpty { "Session" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (l.calls) Box(Modifier.popIn().size(8.dp).clip(CircleShape).background(rx.accent))
        IconTap(Glyphs.PlusCircle, "New tab in ${s.label}", { c.newTab(hub, s.id, l.folder) }, size = 19.dp, reach = 42.dp)
        Chevron(l.collapsed, flip)
        Menu(menu, { menu = false }) {
            val i = order.indexOf(s.id)
            item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(hub, LabelKind.Session, s.id, s.id, s.label) }
            item("Move up", Glyphs.ArrowUp, enabled = i > 0) { c.attempt { hub.moveSession(s.id, order[i - 1]) } }
            item("Move down", Glyphs.ArrowDown, enabled = i in 0 until order.lastIndex) { c.attempt { hub.moveSession(s.id, order.getOrNull(i + 2)) } }
            item("Copy session link", Glyphs.Link) { c.copy("rex://session?session=${s.id}") }
            line()
            item("Close session", Glyphs.Close, danger = true) { c.confirmClose(hub, s) }
        }
    }
}

@Composable
private fun NoTabs(onNew: () -> Unit, modifier: Modifier) =
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card).padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("No tabs", Modifier.weight(1f), color = rx.secondary)
        BigButton("New tab", onNew, height = 38.dp, main = false)
    }

/** Slides to the left to close. What's behind it is only made once it moves, because a list has many of these. */
@Composable
private fun SwipeRow(onClose: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val pull = remember { Animatable(0f) }
    var wide by remember { mutableIntStateOf(0) }
    val out by remember { derivedStateOf { pull.value != 0f } }
    val armed by remember { derivedStateOf { wide > 0 && -pull.value > wide * 0.42f } }
    val fast = with(LocalDensity.current) { 1_100.dp.toPx() }
    val close by rememberUpdatedState(onClose)
    Box(
        Modifier.onSizeChanged { wide = it.width }.draggable(
            rememberDraggableState { d -> scope.launch { pull.snapTo((pull.value + d).coerceIn(-wide.toFloat(), 0f)) } }, Orientation.Horizontal,
            onDragStopped = { v ->
                if (armed && v < fast || v < -fast && -pull.value > wide * 0.1f) {
                    pull.animateTo(-wide.toFloat(), spring(1f, 700f), v.coerceAtMost(0f))
                    close()
                    // The row leaves when the server says the tab closed. If it refuses, slide back.
                    delay(1_200)
                }
                pull.animateTo(0f, spring(0.78f, 520f))
            },
        ),
    ) {
        if (out) SwipeBack(armed, Modifier.matchParentSize())
        Box(Modifier.offset { IntOffset(pull.value.roundToInt(), 0) }) { content() }
    }
}

@Composable
private fun SwipeBack(armed: Boolean, modifier: Modifier) {
    val haptics = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(armed) { if (armed) haptics.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
    val grow = animateFloatAsState(if (armed) 1.2f else 0.8f, moving(Motion.pop()), label = "arm")
    val back = animateColorAsState(if (armed) rx.danger else rx.dangerSoft, moving(tween(120)), label = "arm back")
    Box(modifier.drawBehind { drawRect(back.value) }.padding(horizontal = 22.dp), contentAlignment = Alignment.CenterEnd) {
        Icon(Glyphs.Close, "Close", Modifier.size(20.dp).graphicsLayer { scaleX = grow.value; scaleY = grow.value; rotationZ = (grow.value - 0.8f) * 225f }, tint = if (armed) rx.page else rx.danger)
    }
}

@OptIn(ExperimentalFoundationApi::class)
/** [under] names the session, in the activity view, where rows aren't grouped by it. */
@Composable
private fun TabRowView(c: Controller, hub: HostHub, s: SessionView, r: TabRow, under: String?, now: Long, selected: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val back = if (selected) rx.accentSoft else rx.card
    val source = remember { MutableInteractionSource() }
    Box {
        Row(
            Modifier.fillMaxWidth().background(back).combinedClickable(source, LocalIndication.current, onLongClick = { menu = true }) { r.pane?.let { c.open(hub, s.id, it.blockId) } }
                .heightIn(min = 54.dp).padding(start = 16.dp, end = 14.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProgramTile(r.program, 31.dp, r.others, r.unread || r.state == ActivityState.Blocked, Modifier.springy(source, 0.88f).landing(r.pane?.let { Flight.row(it.blockId) }), back)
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
                val old = remember { under != null }
                if (under != null) Text(
                    asking ?: under, Modifier.play(Unit, tween(240), !old, first = true) { k -> alpha = k }, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = when (r.state) {
                        ActivityState.Blocked -> rx.warning
                        ActivityState.Error -> rx.danger
                        else -> rx.secondary
                    },
                )
            }
            Column(Modifier.pop(r.state).padding(start = 10.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (r.state) {
                    ActivityState.Blocked -> Pill("Needs you", rx.warning, rx.warningSoft)
                    ActivityState.Error -> Pill("Failed", rx.danger, rx.dangerSoft)
                    ActivityState.Working -> r.status?.progress?.let { Pill("$it%") } ?: WorkingDots()
                    else -> {}
                }
                if (under != null && r.status != null && r.state != ActivityState.Blocked) Text(ago(r.status.updatedAt, now), style = MaterialTheme.typography.labelSmall, color = rx.tertiary)
            }
            Icon(Glyphs.ChevronRight, null, Modifier.leaning(source).padding(start = 8.dp).size(17.dp), tint = rx.tertiary)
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
            MoveTargets(c, hub, s, r.tab)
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
internal fun MenuScope.MoveTargets(c: Controller, hub: HostHub, session: SessionView, tab: Tab) {
    val sessions by hub.watch { it.sessions }
    sessions.asSequence().filter { it.id != session.id }.take(6).forEach { target ->
        item("Move to ${target.label}", Glyphs.ArrowRight) { c.attempt { hub.transferTab(session.id, tab.id, target.id) } }
    }
}

@Composable
private fun BottomBar(
    c: Controller, settings: Settings, drag: NewDrag, searching: Boolean, query: String, show: Show, onlyHost: String?, hubs: List<HostHub>, states: List<SessionRows>,
    onSearch: (Boolean) -> Unit, onQuery: (String) -> Unit, onShow: (Show) -> Unit, onHost: (String?) -> Unit, modifier: Modifier,
) {
    var filters by rememberSaveable { mutableStateOf(false) }
    val filtered = show != Show.All || onlyHost != null
    // What fades has its margins inside, so that its shadow has room there and isn't cut off.
    Column(modifier.fillMaxWidth().imePadding().navigationBarsPadding()) {
        AnimatedVisibility(
            filters, enter = scaleIn(moving(spring(0.74f, 480f)), 0.9f, TransformOrigin(0.62f, 1f)) + fadeIn(moving(tween(120))), exit = scaleOut(moving(tween(130)), 0.94f, TransformOrigin(0.62f, 1f)) + fadeOut(moving(tween(110))),
        ) {
            Floating(Modifier.padding(horizontal = 18.dp).padding(top = 12.dp).fillMaxWidth(), MaterialTheme.shapes.large, elevation = 10.dp) {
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
        val still = !animated()
        AnimatedContent(
            searching, contentAlignment = Alignment.BottomCenter, label = "bar",
            transitionSpec = {
                // The field opens out of the button that asked for it, and folds back into it.
                val from = TransformOrigin(0.6f, 0.5f)
                if (still) EnterTransition.None togetherWith ExitTransition.None
                else (fadeIn(tween(150, 40)) + scaleIn(spring(0.8f, 460f), if (targetState) 0.7f else 0.94f, from)) togetherWith (fadeOut(tween(100)) + scaleOut(tween(160), if (targetState) 0.94f else 0.7f, from)) using SizeTransform(clip = false)
            },
        ) { search ->
        if (search) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Floating(Modifier.padding(horizontal = 18.dp).padding(top = 10.dp, bottom = 12.dp).fillMaxWidth(), elevation = 10.dp) {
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
            Row(Modifier.padding(horizontal = 18.dp).padding(top = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                // While a tab is being carried, this end takes it for a session of its own.
                val carrying = drag.at != null
                val target = states.mapNotNull { (hub, st) -> hub.takeIf { st.link == LinkState.Online } }.let { up -> up.singleOrNull { it.host.id == onlyHost } ?: up.firstOrNull() }
                Gear({ c.push(Screen.Settings()) }, Modifier.dropTarget(drag, NewDrag.GEAR) { target?.let { c.newSessionOn = it } }, carrying, drag.over == NewDrag.GEAR)
                Spacer(Modifier.weight(1f))
                Floating {
                    Row {
                        IconTap(Glyphs.Search, "Search", { onSearch(true) }, tint = rx.content, size = 21.dp, reach = 50.dp)
                        val on by animateColorAsState(if (filtered || filters) rx.accent else rx.content, moving(Motion.tint()), label = "filter")
                        IconTap(Glyphs.Filter, "Filter", { filters = !filters }, tint = on, size = 21.dp, reach = 50.dp)
                    }
                }
                Spacer(Modifier.width(10.dp))
                val on = settings.activityView
                Box {
                    var options by remember { mutableStateOf(false) }
                    val unread = states.any { it.state.blocks.values.any { block -> block.unread } }
                    val waiting = unread || states.any { it.state.blocks.values.any { block -> block.status?.state == ActivityState.Blocked } }
                    RoundButton(
                        Glyphs.Eye, if (on) "Show by session. Hold for options" else "Show agent activity. Hold for options", { c.graph.store.updateSettings { it.copy(activityView = !on) } }, size = 50.dp, elevation = 6.dp,
                        container = if (on) rx.accent else rx.raised, tint = if (on) rx.onAccent else rx.content, onLongClick = { options = true }, badge = waiting && !on, iconModifier = Modifier.blink(on),
                    )
                    Menu(options, { options = false }) {
                        item("Next waiting agent", Glyphs.Hand) { c.run("client.activity.next") }
                        item("Mark all as read", Glyphs.Check, enabled = unread) { hubs.forEach { it.markAllRead() } }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Box {
                    AddButton(drag, adding) { adding = true }
                    NewMenu(c, hubs, onlyHost, adding) { adding = false }
                }
            }
        }
        }
    }
}

/** The way to the settings, whose gear turns with the finger. While a tab is [carrying] it takes it for a session of its own. */
@Composable
private fun Gear(onClick: () -> Unit, modifier: Modifier, carrying: Boolean = false, over: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val grow = animateFloatAsState(if (over) 1.14f else 1f, moving(Motion.pop()), label = "gear")
    RoundButton(
        if (carrying) Glyphs.NewTab else Glyphs.Settings, if (carrying) "New session" else "Settings", onClick, modifier.graphicsLayer { scaleX = grow.value; scaleY = grow.value }, size = 50.dp, elevation = 6.dp,
        container = if (over) rx.accent else rx.raised, tint = if (over) rx.onAccent else rx.content, source = source, iconModifier = Modifier.pressed(source, "gear") { k -> rotationZ = 60f * k },
    )
}
