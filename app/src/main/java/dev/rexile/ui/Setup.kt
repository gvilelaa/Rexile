package dev.rexile.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import dev.rexile.core.LinkState
import dev.rexile.data.DEVICE_KEY
import dev.rexile.data.Host
import dev.rexile.data.HostIcon
import dev.rexile.net.Address
import dev.rexile.net.RexLink

enum class SetupStep(val title: String) {
    Welcome("Welcome to Rexile"), Try("Try it"), Connect("Connect your computer"), Link("Connection"), Alerts("Alerts"), Look("Appearance"),
}

/** The ways to say where a computer is. */
enum class ConnectWay(val label: String) { Scan("QR code"), Ssh("SSH"), Address("Address") }

/**
 * The way from a new app to a first terminal. It shows what the app is for before it asks for anything, asks for each
 * thing when there's a use for it, and has a default for all of it. With [tour] there is a computer already, and it
 * leaves out the connection.
 */
@Stable
class Setup(private val c: Controller, first: SetupStep, val tour: Boolean) {
    private val store = c.graph.store

    /** Whether this only adds a computer, for someone who has been through the rest. */
    val brief = !tour && store.settings.value.setupFinished
    private val leavable = store.settings.value.onboardingComplete

    var step by mutableStateOf(first)
        private set
    var forward by mutableStateOf(true)
        private set
    var tried by mutableStateOf(first == SetupStep.Try)
        private set

    // What has been typed stays while someone goes back and forth.
    var way by mutableStateOf(ConnectWay.Scan)
    private var loginText by mutableStateOf("")
    var login: String
        get() = loginText
        set(value) {
            if (value != loginText) password = ""
            loginText = value
        }
    var password by mutableStateOf("")
    /** The imported keys to sign in with. Null until someone chooses, which leaves a host that's already here as it is. */
    var keys by mutableStateOf<List<String>?>(null)
    var address by mutableStateOf("")
    var problem by mutableStateOf<String?>(null)

    /** The address from a code or link and the name that came with it, for as long as nobody edits the address. */
    private var offered: Pair<String, String>? = null

    var hostId by mutableStateOf<String?>(null)

    /** Whether [hostId] was made here, and so goes away again when the person turns back. In a new app every host is. */
    private var made = !leavable && first == SetupStep.Link

    /** Set by someone who reaches the tailnet through the Tailscale app. */
    var ownTailnet by mutableStateOf(false)

    /** Whether the person asked to sign in to Tailscale, so that its page may open as soon as there is one. */
    var signingIn by mutableStateOf(false)

    /** Whether built-in Tailscale was turned on here, so that cancelling turns it off again. */
    private var joining = false

    fun signIn() {
        signingIn = true
        if (!store.settings.value.tailscaleEnabled) joining = true
        store.updateSettings { it.copy(tailscaleEnabled = true) }
    }

    /** Once connected, the computer and the chosen network are no longer provisional. */
    fun connected() {
        made = false
        joining = false
        signingIn = false
    }

    val canGoBack get() = when (step) {
        SetupStep.Welcome -> leavable
        SetupStep.Connect -> leavable || !brief
        else -> true
    }

    fun go(to: SetupStep) {
        if (to == SetupStep.Try) tried = true
        if (to == SetupStep.Welcome) tried = false
        forward = to > step
        step = to
        problem = null
        store.updateSettings { if (it.onboardingComplete) it else it.copy(setupStep = to.name) }
    }

    // A button on its way off screen or a late permission result can't skip another step.
    fun next(from: SetupStep) {
        if (step != from || c.setup !== this) return
        when (from) {
            SetupStep.Welcome -> go(SetupStep.Try)
            SetupStep.Try -> go(if (tour) SetupStep.Alerts else SetupStep.Connect)
            SetupStep.Connect -> connect()
            SetupStep.Link -> if (brief) finish() else go(SetupStep.Alerts)
            SetupStep.Alerts -> go(SetupStep.Look)
            SetupStep.Look -> finish()
        }
    }

    fun back() {
        when (step) {
            SetupStep.Welcome -> c.closeSetup()
            SetupStep.Try -> go(SetupStep.Welcome)
            SetupStep.Connect -> if (leavable) c.closeSetup() else go(if (tried) SetupStep.Try else SetupStep.Welcome)
            SetupStep.Link -> {
                signingIn = false
                if (joining && !c.graph.tailscale.state.value.connected) store.updateSettings { it.copy(tailscaleEnabled = false) }
                joining = false
                val id = hostId
                // After a process restart the saved host is the only copy of the form.
                if (id != null && way == ConnectWay.Scan) readHost(id)
                if (made && id != null && c.graph.hub(id)?.state?.value?.link != LinkState.Online) {
                    store.removeHost(id)
                    hostId = null
                }
                go(SetupStep.Connect)
            }
            SetupStep.Alerts -> go(if (tour) SetupStep.Try else SetupStep.Link)
            SetupStep.Look -> go(SetupStep.Alerts)
        }
    }

    /** Leaves with nothing connected. The list of sessions offers to go on from there. */
    fun later() {
        store.updateSettings { it.copy(onboardingComplete = true, setupStep = "") }
        c.closeSetup()
    }

    fun finish() {
        if (c.setup !== this) return
        store.updateSettings { it.copy(onboardingComplete = true, setupStep = "", setupFinished = true) }
        c.closeSetup()
        val hub = c.graph.hub(hostId) ?: return
        val st = hub.state.value
        // With nothing running yet, a first terminal is what comes next.
        if (!tour && !brief && st.link == LinkState.Online && st.sessions.isEmpty()) c.createSession(hub, "")
    }

    /** Takes an address from a code or a link. Without [connect] the person looks at it first. */
    fun offer(at: String, called: String, connect: Boolean) {
        offered = at.trimEnd('/') to called
        if (at.startsWith("ssh://")) useSsh(at) else {
            way = ConnectWay.Address
            address = at
        }
        go(SetupStep.Connect)
        if (connect) connect()
    }

    /** A login pasted into the address field, or received in a link. Keep the password with its original login. */
    fun useSsh(text: String) {
        val next = text.trim().removePrefix("ssh://")
        login = next
        way = ConnectWay.Ssh
        problem = null
    }

    fun connect() {
        if (step != SetupStep.Connect || c.setup !== this) return
        val ssh = way == ConnectWay.Ssh
        // A whole link from Rex, typed or pasted where the address goes.
        if (!ssh && address.trim().startsWith("rex://")) when (val link = RexLink.parse(address)) {
            null -> { problem = "That Rex link is incomplete. Copy the whole link and try again."; return }
            is RexLink.Server -> {
                offered = link.address.trimEnd('/') to link.name
                if (link.address.startsWith("ssh://")) return useSsh(link.address)
                address = link.address
            }
            else -> return c.handle(link)
        }
        if (!ssh) Hints.address(address)?.ssh?.let { return useSsh(it) }
        val at = try {
            if (ssh) Address.fromLogin(login) else address.trim().also { Address.candidates(it) }
        } catch (e: Exception) {
            problem = e.message?.takeIf { e is IllegalArgumentException } ?: "That doesn’t look like an address."
            return
        }
        val known = store.hosts.value.firstOrNull { h -> h.addresses.any { it.trimEnd('/') == at.trimEnd('/') } }
        if (known?.enabled == false) {
            problem = "${known.name} is turned off. Turn it on in Settings → Remote Hosts."
            return
        }
        val host = known ?: Host(name = offered?.takeIf { it.first == at.trimEnd('/') }?.second ?: RexLink.nameOf(at), addresses = listOf(at), icon = if (ssh) HostIcon.Server else HostIcon.Desktop)
        if (ssh && password.isNotEmpty()) store.setSecret("ssh-password:${host.id}", password)
        made = known == null || made && known.id == hostId
        // The switches here say nothing about the keys that an older host already has.
        val had = if (made) listOf(DEVICE_KEY) else host.ssh.identities
        val chosen = keys?.takeIf { ssh }?.let { host.copy(ssh = host.ssh.signingWith((had + it).distinct())) } ?: host
        // A host that's already here connects again by itself when its keys change.
        if (known == null || chosen != known) store.putHost(chosen)
        else c.graph.hub(known.id)?.takeUnless { it.state.value.link == LinkState.Online }?.restart()
        hostId = host.id
        go(SetupStep.Link)
    }

    /** Goes on with a host that was edited in full. */
    fun follow(id: String) {
        made = false
        hostId = id
        readHost(id)
        go(SetupStep.Link)
    }

    private fun readHost(id: String) {
        val host = store.hosts.value.firstOrNull { it.id == id } ?: return
        val at = host.addresses.firstOrNull() ?: return
        offered = at.trimEnd('/') to host.name
        if (at.startsWith("ssh://")) useSsh(at) else { way = ConnectWay.Address; address = at }
    }
}

/** A light tap for something that worked. */
@Composable
internal fun rememberTap(c: Controller): () -> Unit {
    val view = LocalView.current
    return remember(view, c) {
        { if (c.graph.settings.value.haptics) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
    }
}
