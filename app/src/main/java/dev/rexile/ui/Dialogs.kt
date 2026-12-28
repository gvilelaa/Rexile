package dev.rexile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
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
    c.palette?.let { CommandPalette(c, it) }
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
            confirmButton = { TextButton({ c.relayNotice = null; c.openSetup(SetupStep.Connect).offer("ssh://", name, connect = false) }) { Text("Use SSH") } },
            dismissButton = { TextButton({ c.relayNotice = null }) { Text("Close") } },
        )
    }
    c.details?.let { PaneDetails(c, it) }
    c.handoff?.let { HandoffSheet(c, it) }
    c.confirm?.let { q ->
        AlertDialog(
            { c.confirm = null }, title = { Text(q.title) }, text = { Text(q.text) },
            confirmButton = { TextButton({ c.confirm = null; q.run() }) { Text(q.button, color = if (q.danger) rx.danger else rx.accent) } },
            dismissButton = { TextButton({ c.confirm = null }) { Text("Cancel") } },
        )
    }
    c.ask?.let { q -> TextDialog(q.title, q.value, q.hint, q.button, { c.ask = null }, number = q.number, onDone = q.onDone) }
    Picker(c)
    val active by c.graph.activeWindow.collectAsStateWithLifecycle()
    if (active !== c) return
    SshQuestions(c)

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
private fun ConnectSheet(c: Controller) = ModalBottomSheet({ c.pairing = false }, shape = Sheet, containerColor = rx.raised, dragHandle = null) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
            Aurora(rx.isDark, Modifier.matchParentSize(), moving = animated())
            Mascot(104.dp, lively = true)
        }
        Column(Modifier.padding(horizontal = 22.dp).padding(top = 20.dp, bottom = 16.dp).navigationBarsPadding()) {
            Text("Connect to a host", style = MaterialTheme.typography.headlineSmall)
            Text("Scan the code from your Rex server, or enter its address.", Modifier.padding(top = 4.dp, bottom = 20.dp), color = rx.secondary)
            val clip = c.context.getSystemService(android.content.ClipboardManager::class.java)
            BigButton("Scan a QR code", { c.pairing = false; c.push(Screen.Scanner) }, Modifier.fillMaxWidth(), Glyphs.Scan)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Enter address", { c.pairing = false; c.push(Screen.HostEditor(null)) }, Modifier.weight(1f), main = false)
                BigButton("Paste link", {
                    val link = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c.context)?.toString()?.let(RexLink::parse)
                    if (link != null) c.handle(link) else c.toast("There's no Rex link on the clipboard")
                }, Modifier.weight(1f), main = false)
            }
        }
    }
}

@Composable
fun TextDialog(title: String, initial: String, hint: String, confirm: String, onClose: () -> Unit, allowEmpty: Boolean = false, number: Boolean = false, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); runCatching { focus.requestFocus() } }
    AlertDialog(
        onClose, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), placeholder = { Text(hint) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text)) },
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
    ModalBottomSheet({ c.handoff = null }, shape = Sheet, containerColor = rx.raised, dragHandle = null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 22.dp, bottom = 16.dp).navigationBarsPadding()) {
            Text("Hand off this pane", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("The other device gets focus on this pane in its session, and its size back.", Modifier.padding(top = 6.dp, bottom = 16.dp), color = rx.secondary)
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
                            c.graph.closeTerminal(at.hostId, at.blockId)
                            // Focus alone doesn't bring the session up there. The other app does that itself, if it lets this one ask.
                            val asked = runCatching { hub.handoff(p.id, at.sessionId, at.blockId, "session.select", buildJsonObject { put("session_id", at.sessionId); put("block_id", at.blockId) }) }
                            c.snackbar.showSnackbar(
                                if (asked.isSuccess) "${p.name} is showing it now"
                                else "Focused there. To bring it up too, turn on Remote Control in ${p.name}.",
                            )
                        }
                    })
                }
            }
        }
    }
}

/** The pictures that a prompt can name for its items. */
private fun promptIcon(name: String?): ImageVector? = when (name) {
    null -> null
    "document" -> Glyphs.File
    "folder" -> Glyphs.Folder
    "branch" -> Glyphs.Branch
    "terminal" -> Glyphs.Terminal
    "code" -> Glyphs.Code
    "server" -> Glyphs.Server
    "database" -> Glyphs.Database
    "package" -> Glyphs.Package
    "globe" -> Glyphs.Globe
    "link" -> Glyphs.Link
    "person" -> Glyphs.Person
    "tag" -> Glyphs.Tag
    "clock" -> Glyphs.History
    "star" -> Glyphs.Star
    "gear" -> Glyphs.Settings
    "plus" -> Glyphs.Plus
    else -> Glyphs.Zap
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
    fun cancel() = answer { put("cancelled", true) }
    LaunchedEffect(p.request.callId) {
        if (kind != "input" && kind != "pick") {
            p.hub.reply(p.request.callId, errorCode = "not_supported", message = "Rexile can't show this kind of prompt.")
            finish()
        } else {
            delay(p.request.timeoutMs)
            finish()
        }
    }
    if (kind != "input" && kind != "pick") return
    val start = q.str("value").orEmpty()
    // Whole, with the cursor at the end, so that typing goes on from it.
    var field by remember(p) { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }
    val focus = remember { FocusRequester() }
    val items = remember(p) { q.arr("items").objects() }
    val multiple = kind == "pick" && q.bool("multiple")
    val other = kind == "pick" && !multiple && q.bool("allow_other")
    val chosen = remember(p) { mutableStateListOf<String>().apply { if (multiple) addAll(items.filter { it.bool("selected") }.mapNotNull { it.str("id") }) } }
    LaunchedEffect(p) { if (kind == "input" || items.size > 7 || other) { delay(120); runCatching { focus.requestFocus() } } }
    val asker = p.request.action?.let { name -> p.hub.keymap.value?.actions?.firstOrNull { it.name == name }?.title ?: name }
    AlertDialog(
        ::cancel, title = { Text(q.str("title").orEmpty()) },
        text = {
            Column {
                Text(listOfNotNull(asker, p.hub.host.name).joinToString(" · "), Modifier.padding(bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                if (kind == "input" || items.size > 7 || other || start.isNotEmpty()) OutlinedTextField(
                    field, { field = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp).focusRequester(focus), placeholder = { Text(q.str("placeholder") ?: if (kind == "pick") "Search" else "") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { if (kind == "input") answer { put("text", field.text) } }),
                )
                if (kind == "pick") {
                    val shown = items.filter { i -> fuzzy(field.text, "${i.str("title") ?: i.str("id")} ${i.str("subtitle").orEmpty()}") > 0 }
                    if (shown.isEmpty()) Text(if (items.isEmpty()) "There's nothing to choose from." else "Nothing matches.", Modifier.padding(vertical = 12.dp), color = rx.secondary)
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(shown) { i ->
                            val id = i.str("id").orEmpty()
                            Row(
                                Modifier.fillMaxWidth().clickable { if (multiple) { if (id in chosen) chosen -= id else chosen += id } else answer { putJsonArray("ids") { add(id) } } }.padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (multiple) Checkbox(id in chosen, null)
                                promptIcon(i.str("icon"))?.let { Icon(it, null, Modifier.size(18.dp), tint = rx.secondary) }
                                Column(Modifier.weight(1f)) {
                                    Text(i.str("title") ?: id, style = MaterialTheme.typography.bodyLarge)
                                    i.str("subtitle")?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = rx.secondary) }
                                }
                                i.str("detail")?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = rx.secondary) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val label = q.str("confirm")
            when {
                kind == "input" -> TextButton({ answer { put("text", field.text) } }) { Text(label ?: "Done") }
                // The answer keeps the order of the items, not of the taps.
                multiple -> TextButton({ answer { putJsonArray("ids") { items.mapNotNull { it.str("id") }.filter { it in chosen }.forEach { add(it) } } } }) { Text("${label ?: "Done"} (${chosen.size})") }
                other && field.text.isNotBlank() -> TextButton({ answer { put("text", field.text) } }) { Text(label ?: "Use “${field.text.take(18)}”") }
            }
        },
        dismissButton = { TextButton(::cancel) { Text("Cancel") } },
    )
}

private fun linksIn(text: String) = Regex("https://[^\\s<>\"']+").findAll(text).map { dev.rexile.term.Links.trim(it.value) }.distinct().toList()

@Composable
private fun SshNotice(c: Controller, text: String, everyLink: Boolean) {
    SelectionContainer { Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
    if (everyLink) linksIn(text).forEach { l -> TextButton({ c.visit(l) }) { Text(l, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) } }
}

/** What a server says or asks while it lets this phone sign in over SSH. */
@Composable
private fun SshQuestions(c: Controller) {
    val said by c.graph.sshPrompts.message.collectAsStateWithLifecycle()
    val asked by c.graph.sshPrompts.questions.collectAsStateWithLifecycle()
    asked.firstOrNull()?.let { q ->
        val answers = remember(q) { mutableStateListOf<String>().apply { repeat(q.fields.size) { add("") } } }
        val notice = said?.takeIf { it.host == q.host }
        AlertDialog(
            { q.answer.complete(null) }, title = { Text("Sign in to ${q.host}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (notice != null) Column(Modifier.padding(bottom = 10.dp)) { SshNotice(c, notice.text, everyLink = true) }
                    if (q.text.isNotBlank()) Text(q.text, Modifier.padding(bottom = 10.dp))
                    q.fields.forEachIndexed { i, (label, echo) -> Field(label.trim().trimEnd(':').ifEmpty { "Answer" }, answers[i], { answers[i] = it }, secret = !echo) }
                }
            },
            confirmButton = { TextButton({ q.answer.complete(answers.toList()) }) { Text("Continue") } }, dismissButton = { TextButton({ q.answer.complete(null) }) { Text("Cancel") } },
        )
        return
    }
    said?.let { m ->
        // Many servers greet everyone. That's only worth reading when the login waits for something.
        var waiting by remember(m.host) { mutableStateOf(false) }
        LaunchedEffect(m.host) { delay(1_500); waiting = true }
        if (!waiting) return@let
        val links = remember(m) { linksIn(m.text) }
        AlertDialog(
            { c.graph.sshPrompts.dismiss(m) }, title = { Text("${m.host} says") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    SshNotice(c, m.text, everyLink = links.size > 1)
                }
            },
            confirmButton = { if (links.size == 1) TextButton({ c.visit(links[0]) }) { Text("Open") } else TextButton({ c.graph.sshPrompts.dismiss(m) }) { Text("OK") } },
            dismissButton = { TextButton({ c.copy(m.text) }) { Text("Copy message") } },
        )
    }
}
