package dev.rexile.ui

import android.view.HapticFeedbackConstants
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import kotlin.math.roundToInt

/** The new-tab button while a finger carries it, and the places where it can be let go. */
class NewDrag {
    /** Where the finger is, or null when nothing is being carried. */
    var at by mutableStateOf<Offset?>(null)
    private class Spot(val group: String, val at: LayoutCoordinates, val action: () -> Unit)

    // Only looked at while something is carried, so that scrolling the list costs nothing here.
    private val spots = HashMap<String, Spot>()

    /** The place under the finger. The buttons at the foot of the screen lie over the list, so they win. */
    var over by mutableStateOf<String?>(null)
        private set

    private fun under(p: Offset) = spots.values.filter { it.at.isAttached && it.at.boundsInRoot().contains(p) }.minByOrNull { if (it.group == GEAR) 0 else 1 }

    /** Looks again at what's under the finger, after it or the list has moved. */
    fun look() { over = at?.let(::under)?.group }

    fun place(key: String, group: String, c: LayoutCoordinates, action: () -> Unit) { spots[key] = Spot(group, c, action) }

    fun remove(key: String) { spots.remove(key) }

    fun drop() {
        at?.let(::under)?.action?.invoke()
        at = null
        over = null
    }

    companion object {
        const val GEAR = "new-session"
    }
}

/** Takes a carried tab. Several of these can be one place, by the name of their [group]. */
@Composable
fun Modifier.dropTarget(drag: NewDrag, key: String, group: String = key, action: () -> Unit): Modifier {
    val act by rememberUpdatedState(action)
    DisposableEffect(drag, key) { onDispose { drag.remove(key) } }
    return onPlaced { drag.place(key, group, it) { act() } }
}

/** A tap opens the menu of new things. A drag carries a new tab to a session. */
@Composable
fun AddButton(drag: NewDrag, open: Boolean, onTap: () -> Unit) {
    val view = LocalView.current
    val tap by rememberUpdatedState(onTap)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val carrying = drag.at != null
    // An eighth of a turn makes the plus a cross.
    val turn = animateFloatAsState(if (carrying || open) 45f else 0f, moving(spring(0.6f, 420f)), label = "add")
    var held by remember { mutableStateOf(false) }
    val give = animateFloatAsState(if (held) 0.9f else 1f, moving(spring(0.5f, 700f)), label = "add press")
    Floating(Modifier.graphicsLayer { scaleX = give.value; scaleY = give.value }.onGloballyPositioned { origin = it.positionInRoot() }, elevation = 6.dp) {
        Box(
            Modifier.size(50.dp)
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
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                }
                                e.consume()
                                if (moved) {
                                    val before = drag.over
                                    drag.at = origin + e.position
                                    drag.look()
                                    if (drag.over != null && drag.over != before) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                if (!e.pressed) {
                                    if (moved) drag.drop() else tap()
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
        ) { Icon(Glyphs.Plus, null, Modifier.graphicsLayer { rotationZ = turn.value }.size(24.dp), tint = rx.content) }
    }
}

/** The disc under the finger while it carries a new tab. */
@Composable
fun Carried(drag: NewDrag, origin: Offset) {
    if (drag.at == null) return
    // It swells over a place that would take it.
    val grow = animateFloatAsState(if (drag.over != null) 1.16f else 1f, moving(Motion.pop()), label = "carried")
    Box(
        Modifier.offset { val at = drag.at ?: origin; IntOffset((at.x - origin.x - 26.dp.toPx()).roundToInt(), (at.y - origin.y - 26.dp.toPx()).roundToInt()) }
            .popIn().graphicsLayer { scaleX = grow.value; scaleY = grow.value }.size(52.dp).clip(CircleShape).background(rx.accent),
        contentAlignment = Alignment.Center,
    ) { Icon(Glyphs.Plus, null, Modifier.size(24.dp), tint = rx.onAccent) }
}

private enum class NewPage { Top, Sessions, Hosts }

/** New Tab, New Session and Add Host, with a second page to choose where. */
@Composable
fun NewMenu(c: Controller, hubs: List<HostHub>, only: String?, open: Boolean, onClose: () -> Unit) {
    var page by remember(open) { mutableStateOf(NewPage.Top) }
    val states = hubs.map { it to it.state.collectAsStateWithLifecycle().value }.filter { it.second.link == LinkState.Online }
    val online = states.map { it.first }
    // The host being shown, or the only one there is to choose.
    val target = online.singleOrNull { it.host.id == only } ?: online.singleOrNull()
    val moving = animated()
    // The size changes at once, because the menu's window would follow each step of it a frame late.
    Menu(open, onClose) {
        AnimatedContent(
            page, label = "new", transitionSpec = {
                val d = if (targetState == NewPage.Top) -1 else 1
                if (!moving) EnterTransition.None togetherWith ExitTransition.None
                else (slideInHorizontally(tween(240, easing = swift)) { it / 5 * d } + fadeIn(tween(160, 40))) togetherWith (slideOutHorizontally(tween(240, easing = swift)) { -it / 5 * d } + fadeOut(tween(90))) using SizeTransform { _, _ -> snap() }
            },
        ) { now -> Column { when (now) {
            NewPage.Top -> {
                item("New Tab", Glyphs.Plus, enabled = states.any { it.second.sessions.isNotEmpty() }, note = "Choose a session", more = true, stay = true) { page = NewPage.Sessions }
                item("New Session", Glyphs.Terminal, enabled = online.isNotEmpty(), note = target?.let { "On ${it.host.name}" } ?: "Choose a host", more = target == null, stay = target == null) {
                    if (target != null) c.newSessionOn = target else page = NewPage.Hosts
                }
                item("Add Host", Glyphs.Globe, note = "Connect to another computer") { c.pairing = true }
            }
            NewPage.Sessions -> {
                item("Choose a Session", Glyphs.ChevronLeft, stay = true) { page = NewPage.Top }
                line()
                states.filter { only == null || it.first.host.id == only }.forEach { (hub, st) ->
                    if (online.size > 1) Text(hub.host.name, Modifier.offset(x = 16.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary)
                    st.sessions.forEach { s -> item(s.label.ifEmpty { "Session" }, Glyphs.Panels) { c.newTab(hub, s.id) } }
                }
            }
            NewPage.Hosts -> {
                item("New Session on", Glyphs.ChevronLeft, stay = true) { page = NewPage.Top }
                line()
                online.forEach { hub -> item(hub.host.name, hub.host.icon.vector()) { c.newSessionOn = hub } }
            }
        } } }
    }
}
