package dev.rexile.ui

import android.os.SystemClock
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** How long nobody may have touched or typed before the screen changes by itself. */
internal const val FOLLOW_QUIET_MS = 10_000L

/** The focus often passes over panes on its way, and each stop would open a stream. */
private const val PASSING_MS = 150L

/** After a gap, layouts arrive late and in any order, so they don't tell where the focus went last. */
private const val CATCHING_UP_MS = 3_000L

private const val FOLD_MS = 4_000L

/** Whether a window goes along with the focus on the computer, and what holds it back. */
class Following {
    /** Someone went to another pane here, or took over the size. It stays that way until they ask for more. */
    var paused by mutableStateOf(false)
        internal set

    /** Where the focus is, while this screen waits for a good moment to go there. */
    var next by mutableStateOf<PanePlace?>(null)
        internal set

    /** One for each host, because a session's focus says nothing about another computer. */
    private val trails = HashMap<HostHub, FocusTrail>()
    internal fun trail(hub: HostHub) = trails.getOrPut(hub) { FocusTrail() }

    private var touchedAt = 0L
    fun touched() { touchedAt = SystemClock.uptimeMillis() }
    internal fun idleMs(typedAt: Long) = SystemClock.uptimeMillis() - maxOf(touchedAt, typedAt)
}

private data class Laid(val online: Boolean, val connectedAt: Long, val views: Map<String, SessionView>)

/**
 * Goes where the computer's focus goes. It only reads: nothing here moves the focus, claims a terminal or sizes one, so
 * two devices that follow each other stand still. [busy] is what someone is in the middle of on this screen.
 */
@Composable
internal fun FollowFocus(c: Controller, hub: HostHub, busy: Boolean, selecting: () -> Boolean) {
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    if (!settings.followFocus) return
    val follow = c.following
    val wide = settings.followTabs
    val occupied by rememberUpdatedState(busy)
    val selected by rememberUpdatedState(selecting)
    val window = LocalView.current
    LaunchedEffect(Unit) {
        // What someone just closed counts as a touch. The keyboard goes without one.
        snapshotFlow { occupied }.drop(1).collect { follow.touched() }
    }
    VisibleEffect(hub, wide) {
        val trail = follow.trail(hub)
        var last: Laid? = null
        var steadyAt = SystemClock.uptimeMillis() + CATCHING_UP_MS
        // A menu or a dialog has a window of its own. Losing the focus to another app is no reason to wait.
        fun covered() = c.asking || !window.hasWindowFocus() && c.graph.activeWindow.value === c
        fun held() = occupied || selected() || covered()
        try {
            combine(
                hub.state.map { Laid(it.link == LinkState.Online, it.connectedAt, it.views) }.distinctUntilChanged(),
                snapshotFlow { (c.current as? Screen.Terminal)?.takeIf { it.hostId == hub.host.id } to follow.paused },
            ) { laid, (at, paused) ->
                val before = last
                last = laid
                if (before != null && before.connectedAt != laid.connectedAt) steadyAt = SystemClock.uptimeMillis() + CATCHING_UP_MS
                else if (before != null && laid.online && SystemClock.uptimeMillis() >= steadyAt) trail.moved(before.views, laid.views, hub::ownFocus)
                if (!laid.online || at == null || paused) null else trail.target(laid.views, at.blockId, wide)?.let { at to it }
            }.distinctUntilChanged().collectLatest { found ->
                follow.next = null
                val (at, to) = found ?: return@collectLatest
                if (to.blockId == at.blockId) return@collectLatest
                delay(PASSING_MS)
                while (true) {
                    if (held()) follow.touched()
                    val left = FOLLOW_QUIET_MS - follow.idleMs(c.graph.typedAt(hub, at.blockId))
                    if (left <= 0) break
                    follow.next = to
                    // Something can come up at any time during the wait, such as a menu.
                    delay(left.coerceAtMost(250))
                }
                follow.next = null
                c.goAlong(at, to)
            }
        } finally {
            follow.next = null
        }
    }
}

/**
 * Says that this pane follows the computer, and offers what can be done about it: stop, go on, or size it for this
 * screen. It takes the place of the note about another device's size.
 */
@Composable
internal fun FollowPill(c: Controller, hub: HostHub, show: Boolean, viewing: Boolean, onFit: () -> Unit, modifier: Modifier) {
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val follow = c.following
    val next = follow.next
    val text = when {
        follow.paused -> "Following paused"
        next != null -> hub.state.value.findBlock(next.blockId)?.let { (_, tab, _) -> TabRow(tab, hub.state.value, settings.generatedTitles, next.blockId).heading }
            ?.let { "Now in $it" } ?: "Now in another pane"
        settings.followTabs -> "Following"
        else -> "Following this tab"
    }
    // Someone who looks on wants to see the top lines too, so it soon folds into its icon.
    var opened by remember { mutableIntStateOf(0) }
    var folded by remember { mutableStateOf(false) }
    LaunchedEffect(show, text, opened) {
        folded = false
        delay(FOLD_MS)
        folded = next == null
    }
    val icon = if (follow.paused) Glyphs.EyeOff else Glyphs.Eye
    val tint = if (follow.paused) rx.secondary else rx.accent
    val enter = fadeIn(tween(200)) + slideInVertically(moving(spring(0.74f, 380f))) { -it / 2 }
    Box(modifier.fillMaxWidth()) {
        AnimatedVisibility(show && folded, Modifier.align(Alignment.CenterEnd), enter = fadeIn(tween(160)), exit = fadeOut(tween(120))) {
            Floating { IconTap(icon, text, { opened++ }, tint = tint, size = 17.dp) }
        }
        AnimatedVisibility(show && !folded, Modifier.align(Alignment.Center), enter = enter, exit = fadeOut(tween(160))) {
            BoxWithConstraints {
                // A narrow pane, or large text, leaves room for the buttons and the icon.
                val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                val words = maxWidth >= (if (follow.paused && viewing) 300.dp else 250.dp) * scale
                Floating {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, if (words) null else text, Modifier.padding(start = 14.dp).size(17.dp), tint = tint)
                        if (words) Text(
                            text, Modifier.weight(1f, fill = false).padding(start = 9.dp, end = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (follow.paused) Word("Resume", c::resumeFollowing) else if (next != null) Word("Go") {
                            val from = c.current as? Screen.Terminal
                            if (from != null) follow.next?.let { c.goAlong(from, it) }
                        }
                        if (viewing && next == null) Word("Fit here", onFit)
                        IconTap(Glyphs.Close, "Stop following", c::stopFollowing, size = 15.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun Word(text: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(Modifier.clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick).heightIn(min = 44.dp).widthIn(min = 44.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, Modifier.springy(source, 0.9f), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), color = rx.accent, maxLines = 1)
    }
}

/** Leaves the setting off, because a pause already comes by itself. */
private fun Controller.stopFollowing() {
    graph.store.updateSettings { it.copy(followFocus = false) }
    scope.launch {
        if (snackbar.showSnackbar("Stopped following", "Undo") == SnackbarResult.ActionPerformed) graph.store.updateSettings { it.copy(followFocus = true) }
    }
}
