package dev.rexile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.PendingPrompt
import dev.rexile.core.HostHub
import dev.rexile.core.arr
import dev.rexile.core.bool
import dev.rexile.core.objects
import dev.rexile.core.str
import dev.rexile.net.RexLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Everything that can appear over any screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Dialogs(c: Controller) {
    if (c.palette) CommandPalette(c)
    if (c.pairing) ConnectSheet(c)
    c.rename?.let { r ->
        TextDialog("Rename ${r.kind.name.lowercase()}", r.current, "Name", "Rename", { c.rename = null }) { v -> c.attempt { r.hub.setLabel(r.kind, r.sessionId, r.id, v) } }
    }
    c.newSessionOn?.let { h -> TextDialog("New session on ${h.host.name}", "", "Name, such as a project", "Start", { c.newSessionOn = null }, allowEmpty = true) { v -> c.createSession(h, v) } }
    c.relayNotice?.let { name ->
        AlertDialog(
            { c.relayNotice = null }, title = { Text("Rexile can't use this code") },
            text = {
                Text(
                    "The code pairs directly with $name through Superlogical's relays. How a device proves itself inside that connection isn't published, so only Rex's own apps can use it.\n\n" +
                        "You can still connect: turn on Tailscale for the server with\nrex server tailscale on\nand scan the code from\nrex server tailscale pair\n\nOr add the machine with its ssh:// address.",
                )
            },
            confirmButton = { TextButton({ c.relayNotice = null; c.push(Screen.HostEditor(null, "ssh://", name)) }) { Text("Use SSH") } },
            dismissButton = { TextButton({ c.relayNotice = null }) { Text("Close") } },
        )
    }
    c.handoff?.let { HandoffSheet(c, it) }

    val prompts by c.graph.prompts.collectAsStateWithLifecycle()
    prompts.firstOrNull()?.let { ServerPrompt(c, it) }

    val keys by c.graph.sshPrompts.pending.collectAsStateWithLifecycle()
    keys.firstOrNull()?.let { k ->
        AlertDialog(
            { k.answer.complete(false) }, title = { Text("Trust ${k.host}?") },
            text = {
                Column {
                    Text("This is the first connection to this server. Check that its key matches before you trust it.")
                    Text(k.algorithm, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.labelMedium)
                    Text(k.fingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton({ k.answer.complete(true) }) { Text("Trust") } }, dismissButton = { TextButton({ k.answer.complete(false) }) { Text("Don't connect") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectSheet(c: Controller) = ModalBottomSheet({ c.pairing = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 20.dp).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Mascot(92.dp, Modifier.padding(bottom = 14.dp), lively = true)
        Text("Connect to a host", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("Scan the code from your Rex server, or enter its address.", Modifier.padding(top = 6.dp, bottom = 22.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        val clip = c.context.getSystemService(android.content.ClipboardManager::class.java)
        OutlinedButton({ c.pairing = false; c.push(Screen.HostEditor(null)) }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Enter an address") }
        OutlinedButton({
            val link = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c.context)?.toString()?.let(RexLink::parse)
            if (link != null) c.handle(link) else c.toast("There's no Rex link on the clipboard")
        }, Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 52.dp)) { Text("Paste a link") }
        Button({ c.pairing = false; c.push(Screen.Scanner) }, Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(20.dp))
            Text("Scan a QR code", Modifier.padding(start = 10.dp))
        }
    }
}

@Composable
fun TextDialog(title: String, initial: String, hint: String, confirm: String, onClose: () -> Unit, allowEmpty: Boolean = false, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); runCatching { focus.requestFocus() } }
    AlertDialog(
        onClose, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), placeholder = { Text(hint) }, singleLine = true) },
        confirmButton = { TextButton({ onClose(); onDone(text.trim()) }, enabled = allowEmpty || text.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HandoffSheet(c: Controller, at: Screen.Terminal) {
    val hub = c.graph.hub(at.hostId) ?: return
    var clients by remember { mutableStateOf<List<HostHub.PeerClient>?>(null) }
    LaunchedEffect(at) { clients = runCatching { hub.clients().filter { it.kind == "app" && it.id != hub.clientId } }.getOrDefault(emptyList()) }
    ModalBottomSheet({ c.handoff = null }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            Text("Hand off this pane", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("The other device gets focus on this pane in its session, and its size back.", Modifier.padding(top = 6.dp, bottom = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            val list = clients
            if (list != null && list.isEmpty()) Text("No other Rex app is connected to ${hub.host.name}.")
            Group {
                list?.forEachIndexed { i, p ->
                    if (i > 0) RowDivider()
                    SettingRow(p.name, p.platform, onClick = {
                        c.handoff = null
                        c.attempt {
                            hub.focusBlock(at.sessionId, at.blockId)
                            c.home()
                            c.graph.closeTerminal(at.blockId)
                            c.snackbar.showSnackbar("Handed off to ${p.name}")
                        }
                    })
                }
            }
        }
    }
}

/** A question from an action in the server's config file, such as a branch name. */
@Composable
private fun ServerPrompt(c: Controller, p: PendingPrompt) {
    val q = p.request.prompt
    val kind = q.str("kind")
    fun finish() = c.graph.prompts.update { l -> l - p }
    fun answer(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        p.hub.reply(p.request.callId, buildJsonObject(build))
        finish()
    }
    LaunchedEffect(p.request.callId) {
        if (kind != "input" && kind != "pick") {
            p.hub.reply(p.request.callId, errorCode = "not_supported", message = "Rexile can't show this kind of prompt.")
            finish()
        } else {
            delay(p.request.timeoutMs)
            finish()
        }
    }
    if (kind == "input") {
        var text by remember(p) { mutableStateOf(q.str("value").orEmpty()) }
        AlertDialog(
            { answer { put("cancelled", true) } }, title = { Text(q.str("title").orEmpty()) },
            text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text(q.str("placeholder").orEmpty()) }, singleLine = true) },
            confirmButton = { TextButton({ answer { put("text", text) } }) { Text(q.str("confirm") ?: "Done") } }, dismissButton = { TextButton({ answer { put("cancelled", true) } }) { Text("Cancel") } },
        )
    } else if (kind == "pick") {
        val items = q.arr("items").objects()
        val multiple = q.bool("multiple")
        val chosen = remember(p) { mutableStateListOf<String>().apply { addAll(items.filter { it.bool("selected") }.mapNotNull { it.str("id") }) } }
        var search by remember(p) { mutableStateOf("") }
        AlertDialog(
            { answer { put("cancelled", true) } }, title = { Text(q.str("title").orEmpty()) },
            text = {
                Column {
                    if (items.size > 7 || q.bool("allow_other")) OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp), placeholder = { Text(q.str("placeholder") ?: "Search") }, singleLine = true)
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(items.filter { fuzzy(search, "${it.str("title")} ${it.str("subtitle").orEmpty()}") > 0 }) { i ->
                            val id = i.str("id").orEmpty()
                            Row(
                                Modifier.fillMaxWidth().clickable { if (multiple) { if (id in chosen) chosen -= id else chosen += id } else answer { putJsonArray("ids") { add(id) } } }.padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (multiple) Checkbox(id in chosen, null)
                                Column(Modifier.weight(1f)) {
                                    Text(i.str("title").orEmpty(), style = MaterialTheme.typography.bodyLarge)
                                    i.str("subtitle")?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                }
                                i.str("detail")?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (multiple) TextButton({ answer { putJsonArray("ids") { chosen.forEach { add(it) } } } }) { Text(q.str("confirm") ?: "Done") }
                else if (q.bool("allow_other") && search.isNotBlank()) TextButton({ answer { put("text", search) } }) { Text("Use “${search.take(18)}”") }
            },
            dismissButton = { TextButton({ answer { put("cancelled", true) } }) { Text("Cancel") } },
        )
    }
}
