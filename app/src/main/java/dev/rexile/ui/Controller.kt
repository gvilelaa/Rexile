package dev.rexile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import dev.rexile.Graph
import dev.rexile.core.HostHub
import dev.rexile.core.HubSignal
import dev.rexile.core.LabelKind
import dev.rexile.core.LinkState
import dev.rexile.core.Pane
import dev.rexile.core.SessionView
import dev.rexile.core.Tab
import dev.rexile.core.download
import dev.rexile.core.str
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.CloseLastTab
import dev.rexile.net.RexLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.io.File

sealed interface Screen {
    data object Sessions : Screen
    data class Terminal(val hostId: String, val sessionId: String, val blockId: String) : Screen
    data class Overview(val hostId: String, val sessionId: String) : Screen
    data object Scanner : Screen
    data class HostEditor(val hostId: String?, val address: String = "", val name: String = "") : Screen
    data class Settings(val page: String = "root") : Screen
    data class ThemeEditor(val name: String, val duplicate: Boolean) : Screen
}

/** What a terminal screen lets the rest of the app do to it. */
interface TerminalActions {
    fun showKeyboard()
    fun paste()
    fun selectAll()
    fun openComposer(text: String = "")
    fun send(text: String)
}

class RenameRequest(val hub: HostHub, val kind: LabelKind, val sessionId: String, val id: String, val current: String)

/** Navigation, plus every action that the palette, menus and other devices can run. */
class Controller(val graph: Graph, val context: Context, val scope: CoroutineScope) {
    val stack = mutableStateListOf<Screen>(Screen.Sessions)
    val current: Screen get() = stack.last()
    val snackbar = SnackbarHostState()
    var palette by mutableStateOf(false)
    var pairing by mutableStateOf(false)
    var rename by mutableStateOf<RenameRequest?>(null)
    var newSessionOn by mutableStateOf<HostHub?>(null)
    var relayNotice by mutableStateOf<String?>(null)
    var handoff by mutableStateOf<Screen.Terminal?>(null)
    var terminal: TerminalActions? = null
    /** Goes up when something may be undone, so that shaking the phone can offer it. */
    var undoable by mutableStateOf<Pair<HostHub, Long>?>(null)
    var transfer by mutableStateOf<Pair<String, Float>?>(null)
    var shares by mutableStateOf<List<Uri>>(emptyList())
    var sharedText by mutableStateOf<String?>(null)
    var direction by mutableIntStateOf(1)
    /** Whether the keyboard was up when a terminal was last left. */
    var keyboardWasUp = false

    fun push(s: Screen) {
        direction = 1
        if (current != s) stack.add(s)
    }

    fun back(): Boolean {
        if (stack.size <= 1) return false
        direction = -1
        stack.removeAt(stack.lastIndex)
        return true
    }

    fun home() {
        direction = -1
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    fun open(hub: HostHub, sessionId: String, blockId: String) {
        val t = Screen.Terminal(hub.host.id, sessionId, blockId)
        direction = 1
        while (stack.last() is Screen.Overview || stack.last() is Screen.Terminal) stack.removeAt(stack.lastIndex)
        stack.add(t)
        hub.markRead(blockId)
    }

    /** Switches panes in place, without growing the back stack. */
    fun switchTo(blockId: String, sessionId: String? = null, towards: Int = 1) {
        val t = current as? Screen.Terminal ?: return
        direction = towards
        stack[stack.lastIndex] = t.copy(blockId = blockId, sessionId = sessionId ?: t.sessionId)
        graph.hub(t.hostId)?.markRead(blockId)
    }

    fun toast(s: String) = Toast.makeText(context, s, Toast.LENGTH_SHORT).show()

    /** Runs a server action and reports a failure in words. */
    fun attempt(f: suspend () -> Unit) = scope.launch {
        try {
            f()
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            snackbar.showSnackbar("The server took too long to answer.")
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "That didn't work.")
        }
    }

    // ---- Where we are ----

    data class Place(val hub: HostHub, val session: SessionView, val tab: Tab, val pane: Pane)

    fun place(): Place? {
        val t = current as? Screen.Terminal ?: return null
        val hub = graph.hub(t.hostId) ?: return null
        val (s, tab, pane) = hub.state.value.findBlock(t.blockId) ?: return null
        return Place(hub, s, tab, pane)
    }

    private fun anyHub(): HostHub? = place()?.hub ?: (current as? Screen.Overview)?.let { graph.hub(it.hostId) }
        ?: graph.hubs.value.firstOrNull { it.state.value.link == LinkState.Online }

    // ---- Sessions, tabs and panes ----

    fun createSession(hub: HostHub, label: String, command: String? = null) = attempt {
        val (s, b) = hub.newSession(label, command = command)
        await(hub, b)
        open(hub, s, b)
    }

    fun newTab(hub: HostHub, sessionId: String, cwd: String? = null) = attempt {
        val b = hub.newTab(sessionId, cwd)
        await(hub, b)
        open(hub, sessionId, b)
    }

    fun split(horizontal: Boolean) = attempt {
        val p = place() ?: return@attempt
        val b = p.hub.split(p.session.id, p.pane.blockId, horizontal)
        await(p.hub, b)
        open(p.hub, p.session.id, b)
    }

    fun floating() = attempt {
        val p = place() ?: return@attempt
        val b = p.hub.newFloating(p.session.id, p.tab.id)
        await(p.hub, b)
        open(p.hub, p.session.id, b)
    }

    private suspend fun await(hub: HostHub, blockId: String) {
        withTimeoutOrNull(4_000) { hub.state.first { it.findBlock(blockId) != null } }
    }

    private fun offerUndo(hub: HostHub, what: String) {
        undoable = hub to System.currentTimeMillis()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar("$what closed", "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) undo()
        }
    }

    fun undo() {
        val (hub, at) = undoable ?: return
        undoable = null
        if (System.currentTimeMillis() - at > 60_000) return
        attempt { hub.undoClose() }
    }

    fun closePane(hub: HostHub, sessionId: String, blockId: String) = attempt {
        val st = hub.state.value
        val (s, tab, _) = st.findBlock(blockId) ?: return@attempt
        val next = neighbour(s, tab, blockId)
        when {
            tab.panes.size > 1 -> hub.closePane(sessionId, blockId)
            s.tabs.size > 1 || graph.settings.value.closeLastTab == CloseLastTab.KeepSession -> hub.closeTab(sessionId, tab.id)
            else -> hub.closeSession(sessionId)
        }
        leave(blockId, next)
        offerUndo(hub, "Pane")
    }

    fun closeTab(hub: HostHub, s: SessionView, tab: Tab) = attempt {
        val next = s.tabs.filter { it.id != tab.id }.firstNotNullOfOrNull { it.primary }?.blockId
        if (s.tabs.size > 1 || graph.settings.value.closeLastTab == CloseLastTab.KeepSession) hub.closeTab(s.id, tab.id) else hub.closeSession(s.id)
        tab.panes.forEach { leave(it.blockId, next) }
        offerUndo(hub, "Tab")
    }

    fun closeSession(hub: HostHub, s: SessionView) = attempt {
        hub.closeSession(s.id)
        s.tabs.flatMap { it.panes }.forEach { leave(it.blockId, null) }
        offerUndo(hub, "Session")
    }

    private fun neighbour(s: SessionView, tab: Tab, blockId: String): String? {
        tab.panes.firstOrNull { it.blockId != blockId }?.let { return it.blockId }
        val i = s.tabs.indexOfFirst { it.id == tab.id }
        return (s.tabs.getOrNull(i + 1) ?: s.tabs.getOrNull(i - 1))?.primary?.blockId
    }

    private fun leave(blockId: String, next: String?) {
        val t = current as? Screen.Terminal
        if (t?.blockId == blockId) if (next != null) switchTo(next) else back()
        graph.closeTerminal(blockId)
    }

    /** Moves through the panes of a session in reading order, across its tabs. */
    fun step(by: Int) {
        val p = place() ?: return
        val all = p.session.tabs.flatMap { it.panes }.filter { it.isTerminal }
        val i = all.indexOfFirst { it.blockId == p.pane.blockId }
        val next = all.getOrNull(i + by) ?: return
        switchTo(next.blockId, towards = by)
        attempt { p.hub.focusBlock(p.session.id, next.blockId) }
    }

    fun stepSession(by: Int) {
        val p = place() ?: return
        val all = p.hub.state.value.sessions.filter { it.tabs.any { t -> t.primary != null } }
        val s = all.getOrNull(all.indexOfFirst { it.id == p.session.id } + by) ?: return
        val tab = s.tabs.firstOrNull { it.id == s.activeTab } ?: s.tabs.first()
        switchTo(tab.primary!!.blockId, s.id, by)
    }

    /** Opens the next pane that waits on a person, from any host. */
    fun nextWaiting() {
        for (h in graph.hubs.value) {
            val st = h.state.value
            for ((id, b) in st.blocks) if (b.status?.state == dev.rexile.core.ActivityState.Blocked && id != place()?.pane?.blockId) {
                val (s, _, _) = st.findBlock(id) ?: continue
                return open(h, s.id, id)
            }
        }
        toast("Nothing is waiting on you")
    }

    // ---- Links and files ----

    fun openLink(hub: HostHub, link: String) {
        attempt {
            val parsed = RexLink.parse(link)
            if (parsed is RexLink.Session) {
                handle(parsed)
                return@attempt
            }
            val target = Uri.parse(graph.localize(hub, link))
            if (target.scheme == "http" || target.scheme == "https") {
                CustomTabsIntent.Builder().setShowTitle(true).build().apply { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }.launchUrl(context, target)
            } else if (target.scheme == "mailto") {
                context.startActivity(Intent(Intent.ACTION_SENDTO, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                snackbar.showSnackbar("Rexile doesn't open ${target.scheme}: links.")
            }
        }
    }

    fun downloadFile(hub: HostHub, sessionId: String, blockId: String, path: String) = attempt {
        val name = path.trimEnd('/').substringAfterLast('/')
        transfer = "Downloading $name" to 0f
        try {
            val dir = File(context.cacheDir, "downloads")
            val d = hub.download(sessionId, blockId, path, dir) { transfer = "Downloading $name" to it }
            transfer = null
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", d.file)
            val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(d.file.extension.lowercase()) ?: "text/plain"
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The chooser offers viewers first and sharing or saving beside them.
            context.startActivity(
                Intent.createChooser(view, d.name).putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(send)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        } finally {
            transfer = null
        }
    }

    fun copy(text: String, label: String = "Rexile") {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        if (android.os.Build.VERSION.SDK_INT < 33) toast("Copied")
    }

    fun sessionLink(p: Place) = "rex://session?session=${p.session.id}&block=${p.pane.blockId}"

    // ---- Incoming links ----

    fun handle(link: RexLink) {
        when (link) {
            is RexLink.Server -> {
                pairing = false
                val known = graph.store.hosts.value.firstOrNull { h -> h.addresses.any { it.trimEnd('/') == link.address.trimEnd('/') } }
                if (known != null) {
                    toast("${known.name} is already in your list")
                    home()
                } else {
                    while (current is Screen.Scanner) back()
                    push(Screen.HostEditor(null, link.address, link.name))
                }
            }
            is RexLink.RelayPairing -> {
                pairing = false
                while (current is Screen.Scanner) back()
                relayNotice = link.name
            }
            is RexLink.Session -> scope.launch {
                val hubs = graph.hubs.value.filter { link.hostId == null || it.host.id == link.hostId || it.state.value.serverHostId == link.hostId }
                val found = withTimeoutOrNull(12_000) {
                    while (true) {
                        for (h in hubs) {
                            val v = h.state.value.views[link.sessionId] ?: continue
                            val block = link.blockId?.takeIf { h.state.value.findBlock(it) != null }
                                ?: (v.tabs.firstOrNull { it.id == v.activeTab } ?: v.tabs.firstOrNull())?.primary?.blockId ?: continue
                            open(h, v.id, block)
                            return@withTimeoutOrNull true
                        }
                        kotlinx.coroutines.delay(100)
                    }
                    @Suppress("UNREACHABLE_CODE") false
                }
                if (found != true) snackbar.showSnackbar("That session isn't open on any connected host.")
            }
        }
    }

    // ---- Actions ----

    class Action(
        val name: String, val title: String, val category: String, val keywords: String = "",
        val enabled: () -> Boolean = { true }, val run: (JsonObject?) -> Unit,
    )

    val actions: List<Action> by lazy {
        val inTerminal = { current is Screen.Terminal && place() != null }
        fun set(f: (dev.rexile.data.Settings) -> dev.rexile.data.Settings) = graph.store.updateSettings(f)
        listOf(
            Action("session.new", "New Session…", "Session", "create start") { a ->
                anyHub()?.let { h -> if (a != null) createSession(h, a.str("label").orEmpty(), a.str("command")) else newSessionOn = h }
            },
            Action("session.rename", "Rename Session…", "Session", "label", inTerminal) { place()!!.let { p -> rename = RenameRequest(p.hub, LabelKind.Session, p.session.id, p.session.id, p.session.label) } },
            Action("session.next", "Next Session", "Session", "", inTerminal) { stepSession(1) },
            Action("session.previous", "Previous Session", "Session", "", inTerminal) { stepSession(-1) },
            Action("session.copy_link", "Copy Session Link", "Session", "url share", inTerminal) { copy(sessionLink(place()!!)) },
            Action("session.close", "Close Session", "Session", "kill destroy", inTerminal) { place()!!.let { closeSession(it.hub, it.session) } },
            Action("tab.new", "New Tab", "Tab", "window create", inTerminal) { place()!!.let { newTab(it.hub, it.session.id, it.hub.state.value.blocks[it.pane.blockId]?.process?.cwd) } },
            Action("tab.overview", "Tab Overview", "Tab", "grid thumbnails", inTerminal) { place()!!.let { push(Screen.Overview(it.hub.host.id, it.session.id)) } },
            Action("tab.rename", "Rename Tab…", "Tab", "label", inTerminal) { place()!!.let { p -> rename = RenameRequest(p.hub, LabelKind.Tab, p.session.id, p.tab.id, p.tab.label) } },
            Action("tab.close", "Close Tab", "Tab", "window", inTerminal) { place()!!.let { closeTab(it.hub, it.session, it.tab) } },
            Action("pane.split_right", "Split Right", "Pane", "horizontal vertical divide", inTerminal) { split(true) },
            Action("pane.split_down", "Split Down", "Pane", "vertical horizontal divide", inTerminal) { split(false) },
            Action("pane.new_floating", "New Floating Pane", "Pane", "layer window", inTerminal) { floating() },
            Action("pane.float", "Float Pane", "Pane", "layer", inTerminal) { place()!!.let { p -> attempt { p.hub.floatPane(p.session.id, p.pane.blockId) } } },
            Action("pane.zoom", "Zoom Pane", "Pane", "maximize fill", inTerminal) { place()!!.let { p -> attempt { p.hub.zoom(p.session.id, p.pane.blockId, p.tab.zoomedBlock != p.pane.blockId) } } },
            Action("pane.next", "Next Pane", "Pane", "focus", inTerminal) { step(1) },
            Action("pane.previous", "Previous Pane", "Pane", "focus", inTerminal) { step(-1) },
            Action("pane.rename", "Rename Pane…", "Pane", "label", inTerminal) { place()!!.let { p -> rename = RenameRequest(p.hub, LabelKind.Pane, p.session.id, p.pane.blockId, p.pane.label) } },
            Action("pane.handoff", "Hand Off to Another Device…", "Pane", "mac move send", inTerminal) { handoff = current as? Screen.Terminal },
            Action("pane.close", "Close Pane", "Pane", "kill", inTerminal) { place()!!.let { closePane(it.hub, it.session.id, it.pane.blockId) } },
            Action("undo_close", "Undo Close", "App", "reopen restore", { undoable != null }) { undo() },
            Action("composer.open", "Open Composer", "Terminal", "prompt write attach photo file", inTerminal) { a -> terminal?.openComposer(a?.str("text").orEmpty()) },
            Action("terminal.paste", "Paste", "Terminal", "clipboard", inTerminal) { terminal?.paste() },
            Action("terminal.select_all", "Select All", "Terminal", "copy", inTerminal) { terminal?.selectAll() },
            Action("terminal.send", "Send Text", "Terminal", "type", { false }) { a -> terminal?.send(a?.str("text").orEmpty()) },
            Action("terminal.clear", "Clear Terminal", "Terminal", "scrollback", inTerminal) { place()!!.let { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "clear") } } },
            Action("terminal.reset", "Reset Terminal", "Terminal", "", inTerminal) { place()!!.let { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "reset") } } },
            Action("terminal.keyboard", "Show Keyboard", "Terminal", "type", inTerminal) { terminal?.showKeyboard() },
            Action("terminal.bigger", "Bigger Text", "Terminal", "font zoom increase") { set { it.copy(fontSize = (it.fontSize + 1).coerceAtMost(28f)) } },
            Action("terminal.smaller", "Smaller Text", "Terminal", "font zoom decrease") { set { it.copy(fontSize = (it.fontSize - 1).coerceAtLeast(6f)) } },
            Action("activity.next", "Next Waiting Agent", "Activity", "blocked approve claude codex") { nextWaiting() },
            Action("activity.toggle", "Toggle Activity Mode", "Activity", "status working done") { set { it.copy(activityMode = !it.activityMode) } },
            Action("sessions.show", "Show All Sessions", "App", "home list") { home() },
            Action("host.add", "Connect to a Host…", "Host", "pair qr server add") { pairing = true },
            Action("host.reconnect", "Reconnect", "Host", "retry") { graph.hubs.value.filter { it.host.enabled }.forEach { it.restart() } },
            Action("view.scheme", "Switch Light or Dark", "View", "appearance theme") {
                val dark = graph.isDark()
                set { it.copy(colorScheme = if (dark) ColorSchemePref.Light else ColorSchemePref.Dark) }
            },
            // What "rex open" on the server asks an app to do.
            Action("client.url.open", "Open URL", "App", "", { false }) { a -> anyHub()?.let { h -> a?.str("url")?.let { openLink(h, it) } } },
            Action("settings.open", "Settings", "App", "preferences options") { push(Screen.Settings()) },
            Action("settings.themes", "Choose a Theme…", "App", "colors") { push(Screen.Settings("themes")) },
            Action("settings.keyboard", "Keyboard Settings", "App", "key bar shortcuts") { push(Screen.Settings("keyboard")) },
        )
    }

    /** Actions that take an argument, so the palette leaves them out. */
    private val remoteOnly = setOf("terminal.send", "client.url.open")

    /** Performs an action that another client asked for. */
    fun perform(hub: HostHub, p: HubSignal.Perform) {
        val a = actions.firstOrNull { it.name == p.action }
        if (a == null) {
            hub.reply(p.callId, errorCode = "not_supported", message = "Rexile has no action named ${p.action}.")
            return
        }
        val block = p.blockId
        if (block != null) {
            val found = hub.state.value.findBlock(block)
            if (found == null) {
                hub.reply(p.callId, errorCode = "not_found", message = "That pane isn't open on this server.")
                return
            }
            open(hub, found.first.id, block)
        }
        if (!a.enabled() && a.name !in remoteOnly) {
            hub.reply(p.callId, errorCode = "refused", message = "${a.title} isn't available on the screen that's showing.")
            return
        }
        a.run(p.args)
        hub.reply(p.callId)
        toast("${p.requester}: ${a.title.trimEnd('…')}")
    }
}
