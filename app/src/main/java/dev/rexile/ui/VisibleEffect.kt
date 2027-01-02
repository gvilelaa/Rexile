package dev.rexile.ui

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.HostState
import dev.rexile.core.sameWithin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** A screen can stay composed while Android has stopped its activity. */
@Composable
internal fun VisibleEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current = rememberUpdatedState(block)
    LaunchedEffect(owner, *keys) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { current.value(this) }
    }
}

/** Follows one part of what's known about a host. Its state changes often, and most of it matters elsewhere. */
@Composable
internal fun <T> HostHub.watch(vararg keys: Any?, pick: (HostState) -> T): State<T> {
    val flow = remember(this, *keys) { state.map(pick).distinctUntilChanged() }
    return flow.collectAsStateWithLifecycle(remember(this, *keys) { pick(state.value) })
}

/** What's known about a host, as one session's screen needs it. Only good for the blocks of that session. */
@Composable
internal fun HostHub.watchSession(sessionId: String, blockId: String): State<HostState> =
    // Another session starts over. What the last one knew of it may be old, and would show for a frame.
    key(this, sessionId, blockId) {
        val flow = remember { state.distinctUntilChanged { a, b -> a.sameWithin(sessionId, blockId, b) } }
        flow.collectAsStateWithLifecycle(remember { state.value })
    }

/**
 * Calls [step] about every [ms] milliseconds while the screen is in view. All steps of one length fall together, so any
 * number of small animations costs one frame, and far fewer than the screen could show.
 */
@Composable
internal fun Ticks(ms: Long, step: (Long) -> Unit) {
    val current = rememberUpdatedState(step)
    VisibleEffect(ms) {
        while (true) {
            val now = android.os.SystemClock.uptimeMillis()
            current.value(now)
            delay(ms - now % ms)
        }
    }
}
