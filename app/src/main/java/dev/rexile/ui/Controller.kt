package dev.rexile.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.*
import dev.rexile.Graph
import dev.rexile.core.*
import dev.rexile.core.ServerOs
import dev.rexile.data.CloseLastTab
import dev.rexile.data.Settings
import dev.rexile.net.RexLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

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
    internal var transferJob by unfinished::transferJob
    internal var photoAsk by unfinished::photoAsk

    fun cancelTransfer() { transferJob?.cancel() }

    internal suspend fun transferring(label: String, run: suspend ((Float) -> Unit) -> Unit) {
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
    internal val canGoBack get() = visit > 0
    internal val canGoForward get() = visit < visited.lastIndex

    /** The panes that someone was in, the last one first. */
    val recent: List<Screen.Terminal> get() = visited.asReversed().distinctBy { it.hostId to it.blockId }

    private fun remember(t: Screen.Terminal) {
        if (visited.getOrNull(visit) == t) return
        while (visited.lastIndex > visit) visited.removeAt(visited.lastIndex)
        visited += t
        if (visited.size > 50) visited.removeAt(0)
        visit = visited.lastIndex
    }

    internal fun travel(by: Int) {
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
            if (e.stops) throw e
            snackbar.showSnackbar("The server took too long to answer.")
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "That didn’t work. Try again.")
        }
    }

    fun say(message: String) = scope.launch { snackbar.showSnackbar(message) }

    // ---- Where we are ----

    data class Place(val hub: HostHub, val session: SessionView, val tab: Tab, val pane: Pane)

    fun place(): Place? {
        val t = current as? Screen.Terminal ?: return null
        val hub = graph.hub(t.hostId) ?: return null
        val (s, tab, pane) = hub.state.value.findBlock(t.blockId) ?: return null
        return Place(hub, s, tab, pane)
    }

    /** The request from another device that's being carried out, if there is one. */
    internal var acting: Pair<HostHub, HubSignal.Perform>? = null
        private set

    internal fun anyHub(): HostHub? = acting?.first ?: place()?.hub ?: (current as? Screen.Overview)?.let { graph.hub(it.hostId) }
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
    internal fun splitBestFit() = place()?.let { split(if (it.pane.rect.w >= it.pane.rect.h * 0.75f) Side.Right else Side.Down) }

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

    internal fun focusSide(side: Side) {
        val p = place() ?: return
        val n = Layouts.neighbour(p.tab.panes, p.pane, side) ?: return
        switchTo(n.blockId, towards = if (side.before) -1 else 1)
        attempt { p.hub.focusBlock(p.session.id, n.blockId) }
    }

    internal fun swapSide(side: Side) {
        val p = place() ?: return
        val n = Layouts.neighbour(p.tab.panes, p.pane, side) ?: return
        attempt { p.hub.swap(p.session.id, p.pane.blockId, n.blockId) }
    }

    internal fun resizeSide(side: Side, percent: Float) {
        val p = place() ?: return
        p.tab.layout?.let { Layouts.resize(it, p.pane.blockId, side, percent / 100f) }?.let { p.hub.resizePane(p.session.id, it) }
    }

    fun breakOut(p: Place) = attempt { p.hub.breakOut(p.session.id, p.pane.blockId) }

    internal fun showTab(p: Place, tab: Tab?, towards: Int) {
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

    internal fun moveTab(by: Int) {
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

    internal suspend fun await(hub: HostHub, blockId: String) {
        withTimeoutOrNull(4_000) { hub.state.first { it.findBlock(blockId) != null } }
    }

    internal fun offerUndo(hub: HostHub, what: String, count: Int = 1) {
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
    val actions: List<Action> by lazy { catalog() }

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
