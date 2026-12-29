package dev.rexile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState

/** What someone looks for in the list, and how. */
@Stable
internal class Finder(searching: Boolean = false, query: String = "", show: Show = Show.All, host: String? = null) {
    var searching by mutableStateOf(searching)
    var query by mutableStateOf(query)
    var show by mutableStateOf(show)

    /** The only host to show, or null for all of them. */
    var host by mutableStateOf(host)

    val filtered get() = show != Show.All || host != null
    val plain get() = query.isBlank() && show == Show.All

    /** Leaves the search. The filter stays, and says so over the bar. */
    fun stop() { searching = false; query = "" }
    fun clear() { stop(); show = Show.All; host = null }

    companion object {
        val Saver = listSaver<Finder, Any?>({ listOf(it.searching, it.query, it.show.name, it.host) }) { Finder(it[0] as Boolean, it[1] as String, Show.valueOf(it[2] as String), it[3] as String?) }
    }
}

/** The end of a bar that draws in, with its other end where it is. [k] says how far it has. */
private class Drawn(private val k: Float, private val rest: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val by = (size.width - rest).coerceAtLeast(0f) * k
        val round = CornerRadius(size.height / 2)
        return Outline.Rounded(if (layoutDirection == LayoutDirection.Rtl) RoundRect(0f, 0f, size.width - by, size.height, round) else RoundRect(by, 0f, size.width, size.height, round))
    }
}

private val BAR = 60.dp

/**
 * Everything that the list needs a thumb for, in one bar: the settings, the two views, the search and what's new. While
 * the list goes down it draws in to the last two, and any move back up brings it all again.
 */
@Composable
internal fun HomeBar(c: Controller, activity: Boolean, find: Finder, drag: NewDrag, hubs: List<HostHub>, states: List<SessionRows>, tally: Tally, condensed: Boolean, onFirst: () -> Unit, modifier: Modifier) {
    BackHandler(find.searching) { find.stop() }
    Column(modifier.widthIn(max = 520.dp).fillMaxWidth().imePadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val still = !animated()
        AnimatedVisibility(
            find.filtered && !find.searching && drag.at == null, enter = if (still) EnterTransition.None else scaleIn(spring(0.7f, 480f), 0.8f, TransformOrigin(0.5f, 1f)) + fadeIn(tween(120)),
            exit = if (still) ExitTransition.None else scaleOut(tween(130), 0.9f, TransformOrigin(0.5f, 1f)) + fadeOut(tween(110)),
        ) { FilterPill(find, hubs) }
        AnimatedContent(
            find.searching, contentAlignment = Alignment.BottomCenter, label = "bar",
            transitionSpec = {
                // The field opens out of the button that asked for it, and folds back into it.
                val from = TransformOrigin(0.72f, 0.8f)
                if (still) EnterTransition.None togetherWith ExitTransition.None
                else (fadeIn(tween(150, 40)) + scaleIn(spring(0.8f, 460f), if (targetState) 0.7f else 0.94f, from)) togetherWith (fadeOut(tween(100)) + scaleOut(tween(160), if (targetState) 0.94f else 0.7f, from)) using SizeTransform(clip = false)
            },
        ) { search ->
            // What fades has its margins inside, so that its shadow has room there and isn't cut off.
            val room = Modifier.padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 12.dp).fillMaxWidth()
            if (search) SearchBar(find, hubs, room, onFirst) else Bar(c, activity, find, drag, hubs, states, tally, condensed, room)
        }
    }
}

/** Says that the list isn't all there is, and takes it back. */
@Composable
private fun FilterPill(find: Finder, hubs: List<HostHub>) {
    // It says what it was about while it leaves.
    var last by remember { mutableStateOf("") }
    val now = listOfNotNull(find.show.label.takeIf { find.show != Show.All }, hubs.firstOrNull { it.host.id == find.host }?.host?.name).joinToString(" · ")
    if (now.isNotEmpty()) last = now
    Floating(Modifier.padding(top = 10.dp, start = 16.dp, end = 16.dp), color = rx.accentSoft) {
        Row(Modifier.clickable(role = Role.Button, onClickLabel = "Change the filter") { find.searching = true }.padding(start = 16.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Filter, null, Modifier.size(15.dp), tint = rx.accent)
            Text("Only ${last.replaceFirstChar { if (find.show != Show.All) it.lowercase() else "$it" }}", Modifier.padding(start = 9.dp).weight(1f, fill = false), style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = rx.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconTap(Glyphs.Close, "Show everything", { find.show = Show.All; find.host = null }, tint = rx.accent, size = 15.dp, reach = 40.dp)
        }
    }
}

@Composable
private fun SearchBar(find: Finder, hubs: List<HostHub>, modifier: Modifier, onFirst: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Floating(modifier, RoundedCornerShape(30.dp), elevation = 10.dp) {
        Column {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) { Show.entries.forEach { Chip(it.label, find.show == it, { find.show = it }) } }
            if (hubs.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Chip("Every host", find.host == null, { find.host = null })
                hubs.forEach { h -> Chip(h.host.name, find.host == h.host.id, { find.host = h.host.id }, h.host.icon.vector()) }
            }
            Row(Modifier.height(58.dp).padding(start = 20.dp, end = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyphs.Search, null, Modifier.size(19.dp), tint = rx.secondary)
                BasicTextField(
                    find.query, { find.query = it }, Modifier.weight(1f).padding(horizontal = 13.dp).focusRequester(focus).semantics { contentDescription = "Search tabs and folders" }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content), cursorBrush = SolidColor(rx.accent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Go), keyboardActions = KeyboardActions { onFirst() },
                    decorationBox = { inner -> if (find.query.isEmpty()) Text("Search tabs and folders", color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis); inner() },
                )
                IconTap(Glyphs.Close, "Stop searching", { find.stop() }, size = 18.dp)
            }
        }
    }
}

@Composable
private fun Bar(c: Controller, activity: Boolean, find: Finder, drag: NewDrag, hubs: List<HostHub>, states: List<SessionRows>, tally: Tally, condensed: Boolean, modifier: Modifier) {
    val carrying = drag.at != null
    val context = LocalContext.current
    // With a screen reader, everything stays where it was found.
    val explored = remember(condensed) { context.getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled }
    val drawn = animateFloatAsState(if (condensed && !carrying && !explored) 1f else 0f, moving(spring(0.86f, 380f)), label = "condensed")
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val fill = rx.raised
    val sheen = rx.sheen
    Box(
        modifier.height(BAR).graphicsLayer {
            shape = Drawn(drawn.value, 108.dp.toPx())
            clip = true
            shadowElevation = 10.dp.toPx()
        }.drawBehind {
            drawRect(fill)
            val by = (size.width - 108.dp.toPx()).coerceAtLeast(0f) * drawn.value
            val w = 0.75.dp.toPx()
            drawRoundRect(sheen, Offset((if (layoutDirection == LayoutDirection.Rtl) 0f else by) + w / 2, w / 2), Size(size.width - by - w, size.height - w), CornerRadius(size.height / 2), Stroke(w))
        },
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val source = remember { MutableInteractionSource() }
            Row(
                Modifier.weight(1f).graphicsLayer {
                    val k = drawn.value
                    alpha = (1f - k * 1.8f).coerceIn(0f, 1f)
                    translationX = 30.dp.toPx() * k * if (rtl) -1 else 1
                }, verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(46.dp).clip(CircleShape).clickable(source, LocalIndication.current, role = Role.Button) { c.push(Screen.Settings()) }.semantics { contentDescription = "Settings" }, contentAlignment = Alignment.Center) {
                    Icon(Glyphs.Settings, null, Modifier.pressed(source, "gear") { k -> rotationZ = 60f * k }.size(22.dp), tint = rx.content)
                }
                Views(c, activity, tally.needs, states, Modifier.padding(horizontal = 2.dp).weight(1f))
            }
            Box {
                IconTap(Glyphs.Search, "Search and filter", { find.searching = true }, tint = if (find.filtered) rx.accent else rx.content, size = 21.dp, reach = 48.dp)
                if (find.filtered) Box(Modifier.align(Alignment.TopEnd).padding(11.dp).popIn().size(8.dp).clip(CircleShape).background(rx.accent))
            }
            var adding by remember { mutableStateOf(false) }
            Box(Modifier) {
                AddButton(drag, adding) { adding = true }
                NewMenu(c, hubs, find.host, adding) { adding = false }
            }
        }
        if (carrying) DropBar(c, find, drag, states)
    }
}

/** What the bar turns into while a new tab is carried: a place for a session of its own. */
@Composable
private fun BoxScope.DropBar(c: Controller, find: Finder, drag: NewDrag, states: List<SessionRows>) {
    val target = states.mapNotNull { s -> s.hub.takeIf { s.state.link == LinkState.Online } }.let { up -> up.singleOrNull { it.host.id == find.host } ?: up.firstOrNull() }
    val over = drag.over == NewDrag.GEAR
    val back by animateColorAsState(if (over) rx.accent else rx.raised, moving(Motion.tint()), label = "drop")
    val ink by animateColorAsState(if (over) rx.onAccent else rx.content, moving(Motion.tint()), label = "drop ink")
    val dash = rx.tertiary
    Row(Modifier.matchParentSize().background(rx.raised).padding(6.dp)) {
        Row(
            Modifier.play(Unit, spring(0.8f, 500f), first = true) { k -> alpha = k.coerceIn(0f, 1f); translationX = (1f - k) * -24.dp.toPx() }.weight(1f).fillMaxHeight().clip(CircleShape).background(back)
                .drawBehind { if (!over) drawRoundRect(dash, Offset(1f, 1f), Size(size.width - 2f, size.height - 2f), CornerRadius(size.height / 2), Stroke(1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())))) }
                .dropTarget(drag, NewDrag.GEAR, says = "New session") { target?.let { c.newSessionOn = it } },
            Arrangement.Center, Alignment.CenterVertically,
        ) {
            Icon(Glyphs.NewTab, null, Modifier.size(19.dp), tint = ink)
            Text("New session", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
        }
        // Back where it came from, it's let go for nothing.
        Box(Modifier.padding(start = 6.dp).size(48.dp).clip(CircleShape).background(rx.control).dropTarget(drag, NewDrag.HOME, says = "Cancel") {}, contentAlignment = Alignment.Center) { Icon(Glyphs.Close, null, Modifier.size(19.dp), tint = rx.secondary) }
    }
}

/** The two ways to look at the list, with the choice sliding between them. Who waits is counted on the agents' side. */
@Composable
private fun Views(c: Controller, activity: Boolean, needs: Int, states: List<SessionRows>, modifier: Modifier) {
    val slide = rememberSlide(if (activity) 1f else 0f)
    val track = rx.control
    val thumb = if (rx.isDark) rx.stroke else Color.White
    val unread = states.any { s -> s.state.blocks.values.any { it.unread } }
    var options by remember { mutableStateOf(false) }
    val tap = LocalTap.current
    fun to(on: Boolean) { if (on != activity) { tap(false); c.graph.store.updateSettings { it.copy(activityView = on) } } }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().height(46.dp).clip(CircleShape).background(track).padding(3.dp).drawBehind {
                val w = size.width / 2
                val left = if (layoutDirection == LayoutDirection.Rtl) 1 - slide.end else slide.start
                drawRoundRect(thumb, Offset(left * w, 0f), Size((slide.end - slide.start + 1) * w, size.height), CornerRadius(size.height / 2))
            },
        ) {
            ViewTab("Sessions", !activity, Modifier.weight(1f), { to(false) }, { options = true })
            ViewTab("Agents", activity, Modifier.weight(1f).semantics { stateDescription = listOfNotNull(if (needs > 0) "$needs waiting on you" else null, "Unread".takeIf { unread }).joinToString() }, { to(true) }, { options = true }) {
                if (needs > 0) Box(Modifier.padding(start = 5.dp).popIn().height(18.dp).widthIn(min = 18.dp).clip(CircleShape).background(rx.warning).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                    Rolling("$needs", needs) { Text(it, style = MaterialTheme.typography.labelSmall, color = rx.page, maxLines = 1) }
                } else if (unread) Box(Modifier.padding(start = 7.dp).popIn().size(7.dp).clip(CircleShape).background(rx.accent))
            }
        }
        Menu(options, { options = false }) {
            item("Next waiting agent", Glyphs.Hand) { c.run("client.activity.next") }
            item("Mark all as read", Glyphs.CheckCheck, enabled = unread) { states.forEach { it.hub.markAllRead() } }
        }
    }
}

@Composable
private fun ViewTab(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit, onHold: () -> Unit, badge: @Composable RowScope.() -> Unit = {}) {
    val source = remember { MutableInteractionSource() }
    val ink by animateColorAsState(if (on) rx.content else rx.secondary, moving(Motion.tint()), label = "view")
    // Two names side by side have one size, and only so much room to grow in.
    val size = with(androidx.compose.ui.platform.LocalDensity.current) { minOf(13.5.sp.toPx(), 14.5.dp.toPx()).toSp() }
    Row(
        modifier.fillMaxHeight().clip(CircleShape).combinedClickable(source, null, role = Role.Tab, onLongClickLabel = "Options for agents", onLongClick = onHold, onClick = onClick).semantics { selected = on }.padding(horizontal = 4.dp),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f, fill = false).springy(source, 0.93f), color = ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = size), maxLines = 1, softWrap = false)
        badge()
    }
}
