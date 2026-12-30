package dev.rexile

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import dev.rexile.core.*
import dev.rexile.data.AppStore
import dev.rexile.data.BoldBrightPref
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.net.Address
import dev.rexile.net.LocalNetwork
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.net.Updates
import dev.rexile.term.Fonts
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import dev.rexile.ui.Answers
import dev.rexile.ui.Shortcuts
import dev.rexile.ui.Unfinished
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import dev.rexile.ui.Controller
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.put

class RexApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        graph.trimIdle()
        if (level != TRIM_MEMORY_UI_HIDDEN) Fonts.trim()
    }

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
        graph.begin()
    }
}

val Context.graph: Graph get() = (applicationContext as RexApp).graph

data class PendingPrompt(val hub: HostHub, val request: HubSignal.Prompt)

/** The app's long-lived objects, and the rules for when to be connected. */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class Graph(private val app: Application) {
    private val errors = CoroutineExceptionHandler { _, e -> android.util.Log.w("Rexile", "Background task failed", e) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + errors)
    val store = AppStore(app)
    val sshPrompts = SshPrompts { foreground.value }
    val tailscale = Tailscale(app)
    internal val localNetwork = LocalNetwork(app)
    private val router = Router(store, tailscale, sshPrompts, localNetwork)

    /** Tests put one here that asks a server of theirs. */
    internal var updates = Updates(scope)
    private val alerts = lazy { Notifier(app) }
    val notifier by alerts

    private val hubList = MutableStateFlow<List<HostHub>>(emptyList())
    val hubs: StateFlow<List<HostHub>> = hubList
    val prompts = MutableStateFlow<List<PendingPrompt>>(emptyList())

    /** The only window allowed to answer requests, even with two visible tasks. */
    val activeWindow = MutableStateFlow<Controller?>(null)

    private val unfinished = HashMap<String, Unfinished>()

    /** What the window named [id] was in the middle of, for an activity that takes the place of another. */
    fun unfinished(id: String) = unfinished.getOrPut(id) { Unfinished(scope) }
    fun closeWindow(id: String) { unfinished.remove(id)?.scope?.cancel() }

    private var clipboardRead: Job? = null

    /** Every window advertises the same action schemas. Only keymap negotiation needs the JSON. */
    @Volatile private var offer: Lazy<kotlinx.serialization.json.JsonObject>? = null

    fun prepareShortcuts(window: Controller) {
        if (offer != null) return
        // A fresh install needs neither a keymap nor the full list of window actions.
        window.scope.launch {
            store.hosts.flow.first { hosts -> hosts.any { it.enabled } }
            if (offer != null) return@launch
            val schemas = lazy { Shortcuts.offer(window.actions) }
            offer = schemas
            // Keymap negotiation can use the same value even if the host connects very quickly.
            scope.launch(Dispatchers.Default) { schemas.value }
        }
    }

    val foreground = MutableStateFlow(false)

    /** Whether the phone has any network at all, so that an outage isn't blamed on a server. */
    val network = MutableStateFlow(true)
    private var stopper: Job? = null
    private val watchers = HashMap<String, Job>()

    /** Follows the system's light or dark mode, which the activity reports. */
    val systemDark = MutableStateFlow(false)

    val settings: StateFlow<Settings> = store.settings.flow

    /** The terminal on screen when the app last ran: host, session and block. */
    private val memory = app.getSharedPreferences("place", Context.MODE_PRIVATE)
    var lastPlace: Triple<String, String, String>?
        get() = memory.getString("terminal", null)?.split('\n')?.takeIf { it.size == 3 }?.let { Triple(it[0], it[1], it[2]) }
        set(v) = memory.edit().putString("terminal", v?.toList()?.joinToString("\n")).apply()

    fun hub(id: String?): HostHub? = hubList.value.firstOrNull { it.host.id == id }

    fun isDark(s: Settings = settings.value): Boolean = when (s.colorScheme) {
        ColorSchemePref.Auto -> systemDark.value
        ColorSchemePref.Light -> false
        ColorSchemePref.Dark -> true
    }

    /** Everything there is to choose from. Reads the whole collection, so not for the way to the first frame. */
    fun themes(): List<TermTheme> {
        val own = store.themes.value
        val names = own.map { it.name }.toSet()
        return own + Themes.builtIn + Themes.library.filter { it.name !in names }
    }

    fun theme(s: Settings = settings.value): TermTheme {
        val dark = isDark(s)
        val name = if (dark) s.darkTheme else s.lightTheme
        return store.themes.value.firstOrNull { it.name == name } ?: Themes.find(name) ?: Themes.builtIn[if (dark) 0 else 1]
    }

    /** Starts the background work. The constructor can't, because these run at once and need every field. */
    fun begin() {
        // Register channels off the UI thread. Lazy initialization also covers an early service start.
        scope.launch(Dispatchers.IO) { notifier }
        scope.launch(Dispatchers.IO) {
            // Only sweep files from a previous process, never an active transfer or draft.
            val started = System.currentTimeMillis()
            delay(5_000)
            trimTransferCache(app.cacheDir, started)
        }
        if (lastPlace != null) scope.launch(Dispatchers.Default) { runCatching { NativeTerminal().free() } }
        scope.launch { store.hosts.flow.collect(::syncHosts) }
        scope.launch {
            store.settings.flow.map { it.tailscaleEnabled }.distinctUntilChanged().collect { ts ->
                if (ts && foreground.value) tailscale.start(settings.value) else if (!ts) tailscale.stop()
            }
        }
        scope.launch {
            // Typed a letter at a time, so wait for the end of the name.
            store.settings.flow.map { it.deviceLabel }.distinctUntilChanged().drop(1).debounce(900).collect { hubList.value.forEach { h -> h.setClientLabel(clientInfo().label) } }
        }
        scope.launch {
            // A tailnet that just came up can make waiting hosts reachable.
            tailscale.state.map { it.connected }.distinctUntilChanged().collect { if (it) nudge() }
        }
    }

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var networkWatcher: ConnectivityManager.NetworkCallback? = null

    /** What the histories of the hosts were told last. Android repeats itself each time that the app starts to watch. */
    private var toldNetwork: Pair<Network?, PhoneNetwork?>? = null

    @Synchronized private fun tellNetwork(network: Network?, now: PhoneNetwork?) {
        if (toldNetwork == network to now) return
        toldNetwork = network to now
        hubList.value.forEach { if (it.host.enabled) it.history.network(now) }
    }

    private fun NetworkCapabilities.kind() = PhoneNetwork(
        when {
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Carrier.Wifi
            hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Carrier.Mobile
            hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Carrier.Ethernet
            else -> Carrier.Other
        },
        vpn = hasTransport(NetworkCapabilities.TRANSPORT_VPN),
    )

    private fun watchNetwork() {
        if (networkWatcher != null) return
        network.value = connectivity.activeNetwork != null
        if (!network.value) tellNetwork(null, null)
        networkWatcher = object : ConnectivityManager.NetworkCallback() {
            private var validated = false
            private var addresses: Any? = null

            override fun onAvailable(network: Network) {
                this@Graph.network.value = true
                validated = false
                addresses = null
                changed()
            }

            override fun onLost(network: Network) {
                this@Graph.network.value = false
                tellNetwork(null, null)
            }

            // A network can be there for a while before it leads anywhere, as behind a sign-in page.
            override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) {
                tellNetwork(network, c.kind())
                val now = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (now && !validated) scope.launch { nudge() }
                validated = now
            }

            override fun onLinkPropertiesChanged(network: Network, p: LinkProperties) {
                val now = p.interfaceName to p.linkAddresses.toSet()
                if (addresses != null && addresses != now) changed()
                addresses = now
            }

            /** Connections made over the last network may be dead without knowing it. */
            private fun changed() {
                scope.launch {
                    tailscale.networkChanged()
                    hubList.value.forEach { it.checkUp() }
                }
            }
        }.also { connectivity.registerDefaultNetworkCallback(it) }
    }

    /** Checks on every connection while Android lets the app run for a few seconds. */
    suspend fun checkUp() = kotlinx.coroutines.coroutineScope {
        hubList.value.forEach { if (it.host.enabled) launch { it.checkUpAndWait() } }
    }

    /**
     * Runs [work] with a connection to a host, for an alert that's answered after the app was put away or ended. Null when
     * there's none within [patience]. A connection made for this ends with it, unless it's to be kept anyway.
     */
    suspend fun <T> reach(hostId: String, patience: Long, work: suspend (HostHub) -> T): T? {
        val hub = hub(hostId)?.takeIf { it.host.enabled } ?: return null
        val opened = hub.state.value.link == LinkState.Off
        var kept = false
        if (opened) {
            // Android ended the app with the service in it. Tapping an alert is one of the few moments when it can come back.
            kept = !foreground.value && settings.value.keepConnected && ConnectionService.start(app)
            watchNetwork()
            if (settings.value.tailscaleEnabled) tailscale.start(settings.value)
            (if (kept) hubList.value.filter { it.host.enabled } else listOf(hub)).forEach {
                it.background = !foreground.value
                it.start()
            }
        } else hub.nudge()
        try {
            withTimeoutOrNull(patience) { hub.state.first { it.link == LinkState.Online } } ?: return null
            return work(hub)
        } finally {
            if (opened && !kept && !ConnectionService.running) disconnectAll()
        }
    }

    private fun nudge() = hubList.value.forEach { if (it.state.value.link != LinkState.Online) it.nudge() }

    /** Tries one address of a host that's still being edited, and leaves nothing behind on the server. */
    suspend fun probe(host: dev.rexile.data.Host, address: String): Probe = withContext(Dispatchers.IO) {
        probe(router, host, address, clientInfo())
    }

    private fun clientInfo() = ClientInfo(
        "Rexile", BuildConfig.VERSION_NAME, settings.value.deviceLabel.ifBlank { Build.MODEL ?: "Android" },
    )

    /** The host that Rex's theme last came from. */
    private var themeSource: String? = null
    private val themeSync = kotlinx.coroutines.sync.Mutex()

    /** With several hosts, the first in the list that knows a computer's theme decides. */
    private fun followsRex(hub: HostHub): Boolean {
        if (!settings.value.followRex || hub.background) return false
        val hosts = store.hosts.value.filter { it.enabled }.map { it.id }
        val mine = hosts.indexOf(hub.host.id)
        val source = hosts.indexOf(themeSource)
        return mine >= 0 && (source < 0 || mine <= source || hub(themeSource)?.state?.value?.link != LinkState.Online)
    }

    /** Terminals wait for this as they open, so only the first theme from a computer takes their time. */
    private suspend fun importTheme(hub: HostHub) {
        if (!followsRex(hub)) return
        if (settings.value.rexScheme.isEmpty()) syncTheme(hub) else scope.launch { runCatching { syncTheme(hub) } }
    }

    /** Takes the theme of Rex on a computer. The server only knows it as the colors of the terminals that the computer shows. */
    private suspend fun syncTheme(hub: HostHub): Boolean = themeSync.withLock {
        if (!followsRex(hub)) return false
        // The client list and layouts are independent. Start both on the initial connection.
        val clients = hub.clients()
        hub.awaitViews()
        val panes = hub.state.value.sessions.flatMap { session ->
            session.tabs.flatMap { it.panes }.filter { it.isTerminal }.map { session.id to it }
        }
        val computers = clients.filter { it.kind == "app" && it.app != "Rexile" && it.platform !in setOf("ios", "android") && it.id != hub.clientId }.associateBy { it.id }
        for ((sid, pane) in panes.filter { it.second.owner in computers }.take(3)) {
            val colors = try {
                hub.readTheme(sid, pane.blockId, pane.owner)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (colors != null) return useRexTheme(hub, colors, computers.getValue(pane.owner!!).name)
        }
        // With Rex closed, a terminal keeps the last colors it had. Later on, they might as well be this phone's.
        if (settings.value.rexScheme.isNotEmpty()) return false
        val (sid, pane) = panes.firstOrNull { it.second.owner == null } ?: return false
        val colors = hub.readTheme(sid, pane.blockId) ?: return false
        if (Themes.builtIn.any { it.looksLike(colors) }) return false
        useRexTheme(hub, colors, hub.host.name)
    }

    private suspend fun useRexTheme(hub: HostHub, colors: TermTheme, from: String): Boolean {
        val known = kotlinx.coroutines.withContext(Dispatchers.Default) { Themes.recognize(colors, (Themes.builtIn + Themes.library).asSequence()) }
        return kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            if (!followsRex(hub)) return@withContext false
            themeSource = hub.host.id
            val theme = known?.takeIf { !it.custom } ?: store.themes.value.firstOrNull { it.looksLike(colors) && it.cursor == colors.cursor } ?: run {
                // One for each mode, replaced as the computer changes, so that they don't pile up.
                val old = store.themes.value.firstOrNull { it.fromRex && it.isDark == colors.isDark }
                val base = known?.name ?: "Rex · $from"
                val taken = (themes() - setOfNotNull(old)).map { it.name }.toSet()
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in taken }
                (known ?: colors).copy(name = name, fromRex = true).also { new -> store.themes.update { l -> (if (old == null) l else l - old) + new } }
            }
            store.updateSettings { s ->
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
    suspend fun syncThemes(): Boolean {
        val order = store.hosts.value.map { it.id }
        return hubList.value.filter { it.host.enabled && it.state.value.link == LinkState.Online }.sortedBy { order.indexOf(it.host.id) }.any { runCatching { syncTheme(it) }.getOrDefault(false) }
    }

    /** Turns following Rex on, and takes its light or dark mode too. */
    suspend fun followRex(): Boolean {
        themeSource = null
        store.updateSettings { it.copy(followRex = true, rexScheme = "") }
        return syncThemes()
    }

    private fun syncHosts(list: List<dev.rexile.data.Host>) {
        val old = hubList.value.associateBy { it.host.id }
        if (old.isEmpty() && list.isNotEmpty()) {
            scope.launch(Dispatchers.IO) { Fonts.load(app, store.fontDir, settings.value.font) }
        }
        val next = list.map { h ->
            old[h.id]?.also { it.configure(h) } ?: HostHub(
                h, router, ::clientInfo, CoroutineScope(scope.coroutineContext + Dispatchers.Default + SupervisorJob(scope.coroutineContext[Job])), { offer?.value }, ::importTheme, { network.value },
            ).also { hub ->
                if (ConnectionService.running && !foreground.value) hub.background = true
                watch(hub)
            }
        }
        old.values.filter { o -> list.none { it.id == o.host.id } }.forEach {
            closeTerminals(it)
            it.stop(clean = true)
            notifier.forget(it.host.id)
            watchers.remove(it.host.id)?.cancel()
        }
        hubList.value = next
        val run = foreground.value || ConnectionService.running
        next.forEach { if (!it.host.enabled) it.stop(clean = true) else if (run) it.start() }
        syncForwards()
    }

    private var visibleActivities = 0

    fun enterForeground() {
        if (++visibleActivities != 1) return
        expireForwards()
        watchNetwork()
        open.values.forEach { if (it.holders > 0) it.stream(true) }
        foreground.value = true
        hubList.value.forEach { it.background = false }
        stopper?.cancel()
        scope.launch {
            if (settings.value.tailscaleEnabled) tailscale.start(settings.value)
            hubList.value.filter { it.host.enabled }.forEach { it.start() }
        }
        // A connection that lasted since the last time doesn't bring the theme along.
        if (settings.value.rexScheme.isNotEmpty()) scope.launch { syncThemes() }
        ConnectionService.stop(app)
    }

    fun leaveForeground() {
        if (--visibleActivities != 0) return
        foreground.value = false
        hubList.value.forEach { it.background = true }
        hubList.value.forEach { it.hideAll() }
        for (session in open.values) {
            session.setOwning(false)
            // Park the stream immediately. Its resume token keeps short trips cheap even on a busy shell.
            session.stream(false)
        }
        trimIdle()
        if (settings.value.keepConnected && hubList.value.any { it.host.enabled }) {
            if (ConnectionService.start(app)) return
        }
        stopper = scope.launch {
            // A quick trip to another app shouldn't cost a reconnect.
            delay(20_000)
            disconnectAll()
        }
    }

    fun disconnectAll() {
        if (foreground.value) return
        networkWatcher?.let { connectivity.unregisterNetworkCallback(it) }
        networkWatcher = null
        hubList.value.forEach { it.stop(clean = false) }
        scope.launch { tailscale.stop() }
    }

    // ---- Signals from servers ----

    private fun watch(hub: HostHub) {
        watchers[hub.host.id] = scope.launch {
            // The server forgets that it asked once the connection that it asked over is gone.
            launch { hub.state.map { it.link == LinkState.Online }.distinctUntilChanged().collect { up -> if (!up) prompts.update { l -> l.filterNot { it.hub === hub } } } }
            launch { hub.state.map { it.blocks }.distinctUntilChanged().dropWhile { it.isEmpty() }.collect { notifier.settle(hub, it) } }
            launch { hub.visibleBlocks.collect { on -> on.forEach { notifier.seen(hub, it) } } }
            // Saves what the server runs on. Watching the list too restores it after an edit that had an older copy.
            launch {
                combine(hub.state.map { it.os }.distinctUntilChanged(), store.hosts.flow) { os, hosts -> hosts.firstOrNull { it.id == hub.host.id && os != null && it.os != os }?.copy(os = os) }
                    .collect { it?.let(store::putHost) }
            }
            hub.signals.collect { s ->
                when (s) {
                    is HubSignal.Status -> {
                        if (!watching(hub, s.blockId) && settings.value.notifies(s.status.state)) launch { announce(hub, s) }
                    }
                    is HubSignal.Notification -> if (settings.value.notifyTerminal && !watching(hub, s.blockId)) notifier.message(hub, s)
                    is HubSignal.Clipboard -> if (canCopy(hub, s)) {
                        clipboardRead?.cancel()
                        clipboardRead = launch { receiveClipboard(hub, s) }
                    }
                    is HubSignal.Prompt -> prompts.update { it + PendingPrompt(hub, s) }
                    is HubSignal.PromptEnded -> prompts.update { l -> l.filterNot { it.hub === hub && it.request.callId == s.callId } }
                    is HubSignal.Perform -> perform(hub, s)
                    // The app may be away by now. Whoever comes back gets to hear it.
                    is HubSignal.Unsent -> launch { activeWindow.filterNotNull().first().unsent(hub, s) }
                }
            }
        }
    }

    /** Whether the pane is on screen. Anything else can go unnoticed, even with the app open. */
    private fun watching(hub: HostHub, blockId: String) = foreground.value && blockId in hub.visibleBlocks.value

    private fun quiet(s: HubSignal.Status) = listShows(s.status.state, foreground.value && activeWindow.value?.listInView == true)

    private suspend fun announce(hub: HostHub, s: HubSignal.Status) {
        fun current() = !watching(hub, s.blockId) && hub.state.value.blocks[s.blockId]?.main == s.status
        if (s.status.inferred) {
            // A native report can follow a title change in the same redraw. Announce only the
            // authoritative one in that case, with its verified actions.
            delay(300)
            val latest = hub.state.value.blocks[s.blockId]?.main ?: return
            if (!watching(hub, s.blockId) && latest.sameObservation(s.status)) {
                notifier.status(hub, s.copy(status = latest), quiet = quiet(s))
            }
            return
        }
        if (!current()) return
        val asks = s.status.state == ActivityState.Blocked && s.status.kind != "auth"
        val program = Programs.find(hub.state.value.blocks[s.blockId])
        val finished = s.status.state == ActivityState.Done && s.status.message == null && program.agent
        val failed = s.status.state == ActivityState.Error && s.status.message == null && program.logo == "codex"
        // What's on screen is worth its traffic only if someone gets to see it.
        val channel = if (asks) Notifier.WAITING else if (failed) Notifier.FAILED else Notifier.DONE
        if (!asks && !finished && !failed || !notifier.arrives(channel)) return notifier.status(hub, s, quiet = quiet(s))
        var question = if (asks) Answers.known(hub, s.blockId, s.status) else null
        var said: String? = null
        if (question == null) withTimeoutOrNull(4_000) {
            // The status can arrive just ahead of the last lines. A question gets a second look, because without it there are no answers.
            for (wait in if (asks) longArrayOf(300, 1_000) else longArrayOf(300)) {
                delay(wait)
                if (!current()) return@withTimeoutOrNull
                if (asks) question = Answers.read(hub, s.sessionId, s.blockId)
                else said = hub.previewEnd(s.sessionId, s.blockId, format = "text")?.let {
                    if (failed) lastFailure(it, program.logo) else lastReply(it, program.logo)
                }
                if (question != null) break
            }
        }
        // It may have moved on, or someone may have come to look, in the meantime.
        if (current()) notifier.status(hub, s, said, question, quiet(s))
    }

    private fun perform(hub: HostHub, s: HubSignal.Perform) {
        val window = activeWindow.value
        if (!settings.value.remoteControl) {
            hub.reply(s.callId, errorCode = "refused", message = "Remote Control is off on this device. Turn it on in Settings > General.")
        } else if (!foreground.value || window == null) {
            hub.reply(s.callId, errorCode = "refused", message = "Rexile isn’t on screen on this device.")
        } else {
            window.perform(hub, s)
        }
    }

    private fun canCopy(hub: HostHub, s: HubSignal.Clipboard): Boolean {
        val window = activeWindow.value ?: return false
        val pane = window.current as? dev.rexile.ui.Screen.Terminal ?: return false
        return foreground.value && pane.hostId == hub.host.id && pane.sessionId == s.sessionId &&
            pane.blockId == s.blockId && window.terminal?.target == pane && window.terminal?.focused == true && s.blockId in hub.visibleBlocks.value
    }

    private suspend fun receiveClipboard(hub: HostHub, s: HubSignal.Clipboard) {
        // Keep the Android clipboard transaction small. Never publish a partial or superseded copy.
        val text = s.text ?: runCatching {
            val id = s.id ?: return
            val sb = StringBuilder()
            var offset = 0L
            while (canCopy(hub, s)) {
                val r = hub.terminal(s.sessionId, s.blockId, "clipboard_read") { put("id", id); put("offset", offset) }
                val part = r.str("data") ?: return
                val total = r.long("total") ?: return
                if (total > 400_000 || part.isEmpty() || r.long("id") != id) return
                sb.append(part)
                offset += part.encodeToByteArray().size
                if (offset == total) return@runCatching sb.toString()
                if (offset > total) return
            }
            null
        }.getOrNull()
        if (!text.isNullOrEmpty() && text.length <= 400_000 && canCopy(hub, s)) {
            runCatching { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Rexile", text)) }
        }
    }

    // ---- Terminals ----

    /** By host and block, because two hosts can lead to the same server. */
    private val open = LinkedHashMap<Pair<String, String>, TerminalSession>(8, 0.75f, true)

    /** Each holds its whole history in memory. */
    private val warm = if (app.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice) 2 else 6

    /** Returns the terminal for a block, and keeps a few recent ones warm for quick switching. */
    fun terminal(hub: HostHub, sessionId: String, blockId: String): TerminalSession {
        val key = hub.host.id to blockId
        open[key]?.let {
            if (it.sessionId == sessionId) return it
            // An outgoing animation may still refer to the old session.
            if (hub.state.value.findBlock(blockId)?.first?.id != sessionId) return it
            it.close()
        }
        val t = TerminalSession(hub, sessionId, blockId, ::theme, ::applyText, CoroutineScope(scope.coroutineContext + Dispatchers.Default), initiallyActive = false)
        open[key] = t
        trimWarmSoon()
        return t
    }

    internal fun releaseTerminal(session: TerminalSession) {
        if (--session.holders != 0) return
        session.stream(false, if (foreground.value) 5_000 else 0)
        trimWarmSoon()
    }

    private var trimScheduled = false

    // A split creates several sessions before Compose runs any of their DisposableEffects.
    // Evict once the views have registered, and again when a large split leaves the screen.
    private fun trimWarmSoon() {
        if (open.size <= warm || trimScheduled) return
        trimScheduled = true
        scope.launch(Dispatchers.Main) {
            trimScheduled = false
            val oldest = open.values.iterator()
            while (open.size > warm && oldest.hasNext()) {
                val session = oldest.next()
                if (session.holders != 0) continue
                oldest.remove()
                session.close()
            }
        }
    }

    fun trimIdle() {
        if (alerts.isInitialized()) notifier.trim()
        open.entries.removeAll { (_, session) ->
            if (session.holders != 0) false else {
                session.close()
                true
            }
        }
    }

    /** When someone last typed into a terminal here, or 0. */
    internal fun typedAt(hub: HostHub, blockId: String): Long = open[hub.host.id to blockId]?.typedAt ?: 0L

    fun closeTerminal(hostId: String, blockId: String) {
        open.remove(hostId to blockId)?.close()
    }
    private fun closeTerminals(hub: HostHub) = open.keys.filter { it.first == hub.host.id }.forEach { open.remove(it)?.close() }

    fun applyText(t: NativeTerminal) {
        val s = settings.value
        val dark = theme(s).isDark
        val bright = when (s.boldBright) {
            BoldBrightPref.Off -> false
            BoldBrightPref.Always -> true
            BoldBrightPref.LightThemes -> !dark
            BoldBrightPref.DarkThemes -> dark
        }
        t.setTextOptions(bright, s.forcePalette, if (s.improveContrast || s.forcePalette) 4.5 else 1.0)
    }

    /** Pushes a new look to every open terminal. */
    fun restyle() = open.values.forEach { t ->
        t.terminal.value?.let {
            it.setTheme(theme())
            applyText(it)
        }
        t.sendTheme()
    }

    // ---- Port forwarding ----

    private val forwards = HashMap<String, PortForwarder>()
    private val access = mutableMapOf<String, ForwardAccess>()
    private var expiry: Job? = null
    val activeForwards = MutableStateFlow<Map<String, Int>>(emptyMap())

    private fun syncForwards() {
        val want = hubList.value.flatMap { h -> h.host.forwards.filter { it.enabled && h.host.enabled }.map { Triple("${h.host.id}/${it.id}/${it.localPort}/${it.remoteHost}/${it.remotePort}", h, it) } }
        for ((key, grant) in access.toMap()) {
            if (hubList.value.none { grant.matches(it.host) }) closeForward(key)
        }
        forwards.keys.filter { it !in access && want.none { w -> w.first == it } }.forEach { forwards.remove(it)?.close() }
        for ((key, hub, f) in want) if (key !in forwards) {
            runCatching { PortForwarder(hub, f.remoteHost, f.remotePort, f.localPort, scope) }.getOrNull()?.let { forwards[key] = it }
        }
        activeForwards.value = forwards.mapValues { it.value.localPort }
    }

    /** An open port on this phone, and where on a server it leads. */
    data class Forward(val key: String, val host: String, val remote: Int, val local: String)

    fun forwards(): List<Forward> = forwards.map { (key, f) -> Forward(key, f.hostName, f.remotePort, f.authority) }.sortedWith(compareBy({ it.host }, { it.remote }))

    private fun expireForwards() {
        val now = SystemClock.elapsedRealtime()
        access.filterValues { it.expired(now) }.keys.forEach { closeForward(it) }
    }

    private fun scheduleExpiry() {
        expiry?.cancel()
        val next = access.values.mapNotNull { it.until }.minOrNull() ?: return
        expiry = scope.launch {
            delay((next - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            expiry = null
            expireForwards()
            scheduleExpiry()
        }
    }

    /** Reusing a link must never create a listener or silently renew permission. */
    fun forwarded(hub: HostHub, port: Int): String? {
        expireForwards()
        val key = "auto/${hub.host.id}/$port"
        return forwards[key]?.authority?.takeIf { access[key]?.matches(hub.host) == true }
    }

    internal fun forward(hub: HostHub, grant: ForwardAccess): String {
        check(this.hub(hub.host.id) === hub && grant.matches(hub.host)) { "The host changed. Open the port again." }
        expireForwards()
        val port = grant.port
        val key = "auto/${hub.host.id}/$port"
        val f = forwards.getOrPut(key) {
            PortForwarder(hub, "127.0.0.1", port, 0, scope, grant.loopback) {
                !grant.expired(SystemClock.elapsedRealtime())
            }.also { access[key] = grant }
        }
        if (grant.until == null) access.getValue(key).keep()
        scheduleExpiry()
        activeForwards.value = forwards.mapValues { it.value.localPort }
        return f.authority
    }

    /** A failed browser launch must not leave a newly created port open. */
    internal fun revoke(grant: ForwardAccess) {
        access.entries.firstOrNull { it.value === grant }?.key?.let(::closeForward)
    }

    /** Closes a port. One that's saved with its host is turned off there, so that it stays closed. */
    fun closeForward(key: String) {
        if (key.startsWith("auto/")) {
            access.remove(key)
            forwards.remove(key)?.close()
            activeForwards.value = forwards.mapValues { it.value.localPort }
            return
        }
        val (hostId, id) = key.split('/')
        val host = store.hosts.value.firstOrNull { it.id == hostId } ?: return
        store.putHost(host.copy(forwards = host.forwards.map { if (it.id == id) it.copy(enabled = false) else it }))
    }

    fun needsTailscale(address: String): Boolean =
        runCatching { Address.candidates(address) }.getOrDefault(emptyList()).any { it is Address.Web && Address.isTailnet(it.host) || it is Address.Ssh && Address.isTailnet(it.host) }
}
