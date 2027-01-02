package dev.rexile.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.term.TermTheme
import kotlinx.coroutines.launch

/**
 * Every tab of a session as a live miniature, on black whatever the theme. Swipe sideways for other sessions, hold a tab
 * to move it, and throw it up to close it.
 */
@Composable
fun OverviewScreen(c: Controller, at: Screen.Overview) {
    // Said from outside the dark theme below, so that leaving puts the app's own style back.
    StatusBarStyle(c, dark = true)
    // The miniatures keep the terminal's own colors. Only what's around them goes dark.
    val term = LocalTermTheme.current
    RexileTheme(term, dark = true, tint = false) { Overview(c, at, term) }
}

@Composable
private fun Overview(c: Controller, at: Screen.Overview, term: TermTheme) {
    val hub = c.graph.hub(at.hostId)
    if (hub == null) {
        LaunchedEffect(at) { if (c.current == at) c.back() }
        return
    }
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val host = rememberRows(listOf(hub), settings.generatedTitles).single()
    val st = host.state
    val sessions = st.sessions
    val online = st.link == LinkState.Online
    val waiting = remember(host) { host.sessions.map { (_, tabs) -> tabs.any { it.state == ActivityState.Blocked } } }
    // The previous terminal may belong to another host after a switch.
    val currentBlock = remember(at) {
        val previous = c.stack.getOrNull(c.stack.lastIndexOf(at) - 1) as? Screen.Terminal
        previous?.takeIf { it.hostId == at.hostId }?.blockId
    }
    val pager = rememberPagerState(sessions.indexOfFirst { it.id == at.sessionId }.coerceAtLeast(0)) { sessions.size }
    val scope = rememberCoroutineScope()
    val motion = animated()
    val here = pager.targetPage.coerceIn(0, sessions.lastIndex.coerceAtLeast(0))
    val page = sessions.getOrNull(here)
    var more by remember(page?.id) { mutableStateOf(false) }
    val born = remember { SystemClock.uptimeMillis() }
    var creating by remember(hub) { mutableStateOf(false) }
    fun newTab(sessionId: String) {
        if (!online || creating || c.current != at) return
        creating = true
        c.newTab(hub, sessionId).invokeOnCompletion { creating = false }
    }
    fun pick(index: Int) {
        scope.launch {
            if (motion) pager.animateScrollToPage(index) else pager.scrollToPage(index)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        val low = maxHeight < 480.dp
        val wide = maxWidth >= 840.dp
        val railWidth = (maxWidth * 0.26f).coerceIn(224.dp, 304.dp)
        val inline = low && !wide && maxWidth >= 500.dp
        val search = maxWidth >= (if (inline) 620.dp else 360.dp)
        val needsYou = waiting.any { it }
        val canAdd = online && page != null && !creating
        val topAdd = inline || wide
        @Composable
        fun addButton() {
            if (page == null || !online) return
            val label = "New tab in ${page.label.ifBlank { "Session" }}"
            val padding = if (topAdd) Modifier.padding(horizontal = 8.dp) else Modifier.padding(start = 10.dp)
            if (creating) {
                Box(padding.size(if (topAdd) 44.dp else 54.dp), contentAlignment = Alignment.Center) {
                    Spinner(Modifier.size(22.dp).semantics { contentDescription = "Opening tab" }, rx.content, 2.dp)
                }
            } else if (topAdd) RoundButton(Glyphs.NewTab, label, { newTab(page.id) }, padding, size = 44.dp)
            else RoundButton(Glyphs.Plus, label, { newTab(page.id) }, padding, size = 54.dp, container = rx.content, tint = rx.page)
        }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Glyphs.Close, "Close overview", { c.back() }, size = 44.dp)
                HostSwitch(c, hub, Modifier.padding(horizontal = 6.dp).then(if (inline) Modifier.widthIn(max = 170.dp) else Modifier.weight(1f)))
                if (inline && page != null) {
                    SessionStrip(sessions, waiting, here, Modifier.weight(1f).padding(end = 8.dp), false, ::pick)
                } else if (inline) Spacer(Modifier.weight(1f))
                if (needsYou) IconTap(Glyphs.BellRing, "Needs you. Show activity", { c.palette = PalettePage.Activity }, Modifier.popIn(), tint = rx.warning)
                if (search) IconTap(Glyphs.Search, "Find a tab", { c.palette = PalettePage.Anywhere })
                if (topAdd) addButton()
                Box {
                    RoundButton(Glyphs.More, "More actions", { more = true }, size = 44.dp)
                    Menu(more, { more = false }) {
                        if (!search) item("Find a tab", Glyphs.Search) { c.palette = PalettePage.Anywhere }
                        if (!needsYou) item("Activity", Glyphs.Activity) { c.palette = PalettePage.Activity }
                        if (!online && hub.host.enabled) item("Reconnect", Glyphs.Refresh) { hub.restart() }
                        item("New tab", Glyphs.NewTab, enabled = canAdd) { page?.let { newTab(it.id) } }
                        item("New session…", Glyphs.Terminal, enabled = online) { c.newSessionOn = hub }
                        if (page != null) {
                            line()
                            label(page.label.ifBlank { "Session" })
                            item("Rename session…", Glyphs.Pencil, enabled = online) { c.rename = RenameRequest(hub, LabelKind.Session, page.id, page.id, page.label) }
                            item("Close session", Glyphs.Close, danger = true, enabled = online) { c.confirmClose(hub, page) }
                        }
                    }
                }
            }
            if (sessions.isEmpty()) {
                Box(Modifier.weight(1f).widthIn(max = 440.dp).verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    if (st.link == LinkState.Connecting || st.link == LinkState.Reconnecting || online && st.order.isNotEmpty()) {
                        Spinner(Modifier.padding(32.dp).size(28.dp).semantics { contentDescription = "Loading sessions" }, rx.secondary, 2.dp)
                    } else EmptyHost(c, hub, st, settings, Modifier.padding(16.dp))
                }
                return@Column
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (wide) {
                    Column(Modifier.width(railWidth).padding(start = 14.dp, top = 14.dp, bottom = 14.dp)
                        .clip(RoundedCornerShape(24.dp)).background(rx.card).padding(8.dp)) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Sessions", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
                            IconTap(Glyphs.Plus, "New session", { c.newSessionOn = hub }, enabled = online)
                        }
                        SessionStrip(sessions, waiting, here, Modifier.weight(1f), true, ::pick)
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    HorizontalPager(pager, Modifier.fillMaxSize(), key = { sessions.getOrNull(it)?.id ?: it }) { i ->
                        host.sessions.getOrNull(i)?.let { (session, rows) ->
                            CompositionLocalProvider(LocalTermTheme provides term) {
                                TabGrid(c, hub, st, session, rows, currentBlock, low, born, creating, settings.pinnedTabs) { newTab(session.id) }
                            }
                        }
                    }
                    Fade(22.dp, down = false, color = Color.Black)
                }
            }
            if (!topAdd) Row(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp, bottom = 12.dp).widthIn(max = 620.dp).fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                SessionStrip(sessions, waiting, here, Modifier.weight(1f, fill = false), false, ::pick)
                addButton()
            }
        }
    }
}

/** Which computer this is, and the way to the others. */
@Composable
private fun HostSwitch(c: Controller, hub: HostHub, modifier: Modifier) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val link by hub.watch { it.link }
    var pick by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier) {
        val compact = maxWidth < 200.dp * LocalDensity.current.fontScale
        Row(Modifier.clip(CircleShape).clickable(onClickLabel = "Switch host", role = Role.Button) { pick = true }
            .heightIn(min = 44.dp).padding(horizontal = if (compact) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!compact) Icon(hub.host.icon.vector(), null, Modifier.size(18.dp), tint = rx.secondary)
            Text(hub.host.name, Modifier.padding(start = if (compact) 0.dp else 10.dp).weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (compact && (link == LinkState.Failed || link == LinkState.Off)) {
                Icon(Glyphs.WifiOff, linkWord(hub.host.enabled, link), Modifier.padding(start = 6.dp).size(17.dp),
                    tint = if (link == LinkState.Failed) rx.danger else rx.secondary)
            } else LinkMark(hub, link, Modifier.padding(start = 8.dp))
            Icon(Glyphs.UpDown, null, Modifier.padding(start = 6.dp).size(14.dp), tint = rx.tertiary)
        }
        Menu(pick, { pick = false }) {
            hubs.forEach { h ->
                val other by h.state.collectAsStateWithLifecycle()
                item(h.host.name, if (h === hub) Glyphs.Check else h.host.icon.vector(), note = if (other.order.isEmpty()) "No sessions" else count(other.order.size, "session")) {
                    if (h !== hub && c.current is Screen.Overview) {
                        c.stack[c.stack.lastIndex] = Screen.Overview(h.host.id, other.order.firstOrNull().orEmpty())
                    }
                }
            }
            line()
            item("Add host", Glyphs.Globe) { c.pairing = true }
        }
    }
}

/** The same choices form a rail on a tablet and a strip on a phone. */
@Composable
private fun SessionStrip(
    sessions: List<SessionView>, waiting: List<Boolean>, here: Int, modifier: Modifier, rail: Boolean, onPick: (Int) -> Unit,
) {
    val list = rememberLazyListState(here)
    val motion = animated()
    val ids = remember(sessions) { sessions.map { it.id } }
    val room by remember { derivedStateOf { list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset } }
    LaunchedEffect(here, ids, room, motion) {
        if (here !in ids.indices || room <= 0) return@LaunchedEffect
        if (list.layoutInfo.visibleItemsInfo.none { it.index == here }) list.scrollToItem(here, -room / 3)
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == here } ?: return@LaunchedEffect
        if (rail && item.offset >= layout.viewportStartOffset && item.offset + item.size <= layout.viewportEndOffset) return@LaunchedEffect
        val delta = item.offset + item.size / 2f - (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
        if (motion) list.animateScrollBy(delta) else list.scrollBy(delta)
    }

    @Composable
    fun choice(i: Int) {
        val session = sessions[i]
        val on = i == here
        val source = remember { MutableInteractionSource() }
        val back by animateColorAsState(if (on) rx.accentSoft else Color.Transparent, moving(Motion.tint()), label = "session")
        val ink by animateColorAsState(if (on) rx.accent else rx.secondary, moving(Motion.tint()), label = "session ink")
        val tap = LocalTap.current
        val shape = if (rail) RoundedCornerShape(16.dp) else CircleShape
        Row(
            Modifier.then(if (rail) Modifier.fillMaxWidth() else Modifier).springy(source, 0.96f).clip(shape).background(back)
                .selectable(on, source, LocalIndication.current, role = Role.Tab) {
                    if (!on) tap()
                    onPick(i)
                }.heightIn(min = if (rail) 52.dp else 44.dp).padding(horizontal = if (rail) 12.dp else 15.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (waiting[i]) Box(Modifier.padding(end = 8.dp).popIn().size(8.dp).clip(CircleShape).background(rx.warning).semantics { contentDescription = "Needs you" })
            Text(session.label.ifBlank { "Session" }, if (rail) Modifier.weight(1f) else Modifier.widthIn(max = 170.dp),
                style = MaterialTheme.typography.labelLarge, color = ink, maxLines = if (rail) 2 else 1, overflow = TextOverflow.Ellipsis)
            val n = session.tabs.size
            Rolling("$n", n, Modifier.padding(start = 7.dp).clearAndSetSemantics { contentDescription = count(n, "tab") }) {
                Text(it, style = MaterialTheme.typography.labelMedium, color = if (on) ink else rx.tertiary)
            }
        }
    }
    if (rail) LazyColumn(modifier.selectableGroup(), state = list, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items(ids.size, key = { ids[it] }) { choice(it) }
    } else Floating(modifier, elevation = 0.dp) {
        LazyRow(Modifier.selectableGroup(), state = list, contentPadding = PaddingValues(5.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            items(ids.size, key = { ids[it] }) { choice(it) }
        }
    }
}
