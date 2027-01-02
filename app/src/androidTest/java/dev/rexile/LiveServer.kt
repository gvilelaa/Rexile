package dev.rexile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.rexile.core.ClientInfo
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.closeSession
import dev.rexile.core.newSession
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before

/**
 * Runs against a real Rex server. Start a throwaway one on the computer with
 * scripts/test-server.sh, then run the connected tests with an emulator.
 */
abstract class LiveServer {
    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected val server = rexServer
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    protected lateinit var hub: HostHub
    protected var made: String? = null

    @Before fun connect() = runBlocking {
        val store = AppStore(context)
        hub = HostHub(Host(name = "test", addresses = listOf(server)), Router(store, Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "test") }, scope)
        hub.start()
        val up = runCatching { withTimeout(8_000) { hub.state.first { it.link == LinkState.Online } } }.isSuccess
        assumeTrue("No Rex server at $server: ${hub.state.value.error}", up)
    }

    // Close before taking down the test proxy so subsequent measurements start from a clean host.
    protected suspend fun closeTestSession() {
        made?.let { hub.closeSession(it) }
        made = null
    }

    @After fun clean() = runBlocking {
        runCatching { closeTestSession() }.getOrNull()
        hub.stop(clean = true)
        scope.cancel()
    }

    protected suspend fun open(): TerminalSession {
        val (session, block) = hub.newSession("test")
        made = session
        val t = TerminalSession(hub, session, block, { Themes.builtIn[0] }, {}, scope)
        t.setGrid(GridSize(60, 30, 10, 20))
        t.setOwning(true)
        withTimeout(10_000) { t.state.first { it == StreamState.Live } }
        withTimeout(5_000) { while (frame(t).cols != 60) delay(50) }
        return t
    }

    protected fun frame(t: TerminalSession) = NativeTerminal.Frame().also { t.terminal.value?.update(it) }

    protected fun text(t: TerminalSession): String {
        val f = NativeTerminal.Frame()
        val term = t.terminal.value ?: return ""
        term.invalidate()
        if (!term.update(f)) return ""
        return (0 until f.rows).joinToString("\n") { y ->
            (0 until f.cols).joinToString("") { x ->
                val i = f.index(x, y)
                val cp = f.cells.get(i)
                if (cp == 0 || f.cells.get(i + 3) and NativeTerminal.GRAPHEME != 0) " " else String(Character.toChars(cp))
            }.trimEnd()
        }
    }

    protected suspend fun waitFor(t: TerminalSession, what: String) {
        // A long path wraps wherever the row ends.
        fun found() = text(t).let { what in it || what in it.replace("\n", "") }
        val ok = runCatching { withTimeout(8_000) { while (!found()) delay(50) } }.isSuccess
        assertTrue("Didn't find '$what' in:\n${text(t)}", ok)
    }
}
