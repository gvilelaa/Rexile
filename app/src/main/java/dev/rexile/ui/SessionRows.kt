package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.data.Settings
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A row's part of the card that it's in. The corners come and go as it gets to an end of it, or leaves one. */
@Composable
internal fun Place(first: Boolean, last: Boolean, targeted: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val spec = moving(Motion.size<Dp>())
    val top by animateDpAsState(if (first) 22.dp else 0.dp, spec, label = "top")
    val end by animateDpAsState(if (last) 22.dp else 0.dp, spec, label = "end")
    val line = rx.strokeSubtle
    val shape = remember(top, end) { RoundedCornerShape(top, top, end, end) }
    Box(
        modifier.fillMaxWidth().clip(shape).lit(targeted, 0.dp).background(rx.card).drawWithContent {
            drawContent()
            if (first) return@drawWithContent
            val from = 65.dp.toPx()
            val to = 16.dp.toPx()
            if (layoutDirection == LayoutDirection.Rtl) drawLine(line, Offset(to, 0f), Offset(size.width - from, 0f), 0.75.dp.toPx())
            else drawLine(line, Offset(from, 0f), Offset(size.width - to, 0f), 0.75.dp.toPx())
        },
    ) { content() }
}

/** Lights up under a new tab that's being carried. */
@Composable
internal fun Modifier.lit(on: Boolean, corner: Dp = 14.dp): Modifier {
    val k = animateFloatAsState(if (on) 1f else 0f, moving(Motion.tint()), label = "target")
    val color = rx.accent
    return drawWithContent {
        drawContent()
        if (k.value > 0f) drawRoundRect(color, cornerRadius = CornerRadius(corner.toPx()), alpha = 0.16f * k.value)
    }
}

/** Steps back while its host is out of reach, because what it says is from before. */
@Composable
internal fun Modifier.faded(on: Boolean): Modifier {
    val k = animateFloatAsState(if (on) 0.5f else 1f, moving(Motion.tint()), label = "faded")
    return graphicsLayer { alpha = k.value }
}

@Composable
private fun Chevron(collapsed: Boolean, onClick: () -> Unit) {
    val turn = animateFloatAsState(if (collapsed) -90f else 0f, moving(spring(0.7f, 420f)), label = "chevron")
    IconTap(Glyphs.ChevronDown, if (collapsed) "Expand" else "Collapse", onClick, Modifier.graphicsLayer { rotationZ = turn.value }, size = 17.dp, reach = 44.dp, tint = rx.tertiary)
}

/** A group of agents that do the same. */
@Composable
internal fun GroupHeader(title: String, number: Int, collapsed: Boolean, onToggle: () -> Unit, modifier: Modifier) =
    Row(modifier.fillMaxWidth().padding(top = 12.dp).clip(MaterialTheme.shapes.small).clickable(onClick = onToggle).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
        Rolling("$number", number, Modifier.padding(start = 7.dp)) { Text(it, style = MaterialTheme.typography.titleSmall, color = rx.tertiary) }
        Spacer(Modifier.weight(1f))
        Chevron(collapsed, onToggle)
    }

/** Whether a host has just come within reach, for someone who saw it wait. */
@Composable
internal fun arrived(link: LinkState): Boolean {
    var fresh by remember { mutableStateOf(false) }
    val was = remember { arrayOf(link) }
    LaunchedEffect(link) {
        val waited = was[0] != LinkState.Online
        was[0] = link
        fresh = link == LinkState.Online && waited
        if (fresh) { delay(1_800); fresh = false }
    }
    return fresh
}

/** How a host is reached, as a small mark. Nothing at all while it's simply there. */
@Composable
internal fun LinkMark(host: HostHub, link: LinkState, modifier: Modifier = Modifier) {
    val fresh = arrived(link)
    Swap(link to fresh, modifier, from = 0.6f) { (l, new) ->
        when (l) {
            LinkState.Connecting, LinkState.Reconnecting -> Spinner(Modifier.size(14.dp), rx.tertiary, 1.8.dp)
            LinkState.Failed -> Pill("Offline", rx.danger, rx.dangerSoft)
            LinkState.Off -> Pill(if (host.host.enabled) "Paused" else "Off", rx.secondary)
            LinkState.Online -> if (new) {
                var drawn by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { drawn = true }
                Tick(drawn, 17.dp, rx.success)
            }
        }
    }
}

@Composable
internal fun HostMenu(c: Controller, hub: HostHub, st: HostState, open: Boolean, onClose: () -> Unit) = Menu(open, onClose) {
    val asks = st.blocks.values.any { it.status?.state == ActivityState.Blocked }
    val unread = st.blocks.values.any { it.unread }
    item("New session…", Glyphs.Plus, enabled = st.link == LinkState.Online) { c.newSessionOn = hub }
    if (asks) item("Next waiting agent", Glyphs.Hand, enabled = st.link == LinkState.Online) { c.nextWaiting(hub) }
    if (unread) item("Mark all as read", Glyphs.CheckCheck) { hub.markAllRead() }
    line()
    item("Edit host…", Glyphs.Pencil) { c.push(Screen.HostEditor(hub.host.id)) }
    item("Reconnect", Glyphs.Refresh, enabled = hub.host.enabled) { hub.restart() }
    item(if (hub.host.enabled) "Turn off" else "Turn on", Glyphs.Power) { c.graph.store.putHost(hub.host.copy(enabled = !hub.host.enabled)) }
}

/** The head of a host's sessions, where there are several hosts. */
@Composable
internal fun HostHeader(c: Controller, hub: HostHub, st: HostState, modifier: Modifier, targeted: Boolean) {
    var menu by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().padding(top = 18.dp).lit(targeted).clip(MaterialTheme.shapes.small).combinedClickable(onLongClick = { menu = true }, onClickLabel = "Options for ${hub.host.name}") { menu = true }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.padding(start = 12.dp).size(34.dp).clip(CircleShape).background(rx.card), contentAlignment = Alignment.Center) { Icon(hub.host.icon.vector(), null, Modifier.size(18.dp), tint = rx.secondary) }
        Row(Modifier.padding(start = 12.dp).weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(hub.host.name, Modifier.weight(1f, fill = false).semantics { heading() }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            LinkMark(hub, st.link, Modifier.padding(start = 10.dp))
        }
        Box {
            IconTap(Glyphs.More, "Options for ${hub.host.name}", { menu = true })
            HostMenu(c, hub, st, menu) { menu = false }
        }
    }
}

/** Rows that will be there in a moment, for a host that has never been reached since the app started. */
@Composable
internal fun LoadingHost(name: String, modifier: Modifier) = Column(modifier.fillMaxWidth().padding(top = 8.dp).semantics(mergeDescendants = true) { contentDescription = "Connecting to $name" }) {
    Skeleton(Modifier.padding(start = 14.dp, top = 12.dp, bottom = 14.dp).size(64.dp, 12.dp), 6.dp)
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card)) {
        for ((title, line) in listOf(0.58f to 0.36f, 0.4f to 0.62f, 0.5f to 0.28f)) Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Skeleton(Modifier.size(34.dp, 27.dp), 8.dp)
            Column(Modifier.padding(start = 15.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Skeleton(Modifier.fillMaxWidth(title).height(13.dp), 6.dp)
                Skeleton(Modifier.fillMaxWidth(line).height(10.dp), 5.dp)
            }
        }
    }
}

/** [EmptyHost] in a line or two, for one host among several, whose trouble isn't what someone came for. */
@Composable
internal fun SmallEmptyHost(c: Controller, hub: HostHub, st: HostState, settings: Settings, modifier: Modifier) = Column(
    modifier.fillMaxWidth().padding(top = 8.dp).clip(MaterialTheme.shapes.large).background(rx.card).padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
) {
    val on = hub.host.enabled
    val network by c.graph.network.collectAsStateWithLifecycle()
    val failed = on && st.link != LinkState.Online && st.link != LinkState.Off
    Row(verticalAlignment = Alignment.CenterVertically) {
        Mascot(46.dp, mood = if (st.link == LinkState.Online) Mood.Calm else Mood.Asleep)
        Column(Modifier.padding(horizontal = 13.dp).weight(1f)) {
            Text(if (!on) "This host is off." else if (st.link == LinkState.Online) "No sessions yet" else if (st.link == LinkState.Off) "Paused" else if (network) "Can’t connect" else "No internet connection", style = MaterialTheme.typography.titleSmall)
            val more = if (failed) st.error else if (st.link == LinkState.Online) "Start one and it keeps running here" else null
            if (more != null) Text(more, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        when {
            !on -> BigButton("Turn on", { c.graph.store.putHost(hub.host.copy(enabled = true)) }, main = false, height = 42.dp)
            st.link == LinkState.Online -> BigButton("Start", { c.newSessionOn = hub }, main = false, height = 42.dp)
            st.link == LinkState.Off -> BigButton("Connect", { hub.restart() }, main = false, height = 42.dp)
        }
    }
    if (failed) FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BigButton("Try again", { hub.restart() }, height = 42.dp, main = false, icon = Glyphs.Refresh, busy = st.link != LinkState.Failed)
        // Only Tailscale's own control server has this page.
        if (st.blockedByRules && settings.tailscaleControlUrl.isBlank()) BigButton("Access rules", { c.visit("https://login.tailscale.com/admin/acls") }, main = false, height = 42.dp)
        BigButton("Edit host", { c.push(Screen.HostEditor(hub.host.id)) }, main = false, height = 42.dp)
        if (hub.host.addresses.any(c.graph::needsTailscale) && !settings.tailscaleEnabled) BigButton("Tailscale", { c.push(Screen.Settings("tailscale")) }, main = false, height = 42.dp)
    }
}

/** What there is of a host without sessions: how to get some, or how to get to it. */
@Composable
internal fun EmptyHost(c: Controller, hub: HostHub, st: HostState, settings: Settings, modifier: Modifier) = Column(
    modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(28.dp)).background(rx.card), horizontalAlignment = Alignment.CenterHorizontally,
) {
    when {
        !hub.host.enabled -> EmptyState("This host is off.", "Rexile leaves ${hub.host.name} alone until you turn it on.", mood = Mood.Asleep, size = 92.dp) {
            BigButton("Turn on", { c.graph.store.putHost(hub.host.copy(enabled = true)) }, icon = Glyphs.Power, height = 48.dp)
        }
        st.link == LinkState.Online -> EmptyState("No sessions yet", "Start one and it keeps running here", size = 100.dp) {
            BigButton("Start", { c.newSessionOn = hub }, icon = Glyphs.Plus, height = 48.dp)
        }
        st.link == LinkState.Off -> EmptyState("Paused", "Rexile isn’t connected to ${hub.host.name} right now.", mood = Mood.Asleep, size = 92.dp) {
            BigButton("Connect", { hub.restart() }, height = 48.dp)
        }
        else -> {
            val network by c.graph.network.collectAsStateWithLifecycle()
            EmptyState(if (network) "Can’t connect" else "No internet connection", st.error, mood = Mood.Asleep, size = 92.dp) {
                BigButton("Try again", { hub.restart() }, icon = Glyphs.Refresh, height = 48.dp, busy = st.link != LinkState.Failed)
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Only Tailscale's own control server has this page.
                    if (st.blockedByRules && settings.tailscaleControlUrl.isBlank()) BigButton("Access rules", { c.visit("https://login.tailscale.com/admin/acls") }, main = false, height = 44.dp)
                    BigButton("Edit host", { c.push(Screen.HostEditor(hub.host.id)) }, main = false, height = 44.dp)
                    if (hub.host.addresses.any(c.graph::needsTailscale) && !settings.tailscaleEnabled) BigButton("Tailscale", { c.push(Screen.Settings("tailscale")) }, main = false, height = 44.dp)
                }
            }
        }
    }
}

/** Says that the rows under it are from before, once a host has been out of reach for a while. */
@Composable
internal fun StaleHost(c: Controller, hub: HostHub, st: HostState, modifier: Modifier) = Row(
    modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(20.dp)).background(rx.dangerSoft).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val network by c.graph.network.collectAsStateWithLifecycle()
    Icon(if (network) Glyphs.Unplug else Glyphs.WifiOff, null, Modifier.size(19.dp), tint = rx.danger)
    Column(Modifier.padding(horizontal = 13.dp).weight(1f)) {
        Text(if (network) "Can’t reach ${hub.host.name}" else "No internet connection", style = MaterialTheme.typography.labelLarge)
        Text(st.error?.takeIf { network } ?: "This is how it was when Rexile last saw it.", style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    BigButton("Try again", { hub.restart() }, height = 40.dp)
}

@Composable
internal fun SessionHeader(c: Controller, hub: HostHub, s: SessionView, order: List<String>, collapsed: Boolean, calls: Boolean, folder: String?, tabs: Int, targeted: Boolean, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    val flip = { toggle(c, s.id) }
    Row(
        modifier.fillMaxWidth().padding(top = 10.dp).lit(targeted, 16.dp).clip(MaterialTheme.shapes.small).combinedClickable(onLongClick = { menu = true }, onLongClickLabel = "Session options", onClick = flip).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(s.label.ifEmpty { "Session" }, Modifier.weight(1f, fill = false).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // A folded one says how much is in it.
            if (collapsed) Text("$tabs", Modifier.popIn().padding(start = 7.dp).semantics { contentDescription = count(tabs, "tab") }, style = MaterialTheme.typography.titleSmall, color = rx.tertiary)
            if (calls) Box(Modifier.padding(start = 9.dp).popIn().size(8.dp).clip(CircleShape).background(rx.warning))
        }
        IconTap(Glyphs.Plus, "New tab in ${s.label}", { c.newTab(hub, s.id, folder) }, size = 18.dp, reach = 44.dp, tint = rx.secondary)
        Chevron(collapsed, flip)
        Menu(menu, { menu = false }) {
            val i = order.indexOf(s.id)
            tiles {
                tile("New tab", Glyphs.NewTab) { c.newTab(hub, s.id, folder) }
                tile("Overview", Glyphs.Grid, enabled = s.tabs.isNotEmpty()) { c.push(Screen.Overview(hub.host.id, s.id)) }
                tile("Rename", Glyphs.Pencil) { c.rename = RenameRequest(hub, LabelKind.Session, s.id, s.id, s.label) }
            }
            item("Move up", Glyphs.ArrowUp, enabled = i > 0) { c.attempt { hub.moveSession(s.id, order[i - 1]) } }
            item("Move down", Glyphs.ArrowDown, enabled = i in 0 until order.lastIndex) { c.attempt { hub.moveSession(s.id, order.getOrNull(i + 2)) } }
            item("Copy session link", Glyphs.Link) { c.copy("rex://session?session=${s.id}") }
            line()
            item("Close session", Glyphs.Close, danger = true) { c.confirmClose(hub, s) }
        }
    }
}

@Composable
internal fun NoTabs(onNew: () -> Unit, modifier: Modifier) =
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card).padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("No tabs", Modifier.weight(1f), color = rx.secondary)
        BigButton("New tab", onNew, height = 42.dp, main = false, icon = Glyphs.Plus)
    }

/**
 * Slides to the left to close, and to the right to mark as read or unread. What's behind it is only made once it moves,
 * because a list has many of these.
 */
@Composable
internal fun SwipeRow(unread: Boolean, onRead: (() -> Unit)?, onClose: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val pull = remember { Animatable(0f) }
    var wide by remember { mutableIntStateOf(0) }
    val out by remember { derivedStateOf { if (pull.value < -0.5f) -1 else if (pull.value > 0.5f) 1 else 0 } }
    val near = with(LocalDensity.current) { 76.dp.toPx() }
    val still by rememberUpdatedState(!animated())
    val armed by remember(near) { derivedStateOf { wide > 0 && (-pull.value > wide * 0.42f || pull.value >= near) } }
    val fast = with(LocalDensity.current) { 1_100.dp.toPx() }
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val feel = LocalFeel.current
    val close by rememberUpdatedState(onClose)
    val read by rememberUpdatedState(onRead)
    Box(
        Modifier.onSizeChanged { wide = it.width }.draggable(
            rememberDraggableState { d ->
                val at = pull.value
                // To the right it only marks, so it goes a short way and then holds back.
                val step = if (d > 0 && at + d > near) (near - at).coerceIn(0f, d).let { it + (d - it) * 0.22f } else d
                scope.launch { pull.snapTo((at + step).coerceIn(-wide.toFloat(), if (read == null) 0f else wide * 0.5f)) }
            }, Orientation.Horizontal,
            onDragStopped = { v ->
                if (pull.value < 0 && (armed && v < fast || v < -fast && -pull.value > wide * 0.1f)) {
                    if (still) pull.snapTo(-wide.toFloat()) else pull.animateTo(-wide.toFloat(), spring(1f, 700f), v.coerceAtMost(0f))
                    close()
                    // The row leaves when the server says the tab closed. If it refuses, slide back.
                    delay(1_200)
                } else if (pull.value >= near) {
                    feel(Feel.Drop)
                    read?.invoke()
                }
                if (still) pull.snapTo(0f) else pull.animateTo(0f, spring(0.82f, 580f))
            },
        ),
    ) {
        if (out != 0) {
            val left = (out < 0) != rtl
            SwipeBack(armed, if (out < 0) Glyphs.Close else if (unread) Glyphs.Check else Glyphs.Eye, if (out < 0) rx.danger else rx.accent, if (out < 0) rx.dangerSoft else rx.accentSoft, if (left) Alignment.CenterEnd else Alignment.CenterStart, Modifier.matchParentSize()) {
                (abs(pull.value) / near).coerceIn(0f, 1f)
            }
        }
        Box(Modifier.graphicsLayer { translationX = if (rtl) -pull.value else pull.value }) { content() }
    }
}

@Composable
private fun SwipeBack(armed: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, tone: Color, soft: Color, side: Alignment, modifier: Modifier, near: () -> Float) {
    val feel = LocalFeel.current
    LaunchedEffect(armed) { if (armed) feel(Feel.Tick) }
    val grow = animateFloatAsState(if (armed) 1.25f else 1f, moving(Motion.pop()), label = "arm")
    val back = animateColorAsState(if (armed) tone else soft, moving(tween(120)), label = "arm back")
    Box(modifier.drawBehind { drawRect(back.value) }.padding(horizontal = 26.dp), contentAlignment = side) {
        Icon(icon, null, Modifier.size(21.dp).graphicsLayer { val k = (0.4f + 0.6f * near()) * grow.value; scaleX = k; scaleY = k; alpha = near() }, tint = if (armed) rx.page else tone)
    }
}

/** [text] with what someone searches for marked in it. */
@Composable
internal fun found(text: String, query: String): AnnotatedString {
    val color = rx.accent
    return remember(text, query, color) {
        if (query.isBlank()) AnnotatedString(text) else buildAnnotatedString {
            append(text)
            val highlight = SpanStyle(color, fontWeight = FontWeight.SemiBold)
            for (word in searchWords(query)) {
                val at = text.indexOf(word, ignoreCase = true)
                if (at >= 0) addStyle(highlight, at, at + word.length)
            }
        }
    }
}

/** How many panes share a tab. */
@Composable
internal fun PaneCount(n: Int, modifier: Modifier = Modifier) = Row(modifier.semantics(mergeDescendants = true) { contentDescription = count(n, "pane") }, verticalAlignment = Alignment.CenterVertically) {
    Icon(Glyphs.SplitRight, null, Modifier.size(13.dp), tint = rx.tertiary)
    Text("$n", Modifier.padding(start = 3.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary)
}

/** [under] names the session, in the activity view, where rows aren't grouped by it. [time] is how long ago it last said something. */
@Composable
internal fun TabRowView(c: Controller, hub: HostHub, s: SessionView, r: TabRow, under: String?, time: String, selected: Boolean, query: String, pinned: Boolean, paneOnly: Boolean, onRead: (() -> Unit)?, onClose: () -> Unit) {
    val closeLabel = if (paneOnly) "Close pane" else "Close tab"
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val chosen = animateFloatAsState(if (selected) 1f else 0f, moving(spring(0.86f, 520f)), label = "selected")
    val mark = rx.accentSoft
    val edge = rx.accent
    val back = if (selected) rx.accentSoft else rx.card
    val asks = r.state == ActivityState.Blocked || r.state == ActivityState.Error
    Box(Modifier.background(rx.card).drawBehind {
        val k = chosen.value
        if (k <= 0f) return@drawBehind
        // Inset from the card, with an edge that grows out of its middle.
        val gap = 5.dp.toPx()
        drawRoundRect(mark, Offset(gap, gap), Size(size.width - gap * 2, size.height - gap * 2), CornerRadius(17.dp.toPx()), alpha = k.coerceIn(0f, 1f))
        val tall = (size.height - 34.dp.toPx()).coerceAtLeast(18.dp.toPx()) * k
        val wide = 3.5.dp.toPx()
        drawRoundRect(edge, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - gap - wide - 3.dp.toPx() else gap + 3.dp.toPx(), (size.height - tall) / 2), Size(wide, tall), CornerRadius(wide / 2))
    }) {
        Row(
            Modifier.fillMaxWidth().combinedClickable(source, LocalIndication.current, onLongClickLabel = "Tab options", onLongClick = { menu = true }) { r.pane?.let { c.open(hub, s.id, it.blockId) } }
                .semantics {
                    if (r.unread) stateDescription = "Unread"
                    if (selected) this.selected = true
                    // What a swipe does, for someone who can't.
                    customActions = listOfNotNull(
                        CustomAccessibilityAction(if (pinned) "Unpin tab" else "Pin tab") { c.pinTab(hub, r.tab, !pinned); true },
                        CustomAccessibilityAction(closeLabel) { onClose(); true }, onRead?.let { read -> CustomAccessibilityAction(if (r.unread) "Mark as read" else "Mark as unread") { read(); true } })
                }.heightIn(min = 64.dp).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProgramTile(r.program, 34.dp, r.others, r.unread, Modifier.springy(source, 0.88f).landing(r.pane?.let { Flight.row(it.blockId) }), back)
            Column(Modifier.padding(start = 15.dp).weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(found(r.title, query), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, fontWeight = if (r.unread || asks) FontWeight.SemiBold else FontWeight.Medium, color = rx.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (pinned) Icon(Glyphs.Pin, "Pinned", Modifier.padding(start = 6.dp).popIn().size(14.dp), tint = rx.secondary)
                    if (r.tab.panes.size > 1) PaneCount(r.tab.panes.size, Modifier.padding(start = 9.dp))
                }
                if (r.says.isNotEmpty()) Text(
                    found(r.says, query), Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, maxLines = if (under == null) 1 else 2, overflow = TextOverflow.Ellipsis,
                    color = when (r.state) {
                        ActivityState.Blocked -> rx.warning
                        ActivityState.Error -> rx.danger
                        else -> rx.secondary
                    },
                )
                if (under != null) Text(found(under, query), Modifier.padding(top = 3.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (r.status != null) {
                val progress = r.status.progress?.takeIf { r.state == ActivityState.Working }
                if (progress != null) Text("$progress%", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current), color = rx.accent, maxLines = 1)
                else if (time.isNotEmpty()) Text(time, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary, maxLines = 1)
                StatusMark(r.state, Modifier.padding(start = 9.dp), r.status.progress, 21.dp)
            }
        }
        Menu(menu, { menu = false }) {
            val live by hub.state.collectAsStateWithLifecycle()
            val i = s.tabs.indexOfFirst { it.id == r.tab.id }
            r.tab.panes.filter { r.tab.panes.size > 1 && it.isTerminal }.forEach { p ->
                val program = Programs.find(live.blocks[p.blockId])
                item(program.name.ifEmpty { p.label }, leading = { ProgramTile(program, 20.dp, behind = rx.raised) }) { c.open(hub, s.id, p.blockId) }
            }
            if (r.tab.panes.size > 1) line()
            item(if (pinned) "Unpin tab" else "Pin tab", Glyphs.Pin) { c.pinTab(hub, r.tab, !pinned) }
            item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(hub, LabelKind.Tab, s.id, r.tab.id, r.tab.label) }
            item("Move up", Glyphs.ArrowUp, enabled = i > 0) { c.attempt { hub.moveTab(s.id, r.tab.id, s.tabs[i - 1].id) } }
            item("Move down", Glyphs.ArrowDown, enabled = i < s.tabs.lastIndex) { c.attempt { hub.moveTab(s.id, r.tab.id, s.tabs.getOrNull(i + 2)?.id) } }
            MoveTargets(c, hub, s, r.tab)
            r.pane?.let { p ->
                item("Copy tab link", Glyphs.Link) { c.copy(c.tabLink(s.id, p.blockId)) }
                onRead?.let { read -> item(if (r.unread) "Mark as read" else "Mark as unread", if (r.unread) Glyphs.Check else Glyphs.Eye, onClick = read) }
            }
            line()
            item(closeLabel, Glyphs.Close, danger = true, onClick = onClose)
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
