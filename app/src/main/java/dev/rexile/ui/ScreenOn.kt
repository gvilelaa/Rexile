package dev.rexile.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.data.Settings
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** When someone last touched one window, pressed a key in it or came to it. Each window has its own. */
internal class Attention(private val now: () -> Long = SystemClock::uptimeMillis) {
    private val last = MutableStateFlow(now())

    /** How long a minute of the limit takes. Tests can't wait for a real one. */
    var minute = 60_000L

    fun here() { last.value = now() }

    /**
     * Calls [set] with true until nobody has been here for [limit] milliseconds, and again once someone is. Ends with
     * false. A touch only notes the time, and the one timer looks at that when it runs out.
     */
    suspend fun hold(limit: Long, set: (Boolean) -> Unit) {
        try {
            while (true) {
                val left = last.value + limit - now()
                set(left > 0)
                if (left > 0) delay(left) else last.first { it + limit > now() }
            }
        } finally {
            set(false)
        }
    }
}

/**
 * Keeps the screen on while the program in this pane works, if someone chose that. Every pane in view asks through its
 * own view, and Android adds them up for the window. It drops the request with the view or the window, never turns a
 * screen on for it, and gives the screen its usual time once the last request ends. A wake lock would do none of that.
 *
 * What a host said before the connection dropped may no longer be true, so it only counts while online.
 */
@Composable
internal fun KeepScreenOn(c: Controller, hub: HostHub, blockId: String, view: TerminalView, s: Settings, shown: Boolean) {
    if (!s.keepScreenOn) return
    val working by hub.watch(blockId) { it.link == LinkState.Online && it.blocks[blockId]?.working == true }
    val on = shown && working && !LocalConstrained.current
    VisibleEffect(c, view, on, s.screenOnMinutes) {
        if (on) c.attention.hold(s.screenOnMinutes * c.attention.minute) { view.keepScreenOn = it }
    }
}
