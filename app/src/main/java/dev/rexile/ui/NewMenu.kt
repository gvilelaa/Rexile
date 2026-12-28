package dev.rexile.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
    private val bounds = mutableStateMapOf<String, Rect>()
    private val actions = HashMap<String, () -> Unit>()

    /** The place under the finger. The buttons at the foot of the screen lie over the list, so they win. */
    val over: String? get() = at?.let { p -> bounds.entries.filter { it.value.contains(p) }.minByOrNull { if (it.key == GEAR) 0 else 1 }?.key }

    fun place(key: String, rect: Rect, action: () -> Unit) {
        bounds[key] = rect
        actions[key] = action
    }

    fun remove(key: String) {
        bounds.remove(key)
        actions.remove(key)
    }

    fun drop() {
        over?.let { actions[it] }?.invoke()
        at = null
    }

    companion object {
        const val GEAR = "new-session"
    }
}

fun Modifier.dropTarget(drag: NewDrag, key: String, action: () -> Unit): Modifier = composed {
    val act by rememberUpdatedState(action)
    DisposableEffect(drag, key) { onDispose { drag.remove(key) } }
    onGloballyPositioned { drag.place(key, it.boundsInRoot()) { act() } }
}

/** A tap opens the menu of new things. A drag carries a new tab to a session. */
@Composable
fun AddButton(drag: NewDrag, onTap: () -> Unit) {
    val view = LocalView.current
    val tap by rememberUpdatedState(onTap)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val carrying = drag.at != null
    Floating(Modifier.onGloballyPositioned { origin = it.positionInRoot() }, elevation = 6.dp) {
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
                                    if (drag.over != null && drag.over != before) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                if (!e.pressed) {
                                    if (moved) drag.drop() else tap()
                                    break
                                }
                            }
                        } finally {
                            drag.at = null
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Icon(if (carrying) Glyphs.Close else Glyphs.Plus, null, Modifier.size(23.dp), tint = rx.content) }
    }
}

/** The disc under the finger while it carries a new tab. */
@Composable
fun Carried(drag: NewDrag, origin: Offset) {
    val at = drag.at ?: return
    Box(
        Modifier.offset { IntOffset((at.x - origin.x - 26.dp.toPx()).roundToInt(), (at.y - origin.y - 26.dp.toPx()).roundToInt()) }.size(52.dp).clip(CircleShape).background(rx.accent),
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
    Menu(open, onClose) {
        when (page) {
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
        }
    }
}
