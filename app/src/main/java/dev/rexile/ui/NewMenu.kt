package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.count

/** The new-tab button while a finger carries it, and the places where it can be let go. */
class NewDrag {
    /** Where the finger is, or null when nothing is being carried. */
    var at by mutableStateOf<Offset?>(null)
    private class Spot(val group: String, val says: String?, val at: LayoutCoordinates, val action: () -> Unit)

    // Only looked at while something is carried, so that scrolling the list costs nothing here.
    private val spots = HashMap<String, Spot>()

    /** The place under the finger. The buttons at the foot of the screen lie over the list, so they win. */
    var over by mutableStateOf<String?>(null)
        private set

    /** What letting go there would do, in words. */
    var says by mutableStateOf<String?>(null)
        private set

    private fun under(p: Offset) = spots.values.filter { it.at.isAttached && it.at.boundsInRoot().contains(p) }.minByOrNull { if (it.group == GEAR || it.group == HOME) 0 else 1 }

    /** Looks again at what's under the finger, after it or the list has moved. */
    fun look() {
        val spot = at?.let(::under)
        over = spot?.group
        // The words stay for the moment that they take to leave.
        if (at != null) says = spot?.says
    }

    fun place(key: String, group: String, says: String?, c: LayoutCoordinates, action: () -> Unit) { spots[key] = Spot(group, says, c, action) }

    fun remove(key: String) { spots.remove(key) }

    fun drop() {
        at?.let(::under)?.action?.invoke()
        at = null
        over = null
    }

    companion object {
        /** The place for a session of its own, and the one where the button came from, which does nothing. */
        const val GEAR = "new-session"
        const val HOME = "cancel"
    }
}

/** Takes a carried tab. Several of these can be one place, by the name of their [group]. [says] is what would happen. */
@Composable
fun Modifier.dropTarget(drag: NewDrag, key: String, group: String = key, says: String? = null, action: () -> Unit): Modifier {
    val act by rememberUpdatedState(action)
    DisposableEffect(drag, key) { onDispose { drag.remove(key) } }
    return onPlaced { drag.place(key, group, says, it) { act() } }
}

/** A tap opens the menu of new things. A drag carries a new tab to a session. */
@Composable
fun AddButton(drag: NewDrag, open: Boolean, onTap: () -> Unit) {
    val feel by rememberUpdatedState(LocalFeel.current)
    val tap by rememberUpdatedState(onTap)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val carrying = drag.at != null
    // An eighth of a turn makes the plus a cross.
    val turn = animateFloatAsState(if (carrying || open) 45f else 0f, moving(spring(0.6f, 420f)), label = "add")
    var held by remember { mutableStateOf(false) }
    val give = animateFloatAsState(if (held) 0.88f else 1f, moving(spring(0.5f, 700f)), label = "add press")
    Box(
        Modifier.onGloballyPositioned { origin = it.positionInRoot() }.graphicsLayer { scaleX = give.value; scaleY = give.value }.size(48.dp).clip(CircleShape).background(rx.content)
            .semantics {
                contentDescription = "New tab, session or host. Drag onto a session for a tab in it"
                role = Role.Button
                onClick { tap(); true }
            }
            .pointerInput(drag) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    held = true
                    var moved = false
                    try {
                        while (true) {
                            val e = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!moved && (e.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                                feel(Feel.Lift)
                            }
                            e.consume()
                            if (moved) {
                                val before = drag.over
                                drag.at = origin + e.position
                                drag.look()
                                if (drag.over != null && drag.over != before) feel(Feel.Tick)
                            }
                            if (!e.pressed) {
                                if (moved) { if (drag.over != null) feel(Feel.Drop); drag.drop() } else tap()
                                break
                            }
                        }
                    } finally {
                        held = false
                        drag.at = null
                        drag.look()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Icon(Glyphs.Plus, null, Modifier.graphicsLayer { rotationZ = turn.value }.size(23.dp), tint = rx.page) }
}

/** The disc under the finger while it carries a new tab, and over it what letting go would do. */
@Composable
fun Carried(drag: NewDrag, origin: Offset) {
    val here = drag.at != null
    val shown = animateFloatAsState(if (here) 1f else 0f, if (here) moving(Motion.pop()) else moving(tween(130)), label = "carry")
    val gone by remember { derivedStateOf { drag.at == null && shown.value <= 0.01f } }
    if (gone) return
    val last = remember { floatArrayOf(0f, 0f) }
    val good = drag.over != null && drag.over != NewDrag.HOME
    // It swells over a place that would take it.
    val grow = animateFloatAsState(if (good) 1.16f else 1f, moving(Motion.pop()), label = "carried")
    var wide by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    Box(Modifier.fillMaxSize().onSizeChanged { wide = it }.clearAndSetSemantics {}) {
        fun place() { drag.at?.let { last[0] = it.x - origin.x; last[1] = it.y - origin.y } }
        Box(
            Modifier.graphicsLayer {
                place()
                val k = shown.value * grow.value
                translationX = last[0] - 27.dp.toPx()
                translationY = last[1] - 27.dp.toPx()
                scaleX = k
                scaleY = k
                alpha = shown.value.coerceIn(0f, 1f)
                shadowElevation = 14.dp.toPx()
                shape = CircleShape
                clip = true
            }.size(54.dp).background(rx.accent), contentAlignment = Alignment.Center,
        ) { Icon(Glyphs.Plus, null, Modifier.size(24.dp), tint = rx.onAccent) }
        // A finger hides what's under it, so the words float above, and stay on the screen at its edges.
        Floating(
            Modifier.graphicsLayer {
                place()
                val margin = 12.dp.toPx()
                translationX = (last[0] - size.width / 2).coerceIn(margin, (wide.width - size.width - margin).coerceAtLeast(margin))
                translationY = (last[1] - 54.dp.toPx() - size.height).coerceAtLeast(margin)
                alpha = shown.value.coerceIn(0f, 1f)
            }, elevation = 8.dp, color = rx.content,
        ) {
            Swap(drag.says ?: "Drop on a session", Modifier.padding(horizontal = 14.dp, vertical = 8.dp), 0.92f) { Text(it, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = rx.page, maxLines = 1) }
        }
    }
}

private enum class NewPage { Top, Sessions, Hosts }

/**
 * What's new, with the likeliest at the top: a tab in the session that someone was in last, and a session. The rest has a
 * second page to choose where.
 */
@Composable
fun NewMenu(c: Controller, hubs: List<HostHub>, only: String?, open: Boolean, onClose: () -> Unit) {
    var page by remember(open) { mutableStateOf(NewPage.Top) }
    val states = hubs.map { it to it.state.collectAsStateWithLifecycle().value }.filter { it.second.link == LinkState.Online }
    val online = states.map { it.first }
    // The host being shown, or the only one there is to choose.
    val target = online.singleOrNull { it.host.id == only } ?: online.singleOrNull()
    val places = states.filter { only == null || it.first.host.id == only }.flatMap { (hub, st) -> st.sessions.map { hub to it } }
    val last = remember(open, places) { c.recent.firstNotNullOfOrNull { t -> places.firstOrNull { (hub, s) -> hub.host.id == t.hostId && s.id == t.sessionId } } ?: places.firstOrNull() }
    val moving = animated()
    // The size changes at once, because the menu's window would follow each step of it a frame late.
    Menu(open, onClose, DpOffset(0.dp, 10.dp)) {
        AnimatedContent(
            page, label = "new", transitionSpec = {
                val d = if (targetState == NewPage.Top) -1 else 1
                if (!moving) EnterTransition.None togetherWith ExitTransition.None
                else (slideInHorizontally(tween(240, easing = swift)) { it / 5 * d } + fadeIn(tween(160, 40))) togetherWith (slideOutHorizontally(tween(240, easing = swift)) { -it / 5 * d } + fadeOut(tween(90))) using SizeTransform { _, _ -> snap() }
            },
        ) { now -> Column { when (now) {
            NewPage.Top -> {
                if (last != null) {
                    val (hub, s) = last
                    val folder = states.firstOrNull { it.first === hub }?.second?.let { st -> s.currentTab?.primary?.let { st.blocks[it.blockId] } }
                    item("New tab in ${s.label.ifEmpty { "this session" }}", Glyphs.NewTab, note = folder?.cwd ?: "On ${hub.host.name}") { c.newTab(hub, s.id, folder?.process?.cwd) }
                    if (places.size > 1) item("New tab in…", Glyphs.Panels, note = "Choose a session", more = true, stay = true) { page = NewPage.Sessions }
                }
                item("New session", Glyphs.Terminal, enabled = online.isNotEmpty(), note = target?.let { "On ${it.host.name}" } ?: if (online.isEmpty()) "No host is online" else "Choose a host", more = target == null && online.isNotEmpty(), stay = target == null) {
                    if (target != null) c.newSessionOn = target else page = NewPage.Hosts
                }
                line()
                item("Add host", Glyphs.Globe, note = "Connect to another computer") { c.pairing = true }
            }
            NewPage.Sessions -> {
                item("Choose a session", Glyphs.ChevronLeft, stay = true) { page = NewPage.Top }
                line()
                places.groupBy { it.first }.forEach { (hub, list) ->
                    if (online.size > 1) label(hub.host.name)
                    list.forEach { (_, s) -> item(s.label.ifEmpty { "Session" }, Glyphs.Panels, note = count(s.tabs.size, "tab")) { c.newTab(hub, s.id) } }
                }
            }
            NewPage.Hosts -> {
                item("New session on", Glyphs.ChevronLeft, stay = true) { page = NewPage.Top }
                line()
                online.forEach { hub -> item(hub.host.name, hub.host.icon.vector()) { c.newSessionOn = hub } }
            }
        } } }
    }
}
