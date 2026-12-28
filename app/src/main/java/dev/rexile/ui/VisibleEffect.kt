package dev.rexile.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.HostState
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
