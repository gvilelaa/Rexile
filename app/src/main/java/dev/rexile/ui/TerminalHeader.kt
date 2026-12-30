package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import kotlinx.coroutines.delay
import kotlin.math.abs

/** What the header has to say about the connection. Null while there's nothing to say. */
private sealed interface LinkNews {
    data class Away(val text: String, val trying: Boolean) : LinkNews
    data object Back : LinkNews
}

@Composable
private fun rememberLinkNews(c: Controller, hub: HostHub, link: LinkState): LinkNews? {
    val network by c.graph.network.collectAsStateWithLifecycle()
    val online = link == LinkState.Online
    var met by remember(hub) { mutableStateOf(online) }
    var since by remember(hub) { mutableLongStateOf(0L) }
    var minutes by remember(hub) { mutableIntStateOf(0) }
    var back by remember(hub) { mutableStateOf(false) }
    LaunchedEffect(hub, online) {
        if (online) {
            // A blip that nobody saw isn't worth a word.
            back = met && since > 0 && System.currentTimeMillis() - since > 900
            met = true
            since = 0
            minutes = 0
            if (back) { delay(2_200); back = false }
        } else {
            back = false
            if (since == 0L) since = System.currentTimeMillis()
            while (true) { delay(20_000); minutes = ((System.currentTimeMillis() - since) / 60_000).toInt() }
        }
    }
    if (online) return if (back) LinkNews.Back else null
    val name = hub.host.name
    val text = when {
        !network -> "No internet connection"
        link == LinkState.Failed -> "Can’t reach $name"
        met -> "Reconnecting to $name…"
        else -> "Connecting to $name…"
    }
    return LinkNews.Away(if (minutes > 0) "${text.trimEnd('…')} · ${ago(since)}" else text, network && link != LinkState.Failed)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TerminalHeader(c: Controller, hub: HostHub, st: HostState, at: Screen.Terminal, s: SessionView?, tab: Tab?, pane: Pane?, ink: Ink, embedded: Boolean, dock: (@Composable () -> Unit)? = null, bar: BarSwitch? = null) {
    var tabMenu by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 5.dp)) {
        // Leave the title and overflow button usable in narrow split-screen windows.
        val dockSpace = (maxWidth - 250.dp).coerceIn(0.dp, 320.dp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!embedded) RoundButton(Glyphs.ChevronLeft, "Back to sessions", { c.back() }, size = 44.dp, container = ink.chip, tint = ink.text)
            else IconTap(Glyphs.PanelLeft, "Toggle sidebar", { c.run("client.sidebar.toggle") }, tint = ink.soft)
            Box(Modifier.weight(1f)) {
                Heading(c, hub, st, at, s, ink) { tabMenu = true }
                if (s != null && tab != null) TabMenu(c, hub, s, tab, pane, tabMenu) { tabMenu = false }
            }
            if (dock != null && dockSpace >= 160.dp) Box(Modifier.widthIn(max = dockSpace)) { dock() }
            // The dock has this one too, where there's a dock.
            else if (bar != null) Box(Modifier.padding(end = 6.dp)) { RoundButton(bar.icon, bar.label, bar.flip, size = 44.dp, container = ink.chip, tint = ink.text) }
            MoreActions(c, hub, st, at, s, pane, ink)
        }
    }
}

/** The title. A tap shows the tabs, holding it what can be done with this one, and sideways goes to the next session. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Heading(c: Controller, hub: HostHub, st: HostState, at: Screen.Terminal, s: SessionView?, ink: Ink, onHold: () -> Unit) {
    val hosts by c.graph.hubs.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val sessions = remember(st.views, st.order) { st.sessions.filter { it.tabs.any { t -> t.primary != null } } }
    val i = sessions.indexOfFirst { it.id == s?.id }
    val before = if (i > 0) sessions[i - 1] else null
    val after = if (i >= 0) sessions.getOrNull(i + 1) else null
    val around by rememberUpdatedState(before to after)
    var pull by remember { mutableFloatStateOf(0f) }
    var pulling by remember { mutableStateOf(false) }
    val feel = LocalFeel.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // How far the title is pulled, in shares of what it takes to change sessions.
    val lean = animateFloatAsState(pull, if (pulling) snap() else moving(spring(0.7f, 480f)), label = "title")
    val hint = animateFloatAsState(if (pressed || pulling) 1f else 0f, moving(tween(if (pressed || pulling) 140 else 260)), label = "neighbors")
    val far = 64.dp
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).clip(RoundedCornerShape(16.dp))
            .combinedClickable(source, LocalIndication.current, onClickLabel = "Show tab overview", onLongClickLabel = "Tab options", onLongClick = { feel(Feel.Lift); onHold() }) { s?.let { c.push(Screen.Overview(hub.host.id, it.id)) } }
            .semantics {
                customActions = listOfNotNull(
                    around.first?.let { CustomAccessibilityAction("Previous session, ${it.label}") { c.stepSession(-1); true } },
                    around.second?.let { CustomAccessibilityAction("Next session, ${it.label}") { c.stepSession(1); true } },
                )
            }
            .pointerInput(at.sessionId) {
                val length = far.toPx()
                fun end(done: Boolean) { pulling = false; if (done && abs(pull) >= 1f) c.stepSession(if (pull < 0) 1 else -1); pull = 0f }
                var by = 0f
                detectHorizontalDragGestures({ by = 0f; pull = 0f; pulling = true }, { end(true) }, { end(false) }) { change, d ->
                    change.consume()
                    by += d
                    val there = if (by > 0) around.first != null else around.second != null
                    // With no session on that side it gives a little and no more.
                    val next = if (there) by / length else (by / length * 0.18f).coerceIn(-0.4f, 0.4f)
                    if (abs(pull) < 1f && abs(next) >= 1f || abs(pull) >= 1f && abs(next) < 1f) feel(Feel.Tick)
                    pull = next
                }
            }.heightIn(min = 46.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val still = !animated()
        Box(Modifier.graphicsLayer { translationX = lean.value.coerceIn(-1.4f, 1.4f) * 34.dp.toPx(); alpha = 1f - (abs(lean.value) * 0.85f).coerceAtMost(0.85f) }.padding(horizontal = 10.dp)) {
            AnimatedContent(
                at, Modifier.fillMaxWidth(), label = "title", transitionSpec = {
                    // The same way as the terminals under it, and by less.
                    val d = c.direction
                    if (still) EnterTransition.None togetherWith ExitTransition.None using null
                    else (slideInHorizontally(tween(280, easing = swift)) { it / 9 * d } + fadeIn(tween(180, 50))) togetherWith (slideOutHorizontally(tween(280, easing = swift)) { -it / 9 * d } + fadeOut(tween(110))) using null
                },
            ) { here ->
                val place = listOfNotNull(st.findBlock(here.blockId)?.first?.label?.ifEmpty { null }, hub.host.name.takeIf { hosts.size > 1 }, st.blocks[here.blockId]?.cwd).joinToString(" · ")
                Title(c, hub, st, here.blockId, settings, place, ink, source, here.blockId == at.blockId)
            }
        }
        if (before != null) Neighbor(before.label, false, ink, Modifier.align(Alignment.CenterStart), { hint.value }) { lean.value }
        if (after != null) Neighbor(after.label, true, ink, Modifier.align(Alignment.CenterEnd), { hint.value }) { -lean.value }
    }
}

/** The session on one side. Its arrow shows under a finger, and its name comes in as the title is pulled away from it. */
@Composable
private fun Neighbor(name: String, after: Boolean, ink: Ink, modifier: Modifier, hint: () -> Float, pull: () -> Float) {
    Row(modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
        @Composable fun arrow() = Icon(
            if (after) Glyphs.ChevronRight else Glyphs.ChevronLeft, null, Modifier.graphicsLayer {
                val k = pull().coerceIn(0f, 1f)
                alpha = maxOf(hint() * 0.45f, k)
                translationX = (if (after) -1 else 1) * 3.dp.toPx() * k
            }.size(15.dp), tint = ink.text,
        )
        @Composable fun name() = Text(
            name.ifEmpty { "Session" }, Modifier.widthIn(max = 180.dp).graphicsLayer {
                val k = pull().coerceIn(0f, 1.3f)
                alpha = ((k - 0.15f) / 0.6f).coerceIn(0f, 1f)
                translationX = (1f - k.coerceAtMost(1f)) * 30.dp.toPx() * if (after) 1 else -1
                // Large enough once letting go would go there.
                val s = if (k >= 1f) 1f else 0.94f
                scaleX = s
                scaleY = s
            }.padding(horizontal = 4.dp), color = ink.text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (after) { name(); arrow() } else { arrow(); name() }
    }
}

/** The line under the title: where this is, or for as long as it matters, something more urgent. */
private data class Under(val text: String, val news: LinkNews?, val done: Boolean)

@Composable
private fun Title(c: Controller, hub: HostHub, st: HostState, blockId: String, settings: dev.rexile.data.Settings, place: String, ink: Ink, source: MutableInteractionSource, current: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
    val info = st.blocks[blockId]
    val program = Programs.find(info)
    val (_, tab, pane) = st.findBlock(blockId) ?: Triple(null, null, null)
    val heading = tab?.let { TabRow(it, st, settings.generatedTitles, blockId).heading }
    val news = rememberLinkNews(c, hub, st.link)
    val state = info?.status?.state ?: ActivityState.Idle
    // The moment that an agent someone watches gets done.
    var was by remember(blockId) { mutableStateOf(state) }
    var done by remember(blockId) { mutableStateOf(false) }
    LaunchedEffect(state) {
        val from = was
        was = state
        done = state == ActivityState.Done && (from == ActivityState.Working || from == ActivityState.Blocked)
        if (done) { delay(2_600); done = false }
    }
    ProgramTile(
        program, 30.dp, tab?.panes?.filter { it.blockId != blockId }?.map { Programs.find(st.blocks[it.blockId]) }.orEmpty(),
        modifier = Modifier.springy(source, 0.88f).landing(Flight.HEADER.takeIf { current }).pop(program.name), behind = ink.back,
    )
    Column(Modifier.padding(start = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(heading ?: program.name.ifEmpty { pane?.label ?: "Terminal" }, Modifier.weight(1f, fill = false), color = ink.text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tab != null && settings.isPinned(hub.host.id, tab.id)) Icon(Glyphs.Pin, "Pinned tab", Modifier.padding(start = 6.dp).popIn().size(13.dp), tint = ink.soft)
        }
        val under = when {
            news is LinkNews.Away -> Under(news.text, news, false)
            news is LinkNews.Back -> Under("Back online", news, false)
            done -> Under("Done", null, true)
            else -> Under(place, null, false)
        }
        Row(Modifier.padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            val mark = if (under.news != null) under.news::class.simpleName.orEmpty() else if (state == ActivityState.Idle) "" else state.name
            if (mark.isNotEmpty()) Box(Modifier.padding(end = 6.dp).size(14.dp).pop(mark), contentAlignment = Alignment.Center) {
                when (val n = under.news) {
                    is LinkNews.Away -> if (n.trying) Spinner(Modifier.size(12.dp), ink.tone(rx.warning), 1.8.dp) else Icon(Glyphs.WifiOff, null, Modifier.size(14.dp), tint = ink.tone(rx.warning))
                    LinkNews.Back -> Icon(Glyphs.Check, null, Modifier.size(14.dp), tint = ink.tone(rx.success))
                    null -> StatusMark(state, progress = info?.status?.progress, size = 14.dp)
                }
            }
            Swap(under, Modifier.weight(1f, fill = false).semantics { if (under.news != null) liveRegion = LiveRegionMode.Polite }, 0.97f) { u ->
                val color = if (u.news is LinkNews.Away) ink.tone(rx.warning) else if (u.done || u.news == LinkNews.Back) ink.tone(rx.success) else ink.soft
                Text(u.text, color = color, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Glyphs.ChevronDown, null, Modifier.padding(start = 3.dp, top = 1.dp).size(13.dp), tint = ink.faint)
        }
    }
}
