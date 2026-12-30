package dev.rexile.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import dev.rexile.core.Interrupt
import dev.rexile.core.KeyInput
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.core.bool
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay

/** Guards the keys that send Ctrl+C to [view], for someone who wants to hold them. */
internal class InterruptGuard(private val view: TerminalView, private val feel: (Feel) -> Unit, private val tell: (String) -> Unit) {
    private val info get() = view.session()?.let { it.hub.state.value.blocks[it.blockId] }

    /** Whether a press that starts now has to be held. */
    fun needed() = Interrupt.mayClear(info, view.lineReader)

    /** Remembers where a press began. Once it's complete, the result says whether that's still there, and tells if not. */
    fun aim(): () -> Boolean {
        val session = view.session()
        val link = session?.hub?.currentLink()
        val before = info
        return {
            val same = session != null && view.session() === session
            val why = when {
                !same || link == null || session.hub.currentLink() !== link -> LOST
                before?.process != null && !before.sameProgram(info?.process) -> "The terminal changed. Nothing was sent."
                else -> null
            }
            why?.let(tell)
            why == null
        }
    }

    fun send(k: KeyInput) { if (!view.sendNow(k)) tell(LOST) }

    /** The press ended too soon. */
    fun early(slides: Boolean) {
        feel(Feel.Reject)
        tell(if (view.session()?.hub?.currentLink() == null) LOST else if (slides) "Slide up and hold to send Ctrl+C." else "Hold the key to send Ctrl+C.")
    }

    /** For someone who pressed the key without touching it, such as with TalkBack. */
    fun explain() = tell("Choose “$ACTION” from this key’s actions, or hold it.")

    companion object {
        /** Longer than a slow tap, and short enough to stop something that the app wrongly takes for a prompt. */
        const val MS = 600L
        const val ACTION = "Send Ctrl+C"
        const val LOST = "Connection lost. Nothing was sent."

        /** Lasts as long as the hold and reports how far it is. When it's not [smooth], it does so in three steps. */
        suspend fun wait(ms: Long, smooth: Boolean, progress: (Float) -> Unit) {
            // Compose's own animations end at once when Android's are off, and this has to take its time.
            val start = SystemClock.uptimeMillis()
            while (true) {
                val gone = SystemClock.uptimeMillis() - start
                if (gone >= ms) break
                progress(if (smooth) gone / ms.toFloat() else gone * 3 / ms / 3f)
                delay(minOf(if (smooth) 16 else ms / 3 - gone % (ms / 3), ms - gone))
            }
            progress(1f)
        }
    }
}

/** Null when nothing has to be held. */
internal val LocalInterruptGuard = compositionLocalOf<InterruptGuard?> { null }

/** Keeps [TerminalView.lineReader] up to date while a shell that could be running a script is in front in [view]. */
@Composable
internal fun TellScripts(session: TerminalSession, stream: StreamState, view: TerminalView) {
    val shell by session.hub.watch(session) { st -> st.blocks[session.blockId]?.takeIf(Interrupt::couldBeScript)?.process?.copy(cwd = null) }
    VisibleEffect(session, shell, stream) {
        val front = shell
        if (front != null && stream == StreamState.Live) try {
            session.output.whenQuiet(quietMs = 150, maxMs = 3_000, initially = true) {
                runCatching { session.call("input_mode") }.onSuccess { view.lineReader = front.takeIf { _ -> it.bool("canonical") } }
            }
        } finally {
            view.lineReader = null
        }
    }
}
