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
import dev.rexile.core.ActivityState
import dev.rexile.core.Binding
import dev.rexile.core.KeyEngine
import dev.rexile.core.KeyInput
import dev.rexile.core.Keymap
import dev.rexile.core.Layouts
import dev.rexile.core.Side
import dev.rexile.core.TERMINAL
import dev.rexile.core.bool
import dev.rexile.core.double
import dev.rexile.core.int
import dev.rexile.core.LabelKind
import dev.rexile.core.LinkState
import dev.rexile.core.Pane
import dev.rexile.core.SessionView
import dev.rexile.core.Tab
import dev.rexile.core.download
import dev.rexile.core.str
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.data.CloseLastTab
import dev.rexile.net.RexLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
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
    fun hideKeyboard()
    fun paste()
    val hasSelection: Boolean
    fun copy()
    fun selectAll()
    fun openComposer(text: String = "")
    fun send(text: String)
    fun key(k: KeyInput)
    fun find()

    /** Goes to the next match toward older or newer output. */
    fun findStep(older: Boolean)
    fun scroll(to: ScrollTo)
}

sealed interface ScrollTo {
    data object Start : ScrollTo
    data object End : ScrollTo
    data class Lines(val count: Int) : ScrollTo
    data class Pages(val count: Float) : ScrollTo
    data class Prompts(val count: Int) : ScrollTo
}

/** What the palette is asking for. */
sealed interface PalettePage {
    data object Commands : PalettePage
    data object Sessions : PalettePage
    data object Anywhere : PalettePage
    data object Activity : PalettePage
    data object Themes : PalettePage
    data object MoveToTab : PalettePage

    /** Picks a folder for a new tab, or with [insert] a path to type. */
    data class Folder(val insert: Boolean) : PalettePage
}

/** Something to agree to first. */
class Confirm(val title: String, val text: String, val button: String, val danger: Boolean = true, val run: () -> Unit)

/** One line of text to ask for. */
class TextAsk(val title: String, val hint: String, val button: String, val value: String = "", val number: Boolean = false, val onDone: (String) -> Unit)

enum class Pick { Photos, Files }

class RenameRequest(val hub: HostHub, val kind: LabelKind, val sessionId: String, val id: String, val current: String)

/** Navigation, plus every action that the palette, menus and other devices can run. */
class Controller(val graph: Graph, val context: Context, val scope: CoroutineScope) {
    val stack = mutableStateListOf<Screen>(Screen.Sessions)
    val current: Screen get() = stack.last()
    val snackbar = SnackbarHostState()
    var palette by mutableStateOf<PalettePage?>(null)

    /** Whether the map of the tab's panes is open. */
    var arranging by mutableStateOf(false)

    /** Goes up to ask the sessions list to start a search. */
    var filterAsked by mutableIntStateOf(0)
    var pairing by mutableStateOf(false)
    var rename by mutableStateOf<RenameRequest?>(null)
    var newSessionOn by mutableStateOf<HostHub?>(null)
    var relayNotice by mutableStateOf<String?>(null)
    var handoff by mutableStateOf<Screen.Terminal?>(null)
    var terminal: TerminalActions? = null
    var confirm by mutableStateOf<Confirm?>(null)
    var ask by mutableStateOf<TextAsk?>(null)

    /** Closes that can still be undone, oldest first. [count] is how many of the server's belong to one of ours. */
    data class Closed(val hub: HostHub, val at: Long, val count: Int)

    private val closes = ArrayList<Closed>()

    /** The newest of them, so that shaking the phone can offer it. */
    var undoable by mutableStateOf<Closed?>(null)
        private set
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
        remember(t)
    }

    /** Switches panes in place, without growing the back stack. */
    fun switchTo(blockId: String, sessionId: String? = null, towards: Int = 1) {
        val t = current as? Screen.Terminal ?: return
        if (t.blockId == blockId) return
        direction = towards
        val next = t.copy(blockId = blockId, sessionId = sessionId ?: t.sessionId)
        stack[stack.lastIndex] = next
        graph.hub(t.hostId)?.markRead(blockId)
        remember(next)
    }

    /** Panes in the order they were visited, as a browser keeps its pages. */
    private val visited = ArrayList<Screen.Terminal>()
    private var visit = -1

    private fun remember(t: Screen.Terminal) {
        if (visited.getOrNull(visit) == t) return
        while (visited.lastIndex > visit) visited.removeAt(visited.lastIndex)
        visited += t
        if (visited.size > 50) visited.removeAt(0)
        visit = visited.lastIndex
    }

    private fun travel(by: Int) {
        var i = visit + by
        while (i in visited.indices) {
            val t = visited[i]
            val hub = graph.hub(t.hostId)
            if (hub != null && hub.state.value.findBlock(t.blockId) != null) {
                visit = i
                return open(hub, t.sessionId, t.blockId)
            }
            i += by
        }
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

    fun split(side: Side) = attempt {
        val p = place() ?: return@attempt
        val b = p.hub.split(p.session.id, p.pane.blockId, side.horizontal, before = side.before, cwd = p.hub.state.value.blocks[p.pane.blockId]?.process?.cwd)
        await(p.hub, b)
        open(p.hub, p.session.id, b)
        evenOut(p.hub, b)
    }

    /** Splits along the pane's longer side on the desktop, where there's more room. */
    private fun splitBestFit() = place()?.let { split(if (it.pane.rect.w >= it.pane.rect.h * 0.75f) Side.Right else Side.Down) }

    fun float(p: Place) = attempt {
        if (p.pane.floating) {
            val anchor = p.tab.panes.firstOrNull { !it.floating } ?: throw IllegalStateException("There's no pane to dock beside.")
            p.hub.moveBlock(p.session.id, p.pane.blockId, anchor.blockId, Side.Right)
        } else {
            p.hub.floatPane(p.session.id, p.pane.blockId)
        }
    }

    fun toggleZoom(p: Place) = attempt { p.hub.zoom(p.session.id, p.pane.blockId, p.tab.zoomedBlock != p.pane.blockId) }

    /** With Autobalance Splits on, gives the tiled panes of a pane's tab equal shares. */
    private fun evenOut(hub: HostHub, blockId: String?) {
        if (!graph.settings.value.autobalance || blockId == null) return
        val (s, tab, _) = hub.state.value.findBlock(blockId) ?: return
        tab.layout?.let { l -> Layouts.balance(l).forEach { hub.resizePane(s.id, it) } }
    }

    fun balance(p: Place) {
        p.tab.layout?.let { l -> Layouts.balance(l).forEach { p.hub.resizePane(p.session.id, it) } }
    }

    private fun focusSide(side: Side) {
        val p = place() ?: return
        val n = Layouts.neighbour(p.tab.panes, p.pane, side) ?: return
        switchTo(n.blockId, towards = if (side.before) -1 else 1)
        attempt { p.hub.focusBlock(p.session.id, n.blockId) }
    }

    private fun swapSide(side: Side) {
        val p = place() ?: return
        val n = Layouts.neighbour(p.tab.panes, p.pane, side) ?: return
        attempt { p.hub.swap(p.session.id, p.pane.blockId, n.blockId) }
    }

    private fun resizeSide(side: Side, percent: Float) {
        val p = place() ?: return
        p.tab.layout?.let { Layouts.resize(it, p.pane.blockId, side, percent / 100f) }?.let { p.hub.resizePane(p.session.id, it) }
    }

    fun breakOut(p: Place) = attempt { p.hub.breakOut(p.session.id, p.pane.blockId) }

    private fun showTab(p: Place, tab: Tab?, towards: Int) {
        val b = tab?.primary ?: return
        switchTo(b.blockId, towards = towards)
        attempt { p.hub.focusBlock(p.session.id, b.blockId) }
    }

    /** Goes [by] tabs along the session, and around its ends. */
    fun stepTab(by: Int) {
        val p = place() ?: return
        val all = p.session.tabs
        showTab(p, all[(all.indexOfFirst { it.id == p.tab.id } + by).mod(all.size)], by)
    }

    private fun moveTab(by: Int) {
        val p = place() ?: return
        val all = p.session.tabs
        val i = all.indexOfFirst { it.id == p.tab.id }
        if (i + by !in all.indices) return
        attempt { p.hub.moveTab(p.session.id, p.tab.id, all.getOrNull(if (by < 0) i - 1 else i + 2)?.id) }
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

    private fun offerUndo(hub: HostHub, what: String, count: Int = 1) {
        closes += Closed(hub, System.currentTimeMillis(), count)
        undoable = closes.last()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar("$what closed", "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) undo()
        }
    }

    /** Forgets closes that the server no longer holds. It keeps them for about a minute. */
    fun expireUndo() {
        closes.removeAll { System.currentTimeMillis() - it.at > UNDO_MS }
        undoable = closes.lastOrNull()
    }

    /** Brings back what was closed last. Again brings back the one before. */
    fun undo() {
        expireUndo()
        val last = closes.removeLastOrNull() ?: return
        undoable = closes.lastOrNull()
        attempt {
            val here = place()
            val back = List(last.count) { last.hub.undoClose() }.last()
            val block = back.blockId
            if (last.count > 1 && here != null) {
                // Several came back around the pane on screen, which keeps the focus.
                last.hub.focusBlock(here.session.id, here.pane.blockId)
            } else if (block != null && back.sessionId != null) {
                await(last.hub, block)
                open(last.hub, back.sessionId, block)
            }
        }
    }

    fun closePane(hub: HostHub, sessionId: String, blockId: String) = attempt {
        val st = hub.state.value
        val (s, tab, _) = st.findBlock(blockId) ?: return@attempt
        val next = neighbour(s, tab, blockId)
        when {
            tab.panes.size > 1 -> {
                hub.closePane(sessionId, blockId)
                withTimeoutOrNull(1_000) { hub.state.first { it.findBlock(blockId) == null } }
                evenOut(hub, next)
            }
            s.tabs.size > 1 || graph.settings.value.closeLastTab == CloseLastTab.KeepSession -> hub.closeTab(sessionId, tab.id)
            else -> hub.closeSession(sessionId)
        }
        leave(blockId, next)
        offerUndo(hub, "Pane")
    }

    fun closeTab(hub: HostHub, s: SessionView, tab: Tab) = attempt {
        val i = s.tabs.indexOfFirst { it.id == tab.id }
        // The tab after it takes its place, or the one before at the end of the row.
        val next = (s.tabs.drop(i + 1) + s.tabs.take(i).reversed()).firstNotNullOfOrNull { it.primary }?.blockId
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

    /** Every terminal of a session, tab by tab. Those in minimized windows come last. */
    fun panesOf(s: SessionView): List<Pane> = s.tabs.flatMap { it.panes }.filter { it.isTerminal }.sortedBy { it.minimized }

    /** Moves through the panes of a session in reading order, across its tabs. */
    fun step(by: Int) {
        val p = place() ?: return
        val all = panesOf(p.session)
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
            for ((id, b) in st.blocks) if (b.status?.state == ActivityState.Blocked && id != place()?.pane?.blockId) {
                val (s, _, _) = st.findBlock(id) ?: continue
                return open(h, s.id, id)
            }
        }
        toast("Nothing is waiting on you")
    }

    // ---- Links and files ----

    /**
     * Opens a link from a terminal. [shown] is the address its text names, if the text is an address. A program can
     * print one and link to another, so a different one is worth a question.
     */
    fun openLink(hub: HostHub, link: String, sessionId: String? = null, blockId: String? = null, shown: String? = null) {
        when (val kind = LinkPolicy.sort(link, shown)) {
            is LinkPolicy.Kind.Rex -> handle(kind.link)
            is LinkPolicy.Kind.File -> if (sessionId != null && blockId != null) downloadFile(hub, sessionId, blockId, kind.path) else say("Rexile needs to know which terminal that file belongs to.")
            LinkPolicy.Kind.Web -> attempt { browse(Uri.parse(graph.localize(hub, link))) }
            LinkPolicy.Kind.Disguised -> confirm = Confirm("This link goes somewhere else", "Its text says\n$shown\n\nIt opens\n$link", "Open anyway") { attempt { browse(Uri.parse(graph.localize(hub, link))) } }
            LinkPolicy.Kind.Mail -> launch(Intent(Intent.ACTION_SENDTO, Uri.parse(link)))
            LinkPolicy.Kind.App -> confirm = Confirm("Open another app?", "A terminal on ${hub.host.name} links to\n$link", "Open", danger = false) {
                launch(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE))
            }
            LinkPolicy.Kind.Blocked -> say("Rexile doesn't open ${link.substringBefore(':')}: links.")
        }
    }

    fun say(message: String) = scope.launch { snackbar.showSnackbar(message) }

    fun visit(link: String) = attempt { browse(Uri.parse(link)) }

    private fun browse(target: Uri) = CustomTabsIntent.Builder().setShowTitle(true).build().apply { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }.launchUrl(context, target)

    private fun launch(i: Intent) {
        runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { say("No app on this phone opens that link.") }
    }

    /** Sends files from this phone to a terminal, which gets their paths typed into it. */
    fun sendFiles(hub: HostHub, sessionId: String, blockId: String, uris: List<Uri>, done: () -> Unit = {}) = attempt {
        val label = if (uris.size == 1) "Sending ${displayName(context, uris[0])}" else "Sending ${uris.size} files"
        transfer = label to 0f
        try {
            uploadAll(context, hub, sessionId, blockId, uris) { transfer = label to it }
        } finally {
            transfer = null
            done()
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

    // ---- Keys ----

    private var tick by mutableIntStateOf(0)
    private val engine = KeyEngine(::available) { tick++ }
    private var keyed: Keymap? = null

    /** The keys of a sequence that isn't over, or the mode that's on, to show on screen. */
    val keyHint: Pair<String?, List<String>>? get() = tick.let { if (engine.idle) null else engine.mode to engine.waiting }

    fun leaveMode() = engine.reset()

    fun keymap(): Keymap = (place()?.hub ?: anyHub())?.keymap?.value ?: Shortcuts.keymap

    /** Runs the shortcut that a key belongs to. False when it's just a key. */
    fun onKey(k: KeyInput): Boolean {
        val m = keymap()
        if (m !== keyed) {
            keyed = m
            engine.map = m
        }
        return when (val o = engine.press(k)) {
            KeyEngine.Outcome.Pass -> false
            KeyEngine.Outcome.Taken -> true
            is KeyEngine.Outcome.Run -> true.also { run(o.binding.action, o.binding.args, "key") }
        }
    }

    private fun available(b: Binding): Boolean {
        val own = byName[b.action]
        return if (own != null) own.enabled() else keymap().actions.any { it.name == b.action }
    }

    fun run(name: String, args: JsonObject? = null, origin: String = "palette") {
        val own = byName[name]
        if (own != null) {
            if (own.enabled()) own.run(args)
            return
        }
        attempt {
            val hub = place()?.hub ?: anyHub() ?: return@attempt
            val r = hub.call("client.action", 35_000) {
                put("action", name)
                if (args != null) put("args", args)
                put("origin", origin)
                place()?.let { p ->
                    put("session_id", p.session.id)
                    put("block_id", p.pane.blockId)
                }
            }
            // A script can ask the app to do things in turn.
            (r["client_actions"] as? kotlinx.serialization.json.JsonArray)?.forEach { a ->
                (a as? JsonObject)?.let { o -> byName[o.str("action")]?.takeIf { it.enabled() }?.run?.invoke(o["args"] as? JsonObject) }
            }
        }
    }

    // ---- Actions ----

    class Action(
        val name: String, val title: String, val category: String, val keywords: String = "",
        val enabled: () -> Boolean = { true },
        /** Hidden from the palette, because it needs arguments or repeats another action. */
        val hidden: Boolean = false,
        val run: (JsonObject?) -> Unit,
    )

    private val byName by lazy { actions.associateBy { it.name } }
    fun action(name: String): Action? = byName[name]

    /** Named as in Rex's own apps, so that the same key bindings and scripts work here. */
    val actions: List<Action> by lazy {
        val inTerminal = { current is Screen.Terminal && place() != null }
        val inSplit = { (place()?.tab?.panes?.size ?: 1) > 1 }
        val manyTabs = { (place()?.session?.tabs?.size ?: 1) > 1 }
        fun set(f: (Settings) -> Settings) = graph.store.updateSettings(f)
        fun fontBy(d: Float) = set { it.copy(fontSize = (it.fontSize + d).coerceIn(6f, 28f)) }
        fun at(f: (Place) -> Unit): (JsonObject?) -> Unit = { place()?.let(f) }
        buildList {
            fun add(name: String, title: String, category: String, keywords: String = "", enabled: () -> Boolean = { true }, hidden: Boolean = false, run: (JsonObject?) -> Unit) =
                add(Action(name, title, category, keywords, enabled, hidden, run))

            add("client.palette.toggle", "Command Palette…", "App", "search commands", hidden = true) { palette = if (palette == null) PalettePage.Commands else null }
            add("pane.go_to", "Go to Anything…", "Go to", "jump switch find tab pane session agent") { palette = PalettePage.Anywhere }
            add("session.switch", "Change Session…", "Go to", "switch jump go") { palette = PalettePage.Sessions }
            add("pane.view_activity", "View Activity…", "Go to", "active working blocked failed done agents status") { palette = PalettePage.Activity }
            add("client.activity.next", "Next Waiting Agent", "Go to", "blocked approve claude codex") { nextWaiting() }
            add("client.navigate.back", "Back to Last Pane", "Go to", "history previous", { visit > 0 }) { travel(-1) }
            add("client.navigate.forward", "Forward to Next Pane", "Go to", "history", { visit < visited.lastIndex }) { travel(1) }
            add("client.home", "Show All Sessions", "Go to", "home list") { home() }

            add("client.tab.new", "New Tab", "Tab", "create window add", inTerminal, run = at { newTab(it.hub, it.session.id, it.hub.state.value.blocks[it.pane.blockId]?.process?.cwd) })
            add("client.tab.overview", "Tab Overview", "Tab", "grid thumbnails", inTerminal, run = at { push(Screen.Overview(it.hub.host.id, it.session.id)) })
            add("client.tab.next", "Show Next Tab", "Tab", "cycle forward", { inTerminal() && manyTabs() }) { stepTab(1) }
            add("client.tab.previous", "Show Previous Tab", "Tab", "cycle back", { inTerminal() && manyTabs() }) { stepTab(-1) }
            add("client.tab.goto", "Go to Tab", "Tab", "number index", inTerminal, hidden = true) { a ->
                val p = place() ?: return@add
                val i = a?.int("index") ?: return@add
                showTab(p, p.session.tabs.getOrNull(if (i < 0) p.session.tabs.size + i else i - 1), if (i > p.session.tabs.indexOfFirst { it.id == p.tab.id }) 1 else -1)
            }
            add("client.tab.rename", "Rename Tab…", "Tab", "label title", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Tab, it.session.id, it.tab.id, it.tab.label) })
            add("client.tab.move.backward", "Move Tab Backward", "Tab", "reorder left earlier", { inTerminal() && manyTabs() }) { moveTab(-1) }
            add("client.tab.move.forward", "Move Tab Forward", "Tab", "reorder right later", { inTerminal() && manyTabs() }) { moveTab(1) }
            add("client.tab.move", "Move Tab", "Tab", enabled = inTerminal, hidden = true) { moveTab(if (it?.str("direction") == "backward") -1 else 1) }
            add("client.tab.close", "Close Tab", "Tab", "window", inTerminal, run = at { closeTab(it.hub, it.session, it.tab) })
            add("client.tab.close_others", "Close Other Tabs", "Tab", "only keep", { inTerminal() && manyTabs() }, run = at { p ->
                attempt {
                    val others = p.session.tabs.filter { it.id != p.tab.id }
                    others.forEach { t -> p.hub.closeTab(p.session.id, t.id); t.panes.forEach { graph.closeTerminal(it.blockId) } }
                    if (others.isNotEmpty()) offerUndo(p.hub, "Other tabs", others.size)
                }
            })

            add("client.pane.arrange", "Arrange Panes…", "Pane", "layout map move resize drag split window", inTerminal) { arranging = true }
            add("pane.split.right", "Split Pane Right", "Pane", "horizontal divide new", inTerminal) { split(Side.Right) }
            add("pane.split.down", "Split Pane Down", "Pane", "vertical divide new below", inTerminal) { split(Side.Down) }
            add("pane.split.left", "Split Pane Left", "Pane", "divide new", inTerminal) { split(Side.Left) }
            add("pane.split.up", "Split Pane Up", "Pane", "divide new above", inTerminal) { split(Side.Up) }
            add("pane.split.auto", "Split Pane Best Fit", "Pane", "automatic divide new", inTerminal) { splitBestFit() }
            add("pane.split", "Split Pane", "Pane", enabled = inTerminal, hidden = true) { a -> Side.of(a?.str("direction"))?.let(::split) ?: splitBestFit() }
            add("pane.new_floating", "New Floating Pane", "Pane", "overlay popup scratchpad window", inTerminal) { floating() }
            add("pane.float", "Float or Dock Pane", "Pane", "layer detach tile", { inTerminal() && inSplit() }, run = at(::float))
            add("pane.minimize_floating", "Minimize Floating Window", "Pane", "hide stash", { place()?.pane?.floating == true }, run = at { p -> attempt { p.hub.minimize(p.session.id, p.pane.layerId, !p.pane.minimized) } })
            add("pane.zoom", "Zoom Pane", "Pane", "maximize fill restore", { inTerminal() && inSplit() }, run = at(::toggleZoom))
            add("pane.balance", "Balance Splits", "Pane", "equalize evenly", { inTerminal() && inSplit() }, run = at(::balance))
            add("pane.focus_next", "Focus Next Pane", "Pane", "forward", inTerminal) { step(1) }
            add("pane.focus_previous", "Focus Previous Pane", "Pane", "back", inTerminal) { step(-1) }
            for (d in Side.entries) {
                val id = d.name.lowercase()
                add("pane.focus.$id", "Focus Pane ${d.name}", "Pane", "navigate", { inTerminal() && inSplit() }) { focusSide(d) }
                add("pane.move.$id", "Move Pane ${d.name}", "Pane", "swap rearrange", { inTerminal() && inSplit() }) { swapSide(d) }
            }
            add("pane.resize", "Resize Pane", "Pane", enabled = { inTerminal() && inSplit() }, hidden = true) { a -> Side.of(a?.str("direction"))?.let { resizeSide(it, a?.get("amount")?.double()?.toFloat() ?: 5f) } }
            add("pane.move_to_new_tab", "Move Pane to New Tab", "Pane", "detach break out", { inTerminal() && inSplit() }, run = at(::breakOut))
            add("pane.move_to_tab", "Move Pane to Tab…", "Pane", "send join", { inTerminal() && manyTabs() }) { palette = PalettePage.MoveToTab }
            add("pane.rename", "Rename Pane…", "Pane", "label title", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Pane, it.session.id, it.pane.blockId, it.pane.label) })
            add("pane.handoff", "Hand Off to Another Device…", "Pane", "mac move send", inTerminal) { handoff = current as? Screen.Terminal }
            add("pane.copy_id", "Copy Block ID", "Pane", "identifier target agent", inTerminal, run = at { copy(it.pane.blockId) })
            add("pane.close", "Close Pane", "Pane", "kill", inTerminal, run = at { closePane(it.hub, it.session.id, it.pane.blockId) })
            add("client.close", "Close", "Pane", enabled = inTerminal, hidden = true, run = at { closePane(it.hub, it.session.id, it.pane.blockId) })
            add("pane.close_others", "Close Other Panes", "Pane", "only keep", { inTerminal() && inSplit() }, run = at { p ->
                attempt {
                    val others = p.tab.panes.filter { it.blockId != p.pane.blockId }
                    others.forEach { p.hub.closePane(p.session.id, it.blockId); graph.closeTerminal(it.blockId) }
                    if (others.isNotEmpty()) offerUndo(p.hub, "Other panes", others.size)
                }
            })

            add("client.find.open", "Find…", "Terminal", "search text scrollback history", inTerminal) { terminal?.find() }
            add("client.find.next", "Find Next", "Terminal", enabled = inTerminal, hidden = true) { terminal?.findStep(true) }
            add("client.find.previous", "Find Previous", "Terminal", enabled = inTerminal, hidden = true) { terminal?.findStep(false) }
            add("client.composer.open", "Compose Input…", "Terminal", "prompt write attach photo image file upload", inTerminal) { a -> terminal?.openComposer(a?.str("text").orEmpty()) }
            add("pane.go_to_directory", "Go to Directory…", "Terminal", "folder path cd new tab", inTerminal) { palette = PalettePage.Folder(insert = false) }
            add("pane.insert_path", "Insert Path…", "Terminal", "file folder type browse", inTerminal) { palette = PalettePage.Folder(insert = true) }
            add("pane.paste", "Paste", "Terminal", "clipboard insert", inTerminal) { terminal?.paste() }
            add("pane.copy", "Copy", "Terminal", "selection clipboard", { inTerminal() && terminal?.hasSelection == true }) { terminal?.copy() }
            add("pane.select_all", "Select All", "Terminal", "copy scrollback", inTerminal) { terminal?.selectAll() }
            add("client.prompt.previous", "Jump to Previous Prompt", "Terminal", "scroll command history up", inTerminal) { terminal?.scroll(ScrollTo.Prompts(-1)) }
            add("client.prompt.next", "Jump to Next Prompt", "Terminal", "scroll command history down", inTerminal) { terminal?.scroll(ScrollTo.Prompts(1)) }
            add("client.scroll.top", "Scroll to Top", "Terminal", "start oldest", inTerminal) { terminal?.scroll(ScrollTo.Start) }
            add("client.scroll.bottom", "Scroll to Bottom", "Terminal", "end latest newest", inTerminal) { terminal?.scroll(ScrollTo.End) }
            add("client.scroll.page_up", "Scroll Page Up", "Terminal", enabled = inTerminal, hidden = true) { terminal?.scroll(ScrollTo.Pages(-1f)) }
            add("client.scroll.page_down", "Scroll Page Down", "Terminal", enabled = inTerminal, hidden = true) { terminal?.scroll(ScrollTo.Pages(1f)) }
            add("client.scroll.lines", "Scroll by Lines", "Terminal", enabled = inTerminal, hidden = true) { a -> terminal?.scroll(ScrollTo.Lines(a?.int("count") ?: 0)) }
            add("client.scroll.pages", "Scroll by Pages", "Terminal", enabled = inTerminal, hidden = true) { a -> terminal?.scroll(ScrollTo.Pages(a?.get("count")?.double()?.toFloat() ?: 0f)) }
            add("pane.send_key", "Send Key", "Terminal", enabled = inTerminal, hidden = true) { a -> a?.str("key")?.let(KeyInput::parse)?.let { terminal?.key(it) } }
            add("terminal.send", "Send Text", "Terminal", enabled = inTerminal, hidden = true) { a -> terminal?.send(a?.str("text").orEmpty()) }
            add("$TERMINAL.clear", "Clear Terminal", "Terminal", "scrollback erase", inTerminal, run = at { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "clear") } })
            add("$TERMINAL.reset", "Reset Terminal", "Terminal", "", inTerminal, run = at { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "reset") } })
            add("client.keyboard.show", "Show Keyboard", "Terminal", "type input", inTerminal) { terminal?.showKeyboard() }
            add("client.keyboard.hide", "Hide Keyboard", "Terminal", "dismiss", inTerminal) { terminal?.hideKeyboard() }

            add("session.new", "New Session…", "Session", "create start") { a -> anyHub()?.let { h -> if (a != null) createSession(h, a.str("label").orEmpty(), a.str("command")) else newSessionOn = h } }
            add("session.next", "Next Session", "Session", "cycle", inTerminal) { stepSession(1) }
            add("session.previous", "Previous Session", "Session", "cycle", inTerminal) { stepSession(-1) }
            add("session.select", "Go to Session", "Session", hidden = true) { a -> a?.str("session_id")?.let { handle(RexLink.Session(it, a.str("block_id"), null)) } }
            add("session.rename", "Rename Session…", "Session", "label", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Session, it.session.id, it.session.id, it.session.label) })
            add("session.copy_link", "Copy Session Link", "Session", "url share", inTerminal, run = at { copy(sessionLink(it)) })
            add("session.close", "Close Session", "Session", "kill destroy", inTerminal, run = at { closeSession(it.hub, it.session) })
            add("session.undo_close", "Undo Close", "Session", "reopen restore", { undoable != null }) { undo() }
            add("session.refresh", "Reconnect", "Session", "reload sync retry") { graph.hubs.value.filter { it.host.enabled }.forEach { it.restart() } }

            add("client.sidebar.toggle", "Toggle Sidebar", "View", "hide show sessions list") { set { it.copy(sidebar = !it.sidebar) } }
            add("client.sidebar.activity.toggle", "Toggle Activity", "View", "status working done") { set { it.copy(activityView = !it.activityView) } }
            add("client.sidebar.filter.focus", "Filter Tabs", "View", "search sessions") { home(); filterAsked++ }
            add("client.font.increase", "Increase Font Size", "View", "bigger zoom") { fontBy(1f) }
            add("client.font.decrease", "Decrease Font Size", "View", "smaller zoom") { fontBy(-1f) }
            add("client.font.reset", "Reset Font Size", "View", "default") { set { it.copy(fontSize = Settings().fontSize) } }
            add("client.theme.change", "Change Theme…", "View", "color palette appearance") { a ->
                val t = a?.str("name")?.let { q -> graph.themes().map { it to fuzzy(q, it.name) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first }
                if (t != null) set { if (graph.isDark(it)) it.copy(darkTheme = t.name) else it.copy(lightTheme = t.name) } else palette = PalettePage.Themes
            }
            add("client.appearance.switch_mode", "Switch Light or Dark", "View", "appearance mode") { a ->
                val dark = when (a?.str("mode")) { "dark" -> true; "light" -> false; else -> !graph.isDark() }
                set { it.copy(colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) }
            }

            add("client.host.add", "Connect to a Host…", "Host", "pair qr server add remote") { pairing = true }
            add("client.host.forward_port", "Forward Port…", "Host", "tunnel localhost") { anyHub()?.let { push(Screen.HostEditor(it.host.id)) } }
            add("client.settings", "Settings…", "App", "preferences options") { push(Screen.Settings()) }
            add("client.settings.keyboard", "Keyboard Settings…", "App", "key bar") { push(Screen.Settings("keyboard")) }
            add("client.settings.shortcuts", "Keyboard Shortcuts", "App", "keys bindings help cheat sheet") { push(Screen.Settings("shortcuts")) }
            add("client.version.copy", "Copy Version Info", "App", "about build") { copy("Rexile ${dev.rexile.BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}") }
            // What "rex open" on the server asks an app to do.
            add("client.url.open", "Open URL", "App", hidden = true) { a -> anyHub()?.let { h -> a?.str("url")?.let { openLink(h, it) } } }
        }
    }

    /** Names from before this app used Rex's own, for scripts that still send them. */
    private val formerly = mapOf(
        "tab.new" to "client.tab.new", "tab.overview" to "client.tab.overview", "tab.rename" to "client.tab.rename", "tab.close" to "client.tab.close",
        "pane.split_right" to "pane.split.right", "pane.split_down" to "pane.split.down", "pane.next" to "pane.focus_next", "pane.previous" to "pane.focus_previous",
        "undo_close" to "session.undo_close", "composer.open" to "client.composer.open", "terminal.paste" to "pane.paste", "terminal.select_all" to "pane.select_all",
        "terminal.clear" to "$TERMINAL.clear", "terminal.reset" to "$TERMINAL.reset", "terminal.keyboard" to "client.keyboard.show", "terminal.bigger" to "client.font.increase",
        "terminal.smaller" to "client.font.decrease", "activity.next" to "client.activity.next", "activity.toggle" to "client.sidebar.activity.toggle", "sessions.show" to "client.home",
        "host.add" to "client.host.add", "host.reconnect" to "session.refresh", "view.scheme" to "client.appearance.switch_mode", "settings.open" to "client.settings",
        "settings.themes" to "client.theme.change", "settings.keyboard" to "client.settings.keyboard",
    )

    /** Performs an action that another client asked for. */
    fun perform(hub: HostHub, p: HubSignal.Perform) {
        val a = byName[formerly[p.action] ?: p.action]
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
        if (!a.enabled()) {
            hub.reply(p.callId, errorCode = "refused", message = "${a.title} isn't available on the screen that's showing.")
            return
        }
        a.run(p.args)
        hub.reply(p.callId)
        toast("${p.requester}: ${a.title.trimEnd('…')}")
    }

    private companion object {
        const val UNDO_MS = 58_000L
    }
}
