package dev.rexile.ui

import dev.rexile.core.ServerOs
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import dev.rexile.core.count
import dev.rexile.Graph
import dev.rexile.core.*
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.data.CloseLastTab
import dev.rexile.net.RexLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import java.io.File

sealed interface Screen {
    data object Sessions : Screen
    data class Terminal(val hostId: String, val sessionId: String, val blockId: String) : Screen
    data class Overview(val hostId: String, val sessionId: String) : Screen
    data object Scanner : Screen

    /** The first steps, whose state is in [Controller.setup]. */
    data object Setup : Screen
    data class HostEditor(val hostId: String?, val address: String = "", val name: String = "") : Screen

    /** [find] is the name of a setting on the page, which it goes to and lights up. */
    data class Settings(val page: String = "root", val find: String? = null) : Screen
    data class ThemeEditor(val name: String, val duplicate: Boolean) : Screen
}

/** What a terminal screen lets the rest of the app do to it. */
interface TerminalActions {
    val focused: Boolean
    val target: Screen.Terminal?
    fun showKeyboard()
    fun hideKeyboard()
    fun paste()
    val hasSelection: Boolean
    fun copy()
    fun selectAll()
    fun openComposer(text: String = "")
    fun send(text: String)
    fun key(k: KeyInput, prefix: List<String> = emptyList())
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
    data class Folder(val insert: Boolean, val browse: Boolean = false) : PalettePage

    /** Picks a host to remove. */
    data object RemoveHost : PalettePage

    /** Picks an open port forward to close. */
    data object Forwards : PalettePage
    data object Ports : PalettePage
    data object BlockActions : PalettePage
}

/** Something to agree to first. */
class Confirm(val title: String, val text: String, val button: String, val danger: Boolean = true, val run: () -> Unit)

/** One line of text to ask for. */
class TextAsk(val title: String, val hint: String, val button: String, val value: String = "", val number: Boolean = false, val onDone: (String) -> Unit)

enum class Pick { Photos, Files }

class RenameRequest(val hub: HostHub, val kind: LabelKind, val sessionId: String, val id: String, val current: String)

/** Navigation, plus every action that the palette, menus and other devices can run. */
class Controller(val graph: Graph, val context: Context, val scope: CoroutineScope, internal val unfinished: Unfinished = Unfinished(graph.scope)) {
    val stack = mutableStateListOf<Screen>(Screen.Sessions)
    val current: Screen get() = stack.last()
    internal val drafts get() = unfinished.drafts
    val snackbar get() = unfinished.snackbar
    internal val attention = Attention()
    var palette by mutableStateOf<PalettePage?>(null)

    /** Where someone was in the settings, and what they haven't saved there yet. */
    internal val desk = SettingsDesk()

    /** Whether the map of the tab's panes is open. */
    var arranging by mutableStateOf(false)

    /** Whether the sessions list is on screen, as a page or at the side, so that alerts needn't repeat what it shows. */
    @Volatile var listInView = false

    /** Goes up to ask the sessions list to start a search. */
    var filterAsked by mutableIntStateOf(0)
    var pairing by mutableStateOf(false)
    var rename by mutableStateOf<RenameRequest?>(null)
    var newSessionOn by mutableStateOf<HostHub?>(null)
    var relayNotice by mutableStateOf<String?>(null)
    var details by mutableStateOf<Screen.Terminal?>(null)
    var handoff by mutableStateOf<Screen.Terminal?>(null)

    /** The agent whose menu for its model and effort is open. */
    var agentMenu by mutableStateOf<Screen.Terminal?>(null)
    var terminal by mutableStateOf<TerminalActions?>(null)
    var confirm by mutableStateOf<Confirm?>(null)
    var ask by mutableStateOf<TextAsk?>(null)

    /** Which picker to open for the terminal on screen. */
    var picking by mutableStateOf<Pick?>(null)

    /** Closes that can still be undone, oldest first. [count] is how many of the server's belong to one of ours. */
    data class Closed(val hub: HostHub, val at: Long, val count: Int)

    private val closes = ArrayList<Closed>()

    /** The newest of them, so that shaking the phone can offer it. */
    var undoable by mutableStateOf<Closed?>(null)
        private set
    var transfer by unfinished::transfer
    private var transferJob by unfinished::transferJob
    internal var photoAsk by unfinished::photoAsk
        private set

    fun cancelTransfer() { transferJob?.cancel() }

    private suspend fun transferring(label: String, run: suspend ((Float) -> Unit) -> Unit) {
        if (transferJob != null) {
            say("Wait for the current transfer to finish.")
            return
        }
        transferJob = currentCoroutineContext()[Job]
        transfer = label to 0f
        try {
            run { transfer = label to it }
        } finally {
            transferJob = null
            transfer = null
        }
    }
    var shares by mutableStateOf<List<Uri>>(emptyList())
    var sharedText by mutableStateOf<String?>(null)
    var direction by mutableIntStateOf(1)
    /** Whether the keyboard was up when a terminal was last left. */
    var keyboardWasUp = false

    /** Whether a hardware keyboard stands in for the key bar, as [Settings.hideKeyBar] wants. */
    var keyBarSpare by mutableStateOf(false)

    /** Whether someone wants the bar next to that keyboard. It lasts until the keyboard goes. */
    var keyBarAsked by mutableStateOf(false)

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
        setup = null
    }

    /** The setup, while it's open. Other screens can lie over it, such as the scanner. */
    var setup by mutableStateOf<Setup?>(null)
        private set

    /** Opens the setup at [step]. With [tour] it only shows someone around who has a computer already. */
    fun openSetup(step: SetupStep, tour: Boolean = false): Setup {
        setup?.let { if (Screen.Setup in stack) return it }
        return Setup(this, step, tour).also {
            setup = it
            push(Screen.Setup)
        }
    }

    /** Opens the setup when the app is new, or when Android ended it halfway through. */
    fun welcome() {
        val s = graph.settings.value
        if (s.onboardingComplete) return
        val hosts = graph.store.hosts.value
        val step = SetupStep.entries.firstOrNull { it.name == s.setupStep } ?: SetupStep.Welcome
        openSetup(if (hosts.isEmpty() && step > SetupStep.Connect) SetupStep.Connect else step).hostId = hosts.lastOrNull()?.id
    }

    /** After a host was edited, or removed when there's no [id]. The setup goes on from there if that's where it was opened. */
    fun saved(id: String?) {
        val open = setup?.takeIf { Screen.Setup in stack } ?: return home()
        while (current !is Screen.Setup) back()
        if (id != null) open.follow(id) else open.go(SetupStep.Connect)
    }

    fun closeSetup() {
        direction = -1
        stack.removeAll { it is Screen.Setup || it is Screen.Scanner }
        setup = null
    }

    /** Goes back to the terminal that was on screen when the app last ran. */
    fun restore(t: Screen.Terminal) {
        val hub = graph.hub(t.hostId) ?: return
        if (current == Screen.Sessions && hub.host.enabled) {
            hub.prepareRestore(t.sessionId, t.blockId)
            stack.add(t)
            remember(t)
        }
    }

    fun open(hub: HostHub, sessionId: String, blockId: String) {
        val t = Screen.Terminal(hub.host.id, sessionId, blockId)
        if (current != t) picked(hub, blockId)
        direction = 1
        while (stack.last() is Screen.Overview || stack.last() is Screen.Terminal) stack.removeAt(stack.lastIndex)
        stack.add(t)
        hub.markRead(blockId)
        remember(t)
    }

    /** Switches panes in place, without growing the back stack. [chosen] is false when nobody asked for it here. */
    fun switchTo(blockId: String, sessionId: String? = null, towards: Int = 1, chosen: Boolean = true) {
        val t = current as? Screen.Terminal ?: return
        if (t.blockId == blockId && (sessionId == null || t.sessionId == sessionId)) return
        if (chosen) graph.hub(t.hostId)?.let { picked(it, blockId) }
        direction = towards
        val next = t.copy(blockId = blockId, sessionId = sessionId ?: t.sessionId)
        stack[stack.lastIndex] = next
        graph.hub(t.hostId)?.markRead(blockId)
        remember(next)
    }

    // ---- Following the computer ----

    val following = Following()

    init {
        // Turning it on again starts afresh.
        scope.launch { graph.settings.map { it.followFocus }.distinctUntilChanged().collect { following.paused = false } }
    }

    /** Whether something over the terminal is about the pane that it was opened on. */
    internal val asking get() = palette != null || arranging || rename != null || details != null || handoff != null || agentMenu != null || confirm != null ||
        ask != null || picking != null || newSessionOn != null || keyHint != null

    /** Whoever picks another pane than the one in focus wants to stay there. */
    private fun picked(hub: HostHub, blockId: String) {
        val s = graph.settings.value
        if (!s.followFocus) return
        val views = hub.state.value.views
        following.paused = following.trail(hub).target(views, blockId, s.followTabs)?.blockId != blockId
    }

    fun resumeFollowing() { following.paused = false }

    /** Moves along with the focus. It tells the server nothing, or two devices could chase each other. */
    internal fun goAlong(from: Screen.Terminal, to: PanePlace) {
        // Someone may have gone elsewhere in the same moment, even to another host, which has no such pane.
        if (current != from || following.paused) return
        val panes = graph.hub(from.hostId)?.state?.value?.views?.get(to.sessionId)?.let(::panesOf)?.map { it.blockId } ?: return
        if (to.blockId in panes) switchTo(to.blockId, to.sessionId, if (panes.indexOf(to.blockId) < panes.indexOf(from.blockId)) -1 else 1, chosen = false)
    }

    /** Panes in the order they were visited, as a browser keeps its pages. */
    private val visited = ArrayList<Screen.Terminal>()
    private var visit = -1

    /** The panes that someone was in, the last one first. */
    val recent: List<Screen.Terminal> get() = visited.asReversed().distinctBy { it.hostId to it.blockId }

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
            val session = hub?.state?.value?.findBlock(t.blockId)?.first
            if (hub != null && session != null) {
                // Moving a tab between sessions keeps its block ID. Following history must preserve Forward.
                visited[i] = t.copy(sessionId = session.id)
                visit = i
                return open(hub, session.id, t.blockId)
            }
            i += by
        }
    }

    private var shown: Toast? = null

    /** Replaces the last one, so that a burst of them doesn't lag behind what it's about. */
    fun toast(s: String) {
        shown?.cancel()
        shown = Toast.makeText(context, s, Toast.LENGTH_SHORT).also { it.show() }
    }

    /** What was typed during an outage and couldn't go out isn't lost. It becomes a draft, to look over and send. */
    fun unsent(hub: HostHub, s: HubSignal.Unsent) {
        val text = s.text?.takeIf { hub.renderer(s.blockId) == TERMINAL }
        if (text != null) drafts.getOrPut(hub.host.id to s.blockId) { ComposerDraft() }.addText(text)
        toast(
            when (s.why) {
                Unsent.Asked -> "Nothing was sent. Try again once ${hub.host.name} is back."
                Unsent.Closed -> "That pane closed. Nothing was sent."
                Unsent.Changed -> if (text != null) "The terminal changed. What you typed is in the composer." else "The terminal changed. Nothing was sent."
                Unsent.Late -> if (text != null) "Nothing was sent. What you typed is in the composer." else "${hub.host.name} was away too long. Nothing was sent."
                Unsent.Unsure -> if (text != null) "Check the line first. The rest of what you typed is in the composer." else "The connection dropped while you typed. Check the line first."
            },
        )
    }

    /** Runs a server action and reports a failure in words. */
    fun attempt(on: CoroutineScope = scope, f: suspend () -> Unit) = on.launch {
        try {
            f()
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            snackbar.showSnackbar("The server took too long to answer.")
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "That didn’t work. Try again.")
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

    /** The request from another device that's being carried out, if there is one. */
    private var acting: Pair<HostHub, HubSignal.Perform>? = null

    private fun anyHub(): HostHub? = acting?.first ?: place()?.hub ?: (current as? Screen.Overview)?.let { graph.hub(it.hostId) }
        ?: graph.hubs.value.firstOrNull { it.state.value.link == LinkState.Online }

    // ---- Sessions, tabs and panes ----

    fun createSession(hub: HostHub, label: String, command: String? = null, cwd: String? = null) = attempt {
        val (s, b) = hub.newSession(label, cwd, command)
        await(hub, b)
        open(hub, s, b)
    }

    fun newTab(hub: HostHub, sessionId: String, cwd: String? = null) = attempt {
        val b = hub.newTab(sessionId, cwd)
        await(hub, b)
        open(hub, sessionId, b)
    }

    fun openItem(p: Place, path: String, file: Boolean) = attempt {
        val id = p.hub.openItem(p.session.id, p.pane, path, file)
        await(p.hub, id)
        open(p.hub, p.session.id, id)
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
            val anchor = p.tab.panes.firstOrNull { !it.floating } ?: throw IllegalStateException("There’s no pane to dock beside.")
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
        leave(hub, blockId, next)
        offerUndo(hub, "Pane")
    }

    fun closeTab(hub: HostHub, s: SessionView, tab: Tab) = attempt {
        val i = s.tabs.indexOfFirst { it.id == tab.id }
        // The tab after it takes its place, or the one before at the end of the row.
        val next = (s.tabs.drop(i + 1) + s.tabs.take(i).reversed()).firstNotNullOfOrNull { it.primary }?.blockId
        if (s.tabs.size > 1 || graph.settings.value.closeLastTab == CloseLastTab.KeepSession) hub.closeTab(s.id, tab.id) else hub.closeSession(s.id)
        tab.panes.forEach { leave(hub, it.blockId, next) }
        offerUndo(hub, "Tab")
    }

    /** Asks before it closes a session, which can hold a lot. */
    fun confirmClose(hub: HostHub, s: SessionView) {
        val tabs = if (s.tabs.size == 1) "Its tab closes too." else "Its ${s.tabs.size} tabs close too."
        if (s.tabs.isEmpty()) closeSession(hub, s)
        else confirm = Confirm("Close ${s.label.ifEmpty { "this session" }}?", "$tabs You can undo it for a minute.", "Close session") { closeSession(hub, s) }
    }

    fun closeSession(hub: HostHub, s: SessionView) = attempt {
        hub.closeSession(s.id)
        s.tabs.flatMap { it.panes }.forEach { leave(hub, it.blockId, null) }
        offerUndo(hub, "Session")
    }

    private fun neighbour(s: SessionView, tab: Tab, blockId: String): String? {
        tab.panes.firstOrNull { it.blockId != blockId }?.let { return it.blockId }
        val i = s.tabs.indexOfFirst { it.id == tab.id }
        return (s.tabs.getOrNull(i + 1) ?: s.tabs.getOrNull(i - 1))?.primary?.blockId
    }

    private fun leave(hub: HostHub, blockId: String, next: String?) {
        val t = current as? Screen.Terminal
        if (t?.hostId == hub.host.id && t.blockId == blockId) if (next != null) switchTo(next, chosen = false) else back()
        drafts.remove(hub.host.id to blockId)
        graph.closeTerminal(hub.host.id, blockId)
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
        val tab = s.currentTab ?: return
        switchTo(tab.primary?.blockId ?: return, s.id, by)
    }

    /** Pinning only changes how this client presents a tab. */
    fun pinTab(hub: HostHub, tab: Tab, pinned: Boolean) {
        graph.store.updateSettings { it.pin(hub.host.id, tab.id, pinned) }
        toast(if (pinned) "Pinned to Sessions" else "Tab unpinned")
    }

    /** Whether the keyboard leaves this pane's grid alone. It's this device's choice, so the server isn't told. */
    fun keepSize(hub: HostHub, blockId: String, on: Boolean) = graph.store.updateSettings { it.steady(hub.host.id, blockId, on) }

    /** Start with the oldest request, then cycle instead of bouncing between the first two. */
    fun nextWaiting(only: HostHub? = null) {
        val waiting = graph.hubs.value.filter { only == null || it === only }.flatMap { h ->
            val st = h.state.value
            if (st.link != LinkState.Online) return@flatMap emptyList()
            st.sessions.flatMap { s ->
                s.tabs.flatMap { tab -> tab.panes.mapNotNull { p ->
                    val status = st.blocks[p.blockId]?.status
                    if (status?.state == ActivityState.Blocked) status.updatedAt to Place(h, s, tab, p) else null
                } }
            }
        }.sortedBy { it.first }
        val at = place()
        val i = waiting.indexOfFirst { (_, p) -> p.hub === at?.hub && p.pane.blockId == at.pane.blockId }
        if (waiting.isEmpty()) return toast("Nothing is waiting on you")
        if (waiting.size == 1 && i == 0) return toast("You’re on the only waiting agent")
        val next = waiting[(i + 1) % waiting.size].second
        open(next.hub, next.session.id, next.pane.blockId)
    }

    // ---- Links and files ----

    /**
     * Opens a link from a terminal. [shown] is the address its text names, if the text is an address. A program can
     * print one and link to another, so a different one is worth a question.
     */
    fun openLink(hub: HostHub, link: String, sessionId: String? = null, blockId: String? = null, shown: String? = null) {
        when (val kind = LinkPolicy.sort(link, shown)) {
            is LinkPolicy.Kind.Rex -> handle(kind.link)
            is LinkPolicy.Kind.File -> if (sessionId != null && blockId != null) downloadFile(hub, sessionId, blockId, kind.path) else say("To download that file, open its link from the terminal it’s in.")
            LinkPolicy.Kind.Web -> openWeb(hub, link)
            LinkPolicy.Kind.Disguised -> confirm = Confirm("This link goes somewhere else", "Its text says\n$shown\n\nIt opens\n$link", "Open anyway") { openWeb(hub, link) }
            LinkPolicy.Kind.Mail -> launch(Intent(Intent.ACTION_SENDTO, Uri.parse(link)))
            LinkPolicy.Kind.App -> confirm = Confirm("Open another app?", "A terminal on ${hub.host.name} links to\n$link", "Open", danger = false) {
                launch(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE))
            }
            LinkPolicy.Kind.Blocked -> say("Rexile doesn’t open ${link.substringBefore(':')}: links.")
        }
    }

    fun say(message: String) = scope.launch { snackbar.showSnackbar(message) }

    fun visit(link: String) = attempt { browse(Uri.parse(link)) }

    private fun browse(target: Uri) = CustomTabsIntent.Builder().setShowTitle(true).build().apply { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }.launchUrl(context, target)

    private fun launch(i: Intent) {
        runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { say("No app on this phone opens that link.") }
    }

    /** Sends files from this phone to a terminal, which gets their paths typed into it. */
    fun sendFiles(hub: HostHub, sessionId: String, blockId: String, uris: List<Uri>, done: () -> Unit = {}) = attempt(unfinished.scope) {
        val context = context.applicationContext
        if (hub.renderer(blockId) != TERMINAL) {
            done()
            say("Choose a shell to upload files.")
            return@attempt
        }
        try {
            val label = if (uris.size == 1) "Sending ${displayName(context, uris[0])}" else "Sending ${uris.size} files"
            val photos = withContext(Dispatchers.IO) { uris.mapNotNull { largePhoto(context, it) } }
            var problem: String? = null
            do {
                val smaller = photos.isNotEmpty() && (askPhotoSize(photos, uris.size, problem) ?: break)
                problem = null
                try {
                    transferring(label) { progress -> uploadAll(context, hub, sessionId, blockId, uris, smaller, { transfer = "Preparing photos" to it }, progress) }
                } catch (e: SmallerCopyException) {
                    problem = e.message
                }
            } while (problem != null)
        } finally {
            done()
        }
    }

    /** Whether to send copies, or null to send nothing. */
    private suspend fun askPhotoSize(photos: List<LargePhoto>, files: Int, problem: String?): Boolean? {
        if (transferJob != null || photoAsk != null) {
            say("Wait for the current transfer to finish.")
            return null
        }
        val ask = PhotoAsk(photos, files, problem)
        photoAsk = ask
        return try { ask.answer.await() } finally { photoAsk = null }
    }

    private fun openWeb(hub: HostHub, link: String) {
        val target = LinkPolicy.local(link)
        if (target == null) {
            visit(link)
            return
        }
        val local = graph.forwarded(hub, target.port)
        if (local != null) visit(target.url(local))
        else askForward(hub, target.port, keep = false) { browse(Uri.parse(target.url(it))) }
    }

    /** No listener exists until the person agrees, including for remote client.url.open actions. */
    private fun askForward(hub: HostHub, port: Int, keep: Boolean, opened: suspend (String) -> Unit) {
        if (port !in 1..65535) {
            say("Choose a port from 1 to 65535.")
            return
        }
        val host = hub.host
        val duration = if (keep) "It stays open until you close it or Rexile stops." else "It closes after ${ForwardAccess.MINUTES} minutes, even if in use."
        confirm = Confirm(
            "Forward port $port?",
            "Any app on this phone can reach port $port on ${host.name} through this connection. $duration\n\nTo stop it sooner, choose Close Port Forward.",
            if (keep) "Keep forwarded" else "Forward and open",
        ) {
            attempt {
                val grant = ForwardAccess(host, port, android.os.SystemClock.elapsedRealtime(), keep)
                val local = graph.forward(hub, grant)
                try {
                    opened(local)
                } catch (e: Exception) {
                    if (!keep) graph.revoke(grant)
                    throw e
                }
            }
        }
    }

    fun forward(hub: HostHub, port: Int) = askForward(hub, port, keep = true) { local ->
        val r = snackbar.showSnackbar("$local leads to $port on ${hub.host.name}", "Open", duration = SnackbarDuration.Long)
        if (r == SnackbarResult.ActionPerformed && graph.forwarded(hub, port) == local) browse(Uri.parse("http://$local"))
    }

    /** Runs a command in a tab of its own, in the session on screen or the host's first. */
    private fun runInTab(hub: HostHub, command: String) = attempt {
        val session = place()?.takeIf { it.hub === hub }?.session?.id ?: hub.state.value.order.firstOrNull()
        val (s, b) = if (session == null) hub.newSession("", command = command) else session to hub.newTab(session, command = command)
        await(hub, b)
        open(hub, s, b)
    }

    /** What's needed to look into a problem. It names no secrets. */
    fun debugInfo(): String = buildString {
        appendLine("Rexile ${dev.rexile.BuildConfig.VERSION_NAME} (${dev.rexile.BuildConfig.BUILD_TYPE}, API revision ${dev.rexile.core.API_REVISION})")
        appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        appendLine("Network: ${if (graph.network.value) "available" else "none"}. Built-in Tailscale: ${graph.tailscale.state.value.backend}")
        graph.hubs.value.forEach { h ->
            val st = h.state.value
            appendLine()
            appendLine("${h.host.name}: ${st.link}${if (h.host.enabled) "" else ", turned off"}, ${count(st.drops, "drop")}")
            st.route?.let { appendLine("  route: $it") }
            st.serverVersion?.let { appendLine("  server: Rex $it") }
            st.apiRevision?.let { appendLine("  negotiated API revision: $it") }
            h.clientId?.let { appendLine("  client: $it") }
            st.error?.let { appendLine("  error: $it") }
            appendLine("  ${count(st.order.size, "session")}, ${count(st.views.values.sumOf { it.tabs.size }, "tab")}, ${count(st.blocks.size, "terminal")}")
            h.keymap.value?.let { k -> appendLine("  config: ${k.path ?: "none"}, ${count(k.bindings.size, "binding")}, ${count(k.problems.size, "problem")}") }
        }
    }.trimEnd()

    /** The history of one host for a bug report. Unlike [debugInfo] it can be pasted as it is. */
    internal fun historyReport(hub: HostHub, entries: List<HistoryEntry>): String = dev.rexile.core.historyReport(
        "Rexile ${dev.rexile.BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}",
        graph.hubs.value.indexOf(hub) + 1, hub.history.since, entries,
    )

    fun downloadFile(hub: HostHub, sessionId: String, blockId: String, path: String, archive: Boolean = false, save: Boolean = false) = attempt {
        val name = dev.rexile.core.plainText(path.trimEnd('/').substringAfterLast('/'))
        transferring("Downloading $name") { progress ->
            fun mime(filename: String) = android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(filename.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            if (save || archive) {
                val saved = if (archive) {
                    hub.downloadFolder(sessionId, blockId, path, progress) { saveToDownloads(context, "application/x-tar") to "application/x-tar" }
                } else {
                    hub.download(sessionId, blockId, path, progress) {
                        val type = mime(this.name)
                        saveToDownloads(context, type) to type
                    }
                }
                val (uri, type) = saved
                scope.launch {
                    if (snackbar.showSnackbar("Saved to Downloads", "Open") == SnackbarResult.ActionPerformed) {
                        this@Controller.launch(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }
                }
                return@transferring
            }
            val d = hub.download(sessionId, blockId, path, progress) { cache(File(context.cacheDir, "downloads")) }
            val type = mime(d.name)
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", d.file)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The chooser offers viewers first and sharing or saving beside them.
            context.startActivity(
                Intent.createChooser(view, d.name).putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(send)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
    }

    fun copy(text: String, label: String = "Rexile") {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        if (android.os.Build.VERSION.SDK_INT < 33) toast("Copied")
    }

    fun sessionLink(p: Place) = tabLink(p.session.id, p.pane.blockId)
    fun tabLink(sessionId: String, blockId: String) = "rex://session?session=$sessionId&block=$blockId"

    // ---- Incoming links ----

    /** Follows a link. One that was [scanned] is from a computer in front of the person, so there's nothing to confirm. */
    fun handle(link: RexLink, scanned: Boolean = false) {
        when (link) {
            is RexLink.Server -> {
                pairing = false
                val known = graph.store.hosts.value.firstOrNull { h -> h.addresses.any { it.trimEnd('/') == link.address.trimEnd('/') } }
                while (current is Screen.Scanner) back()
                val open = setup
                when {
                    open != null || known == null -> (open ?: openSetup(SetupStep.Connect)).offer(link.address, link.name, connect = scanned)
                    else -> {
                        toast("${known.name} is already in your list")
                        home()
                    }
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
                            val block = link.blockId?.takeIf { h.state.value.findBlock(it)?.first?.id == v.id }
                                ?: v.currentTab?.primary?.blockId ?: continue
                            open(h, v.id, block)
                            return@withTimeoutOrNull true
                        }
                        kotlinx.coroutines.delay(100)
                    }
                    @Suppress("UNREACHABLE_CODE") false
                }
                if (found != true) snackbar.showSnackbar("That session isn’t open on any connected host.")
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

    /** Whether the shortcut that a key just ran should run again while the key is held. */
    var repeats = false
        private set

    /** Whose keys to show: those of the server on screen, in the light of all the others. */
    fun keyOs(): ServerOs {
        fun os(h: HostHub) = h.state.value.os ?: h.host.os
        val shown = place()?.hub ?: (current as? Screen.Overview)?.let { graph.hub(it.hostId) }
        return ServerOs.keys(shown?.let(::os), graph.hubs.value.mapNotNull(::os))
    }

    fun keymap(): Keymap = ((place()?.hub ?: anyHub())?.keymap?.value ?: Shortcuts.keymap).on(keyOs())

    /** Runs the shortcut that a key belongs to. False when it's just a key. */
    fun onKey(k: KeyInput): Boolean {
        // The keyboard's Enter can come without any text.
        attention.here()
        val m = keymap()
        if (m !== keyed) {
            keyed = m
            engine.map = m
        }
        repeats = false
        return when (val o = engine.press(k)) {
            KeyEngine.Outcome.Pass -> false
            KeyEngine.Outcome.Taken -> true
            is KeyEngine.Outcome.Run -> true.also {
                val b = o.binding
                if (b.action == Keymap.FORWARD) {
                    // The server runs the Lua function, or passes the key on if the function doesn't take it.
                    terminal?.key(k, o.prefix)
                    repeats = o.prefix.isEmpty()
                } else {
                    // Held keys only repeat a shortcut of one key. The others would need their first keys again.
                    repeats = b.keys.size == 1 && (byName[b.action]?.repeats ?: m.actions.any { it.name == b.action && it.repeats })
                    run(b.action, b.args, "key")
                }
            }
        }
    }

    private fun available(b: Binding): Boolean {
        val own = byName[b.action]
        return if (own != null) own.enabled() else keymap().actions.any { it.name == b.action }
    }

    fun run(name: String, args: JsonObject? = null, origin: String = "palette") {
        val own = byName[name]
        if (own != null) {
            if (!own.enabled()) return
            val problem = own.problem(args)
            if (problem != null) say(problem) else try {
                own.run(args)
            } catch (e: Refusal) {
                say(e.message.orEmpty())
            }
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

    private val byName by lazy { actions.associateBy { it.name } }
    fun action(name: String): Action? = byName[name]

    /** Named as in Rex's own apps, so that the same key bindings and scripts work here. */
    val actions: List<Action> by lazy {
        val inTerminal = { current is Screen.Terminal && place() != null }
        val shell = { inTerminal() && place()?.pane?.creator == TERMINAL }
        val inSplit = { (place()?.tab?.panes?.size ?: 1) > 1 }
        val manyTabs = { (place()?.session?.tabs?.size ?: 1) > 1 }
        fun set(f: (Settings) -> Settings) = graph.store.updateSettings(f)
        fun fontBy(d: Float) = set { it.copy(fontSize = (it.fontSize + d).coerceIn(6f, 28f)) }
        fun at(f: (Place) -> Unit): (JsonObject?) -> Unit = { place()?.let(f) }
        val words = Arg.Type.Text
        val sides = Side.entries.map { it.name.lowercase() }
        buildList {
            fun add(name: String, title: String, category: String, keywords: String = "", enabled: () -> Boolean = { true }, hidden: Boolean = false, args: List<Arg> = emptyList(), repeats: Boolean = false, run: (JsonObject?) -> Unit) =
                add(Action(name, title, category, keywords, enabled, hidden, args, repeats, run = run))

            add("client.palette.toggle", "Command Palette…", "App", "search commands", hidden = true) { palette = if (palette == null) PalettePage.Commands else null }
            add("pane.go_to", "Go to Anything…", "Go to", "jump switch find tab pane session agent") { palette = PalettePage.Anywhere }
            add("session.switch", "Change Session…", "Go to", "switch jump go") { palette = PalettePage.Sessions }
            add("pane.view_activity", "View Activity…", "Go to", "active working blocked failed done agents status") { palette = PalettePage.Activity }
            add("client.tab.pin", "Pin or Unpin Tab", "Tab", "bookmark favorite sessions", { place() != null }) {
                place()?.let { p -> pinTab(p.hub, p.tab, !graph.settings.value.isPinned(p.hub.host.id, p.tab.id)) }
            }
            add("client.activity.next", "Next Waiting Agent", "Go to", "blocked approve claude codex") { nextWaiting() }
            add("client.navigate.back", "Back to Last Pane", "Go to", "history previous", { visit > 0 }) { travel(-1) }
            add("client.navigate.forward", "Forward to Next Pane", "Go to", "history", { visit < visited.lastIndex }) { travel(1) }
            add("client.home", "Show All Sessions", "Go to", "home list") { home() }

            add("client.window.new", "New Window", "App", "workspace split screen") {
                dev.rexile.WorkspaceActivity.launch(context as android.app.Activity, null)
            }
            add("client.window.close", "Close Window", "App", "workspace leave sessions running") {
                (context as android.app.Activity).finishAndRemoveTask()
            }
            add("client.tab.move_to_new_window", "Move Tab to New Window", "Tab", "workspace split screen detach", inTerminal, run = at { p ->
                dev.rexile.WorkspaceActivity.launch(context as android.app.Activity, current as Screen.Terminal)
                // Tabs belong to the server and stay accessible from both windows.
                if (p.session.tabs.size > 1) stepTab(1) else home()
            })
            add("client.tab.new", "New Tab", "Tab", "create window add", inTerminal, run = at { newTab(it.hub, it.session.id, it.hub.state.value.blocks[it.pane.blockId]?.process?.cwd) })
            add("client.tab.overview", "Tab Overview", "Tab", "grid thumbnails", inTerminal, run = at { push(Screen.Overview(it.hub.host.id, it.session.id)) })
            add("client.tab.next", "Show Next Tab", "Tab", "cycle forward", { inTerminal() && manyTabs() }) { stepTab(1) }
            add("client.tab.previous", "Show Previous Tab", "Tab", "cycle back", { inTerminal() && manyTabs() }) { stepTab(-1) }
            add("client.tab.goto", "Go to Tab", "Tab", "number index", inTerminal, hidden = true, args = listOf(Arg("index", Arg.Type.Whole, required = true, about = "The tab to show. Tabs count from 1, and -1 means the last tab."))) { a ->
                val p = place() ?: return@add
                val i = a?.int("index") ?: return@add
                showTab(p, p.session.tabs.getOrNull(if (i < 0) p.session.tabs.size + i else i - 1), if (i > p.session.tabs.indexOfFirst { it.id == p.tab.id }) 1 else -1)
            }
            add("client.tab.rename", "Rename Tab…", "Tab", "label title", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Tab, it.session.id, it.tab.id, it.tab.label) })
            add("client.tab.move.backward", "Move Tab Backward", "Tab", "reorder left earlier", { inTerminal() && manyTabs() }) { moveTab(-1) }
            add("client.tab.move.forward", "Move Tab Forward", "Tab", "reorder right later", { inTerminal() && manyTabs() }) { moveTab(1) }
            add("client.tab.move", "Move Tab", "Tab", enabled = inTerminal, hidden = true, args = listOf(Arg("direction", words, required = true, choices = listOf("backward", "forward")))) { moveTab(if (it?.str("direction") == "backward") -1 else 1) }
            add("client.tab.close", "Close Tab", "Tab", "window", inTerminal, run = at { closeTab(it.hub, it.session, it.tab) })
            add("client.tab.close_others", "Close Other Tabs", "Tab", "only keep", { inTerminal() && manyTabs() }, run = at { p ->
                attempt {
                    val others = p.session.tabs.filter { it.id != p.tab.id }
                    others.forEach { t -> p.hub.closeTab(p.session.id, t.id); t.panes.forEach { graph.closeTerminal(p.hub.host.id, it.blockId) } }
                    if (others.isNotEmpty()) offerUndo(p.hub, "Other tabs", others.size)
                }
            })

            add("client.pane.arrange", "Arrange Panes…", "Pane", "layout map move resize drag split window", inTerminal) { arranging = true }
            add("pane.split.right", "Split Pane Right", "Pane", "horizontal divide new", inTerminal) { split(Side.Right) }
            add("pane.split.down", "Split Pane Down", "Pane", "vertical divide new below", inTerminal) { split(Side.Down) }
            add("pane.split.left", "Split Pane Left", "Pane", "divide new", inTerminal) { split(Side.Left) }
            add("pane.split.up", "Split Pane Up", "Pane", "divide new above", inTerminal) { split(Side.Up) }
            add("pane.split.auto", "Split Pane Best Fit", "Pane", "automatic divide new", inTerminal) { splitBestFit() }
            add("pane.split", "Split Pane", "Pane", enabled = inTerminal, hidden = true, args = listOf(Arg("direction", words, required = true, choices = sides + "auto"))) { a -> Side.of(a?.str("direction"))?.let(::split) ?: splitBestFit() }
            add("pane.new_floating", "New Floating Pane", "Pane", "overlay popup scratchpad window", inTerminal) { floating() }
            add("pane.float", "Float or Dock Pane", "Pane", "layer detach tile", { inTerminal() && inSplit() }, run = at(::float))
            add("pane.minimize_floating", "Minimize Floating Window", "Pane", "hide stash", { place()?.pane?.floating == true }, run = at { p -> attempt { p.hub.minimize(p.session.id, p.pane.layerId, !p.pane.minimized) } })
            add("pane.minimize_all_floating", "Minimize All Floating Windows", "Pane", "hide stash", { place()?.tab?.panes?.any { it.floating && !it.minimized } == true }, run = at { p ->
                attempt { p.tab.panes.filter { it.floating && !it.minimized }.map { it.layerId }.distinct().forEach { p.hub.minimize(p.session.id, it, true) } }
            })
            add("pane.zoom", "Zoom Pane", "Pane", "maximize fill restore", { inTerminal() && inSplit() }, run = at(::toggleZoom))
            add("pane.balance", "Balance Splits", "Pane", "equalize evenly", { inTerminal() && inSplit() }, run = at(::balance))
            add("pane.focus_next", "Focus Next Pane", "Pane", "forward", inTerminal) { step(1) }
            add("pane.focus_previous", "Focus Previous Pane", "Pane", "back", inTerminal) { step(-1) }
            for (d in Side.entries) {
                val id = d.name.lowercase()
                add("pane.focus.$id", "Focus Pane ${d.name}", "Pane", "navigate", { inTerminal() && inSplit() }) { focusSide(d) }
                add("pane.move.$id", "Move Pane ${d.name}", "Pane", "swap rearrange", { inTerminal() && inSplit() }) { swapSide(d) }
            }
            add("pane.resize", "Resize Pane", "Pane", enabled = { inTerminal() && inSplit() }, hidden = true, repeats = true, args = listOf(Arg("direction", words, required = true, choices = sides), Arg("amount", Arg.Type.Number, about = "How far to move the divider, as a percentage of the split it divides. The default is 5."))) { a ->
                val amount = a?.get("amount")?.double()?.toFloat() ?: 5f
                if (!amount.isFinite() || amount <= 0) throw Refusal("The resize amount must be greater than zero.")
                Side.of(a?.str("direction"))?.let { resizeSide(it, amount) }
            }
            add("pane.move_to_new_tab", "Move Pane to New Tab", "Pane", "detach break out", { inTerminal() && inSplit() }, run = at(::breakOut))
            add("pane.move_to_tab", "Move Pane to Tab…", "Pane", "send join", { inTerminal() && manyTabs() }) { palette = PalettePage.MoveToTab }
            add("pane.rename", "Rename Pane…", "Pane", "label title", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Pane, it.session.id, it.pane.blockId, it.pane.label) })
            add("client.pane.details", "Pane Details…", "Pane", "program resume records activity subagents status size process directory", inTerminal) {
                details = current as? Screen.Terminal
            }
            add("client.agent.model", "Model and Effort…", "Pane", "agent codex claude reasoning thinking switch opus sonnet gpt", {
                inTerminal() && place()?.let { AgentMenus.offered(it.hub.state.value.blocks[it.pane.blockId]) } == true
            }) { agentMenu = current as? Screen.Terminal }
            add("client.pane.keep_size", "Keep Pane Size with Keyboard", "Pane", "resize shrink grid rows stable shift soft", inTerminal, run = at { p ->
                val on = !graph.settings.value.isSteady(p.hub.host.id, p.pane.blockId)
                keepSize(p.hub, p.pane.blockId, on)
                toast(if (on) "This pane keeps its size" else "This pane shrinks for the keyboard")
            })
            add("client.following.resume", "Resume Following", "Go to", "computer focus watch", { following.paused && current is Screen.Terminal }) { resumeFollowing() }
            add("pane.handoff", "Hand Off to Another Device…", "Pane", "mac move send", inTerminal) { handoff = current as? Screen.Terminal }
            add("pane.copy_id", "Copy Block ID", "Pane", "identifier target agent", inTerminal, run = at { copy(it.pane.blockId) })
            add("pane.close", "Close Pane", "Pane", "kill", inTerminal, run = at { closePane(it.hub, it.session.id, it.pane.blockId) })
            add("client.close", "Close", "Pane", enabled = inTerminal, hidden = true, run = at { closePane(it.hub, it.session.id, it.pane.blockId) })
            add("pane.close_others", "Close Other Panes", "Pane", "only keep", { inTerminal() && inSplit() }, run = at { p ->
                attempt {
                    val others = p.tab.panes.filter { it.blockId != p.pane.blockId }
                    others.forEach { p.hub.closePane(p.session.id, it.blockId); graph.closeTerminal(p.hub.host.id, it.blockId) }
                    if (others.isNotEmpty()) offerUndo(p.hub, "Other panes", others.size)
                }
            })

            add("client.find.open", "Find…", "Terminal", "search text scrollback history", inTerminal) { terminal?.find() }
            add("client.find.next", "Find Next", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.findStep(true) }
            add("client.find.previous", "Find Previous", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.findStep(false) }
            add("client.composer.open", "Compose Input…", "Terminal", "prompt write attach photo image file upload", shell, args = listOf(Arg("text", words, about = "What to start the message with."))) { a -> terminal?.openComposer(a?.str("text").orEmpty()) }
            add("pane.insert_photo", "Insert Photo…", "Terminal", "image picture upload send library", shell) { picking = Pick.Photos }
            add("pane.insert_file", "Insert File…", "Terminal", "upload send document", shell) { picking = Pick.Files }
            add("pane.go_to_directory", "Go to Directory…", "Terminal", "folder path cd new tab", shell) { palette = PalettePage.Folder(insert = false) }
            add("client.block.shortcuts", "Block Shortcuts…", "Terminal", "viewer browser files wrap hidden filter", {
                place()?.pane?.flavor in setOf(dev.rexile.core.BROWSER_FLAVOR, dev.rexile.core.VIEWER_FLAVOR)
            }) { palette = PalettePage.BlockActions }
            add("client.files.browse", "Browse Remote Files…", "Terminal", "download save share path folder symlink hidden", shell) {
                palette = PalettePage.Folder(insert = true, browse = true)
            }
            add("pane.insert_path", "Insert Path…", "Terminal", "file folder type browse", shell) { palette = PalettePage.Folder(insert = true) }
            add("pane.paste", "Paste", "Terminal", "clipboard insert", inTerminal) { terminal?.paste() }
            add("pane.copy", "Copy", "Terminal", "selection clipboard", { inTerminal() && terminal?.hasSelection == true }) { terminal?.copy() }
            add("pane.select_all", "Select All", "Terminal", "copy scrollback", inTerminal) { terminal?.selectAll() }
            add("client.prompt.previous", "Jump to Previous Prompt", "Terminal", "scroll command history up", inTerminal, repeats = true) { terminal?.scroll(ScrollTo.Prompts(-1)) }
            add("client.prompt.next", "Jump to Next Prompt", "Terminal", "scroll command history down", inTerminal, repeats = true) { terminal?.scroll(ScrollTo.Prompts(1)) }
            add("client.scroll.top", "Scroll to Top", "Terminal", "start oldest", inTerminal) { terminal?.scroll(ScrollTo.Start) }
            add("client.scroll.bottom", "Scroll to Bottom", "Terminal", "end latest newest", inTerminal) { terminal?.scroll(ScrollTo.End) }
            add("client.scroll.page_up", "Scroll Page Up", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.scroll(ScrollTo.Pages(-1f)) }
            add("client.scroll.page_down", "Scroll Page Down", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.scroll(ScrollTo.Pages(1f)) }
            add("client.scroll.lines", "Scroll by Lines", "Terminal", enabled = inTerminal, hidden = true, repeats = true, args = listOf(Arg("count", Arg.Type.Whole, required = true, about = "How many rows to scroll. Negative scrolls back through the scrollback."))) { a -> terminal?.scroll(ScrollTo.Lines(a?.int("count") ?: 0)) }
            add("client.scroll.pages", "Scroll by Pages", "Terminal", enabled = inTerminal, hidden = true, repeats = true, args = listOf(Arg("count", Arg.Type.Number, required = true, about = "How many pages to scroll, where 0.5 is half a page. Negative scrolls back through the scrollback."))) { a -> terminal?.scroll(ScrollTo.Pages(a?.get("count")?.double()?.toFloat() ?: 0f)) }
            add("pane.send_key", "Send Key", "Terminal", enabled = inTerminal, hidden = true, repeats = true, args = listOf(Arg("key", words, required = true, about = "The key to send, written the way a key binding is, such as ctrl+u."))) { a ->
                val key = a?.str("key").orEmpty()
                terminal?.key(KeyInput.parse(key) ?: throw Refusal("“$key” isn’t a key Rexile knows."))
            }
            add("terminal.send", "Send Text", "Terminal", enabled = inTerminal, hidden = true, args = listOf(Arg("text", words, required = true))) { a -> terminal?.send(a?.str("text").orEmpty()) }
            add("$TERMINAL.clear", "Clear Terminal", "Terminal", "scrollback erase", shell, run = at { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "clear") } })
            add("$TERMINAL.reset", "Reset Terminal", "Terminal", "", shell, run = at { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "reset") } })
            add("client.keyboard.show", "Show Keyboard", "Terminal", "type input", inTerminal) { terminal?.showKeyboard() }
            add("client.keyboard.hide", "Hide Keyboard", "Terminal", "dismiss", inTerminal) { terminal?.hideKeyboard() }
            add("client.key_bar.show", "Show Key Bar", "Terminal", "hardware keyboard touch keys", { inTerminal() && keyBarSpare && !keyBarAsked }) { keyBarAsked = true }
            add("client.key_bar.hide", "Hide Key Bar", "Terminal", "hardware keyboard touch keys", { inTerminal() && keyBarSpare && keyBarAsked }) { keyBarAsked = false }

            add("session.new", "New Session…", "Session", "create start", args = listOf(Arg("label", words), Arg("command", words, about = "What to run in it."))) { a -> anyHub()?.let { h -> if (a != null) createSession(h, a.str("label").orEmpty(), a.str("command")) else newSessionOn = h } }
            add("session.next", "Next Session", "Session", "cycle", inTerminal) { stepSession(1) }
            add("session.previous", "Previous Session", "Session", "cycle", inTerminal) { stepSession(-1) }
            add(
                "session.select", "Go to Session", "Session", hidden = true,
                args = listOf(Arg("session_id", words, required = true), Arg("window_id", words, about = "A window in the session to show."), Arg("block_id", words, about = "A block in the session to show.")),
            ) { a ->
                val session = a?.str("session_id") ?: return@add
                val window = a.str("window_id")
                val block = a.str("block_id")
                val hubs = acting?.first?.let { listOf(it) } ?: graph.hubs.value
                for (hub in hubs) {
                    val view = hub.state.value.views[session] ?: continue
                    val tab = when {
                        window != null -> view.tabs.firstOrNull { it.id == window }
                        block != null -> view.tabs.firstOrNull { t -> t.panes.any { it.blockId == block } }
                        else -> view.tabs.firstOrNull { it.id == view.activeTab } ?: view.tabs.firstOrNull()
                    } ?: continue
                    val pane = if (block != null) tab.panes.firstOrNull { it.blockId == block } else tab.primary
                    if (pane != null) {
                        open(hub, session, pane.blockId)
                        return@add
                    }
                }
                throw Refusal("That session or pane is no longer available.")
            }
            add("session.rename", "Rename Session…", "Session", "label", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Session, it.session.id, it.session.id, it.session.label) })
            add("session.copy_link", "Copy Tab Link", "Session", "url share session", inTerminal, run = at { copy(sessionLink(it)) })
            add("session.close", "Close Session", "Session", "kill destroy", inTerminal, run = at { if (acting != null) closeSession(it.hub, it.session) else confirmClose(it.hub, it.session) })
            add("session.undo_close", "Undo Close", "Session", "reopen restore", { undoable != null }) { undo() }
            add("session.refresh", "Reconnect", "Session", "reload sync retry") { graph.hubs.value.filter { it.host.enabled }.forEach { it.restart() } }

            add("client.sidebar.toggle", "Toggle Sidebar", "View", "hide show sessions list") { set { it.copy(sidebar = !it.sidebar) } }
            add("client.sidebar.activity.toggle", "Toggle Activity", "View", "status working done") { set { it.copy(activityView = !it.activityView) } }
            add("client.sidebar.filter.focus", "Filter Tabs", "View", "search sessions") { home(); filterAsked++ }
            add("client.font.increase", "Increase Font Size", "View", "bigger zoom", repeats = true) { fontBy(1f) }
            add("client.font.decrease", "Decrease Font Size", "View", "smaller zoom", repeats = true) { fontBy(-1f) }
            add("client.font.reset", "Reset Font Size", "View", "default") { set { it.copy(fontSize = Settings().fontSize) } }
            add("client.theme.change", "Change Theme…", "View", "color palette appearance", args = listOf(Arg("name", words, about = "Theme name to fuzzy-match. Omit to open the theme picker."))) { a ->
                val t = a?.str("name")?.let { q -> graph.themes().map { it to fuzzy(q, it.name) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first }
                if (t != null) set { it.withTheme(t).copy(colorScheme = if (t.isDark == graph.isDark(it)) it.colorScheme else if (t.isDark) ColorSchemePref.Dark else ColorSchemePref.Light) } else palette = PalettePage.Themes
            }
            add("client.appearance.switch_mode", "Switch Light or Dark", "View", "appearance mode", args = listOf(Arg("mode", words, choices = listOf("light", "dark", "toggle")))) { a ->
                val dark = when (a?.str("mode")) { "dark" -> true; "light" -> false; else -> !graph.isDark() }
                set { it.copy(colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) }
            }

            add("client.host.add", "Connect to a Host…", "Host", "pair qr server add remote") { pairing = true }
            add("client.host.remove", "Remove Host…", "Host", "delete forget server", { graph.hubs.value.isNotEmpty() }) { palette = PalettePage.RemoveHost }
            add("client.ports.list", "Listening Ports…", "Terminal", "localhost web open tunnel development server", shell) { palette = PalettePage.Ports }
            add("client.host.forward_port", "Forward Port…", "Host", "tunnel localhost", { anyHub() != null }) {
                val hub = anyHub() ?: return@add
                ask = TextAsk("Forward a port of ${hub.host.name}", "3000", "Forward", number = true) { v ->
                    val port = v.toIntOrNull()?.takeIf { it in 1..65535 }
                    if (port == null) say("A port is a number from 1 to 65535.") else forward(hub, port)
                }
            }
            add("client.host.close_port_forward", "Close Port Forward…", "Host", "tunnel localhost stop", { graph.forwards().isNotEmpty() }) { palette = PalettePage.Forwards }
            add("client.settings", "Settings…", "App", "preferences options") { push(Screen.Settings()) }
            add("client.settings.keyboard", "Keyboard Settings…", "App", "key bar") { push(Screen.Settings("keyboard")) }
            add("client.settings.shortcuts", "Keyboard Shortcuts", "App", "keys bindings help cheat sheet") { push(Screen.Settings("shortcuts")) }
            add("client.version.copy", "Copy Version Info", "App", "about build") {
                val servers = graph.hubs.value.mapNotNull { h -> h.state.value.serverVersion?.let { "Rex $it on ${h.host.name}" } }
                copy((listOf("Rexile ${dev.rexile.BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}") + servers).joinToString("\n"))
            }
            add("client.debug.copy", "Copy Debug Info", "App", "report diagnostics troubleshoot support bug") { copy(debugInfo()) }
            add("client.diagnostics", "Rex Diagnostics", "App", "logs debug network troubleshoot connection") { push(Screen.Settings("diagnostics")) }
            add("client.agents.setup", "Install Rex for Agents", "App", "skill hooks claude code codex cursor gemini", { anyHub() != null }) { anyHub()?.let { runInTab(it, "rex skill setup") } }
            add("client.config.copy_path", "Copy Config File Path", "App", "init.lua lua settings shortcuts location where", { anyHub()?.keymap?.value?.path != null }) { anyHub()?.keymap?.value?.path?.let { copy(it) } }
            // What "rex open" on the server asks an app to do. The address belongs to the server that asked.
            add("client.url.open", "Open URL", "App", hidden = true, args = listOf(Arg("url", words, required = true, about = "The URL to open, with its scheme, such as https://example.com."))) { a ->
                val hub = anyHub() ?: return@add
                val from = acting?.second
                a?.str("url")?.let { openLink(hub, it, from?.sessionId ?: place()?.session?.id, from?.blockId ?: place()?.pane?.blockId) }
            }
            addAll(SettingActions({ graph.settings.value }, ::set, { dark -> graph.themes().filter { it.isDark == dark }.map { it.name } }, { dev.rexile.term.Fonts.names(graph.store.fontDir) }).all)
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
        val problem = a.problem(p.args)
        if (problem != null) {
            hub.reply(p.callId, errorCode = "refused", message = problem)
            return
        }
        // Only what acts on a pane needs it on screen. A link, a setting or a theme leaves the screen alone.
        if (a.category in placed || a.name in sessionTargets) {
            val st = hub.state.value
            val here = place()?.takeIf { it.hub === hub }
            val block = p.blockId ?: here?.takeIf { p.sessionId == null || it.session.id == p.sessionId }?.pane?.blockId
                ?: p.sessionId?.let { id -> st.views[id]?.currentTab?.primary?.blockId }
            if (block == null || (p.sessionId != null && st.findBlock(block)?.first?.id != p.sessionId)) {
                hub.reply(p.callId, errorCode = "refused", message = "No matching pane on this server.")
                return
            }
            if (block != here?.pane?.blockId) {
                val found = st.findBlock(block)
                if (found == null) {
                    hub.reply(p.callId, errorCode = "refused", message = "That pane isn’t open on this server.")
                    return
                }
                open(hub, found.first.id, block)
            }
        }
        // Opening a different pane schedules a Compose pass. Its predecessor can still own
        // the view for a few frames, so wait for the exact target before sending input.
        if (a.category == "Terminal" && terminal?.target != current) {
            val target = current
            scope.launch {
                val ready = withTimeoutOrNull(3_000) {
                    androidx.compose.runtime.snapshotFlow { current != target || terminal?.target == target }.first { it }
                }
                if (ready == true && current == target && graph.activeWindow.value === this@Controller && graph.settings.value.remoteControl) {
                    executeRemote(hub, p, a)
                } else hub.reply(p.callId, errorCode = "refused", message = "The requested terminal isn’t active.")
            }
            return
        }
        executeRemote(hub, p, a)
    }

    private fun executeRemote(hub: HostHub, p: HubSignal.Perform, a: Action) {
        acting = hub to p
        try {
            if (!a.enabled()) throw Refusal("${a.title.trimEnd('…')} isn’t available on the screen that’s showing.")
            a.run(p.args)
            hub.reply(p.callId)
            toast("${p.requester}: ${a.title.trimEnd('…')}")
        } catch (e: Refusal) {
            hub.reply(p.callId, errorCode = "refused", message = e.message)
        } finally {
            acting = null
        }
    }

    companion object {
        private const val UNDO_MS = 58_000L

        /** Groups of actions that work on the pane, tab or session on screen. */
        private val sessionTargets = setOf("session.rename", "session.copy_link", "session.close", "session.next", "session.previous")
        private val placed = setOf("Pane", "Tab", "Terminal")
    }
}
