package dev.rexile.ui

import android.net.Uri
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.ListedHost
import dev.rexile.core.count
import dev.rexile.core.listedHosts
import dev.rexile.data.DEVICE_KEY
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.data.SshKey
import dev.rexile.data.using
import dev.rexile.net.*
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun HostsPage(c: Controller, go: (String) -> Unit) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val links = hubs.map { it.watch { s -> s.link }.value }
    val known = hubs.map { it.watch { s -> s.serverHostId }.value }.filterNotNull().toSet()
    val lists = hubs.map { it.watch { s -> s.hostsRevision }.value }
    if (hubs.isEmpty()) EmptyState("No hosts yet", "A host is a computer that runs Rex. Scan the code it shows, or enter its address.") { BigButton("Add host", { c.pairing = true }, icon = Glyphs.Plus) }
    else {
        val network by c.graph.network.collectAsStateWithLifecycle()
        if (!network && hubs.any { it.host.enabled }) {
            Note(Glyphs.WifiOff, "This device is offline. You can still edit your hosts.", Modifier.padding(bottom = 10.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 380.dp * LocalDensity.current.fontScale
            ReorderColumn(hubs, { it.host.id }, { it.host.name }, { reordered ->
                val order = reordered.map { it.host.id }
                c.graph.store.hosts.update { all -> all.sortedBy { order.indexOf(it.id) } }
            }, Modifier.cascade(), 10.dp) { h, _, handle, lifted ->
                HostCard(c, h, if (hubs.size > 1) handle else null, lifted, compact)
            }
        }
        if (hubs.size > 1) Text("Drag to reorder. When you match Rex’s theme, the first host with a theme takes priority.", Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp), style = MaterialTheme.typography.bodySmall, color = rx.tertiary)
        BigButton("Add host", { c.pairing = true }, Modifier.cascade().padding(top = 14.dp, bottom = 26.dp).fillMaxWidth(), Glyphs.Plus, main = false, quiet = rx.card)
    }
    Group {
        SettingRow("SSH Keys", "Manage keys and trusted servers", { IconTile(Glyphs.KeyRound) }, onClick = { go("ssh") })
        if (links.any { it == LinkState.Failed }) {
            RowDivider(66.dp)
            SettingRow("Diagnostics", "Review connection errors and reconnect", { IconTile(Glyphs.Activity) }, onClick = { go("diagnostics") })
        }
    }
    val mine = hubs.flatMap { it.host.addresses }.map(::plainHost).toSet()
    hubs.forEachIndexed { i, h -> key(h.host.id) { ListedHosts(c, h, links[i], lists[i], known, mine) } }
}

@Composable
private fun HostCard(c: Controller, h: HostHub, handle: Modifier?, lifted: Boolean, compact: Boolean) {
    // Terminal output and session edits don't change this card.
    val (link, route, error) = h.watch { Triple(it.link, it.route, it.error) }.value
    val on = h.host.enabled
    val source = remember { MutableInteractionSource() }
    val back by animateColorAsState(if (lifted) rx.raised else rx.card, moving(Motion.tint()), label = "host")
    val tone by animateColorAsState(linkTone(on, link), moving(Motion.tint()), label = "link")
    var ms by remember { mutableLongStateOf(h.rttMs) }
    val online = on && link == LinkState.Online
    if (online) VisibleEffect(h) { while (true) { ms = h.rttMs; delay(2_000) } }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(back).clickable(source, LocalIndication.current, onClickLabel = "Edit ${h.host.name}", role = Role.Button) { c.push(Screen.HostEditor(h.host.id)) }.padding(start = if (handle != null) 2.dp else 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (handle != null) Grip(handle)
        if (!compact || handle == null) Box(Modifier.springy(source, 0.9f).size(46.dp).border(1.75.dp, tone, CircleShape).padding(4.dp).clip(CircleShape).background(rx.control), Alignment.Center) {
            if (on && (link == LinkState.Connecting || link == LinkState.Reconnecting)) Spinner(Modifier.fillMaxSize().padding(1.dp), rx.accent, 1.5.dp)
            Icon(h.host.icon.vector(), null, Modifier.size(20.dp), tint = if (on) rx.content else rx.tertiary)
        }
        Column(Modifier.weight(1f).padding(start = if (compact && handle != null) 4.dp else 14.dp, end = 10.dp)) {
            Text(h.host.name, style = MaterialTheme.typography.titleMedium, color = if (on) rx.content else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(linkWord(on, link), route?.substringBefore(" · ").takeIf { online }, "$ms ms".takeIf { online && ms > 0 }).joinToString(" · "), Modifier.padding(top = 1.dp),
                style = MaterialTheme.typography.bodySmall, color = if (on && link == LinkState.Failed) rx.danger else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val problem = error?.takeIf { on && !online }
            val more = problem ?: route?.substringAfter(" · ", "")?.takeIf { online && it.isNotEmpty() } ?: h.host.addresses.firstOrNull()
            if (more != null) Text(more, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium.copy(fontFamily = if (problem != null) null else LocalMono.current), color = rx.tertiary, maxLines = if (problem != null) 3 else 1, overflow = TextOverflow.Ellipsis)
        }
        Toggle(on, { v -> c.graph.store.putHost(h.host.copy(enabled = v)) }, Modifier.semantics { contentDescription = "Connect to ${h.host.name}" })
    }
}

private fun plainHost(a: String) = a.trim().trimEnd('/').substringAfter("://").substringBefore(':').lowercase()

/** The servers that a connected one knows about and this device doesn't, such as those its init.lua declares. */
@Composable
private fun ListedHosts(c: Controller, hub: HostHub, link: LinkState, revision: Long, ids: Set<String>, mine: Set<String>) {
    var listed by remember { mutableStateOf<List<ListedHost>>(emptyList()) }
    LaunchedEffect(link, revision) { if (link == LinkState.Online) listed = runCatching { hub.listedHosts() }.getOrDefault(emptyList()) }
    val new = listed.mapNotNull { l ->
        // A socket's path only means something on the computer that has it.
        val usable = l.endpoints.filter { a -> !a.startsWith("unix:") && runCatching { Address.candidates(a) }.isSuccess }
        if (usable.isEmpty() || l.hostId in ids || usable.any { plainHost(it) in mine }) null else l.label to usable
    }
    if (new.isNotEmpty()) Group("Also known to ${hub.host.name}", "Tap one to add it here.") {
        new.forEachIndexed { i, (label, addresses) ->
            if (i > 0) RowDivider()
            SettingRow(label, addresses.first(), { IconTile(Glyphs.Plus) }, onClick = { c.push(Screen.HostEditor(null, addresses.joinToString("\n"), label)) })
        }
    }
}

// ---- SSH ----

/** The short form of a public key that people compare, as ssh-keygen -l shows it. */
private fun fingerprint(blob: ByteArray) = "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(blob), Base64.NO_WRAP or Base64.NO_PADDING)

private fun algorithm(blob: ByteArray): String = runCatching {
    val n = java.nio.ByteBuffer.wrap(blob).int
    String(blob, 4, n)
}.getOrDefault("").let { a ->
    when {
        "ed25519" in a -> "Ed25519"
        "nistp" in a -> "ECDSA P-${a.substringAfter("nistp").take(3)}"
        "rsa" in a -> "RSA"
        else -> a.ifEmpty { "Key" }
    }
}

private fun blobOf(line: String): ByteArray? = runCatching { Base64.decode(line.split(' ')[1], Base64.DEFAULT) }.getOrNull()

/** A key by its kind and its fingerprint, in groups of four that can be read out. */
@Composable
private fun KeyFace(blob: ByteArray, title: String, icon: ImageVector = Glyphs.KeyRound) = Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp)) {
    Badge(icon, rx.success, rx.successSoft, 42.dp)
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(algorithm(blob), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        SelectionContainer { Text(fingerprint(blob), Modifier.padding(top = 7.dp), style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current, lineHeight = 18.sp), color = rx.secondary) }
    }
}

/** Which logins go without a key once it's gone. Null if none use it. */
private fun losing(users: List<Host>): String? {
    if (users.isEmpty()) return null
    val shown = users.take(if (users.size > 4) 3 else 4).map { it.name } + listOfNotNull(if (users.size > 4) count(users.size - 3, "other host") else null)
    val names = if (shown.size == 1) shown[0] else shown.dropLast(1).joinToString() + " and " + shown.last()
    return if (users.size == 1) "$names signs in with it, and needs another key or a password to connect after this." else "$names sign in with it, and need another key or a password to connect after this."
}

@Composable
private fun ImportedKey(c: Controller, k: SshKey, users: List<Host>, shut: Boolean) = Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    val store = c.graph.store
    var open by remember { mutableStateOf(false) }
    val blob = remember(k.publicKey) { blobOf(k.publicKey) }
    val use = if (users.isEmpty()) "No host uses it" else if (users.size == 1) "Used by ${users[0].name}" else "Used by ${count(users.size, "host")}"
    Row(Modifier.weight(1f).padding(start = 16.dp, top = 14.dp, bottom = 14.dp)) {
        if (shut) Badge(Glyphs.TriangleAlert, rx.danger, rx.dangerSoft, 42.dp) else Badge(Glyphs.KeyRound, rx.success, rx.successSoft, 42.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(k.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(blob?.let(::algorithm), use).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
            if (shut) Text("This device can’t open it. Import it again.", Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = rx.danger)
            if (blob != null) SelectionContainer { Text(fingerprint(blob), Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current, lineHeight = 18.sp), color = rx.secondary) }
        }
    }
    Box {
        IconTap(Glyphs.More, "Actions for ${k.label}", { open = true }, size = 18.dp)
        Menu(open, { open = false }) {
            if (blob != null) item("Copy public key", Glyphs.Copy) { c.copy(k.publicKey) }
            item("Rename…", Glyphs.Pencil) { c.ask = TextAsk("Rename key", "Name", "Rename", k.label) { store.renameKey(k.id, it) } }
            item("Remove…", Glyphs.Trash, danger = true) {
                c.confirm = Confirm("Remove “${k.label}”?", listOfNotNull(losing(users), "Rexile can’t get it back, so make sure you have a copy.").joinToString(" "), "Remove") {
                    c.attempt { withContext(Dispatchers.IO) { store.removeKey(k.id) } }
                }
            }
        }
    }
}

/** A switch for each imported key, under the one for this device's own. */
@Composable
internal fun ImportedKeys(c: Controller, chosen: List<String>, onChange: (String, Boolean) -> Unit) {
    val keys by c.graph.store.sshKeys.collectAsStateWithLifecycle()
    var shut by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(Unit) { shut = withContext(Dispatchers.IO) { c.graph.store.readKeys() } }
    keys.forEach { k ->
        key(k.id) {
            val blob = remember(k.publicKey) { blobOf(k.publicKey) }
            RowDivider()
            // The end of a fingerprint is enough to tell two keys apart.
            ToggleRow(k.label, k.id in chosen, if (k.id in shut || blob == null) "This device can’t open it" else "${algorithm(blob)} · …${fingerprint(blob).takeLast(8)}") { onChange(k.id, it) }
        }
    }
}

@Composable
internal fun SshPage(c: Controller) {
    val store = c.graph.store
    var version by remember { mutableIntStateOf(0) }
    val device = remember(version) { DeviceKey.exists() }
    val known by store.knownHosts.flow.collectAsStateWithLifecycle()
    var pem by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var curve by remember { mutableStateOf(DeviceKey.Curve.P256) }
    var creating by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    val from = remember { c.stack.getOrNull(c.stack.lastIndex - 1) }
    val keys by store.sshKeys.collectAsStateWithLifecycle()
    val hosts by store.hosts.flow.collectAsStateWithLifecycle()
    var shut by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(Unit) { shut = withContext(Dispatchers.IO) { store.readKeys() } }
    Group("This device’s key", "Android Keystore holds the private key. P-384 is available on devices that support it.", fluid = true) {
        if (device) {
            val line = remember(version) { DeviceKey.publicLine() }
            blobOf(line)?.let { KeyFace(it, "Made on this device") }
            RowDivider()
            CopyRow("Copy public key", "Add it to ~/.ssh/authorized_keys on the server") { c.copy(line) }
            RowDivider()
            SettingRow("Delete key", chevron = false, danger = true, onClick = {
                c.confirm = Confirm("Delete this SSH key?", losing(hosts.using(DEVICE_KEY)) ?: "You’ll need another way to sign in to computers that use this key.", "Delete") {
                    DeviceKey.delete()
                    version++
                }
            })
        } else {
            Text("A key is safer than a password. It’s made on this device and can’t leave it.", Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
            SegmentRow("Key type", DeviceKey.Curve.entries.map { it to "ECDSA P-${it.bits}" }, curve) { curve = it }
            BigButton(if (creating) "Creating" else "Create a key", {
                creating = true
                val chosen = curve
                c.attempt {
                    try {
                        withContext(Dispatchers.IO) { DeviceKey.create(chosen) }
                        version++
                    } finally {
                        creating = false
                    }
                }
            }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).fillMaxWidth(), busy = creating, height = 48.dp)
        }
    }
    if (keys.isNotEmpty()) Group("Imported keys", "Encrypted on this device. Each host’s settings say which ones it gets.") {
        keys.forEachIndexed { i, k ->
            key(k.id) {
                if (i > 0) RowDivider()
                ImportedKey(c, k, hosts.using(k.id), k.id in shut)
            }
        }
    }
    Column(Modifier.cascade().padding(bottom = 26.dp)) {
        Text("Import a private key", Modifier.fillMaxWidth().spotted("Import a private key").padding(start = 16.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp), color = rx.secondary)
        RexField("Private key", pem, { pem = it; error = null }, hint = "-----BEGIN OPENSSH PRIVATE KEY-----", lines = 4, error = error, mono = pem.isNotEmpty())
        Reveal(pem.isNotBlank()) {
            RexField("Name", label, { label = it }, Modifier.padding(top = 10.dp), "Work laptop")
            RexField("Passphrase", pass, { pass = it; error = null }, Modifier.padding(top = 10.dp), "If the key has one", secret = true)
            BigButton("Import", {
                importing = true
                c.attempt {
                    try {
                        val added = withContext(Dispatchers.IO) { store.importKey(label, pem, pass) }
                        // Whoever came here from a login wants the key for that one.
                        when (from) {
                            is Screen.HostEditor -> c.desk.host?.takeIf { it.at == from }?.let { d -> d.host = d.host.copy(ssh = d.host.ssh.withKey(added.id, true)) }
                            is Screen.Setup -> c.setup?.let { it.keys = (it.keys.orEmpty() + added.id).distinct() }
                            else -> {}
                        }
                        pem = ""
                        pass = ""
                        label = ""
                        shut = shut - added.id
                    } catch (e: IllegalArgumentException) {
                        error = e.message
                    } finally {
                        importing = false
                    }
                }
            }, Modifier.padding(top = 12.dp).fillMaxWidth(), height = 48.dp, busy = importing, enabled = !importing)
        }
    }
    Group("Trusted servers", if (known.isEmpty()) null else "Rexile refuses to connect if one of them shows another key.") {
        if (known.isEmpty()) Note(Glyphs.ShieldCheck, "None yet. Rexile asks about a server’s key the first time it connects over SSH, and remembers it here.", Modifier.padding(vertical = 10.dp))
        known.keys.sorted().forEachIndexed { i, h ->
            key(h) {
                if (i > 0) RowDivider()
                KnownServer(c, h, known.getValue(h)) { c.confirm = Confirm("Forget $h?", "The next connection asks you to check its key again.", "Forget") { store.knownHosts.update { it - h } } }
            }
        }
    }
}

@Composable
private fun KnownServer(c: Controller, name: String, key: String, onForget: () -> Unit) {
    val blob = remember(key) { runCatching { Base64.decode(key, Base64.DEFAULT) }.getOrDefault(ByteArray(0)) }
    val print = remember(key) { fingerprint(blob) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(algorithm(blob), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary)
            }
            Text(print, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current, lineHeight = 17.sp), color = rx.secondary)
        }
        IconTap(Glyphs.Copy, "Copy the fingerprint of $name", { c.copy(print) }, size = 18.dp)
        IconTap(Glyphs.Trash, "Forget $name", onForget, size = 18.dp)
    }
}

// ---- Tailscale ----

@Composable
internal fun TailscalePage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    var status by remember { mutableStateOf(TailStatus()) }
    VisibleEffect(ts.connected) { while (ts.connected) { status = c.graph.tailscale.status(); delay(4_000) } }
    val on = s.tailscaleEnabled
    val url = ts.authUrl
    val network by c.graph.network.collectAsStateWithLifecycle()
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(ts.backend, on) { slow = false; delay(15_000); slow = true }
    val waiting = on && !ts.connected && ts.error == null && url == null && ts.backend != "NeedsMachineAuth"
    // One card says how it is and has the one thing to do next.
    Column(Modifier.cascade().padding(bottom = 9.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(rx.card)) {
        Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            val tone = if (!on) rx.secondary else if (ts.error != null) rx.danger else if (ts.connected) rx.success else if (waiting) rx.accent else rx.warning
            val soft = if (!on) rx.control else if (ts.error != null) rx.dangerSoft else if (ts.connected) rx.successSoft else if (waiting) rx.accentSoft else rx.warningSoft
            Box(contentAlignment = Alignment.Center) {
                Badge(if (on && ts.error != null) Glyphs.TriangleAlert else Glyphs.Network, tone, soft, 52.dp)
                if (waiting) Spinner(Modifier.size(52.dp), rx.accent, 2.dp)
            }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(
                    when {
                        !on -> "Not in use"
                        ts.error != null -> "Tailscale didn’t start"
                        ts.connected -> status.dnsName.substringBefore('.').ifEmpty { "Connected" }
                        url != null -> "One sign-in to go"
                        ts.backend == "NeedsMachineAuth" -> "Needs approval"
                        ts.backend == "Starting" -> "Connecting to your tailnet"
                        else -> "Starting"
                    },
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        !on -> "Reach computers on your tailnet directly from Rexile."
                        ts.error != null -> ts.error.orEmpty()
                        ts.connected -> listOf(status.ip, status.tailnet.ifEmpty { status.user }).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "On your tailnet" }
                        url != null -> "Sign in to add this device to your tailnet."
                        ts.backend == "NeedsMachineAuth" -> "This device signed in, but the tailnet hasn’t let it join yet."
                        slow -> if (!network) "This device is offline." else "This is taking a while. ${ts.log.lastOrNull() ?: "Tailscale hasn’t said why."}"
                        else -> "This takes a few seconds."
                    },
                    Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, maxLines = 5, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val wide = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).fillMaxWidth()
        when {
            on && ts.error != null -> BigButton("Try again", { c.graph.tailscale.let { t -> c.attempt { t.stop(); t.start(s) } } }, wide, Glyphs.Refresh, height = 48.dp)
            on && url != null -> BigButton("Sign in to Tailscale", { CustomTabsIntent.Builder().build().launchUrl(c.context, Uri.parse(url)) }, wide, Glyphs.External, height = 48.dp)
            on && ts.backend == "NeedsMachineAuth" -> BigButton("Open the admin console", { c.visit("https://login.tailscale.com/admin/machines") }, wide, Glyphs.External, height = 48.dp)
            on && slow && waiting -> BigButton("Diagnostics", { c.push(Screen.Settings("diagnostics")) }, wide, Glyphs.Activity, main = false, height = 48.dp)
        }
        RowDivider(0.dp)
        ToggleRow("Use Built-in Tailscale", on) { v -> set { it.copy(tailscaleEnabled = v) } }
    }
    Text(
        if (on && ts.backend == "NeedsMachineAuth") "An admin of the tailnet approves new devices in the Tailscale admin console. Rexile connects on its own after that."
        else "Only Rexile uses this connection. If you already use the Tailscale app on this device, you can leave this off.",
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp), style = MaterialTheme.typography.bodySmall, color = rx.tertiary,
    )
    if (on && ts.connected) {
        Group("This device") {
            CopyRow("Name", status.dnsName.ifEmpty { "…" }) { c.copy(status.dnsName) }
            RowDivider()
            CopyRow("Address", status.ip.ifEmpty { "…" }) { c.copy(status.ip) }
            RowDivider()
            SettingRow("Account", value = status.user)
            if (status.relay.isNotEmpty()) { RowDivider(); SettingRow("Relay", value = status.relay) }
        }
        val hosts by c.graph.store.hosts.flow.collectAsStateWithLifecycle()
        val mine = hosts.flatMap { it.addresses }.map { plainHost(it).substringAfter('@') }.toSet()
        val peers = status.peers.sortedWith(compareBy({ !it.online }, { it.name }))
        if (peers.isNotEmpty()) Group("Devices", "Tap one to add it as a host.") {
            peers.take(40).forEachIndexed { i, p ->
                key(p.dnsName, p.ip) {
                    if (i > 0) RowDivider(66.dp)
                    val added = p.dnsName.trimEnd('.').lowercase() in mine || p.ip in mine
                    SettingRow(
                        p.name, listOf(p.os, if (!p.online) "offline" else if (p.direct.isNotEmpty()) "direct" else if (p.relay.isNotEmpty()) "through relay ${p.relay}" else "online").filter { it.isNotEmpty() }.joinToString(" · "),
                        { Box { IconTile(osIcon(p.os)); Dot(if (p.online) rx.success else rx.stroke, Modifier.align(Alignment.BottomEnd)) } }, value = if (added) "Added" else null, chevron = !added,
                        onClick = if (added) null else { { c.push(Screen.HostEditor(null, p.dnsName.ifEmpty { p.ip }, p.name)) } },
                    )
                }
            }
            if (peers.size > 40) Note(Glyphs.Info, "And ${count(peers.size - 40, "more device")}. Add them by address.", Modifier.padding(vertical = 6.dp))
        }
        Group { SettingRow("Sign out", chevron = false, danger = true, onClick = {
            c.confirm = Confirm("Sign out of Tailscale?", "This device leaves your tailnet. Hosts on it can’t be reached until you sign in again.", "Sign out") { c.attempt { c.graph.tailscale.logout(); set { it.copy(tailscaleEnabled = false) } } }
        }) }
    }
    Column(Modifier.cascade()) {
        Text("Advanced", Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp), color = rx.secondary)
        RexField("Preferred hostname", s.tailscaleHostname, { v -> set { it.copy(tailscaleHostname = v.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }) } }, Modifier.spotted("Preferred hostname").padding(bottom = 10.dp), remember { defaultTailnetName(c.context) })
        RexField("Control server", s.tailscaleControlUrl, { v -> set { it.copy(tailscaleControlUrl = v.trim()) } }, Modifier.spotted("Control server").padding(bottom = 16.dp), "Tailscale’s own, or a Headscale URL")
    }
    Group(footer = "These apply the next time the built-in Tailscale starts. Tailscale’s log upload is off unless you turn it on.") {
        ToggleRow("Send Logs to Tailscale", s.tailscaleLogs) { v -> set { it.copy(tailscaleLogs = v) } }
    }
}

@Composable
private fun Dot(color: Color, modifier: Modifier) = Box(modifier.offset(3.dp, 3.dp).size(12.dp).clip(CircleShape).background(rx.card).padding(2.dp).clip(CircleShape).background(color))

private fun osIcon(os: String): ImageVector = when (os.lowercase()) {
    "ios", "android" -> Glyphs.Smartphone
    "macos" -> Glyphs.Laptop
    "windows" -> Glyphs.Desktop
    "linux" -> Glyphs.Server
    else -> Glyphs.Desktop
}
