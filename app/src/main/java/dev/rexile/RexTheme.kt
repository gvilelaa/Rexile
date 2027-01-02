package dev.rexile

import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.clients
import dev.rexile.core.readTheme
import dev.rexile.core.smallestFirst
import dev.rexile.data.ColorSchemePref
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Follows the theme that Rex has on a computer, if someone wants that. */
class RexTheme(private val graph: Graph) {
    /** The host that Rex's theme last came from. */
    private var themeSource: String? = null
    private val lock = Mutex()

    /** With several hosts, the first in the list that knows a computer's theme decides. */
    private fun followsRex(hub: HostHub): Boolean {
        if (!graph.settings.value.followRex || hub.background) return false
        val hosts = graph.store.hosts.value.filter { it.enabled }.map { it.id }
        val mine = hosts.indexOf(hub.host.id)
        val source = hosts.indexOf(themeSource)
        return mine >= 0 && (source < 0 || mine <= source || graph.hub(themeSource)?.state?.value?.link != LinkState.Online)
    }

    /**
     * Terminals wait for this as they open, so only the first look at a host takes their time. Where there's no
     * theme to find, every start would otherwise wait for a few round trips.
     */
    suspend fun onConnect(hub: HostHub) {
        if (!followsRex(hub)) return
        val s = graph.settings.value
        if (s.rexScheme.isEmpty() && hub.host.id !in s.rexLooked) {
            sync(hub)
            graph.store.updateSettings { it.copy(rexLooked = it.rexLooked + hub.host.id) }
        } else graph.scope.launch { runCatching { sync(hub) } }
    }

    /** Takes the theme of Rex on a computer. The server only knows it as the colors of the terminals that the computer shows. */
    private suspend fun sync(hub: HostHub): Boolean = lock.withLock {
        if (!followsRex(hub)) return false
        // The client list and layouts are independent. Start both on the initial connection.
        val clients = hub.clients()
        hub.awaitViews()
        val panes = hub.state.value.sessions.flatMap { session ->
            session.tabs.flatMap { it.panes }.filter { it.isTerminal }.map { session.id to it }
        }
        val computers = clients.filter { it.kind == "app" && it.app != "Rexile" && it.platform !in setOf("ios", "android") && it.id != hub.clientId }.associateBy { it.id }
        // Every terminal of a computer has its colors, so the smallest will do. The first computer still goes first.
        val theirs = panes.filter { it.second.owner in computers }.groupBy { it.second.owner }.values
        for ((sid, pane) in theirs.take(3).flatMap { hub.smallestFirst(it) }.take(3)) {
            val colors = try {
                hub.readTheme(sid, pane.blockId, pane.owner)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (colors != null) return adopt(hub, colors, computers.getValue(pane.owner!!).name)
        }
        // With Rex closed, a terminal keeps the last colors it had. Later on, they might as well be this phone's.
        if (graph.settings.value.rexScheme.isNotEmpty()) return false
        val (sid, pane) = hub.smallestFirst(panes.filter { it.second.owner == null }).firstOrNull() ?: return false
        val colors = hub.readTheme(sid, pane.blockId) ?: return false
        if (Themes.builtIn.any { it.looksLike(colors) }) return false
        adopt(hub, colors, hub.host.name)
    }

    private suspend fun adopt(hub: HostHub, colors: TermTheme, from: String): Boolean {
        val known = withContext(Dispatchers.Default) { Themes.recognize(colors, (Themes.builtIn + Themes.library).asSequence()) }
        return withContext(Dispatchers.Main.immediate) {
            if (!followsRex(hub)) return@withContext false
            themeSource = hub.host.id
            val theme = known?.takeIf { !it.custom } ?: graph.store.themes.value.firstOrNull { it.looksLike(colors) && it.cursor == colors.cursor } ?: run {
                // One for each mode, replaced as the computer changes, so that they don't pile up.
                val old = graph.store.themes.value.firstOrNull { it.fromRex && it.isDark == colors.isDark }
                val base = known?.name ?: "Rex · $from"
                val taken = (graph.themes() - setOfNotNull(old)).map { it.name }.toSet()
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in taken }
                (known ?: colors).copy(name = name, fromRex = true).also { new -> graph.store.themes.update { l -> (if (old == null) l else l - old) + new } }
            }
            graph.store.updateSettings { s ->
                val scheme = if (theme.isDark) "dark" else "light"
                val n = if (theme.isDark) s.copy(darkTheme = theme.name) else s.copy(lightTheme = theme.name)
                n.copy(
                    rexScheme = scheme, rexFrom = from,
                    // Only when it changes over there, so that a mode chosen here stays until then.
                    colorScheme = if (s.rexScheme == scheme) s.colorScheme else if (theme.isDark) ColorSchemePref.Dark else ColorSchemePref.Light,
                )
            }
            true
        }
    }

    /** Looks at every connected host again. Returns whether one of them had a theme. */
    suspend fun syncAll(): Boolean {
        val order = graph.store.hosts.value.map { it.id }
        return graph.hubs.value.filter { it.host.enabled && it.state.value.link == LinkState.Online }.sortedBy { order.indexOf(it.host.id) }.any { runCatching { sync(it) }.getOrDefault(false) }
    }

    /** Turns following Rex on, and takes its light or dark mode too. */
    suspend fun followRex(): Boolean {
        themeSource = null
        graph.store.updateSettings { it.copy(followRex = true, rexScheme = "", rexLooked = emptyList()) }
        return syncAll()
    }
}
