package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.LinkState
import dev.rexile.core.Probe
import dev.rexile.data.*
import dev.rexile.net.Address
import dev.rexile.net.DeviceKey
import dev.rexile.net.RexLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String = "", secret: Boolean = false, lines: Int = 1, keyboard: KeyboardType = KeyboardType.Text, error: String? = null) =
    RexField(label, value, onChange, Modifier.padding(bottom = 10.dp), hint, error, secret, lines, keyboard = keyboard)

/** One address while it's typed. What's wrong with it shows once someone has [left] it. */
internal class AddressLine(text: String) {
    val id = "${next++}"
    var text by mutableStateOf(text)
    var left by mutableStateOf(text.isNotBlank())
    var result by mutableStateOf<Probe?>(null)
    var trying by mutableStateOf(false)

    /** Added by a tap, so what comes next is typing in it. */
    var wanted = false

    val problem: String? get() = if (text.isBlank()) null else runCatching { Address.candidates(text) }.exceptionOrNull()?.let { it.message ?: "That doesn’t look like an address." }

    private companion object { var next = 0 }
}

/** A host as it's being edited, with everything about it that isn't saved yet. */
internal class HostDraft(val at: Screen.HostEditor, val old: Host?, store: AppStore) {
    private val start: Host = old ?: Host(name = at.name, addresses = at.address.lines(), icon = if (at.address.startsWith("ssh://")) HostIcon.Server else HostIcon.Desktop, ssh = SshOptions().signingWith(listOf(DEVICE_KEY)))
    private val password0 = store.secret("ssh-password:${start.id}").orEmpty()
    private val proxy0 = store.secret("proxy-password:${start.id}").orEmpty()
    var host by mutableStateOf(start)
    val lines = start.addresses.ifEmpty { listOf("") }.map { AddressLine(it) }.toMutableStateList()
    var password by mutableStateOf(password0)
    var proxyPassword by mutableStateOf(proxy0)

    val addresses: List<String> get() = lines.map { it.text.trim() }.filter { it.isNotEmpty() }
    val ssh get() = addresses.any { it.startsWith("ssh://") }
    val dirty get() = host != start || addresses != start.addresses.filter { it.isNotBlank() } || password != password0 || proxyPassword != proxy0
}

@Composable
fun HostEditorScreen(c: Controller, at: Screen.HostEditor) {
    val store = c.graph.store
    val fresh = LocalCascade.current != null
    val d = remember { c.desk.host?.takeIf { !fresh && it.at == at } ?: HostDraft(at, store.hosts.value.firstOrNull { it.id == at.hostId }, store).also { c.desk.host = it } }
    val old = d.old
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    var missing by remember { mutableStateOf(false) }
    var refused by remember { mutableIntStateOf(0) }
    val feel = LocalFeel.current
    val leave = rememberLeave(c, d.dirty, "Discard your changes?", if (old == null) "This host isn’t saved yet." else "${old.name} stays as it was.")
    val badPort = d.host.forwards.any { it.localPort !in 1..65535 || it.remotePort !in 1..65535 }

    fun save(): Boolean {
        d.lines.forEach { it.left = true }
        missing = d.addresses.isEmpty()
        if (missing || badPort || d.lines.any { it.problem != null }) {
            refused++
            feel(Feel.Reject)
            return false
        }
        val id = d.host.id
        store.setSecret("ssh-password:$id", d.password.takeIf { d.ssh })
        store.setSecret("proxy-password:$id", d.proxyPassword.takeIf { d.ssh && d.host.ssh.proxy != ProxyKind.None })
        // Whether it's on can change elsewhere while this is open, as can what the server runs on.
        val now = store.hosts.value.firstOrNull { it.id == id }
        store.putHost(d.host.copy(name = d.host.name.trim().ifEmpty { RexLink.nameOf(d.addresses.first()) }, addresses = d.addresses, ssh = d.host.ssh.copy(jumps = d.host.ssh.jumps.filter { it.isNotBlank() }), enabled = now?.enabled ?: true, os = now?.os ?: d.host.os,
            startServer = if (now != null && d.host.startServer == old?.startServer) now.startServer else d.host.startServer))
        feel(Feel.Confirm)
        c.desk.host = null
        leaveTo(c, id)
        return true
    }

    Box(Modifier.fillMaxSize().imePadding()) {
        // Over the keyboard the bar would hide the line that's typed on, so its button goes to the top meanwhile.
        val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val unsaved = d.dirty || old == null
        Leaf(c, "host", if (old == null) "New host" else old.name, onBack = leave, actions = { if (typing && unsaved) BigButton(if (old == null) "Add" else "Save", { save() }, Modifier.popIn().shake(refused, refused > 0), height = 46.dp) }) {
            Column {
                Identity(c, d)
                Addresses(c, d, if (missing && d.addresses.isEmpty()) "Enter at least one address." else null, refused)
                Reveal(d.addresses.any(c.graph::needsTailscale) && !settings.tailscaleEnabled) { Group(footer = "Skip this if the Tailscale app already connects this phone.") {
                    SettingRow("This address is on a tailnet", "Set up Rexile’s built-in Tailscale", { IconTile(Glyphs.Network) }, onClick = { if (save() && c.current !is Screen.Setup) c.push(Screen.Settings("tailscale")) })
                } }
                Reveal(d.ssh) { SshPart(c, d) }
                SectionTitle("New terminals")
                RexField("Shell", d.host.shell, { d.host = d.host.copy(shell = it) }, Modifier.padding(bottom = 10.dp), "The server’s default", mono = d.host.shell.isNotEmpty(), icon = Glyphs.Terminal)
                RexField("Run first", d.host.startupCommand, { d.host = d.host.copy(startupCommand = it) }, Modifier.padding(bottom = 24.dp), "claude", mono = true, icon = Glyphs.Prompt)
                Forwards(d, if (d.addresses.isEmpty() || d.lines.any { it.problem != null }) 0 else refused)
                if (old != null) Group {
                    SettingRow("Remove host", icon = { Icon(Glyphs.Trash, null, Modifier.size(20.dp), tint = rx.danger) }, danger = true, chevron = false, onClick = {
                        c.confirm = Confirm("Remove ${old.name}?", "Its sessions keep running on the server. Only this phone forgets it.", "Remove") { c.desk.host = null; store.removeHost(old.id); leaveTo(c, null) }
                    })
                }
                // Room for the bar with the button.
                if (!typing && unsaved) Spacer(Modifier.height(92.dp))
            }
        }
        SaveBar(unsaved && !typing, if (old == null) "Not saved yet" else "Unsaved changes", if (old == null) "Add host" else "Save", refused, Modifier.align(Alignment.BottomCenter)) { save() }
    }
}

/** Back to the list of hosts if that's where this was opened, and otherwise to where the host shows up. */
private fun leaveTo(c: Controller, id: String?) {
    if (c.setup == null && c.stack.getOrNull(c.stack.lastIndex - 1) is Screen.Settings) c.back() else c.saved(id)
}

@Composable
private fun SectionTitle(text: String) = Text(text, Modifier.padding(start = 16.dp, bottom = 9.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)

/** Rises at the foot of the screen, under the thumb, once there's something to save. */
@Composable
internal fun SaveBar(on: Boolean, text: String, button: String, refused: Int, modifier: Modifier, onSave: () -> Unit) {
    val moving = animated()
    androidx.compose.animation.AnimatedVisibility(
        on, modifier, label = "save",
        enter = if (moving) androidx.compose.animation.slideInVertically(androidx.compose.animation.core.spring(0.78f, 420f)) { it } + androidx.compose.animation.fadeIn() else androidx.compose.animation.EnterTransition.None,
        exit = if (moving) androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(180, easing = swift)) { it } + androidx.compose.animation.fadeOut() else androidx.compose.animation.ExitTransition.None,
    ) {
        Box(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 520.dp)) {
            Floating(Modifier.fillMaxWidth().shake(refused, refused > 0), elevation = 14.dp) {
                Row(Modifier.padding(start = 22.dp, end = 7.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                    BigButton(button, onSave, height = 46.dp)
                }
            }
        }
    }
}

/** The host as it will look in lists: its icon and its name. */
@Composable
private fun Identity(c: Controller, d: HostDraft) {
    val feel = LocalFeel.current
    val hub = d.old?.let { o -> c.graph.hub(o.id) }
    val link = hub?.watch { it.link }?.value
    val route = hub?.watch { it.route }?.value
    Column(Modifier.cascade().padding(bottom = 26.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val tone by animateColorAsState(if (link != null) linkTone(d.host.enabled, link) else rx.strokeSubtle, moving(Motion.tint()), label = "link")
        Box(Modifier.size(84.dp).border(2.dp, tone, CircleShape).padding(6.dp).clip(CircleShape).background(rx.card), Alignment.Center) { SwapIcon(d.host.icon.vector(), rx.content, Modifier.size(32.dp)) }
        if (link != null) Text(listOfNotNull(linkWord(d.host.enabled, link), route?.substringBefore(" · ").takeIf { link == LinkState.Online }).joinToString(" · "), Modifier.padding(top = 9.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        FlowRow(Modifier.padding(top = 14.dp, bottom = 16.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HostIcon.entries.forEach { i ->
                val on = d.host.icon == i
                val source = remember { MutableInteractionSource() }
                val back by animateColorAsState(if (on) rx.content else rx.card, moving(Motion.tint()), label = "icon")
                Box(
                    Modifier.springy(source, 0.86f).size(48.dp).clip(CircleShape).background(back).selectable(on, source, null, role = Role.RadioButton) { if (!on) feel(Feel.Key); d.host = d.host.copy(icon = i) }.semantics { contentDescription = i.name }, Alignment.Center,
                ) { Icon(i.vector(), null, Modifier.size(21.dp), tint = if (on) rx.page else rx.secondary) }
            }
        }
        RexField("Name", d.host.name, { d.host = d.host.copy(name = it) }, hint = d.addresses.firstOrNull()?.let { a -> runCatching { RexLink.nameOf(a) }.getOrNull() } ?: "Studio")
    }
}

// ---- Addresses ----

/** What Rexile makes of an address, in words. */
private fun reading(text: String): String? {
    val ways = runCatching { Address.candidates(text) }.getOrNull() ?: return null
    val host = when (val a = ways.first()) { is Address.Web -> a.host; is Address.Ssh -> a.host }
    val where = if (Address.isTailnet(host)) ", on a tailnet" else ""
    val way = ways.first()
    return when {
        way is Address.Ssh -> "Through SSH" + (way.user?.let { " as $it" } ?: "") + (if (way.port != 22) ", port ${way.port}" else "")
        ways.size > 2 -> "HTTPS first, then HTTP on port ${Address.REX_PORT}"
        way is Address.Web && ways.size == 1 -> "${if (way.https) "HTTPS" else "HTTP"}, port ${way.port}"
        else -> "HTTP, then HTTPS"
    } + where
}

@Composable
private fun Addresses(c: Controller, d: HostDraft, error: String?, refused: Int) {
    val feel = LocalFeel.current
    var job by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }
    fun test() {
        val lines = d.lines.filter { it.text.isNotBlank() }
        lines.forEach { it.left = true; it.result = null }
        val store = c.graph.store
        // Under a name of its own, so that the saved host keeps the password that it has.
        val host = d.host.copy(id = "probe", addresses = d.addresses)
        store.setSecret("ssh-password:probe", d.password)
        store.setSecret("proxy-password:probe", d.proxyPassword)
        job = c.attempt {
            try {
                for (l in lines.filter { it.problem == null }) {
                    l.trying = true
                    val tried = l.text
                    try {
                        val r = c.graph.probe(host, tried)
                        if (l.text == tried) l.result = r
                        feel(if (r is Probe.Works) Feel.Confirm else Feel.Reject)
                    } finally {
                        l.trying = false
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                store.setSecret("ssh-password:probe", null)
                store.setSecret("proxy-password:probe", null)
                job = null
            }
        }
    }
    Column(Modifier.cascade().padding(bottom = 24.dp)) {
        SectionTitle("Addresses")
        ReorderColumn(d.lines.toList(), { it.id }, { it.text.ifBlank { "an empty address" } }, { l -> d.lines.clear(); d.lines.addAll(l) }, gap = 10.dp) { l, i, handle, _ ->
            val focus = remember { FocusRequester() }
            val view = remember { BringIntoViewRequester() }
            LaunchedEffect(refused) {
                if (refused > 0 && (if (error != null) i == 0 else d.lines.firstOrNull { it.problem != null } == l)) {
                    withFrameNanos { }
                    view.bringIntoView()
                }
            }
            LaunchedEffect(Unit) { if (l.wanted) { l.wanted = false; withFrameNanos { }; runCatching { focus.requestFocus() } } }
            Row(Modifier.fillMaxWidth()) {
                if (d.lines.size > 1) Box(Modifier.padding(top = 7.dp)) { Grip(handle) }
                Column(Modifier.weight(1f).bringIntoViewRequester(view)) {
                    RexField(
                        if (d.lines.size == 1) "Address" else if (i == 0) "Tried first" else "Then", l.text,
                        { v ->
                            // Several at once, as when a list is pasted.
                            val login = if (v.trimStart().startsWith("ssh ")) runCatching { Address.fromLogin(v) }.getOrNull() else null
                            val parts = login?.let(::listOf) ?: v.split(Regex("\\s+")).filter { it.isNotEmpty() }
                            val next = parts.firstOrNull().orEmpty()
                            if (next != l.text && (l.text.startsWith("ssh://") || parts.any { it.startsWith("ssh://") })) d.password = ""
                            l.text = next
                            l.result = null
                            if (parts.size > 1) { d.lines.addAll(d.lines.indexOf(l) + 1, parts.drop(1).map(::AddressLine)) }
                        },
                        Modifier.onFocusChanged { if (it.hasFocus) l.left = l.left && l.text.isNotBlank() else if (l.text.isNotBlank()) l.left = true }.shake(refused, refused > 0 && (l.problem != null || error != null)),
                        hint = "studio-rex.tailnet.ts.net", error = if (l.left) l.problem ?: error else error, keyboard = KeyboardType.Uri, focus = focus,
                        icon = if (l.text.startsWith("ssh://")) Glyphs.KeyRound else if (c.graph.needsTailscale(l.text)) Glyphs.Network else Glyphs.Globe,
                        trailing = if (l.trying || l.result != null) { {
                            Box(Modifier.size(44.dp), Alignment.Center) {
                                if (l.trying) Spinner(Modifier.size(18.dp), rx.accent, 2.dp)
                                else Icon(if (l.result is Probe.Works) Glyphs.CircleCheck else Glyphs.CircleX, null, Modifier.popIn().size(20.dp), tint = if (l.result is Probe.Works) rx.success else rx.danger)
                            }
                        } } else null,
                    )
                    val said = when (val r = l.result) {
                        is Probe.Works -> "Rex answered in ${r.ms} ms, ${if (r.way.startsWith("Direct")) "directly" else "through ${r.way.substringBefore(" · ").replace("Built-in", "built-in")}"}."
                        is Probe.Fails -> r.why
                        null -> if (l.trying) "Trying…" else if (l.problem == null) reading(l.text) else null
                    }
                    RevealOf(said) { Text(it, Modifier.padding(start = 16.dp, end = 12.dp, top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall, color = if (l.result is Probe.Works) rx.success else if (l.result is Probe.Fails) rx.danger else rx.secondary) }
                }
                if (d.lines.size > 1) IconTap(Glyphs.Close, "Remove this address", { feel(Feel.Key); d.lines.remove(l) }, Modifier.padding(top = 7.dp), size = 17.dp)
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("Add", { d.lines.add(AddressLine("").apply { wanted = true }) }, Modifier.weight(1f), Glyphs.Plus, main = false, height = 46.dp, quiet = rx.card, enabled = d.lines.none { it.text.isBlank() })
            BigButton(if (job != null) "Testing" else "Test", { test() }, Modifier.weight(1f), Glyphs.Zap, main = false, height = 46.dp, quiet = rx.card, enabled = d.addresses.isNotEmpty(), busy = job != null)
        }
        Text("Rexile tries them in order. Use a web address, a bare host name, or ssh://you@host to go through SSH.", Modifier.padding(horizontal = 16.dp).padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = rx.tertiary)
    }
}

// ---- SSH and ports ----

@Composable
private fun SshPart(c: Controller, d: HostDraft) {
    fun edit(f: (SshOptions) -> SshOptions) {
        val before = d.host.ssh
        val after = f(before)
        if (before.proxy != after.proxy || before.proxyAddress != after.proxyAddress || before.proxyUser != after.proxyUser) d.proxyPassword = ""
        d.host = d.host.copy(ssh = after)
    }
    val ssh = d.host.ssh
    Group("Sign in with", "Rexile offers this host only the keys that are on, from the top. Its jump hosts get the same ones.", fluid = true) {
        ToggleRow("This device’s key", DEVICE_KEY in ssh.identities, if (DeviceKey.exists()) "Ready" else "No key yet") { v -> edit { it.withKey(DEVICE_KEY, v) } }
        ImportedKeys(c, ssh.identities) { id, v -> edit { it.withKey(id, v) } }
        RowDivider()
        SettingRow("SSH keys and trusted servers", onClick = { c.push(Screen.Settings("ssh")) })
    }
    RexField("Password", d.password, { d.password = it }, Modifier.padding(bottom = 10.dp), "Optional", secret = true, icon = Glyphs.Lock)
    RexField("Jump hosts, one per line", ssh.jumps.joinToString("\n"), { v -> edit { it.copy(jumps = v.lines()) } }, Modifier.padding(bottom = 16.dp), "you@bastion.example.com:22", lines = 2, keyboard = KeyboardType.Uri)
    Group(fluid = true) {
        SegmentRow("Proxy", ProxyKind.entries.map { k -> k to when (k) { ProxyKind.None -> "None"; ProxyKind.Socks5 -> "SOCKS5"; ProxyKind.Http -> "HTTP" } }, ssh.proxy) { k -> edit { it.copy(proxy = k) } }
        if (ssh.proxy != ProxyKind.None) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RexField("Proxy address", ssh.proxyAddress, { v -> edit { it.copy(proxyAddress = v.trim()) } }, hint = "proxy.example.com:1080", container = rx.control, keyboard = KeyboardType.Uri)
            RexField("Proxy user", ssh.proxyUser, { v -> edit { it.copy(proxyUser = v) } }, hint = "Optional", container = rx.control)
            RexField("Proxy password", d.proxyPassword, { d.proxyPassword = it }, hint = "Optional", secret = true, container = rx.control)
        }
    }
    Group(footer = "Rexile asks first unless this is on. It only starts Rex while the app is open, with rex server start.") {
        ToggleRow("Start Rex if it’s stopped", d.host.startServer) { v -> d.host = d.host.copy(startServer = v) }
    }
}

@Composable
private fun Forwards(d: HostDraft, refused: Int) = Group("Port forwarding", "Any app on this phone can use a saved port to reach the server while the forward is enabled. Links to localhost ask before opening a temporary port.", fluid = true) {
    d.host.forwards.forEachIndexed { i, f ->
        key(f.id) {
            if (i > 0) RowDivider()
            val view = remember { BringIntoViewRequester() }
            LaunchedEffect(refused) {
                if (refused > 0 && d.host.forwards.firstOrNull { it.localPort !in 1..65535 || it.remotePort !in 1..65535 }?.id == f.id) view.bringIntoView()
            }
            Box(Modifier.bringIntoViewRequester(view)) {
                ForwardRow(f, { n -> d.host = d.host.copy(forwards = d.host.forwards.map { if (it.id == f.id) n else it }) }) { d.host = d.host.copy(forwards = d.host.forwards.filterNot { it.id == f.id }) }
            }
        }
    }
    if (d.host.forwards.isNotEmpty()) RowDivider()
    SettingRow("Add a port", icon = { Icon(Glyphs.Plus, null, Modifier.size(20.dp), tint = rx.accent) }, chevron = false, onClick = { d.host = d.host.copy(forwards = d.host.forwards + PortForward(localPort = 3000, remotePort = 3000)) })
}

/** A port here, an arrow, and where it comes out over there. */
@Composable
private fun ForwardRow(f: PortForward, onChange: (PortForward) -> Unit, onRemove: () -> Unit) {
    var local by remember(f.id) { mutableStateOf(f.localPort.takeIf { it > 0 }?.toString().orEmpty()) }
    var remote by remember(f.id) { mutableStateOf(if (f.remoteHost == "127.0.0.1") "${f.remotePort}" else "${f.remoteHost}:${f.remotePort}") }
    val bad = "1 to 65535"
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
        val stacked = LocalDensity.current.fontScale > 1.2f || roomWidth() < 380.dp
        FlowRow(maxItemsInEachRow = if (stacked) 1 else 3, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RexField("This phone", local, { v -> local = v.filter(Char::isDigit).take(5); onChange(f.copy(localPort = local.toIntOrNull() ?: 0)) }, Modifier.weight(0.8f), error = bad.takeIf { f.localPort !in 1..65535 }, mono = true, keyboard = KeyboardType.Number, container = rx.control)
            if (!stacked) Box(Modifier.width(32.dp).height(58.dp), Alignment.Center) { Icon(Glyphs.ArrowRight, null, Modifier.size(16.dp), tint = rx.tertiary) }
            RexField(
                "Server", remote,
                { v ->
                    remote = v.trim()
                    // Only a number is a port on the server itself.
                    val host = if (':' in remote) remote.substringBeforeLast(':') else "127.0.0.1"
                    onChange(f.copy(remoteHost = host.ifEmpty { "127.0.0.1" }, remotePort = remote.substringAfterLast(':').toIntOrNull() ?: 0))
                },
                Modifier.weight(1.2f), hint = "3000 or db:5432", error = bad.takeIf { f.remotePort !in 1..65535 }, mono = true, keyboard = KeyboardType.Uri, container = rx.control,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (f.enabled) "Open while the host is connected" else "Off", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
            IconTap(Glyphs.Trash, "Remove port", onRemove, size = 18.dp)
            Toggle(f.enabled, { onChange(f.copy(enabled = it)) }, Modifier.semantics { contentDescription = "Port ${f.localPort}" })
        }
    }
}
