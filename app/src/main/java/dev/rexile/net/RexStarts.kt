package dev.rexile.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class StartAnswer { No, Once, Always }

/** Whether to start the Rex server on [host], which stays up until it runs or someone has [stopped] waiting. */
class StartQuestion(val host: String, val login: String, val staysOn: Boolean) {
    val answer = CompletableDeferred<StartAnswer>()
    val stopped = CompletableDeferred<Unit>()
}

/** What one login can do about its server. Both block for a while, and can be interrupted. */
internal interface RexLogin {
    suspend fun look(): RexState
    /** Returns what went wrong, "" if nothing did, or null if it isn't known. */
    suspend fun start(limitMs: Long): String?
}

/**
 * Starts Rex servers that aren't running, and only with someone's say-so. All connections to a server take turns here,
 * so they share one question and one attempt. Whatever comes of it counts until someone asks to connect again.
 *
 * [someoneThere] says whether the app is on screen. Nothing is asked or started without it.
 */
class RexStarts(private val limitMs: Long = 45_000, private val pollMs: Long = 700, private val someoneThere: () -> Boolean) {
    private class Server {
        val turn = Mutex()
        /** Why there's nothing more to try for now. */
        @Volatile var over: String? = null
        /** Until when an attempt that's on its way gets to finish, even if its login was lost. */
        @Volatile var until = 0L
        @Volatile var unaskedAt: Long? = null
    }

    private val servers = ConcurrentHashMap<String, Server>()
    private val asked = MutableStateFlow<List<StartQuestion>>(emptyList())
    val questions: StateFlow<List<StartQuestion>> = asked

    private fun now() = System.nanoTime() / 1_000_000

    /** Someone wants another try, so the last answer no longer counts. */
    fun tryAgain(server: String) { servers[server]?.over = null }
    fun runs(server: String) { servers[server]?.run { over = null; until = 0 } }

    /**
     * Returns the state once it's no longer [RexState.Stopped], and otherwise throws with the reason. [always] is
     * whether the person has said yes for good, and [keep] saves that.
     */
    internal suspend fun start(server: String, found: RexState.Stopped, name: String, address: String, always: Boolean, keep: () -> Unit, login: RexLogin): RexState {
        val s = servers.getOrPut(server) { Server() }
        val first = s.turn.tryLock()
        if (!first) s.turn.lock()
        var q: StartQuestion? = null
        try {
            // Someone may have started it while this one waited.
            if (!first) login.look().let { if (it !is RexState.Stopped) return it }
            s.over?.let { throw IOException(it) }
            if (now() >= s.until) {
                if (!someoneThere()) throw IOException(STOPPED)
                // A server that keeps ending doesn't get started over and over without anyone noticing.
                if (always && s.unaskedAt.let { it == null || now() - it > UNASKED_MS }) s.unaskedAt = now()
                else {
                    q = StartQuestion(name, address, found.staysOn).also { q -> asked.update { it + q } }
                    when (withTimeoutOrNull(SshPrompts.ANSWER_MS) { q.answer.await() }) {
                        null -> throw IOException(STOPPED)
                        StartAnswer.No -> { s.over = STOPPED; throw IOException(STOPPED) }
                        StartAnswer.Always -> keep()
                        StartAnswer.Once -> {}
                    }
                    // The answer can take minutes.
                    login.look().let { if (it !is RexState.Stopped) return it }
                }
                s.until = now() + limitMs
                return finish(s, q, login, send = true)
            }
            return finish(s, null, login, send = false)
        } finally {
            q?.let { q -> asked.update { it - q } }
            s.turn.unlock()
        }
    }

    private suspend fun finish(s: Server, q: StartQuestion?, login: RexLogin, send: Boolean): RexState = supervisorScope {
        var failed = ""
        val work = async {
            if (send) failed = login.start(s.until - now()).orEmpty()
            if (failed.isNotEmpty()) s.until = minOf(s.until, now() + GRACE_MS)
            var state = login.look()
            while (state is RexState.Stopped && now() < s.until) {
                delay(pollMs)
                state = login.look()
            }
            state
        }
        val quit = q?.let { launch { it.stopped.await(); work.cancel() } }
        val state = try {
            work.await()
        } catch (e: Exception) {
            ensureActive()
            // An interrupted command can end in any way.
            if (q?.stopped?.isCompleted != true) throw e
            s.over = GAVE_UP
            throw IOException(GAVE_UP)
        } finally {
            quit?.cancel()
        }
        if (state is RexState.Stopped) {
            s.over = if (failed.isEmpty()) TOO_SLOW else "Rex didn’t start there. It said: $failed"
            throw IOException(s.over)
        }
        state
    }

    companion object {
        const val STOPPED = "Rex isn’t running there. Try again if you want Rexile to start it."
        private const val GAVE_UP = "You stopped waiting for Rex to start there. Rexile connects if it still does."
        private const val TOO_SLOW = "Rex was told to start there, but it doesn’t answer yet. Rexile connects once it does."
        private const val UNASKED_MS = 10 * 60_000L
        /** A command that fails can leave a server that's still getting ready. */
        private const val GRACE_MS = 3_000L
    }
}
