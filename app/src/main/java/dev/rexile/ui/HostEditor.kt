package dev.rexile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.data.Host
import dev.rexile.data.HostIcon
import dev.rexile.data.PortForward
import dev.rexile.data.ProxyKind
import dev.rexile.data.SshOptions
import dev.rexile.net.Address
import dev.rexile.net.DeviceKey
import dev.rexile.net.RexLink

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String = "", secret: Boolean = false, lines: Int = 1, keyboard: KeyboardType = KeyboardType.Text, error: String? = null) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(bottom = 10.dp), label = { Text(label) }, placeholder = { if (hint.isNotEmpty()) Text(hint, color = MaterialTheme.colorScheme.outline) },
    singleLine = lines == 1, minLines = lines, shape = MaterialTheme.shapes.medium, isError = error != null, supportingText = error?.let { { Text(it) } },
    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = if (secret) KeyboardType.Password else keyboard),
)

@Composable
fun HostEditorScreen(c: Controller, at: Screen.HostEditor) {
    val store = c.graph.store
    val old = remember { store.hosts.value.firstOrNull { it.id == at.hostId } }
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    var host by remember { mutableStateOf(old ?: Host(name = at.name, addresses = listOf(at.address), icon = if (at.address.startsWith("ssh://")) HostIcon.Server else HostIcon.Desktop)) }
    var addresses by rememberSaveable { mutableStateOf(host.addresses.joinToString("\n")) }
    var password by rememberSaveable { mutableStateOf(store.secret("ssh-password:${host.id}").orEmpty()) }
    var proxyPassword by rememberSaveable { mutableStateOf(store.secret("proxy-password:${host.id}").orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val list = addresses.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val ssh = list.any { it.startsWith("ssh://") }

    fun save() {
        val bad = list.firstNotNullOfOrNull { a -> runCatching { Address.candidates(a) }.exceptionOrNull()?.let { "$a: ${it.message ?: "not an address"}" } }
        if (list.isEmpty() || bad != null) {
            error = bad ?: "Enter at least one address."
            return
        }
        val id = host.id
        store.setSecret("ssh-password:$id", password.takeIf { ssh })
        store.setSecret("proxy-password:$id", proxyPassword.takeIf { ssh && host.ssh.proxy != ProxyKind.None })
        store.putHost(host.copy(name = host.name.trim().ifEmpty { RexLink.nameOf(list.first()) }, addresses = list, forwards = host.forwards.filter { it.localPort in 1..65535 && it.remotePort in 1..65535 }))
        c.home()
    }

    Page(if (old == null) "New host" else host.name, { c.back() }, actions = { RoundButton(Icons.Rounded.Check, "Save", ::save, container = MaterialTheme.colorScheme.primary, tint = MaterialTheme.colorScheme.onPrimary) }) {
        Column(Modifier.imePadding()) {
            Field("Name", host.name, { host = host.copy(name = it) }, "Studio")
            Field("Addresses, one per line", addresses, { addresses = it; error = null }, "https://studio-rex.tailnet.ts.net", lines = 2, keyboard = KeyboardType.Uri, error = error)
            Text(
                "Rexile tries them in order. Use a web address, a bare host name, or ssh://you@host to go through SSH.",
                Modifier.padding(horizontal = 14.dp).padding(bottom = 14.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (list.any(c.graph::needsTailscale) && !settings.tailscaleEnabled) Group(footer = "Skip this if the Tailscale app already connects this phone.") {
                SettingRow("This address is on a tailnet", "Set up Rexile's built-in Tailscale", onClick = { save(); if (error == null) c.push(Screen.Settings("tailscale")) })
            }
            Row(Modifier.padding(bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HostIcon.entries.forEach { i -> FilterChip(host.icon == i, { host = host.copy(icon = i) }, { Icon(i.vector(), i.name) }) }
            }
            if (ssh) {
                fun edit(f: (SshOptions) -> SshOptions) { host = host.copy(ssh = f(host.ssh)) }
                Text("SSH", Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Group {
                    ToggleRow("Sign in with this device's key", host.ssh.useKey, if (DeviceKey.exists() || store.secret("ssh-key") != null) "Ready" else "No key yet") { v -> edit { it.copy(useKey = v) } }
                    RowDivider()
                    SettingRow("SSH key and trusted hosts", onClick = { c.push(Screen.Settings("ssh")) })
                }
                Field("Password", password, { password = it }, "Optional", secret = true)
                Field("Jump hosts, one per line", host.ssh.jumps.joinToString("\n"), { v -> edit { it.copy(jumps = v.lines()) } }, "you@bastion.example.com:22", lines = 2)
                Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProxyKind.entries.forEach { k -> FilterChip(host.ssh.proxy == k, { edit { it.copy(proxy = k) } }, { Text(when (k) { ProxyKind.None -> "No proxy"; ProxyKind.Socks5 -> "SOCKS5"; ProxyKind.Http -> "HTTP" }) }) }
                }
                if (host.ssh.proxy != ProxyKind.None) {
                    Field("Proxy address", host.ssh.proxyAddress, { v -> edit { it.copy(proxyAddress = v) } }, "proxy.example.com:1080")
                    Field("Proxy user", host.ssh.proxyUser, { v -> edit { it.copy(proxyUser = v) } }, "Optional")
                    Field("Proxy password", proxyPassword, { proxyPassword = it }, "Optional", secret = true)
                }
            }
            Text("New terminals", Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Field("Shell", host.shell, { host = host.copy(shell = it) }, "The server's default")
            Field("Run first", host.startupCommand, { host = host.copy(startupCommand = it) }, "claude")
            Group("Port forwarding", "Opens a port on this phone that leads to one on the server. Links to localhost do this on their own.") {
                host.forwards.forEachIndexed { i, f ->
                    if (i > 0) RowDivider()
                    ForwardRow(f, { n -> host = host.copy(forwards = host.forwards.map { if (it.id == f.id) n else it }) }) { host = host.copy(forwards = host.forwards - f) }
                }
                if (host.forwards.isNotEmpty()) RowDivider()
                SettingRow("Add a port", chevron = false, onClick = { host = host.copy(forwards = host.forwards + PortForward(localPort = 3000, remotePort = 3000)) })
            }
            if (old != null) Group { SettingRow("Remove host", danger = true, chevron = false, onClick = { deleting = true }) }
        }
    }
    if (deleting) AlertDialog(
        { deleting = false }, title = { Text("Remove ${host.name}?") }, text = { Text("Its sessions keep running on the server. Only this phone forgets it.") },
        confirmButton = { TextButton({ deleting = false; store.removeHost(host.id); c.home() }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text("Keep") } },
    )
}

@Composable
private fun ForwardRow(f: PortForward, onChange: (PortForward) -> Unit, onRemove: () -> Unit) {
    var local by remember(f.id) { mutableStateOf(f.localPort.toString()) }
    var remote by remember(f.id) { mutableStateOf("${f.remoteHost}:${f.remotePort}") }
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(local, { v -> local = v.filter(Char::isDigit).take(5); onChange(f.copy(localPort = local.toIntOrNull() ?: 0)) }, Modifier.weight(0.7f), label = { Text("Phone") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        OutlinedTextField(
            remote, { v -> remote = v.trim(); onChange(f.copy(remoteHost = remote.substringBeforeLast(':', "127.0.0.1").ifEmpty { "127.0.0.1" }, remotePort = remote.substringAfterLast(':').toIntOrNull() ?: 0)) },
            Modifier.weight(1.3f).padding(start = 8.dp), label = { Text("Server") }, singleLine = true,
        )
        Switch(f.enabled, { onChange(f.copy(enabled = it)) }, Modifier.padding(start = 8.dp))
        IconButton(onRemove) { Icon(Icons.Rounded.Delete, "Remove port") }
    }
}
