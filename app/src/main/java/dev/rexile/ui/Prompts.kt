package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.PendingPrompt
import dev.rexile.core.*
import dev.rexile.net.HostKeyPrompt
import dev.rexile.net.SshQuestion
import dev.rexile.net.StartAnswer
import dev.rexile.net.StartQuestion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

// ---- What an action on the server asks ----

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
internal fun ServerPrompt(c: Controller, p: PendingPrompt) {
    key(p) { Prompt(c, p) }
}

@Composable
private fun Prompt(c: Controller, p: PendingPrompt) {
    val q = p.request.prompt
    val kind = q.str("kind")
    fun finish() = c.graph.prompts.update { l -> l - p }
    fun answer(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        p.hub.reply(p.request.callId, buildJsonObject(build))
        finish()
    }
    fun cancel() = answer { put("cancelled", true) }
    LaunchedEffect(Unit) {
        if (kind != "input" && kind != "pick") {
            p.hub.reply(p.request.callId, errorCode = "not_supported", message = "Rexile can’t show this kind of prompt.")
            finish()
        } else {
            delay(p.request.timeoutMs)
            finish()
        }
    }
    if (kind != "input" && kind != "pick") return
    val start = q.str("value").orEmpty()
    var text by remember { mutableStateOf(start) }
    val focus = remember { FocusRequester() }
    val feel = LocalFeel.current
    val items = remember { q.arr("items").objects() }
    val multiple = kind == "pick" && q.bool("multiple")
    val other = kind == "pick" && !multiple && q.bool("allow_other")
    val chosen = remember { mutableStateListOf<String>().apply { if (multiple) addAll(items.filter { it.bool("selected") }.mapNotNull { it.str("id") }) } }
    val types = kind == "input" || items.size > 7 || other
    FocusSoon(focus, types)
    val asker = p.request.action?.let { name -> p.hub.keymap.value?.actions?.firstOrNull { it.name == name }?.title ?: name }
    val label = q.str("confirm")
    fun send() = answer { put("text", text) }
    RexSheet(::cancel, q.str("title").orEmpty().ifEmpty { asker ?: "Rex asks" }, listOfNotNull(asker, p.hub.host.name).joinToString(" · "), lead = { Badge(if (kind == "input") Glyphs.Ask else Glyphs.Rows3) }, scroll = false) {
        if (kind == "input") Column(Modifier.imePadding()) {
            RexField(q.str("placeholder") ?: "Answer", text, { text = it }, container = rx.control, action = ImeAction.Done, onAction = ::send, focus = focus)
            BigButton(label ?: "Done", ::send, Modifier.fillMaxWidth().padding(top = 12.dp))
        } else Column(Modifier.imePadding()) {
            if (types || start.isNotEmpty()) SearchField(text, { text = it }, q.str("placeholder") ?: "Search", Modifier.padding(bottom = 8.dp), focus, rx.control)
            val hits = remember(text) { items.mapNotNull { i -> match(text, i.str("title") ?: i.str("id").orEmpty())?.let { Triple(i, it.at, it.score + 1_000) } ?: match(text, i.str("subtitle").orEmpty())?.let { Triple(i, IntArray(0), it.score) } }.let { l -> if (text.isBlank()) l else l.sortedByDescending { it.third } } }
            if (hits.isEmpty()) EmptyState(if (items.isEmpty()) "There’s nothing to choose from" else "Nothing matches “$text”", if (other && text.isNotBlank()) "You can use it as it is." else null, size = 72.dp)
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().clip(MaterialTheme.shapes.large)) {
                items(hits) { (i, at) ->
                    val id = i.str("id").orEmpty()
                    PromptRow(i, at, if (multiple) id in chosen else null) {
                        if (multiple) { feel(if (id in chosen) Feel.Off else Feel.On); if (id in chosen) chosen -= id else chosen += id }
                        else { feel(Feel.Confirm); answer { putJsonArray("ids") { add(id) } } }
                    }
                }
            }
            when {
                // The answer keeps the order of the items, not of the taps.
                multiple -> BigButton("${label ?: "Done"}${if (chosen.isEmpty()) "" else " (${chosen.size})"}", { answer { putJsonArray("ids") { items.mapNotNull { it.str("id") }.filter { it in chosen }.forEach { add(it) } } } }, Modifier.fillMaxWidth().padding(top = 10.dp))
                other && text.isNotBlank() -> BigButton(label ?: "Use “${text.take(18)}”", ::send, Modifier.fillMaxWidth().padding(top = 10.dp))
            }
        }
    }
}

@Composable
private fun PromptRow(i: JsonObject, at: IntArray, on: Boolean?, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).then(if (on != null) Modifier.toggleable(on, source, LocalIndication.current, role = Role.Checkbox) { onClick() } else Modifier.clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick))
            .heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        promptIcon(i.str("icon"))?.let { Box(Modifier.springy(source, 0.86f).padding(end = 12.dp).size(34.dp).clip(RoundedCornerShape(11.dp)).background(rx.control), contentAlignment = Alignment.Center) { Icon(it, null, Modifier.size(18.dp), tint = rx.secondary) } }
        Column(Modifier.weight(1f)) {
            Text(marked(i.str("title") ?: i.str("id").orEmpty(), at, rx.accent), style = MaterialTheme.typography.bodyLarge)
            i.str("subtitle")?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = rx.secondary) }
        }
        i.str("detail")?.let { Text(it, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary) }
        if (on != null) TickBox(on, Modifier.padding(start = 12.dp))
    }
}

/** A box that a check mark writes itself in. The row around it takes the tap. */
@Composable
internal fun TickBox(on: Boolean, modifier: Modifier = Modifier) {
    val back by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "box")
    val edge by animateColorAsState(if (on) rx.accent else rx.stroke, moving(Motion.tint()), label = "box edge")
    Box(modifier.pop(on, on).size(24.dp).clip(RoundedCornerShape(8.dp)).background(back).border(1.5.dp, edge, RoundedCornerShape(8.dp)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { Tick(on, 15.dp, rx.onAccent) }
}

// ---- Signing in over SSH ----

private fun linksIn(text: String) = Regex("https://[^\\s<>\"']+").findAll(text).map { dev.rexile.term.Links.trim(it.value) }.distinct().toList()

@Composable
private fun SshNotice(c: Controller, text: String, everyLink: Boolean) {
    SelectionContainer {
        Text(text.trim('\n'), Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(rx.well).padding(horizontal = 14.dp, vertical = 12.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMono.current))
    }
    if (everyLink) linksIn(text).forEach { l -> BigButton(l.removePrefix("https://").let { if (it.length > 34) it.take(33) + "…" else it }, { c.visit(l) }, Modifier.fillMaxWidth().padding(top = 8.dp), Glyphs.External, main = false, height = 46.dp) }
}

/** What a server says or asks while it lets this phone sign in over SSH. */
@Composable
internal fun SshQuestions(c: Controller) {
    val said by c.graph.sshPrompts.message.collectAsStateWithLifecycle()
    val asked by c.graph.sshPrompts.questions.collectAsStateWithLifecycle()
    asked.firstOrNull()?.let { q ->
        key(q) { SshSignIn(c, q, said?.takeIf { it.host == q.host }?.text) }
        return
    }
    said?.let { m ->
        // Many servers greet everyone. That's only worth reading when the login waits for something.
        var waiting by remember(m.host) { mutableStateOf(false) }
        LaunchedEffect(m.host) { delay(1_500); waiting = true }
        if (!waiting) return@let
        val links = remember(m) { linksIn(m.text) }
        RexDialog(
            { c.graph.sshPrompts.dismiss(m) }, "${m.host} says", icon = Glyphs.MessageSquare, confirm = if (links.size == 1) "Open link" else "OK", dismiss = "Copy", onDismiss = { c.copy(m.text) },
            onConfirm = { if (links.size == 1) c.visit(links[0]) else c.graph.sshPrompts.dismiss(m) },
        ) { SshNotice(c, m.text, everyLink = links.size > 1) }
    }
}

@Composable
private fun SshSignIn(c: Controller, q: SshQuestion, notice: String?) {
    val answers = remember { mutableStateListOf<String>().apply { repeat(q.fields.size) { add("") } } }
    val focus = remember { q.fields.map { FocusRequester() } }
    focus.firstOrNull()?.let { FocusSoon(it) }
    fun send() { q.answer.complete(answers.toList()) }
    RexSheet({ q.answer.complete(null) }, "Sign in to ${q.host}", lead = { Badge(Glyphs.KeyRound) }) {
        Column(Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (notice != null) Column { SshNotice(c, notice, everyLink = true) }
            if (q.text.isNotBlank()) Text(q.text, style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
            q.fields.forEachIndexed { i, (label, echo) ->
                val last = i == q.fields.lastIndex
                RexField(label.trim().trimEnd(':').ifEmpty { "Answer" }, answers[i], { answers[i] = it }, secret = !echo, container = rx.control, focus = focus[i], action = if (last) ImeAction.Go else ImeAction.Next, onAction = { if (last) send() else focus[i + 1].requestFocus() })
            }
            BigButton("Continue", ::send, Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
}

/** A fingerprint in groups of four, as people compare them with another screen. */
internal fun groups(fingerprint: String): Pair<String?, List<String>> {
    val kind = fingerprint.substringBefore(':', "").takeIf { it.isNotEmpty() && it.any(Char::isLetter) && it.length > 2 }
    val rest = if (kind != null) fingerprint.substringAfter(':') else fingerprint
    // An old MD5 one has groups of its own.
    return kind to if (':' in rest) rest.split(':').chunked(2) { it.joinToString(":") } else rest.chunked(4)
}

@Composable
internal fun SshTrust(c: Controller, k: HostKeyPrompt) {
    key(k) { Trust(c, k) }
}

@Composable
private fun Trust(c: Controller, k: HostKeyPrompt) {
    // It comes up by itself, maybe under a finger that was about to tap something else.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(800); ready = true }
    fun no() { k.answer.complete(false) }
    RexDialog(
        ::no, "Trust ${k.host}?", "This is the first connection to this server. Check that its key matches before you trust it.", Glyphs.ShieldCheck, "Trust", enabled = ready, dismiss = "Don’t connect", onConfirm = { k.answer.complete(true) },
    ) {
        val (kind, parts) = remember(k) { groups(k.fingerprint) }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(rx.well).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(listOfNotNull(k.algorithm, kind).joinToString(" · "), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconTap(Glyphs.Copy, "Copy the fingerprint", { c.copy(k.fingerprint) }, size = 17.dp)
            }
            Column(Modifier.clearAndSetSemantics { contentDescription = "Fingerprint ${k.fingerprint}" }, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                parts.chunked(4).forEachIndexed { i, line ->
                    Row {
                        line.forEachIndexed { n, g -> Text(g, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = LocalMono.current, fontSize = 16.sp, fontWeight = FontWeight.Medium), color = if ((i + n) % 2 == 0) rx.content else rx.secondary, maxLines = 1, softWrap = false) }
                        repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        val type = when { "ed25519" in k.algorithm -> "ed25519"; "ecdsa" in k.algorithm -> "ecdsa"; "rsa" in k.algorithm -> "rsa"; else -> null }
        if (type != null) {
            Text("On the server, this shows the same letters:", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
            Command(c, "ssh-keygen -lf /etc/ssh/ssh_host_${type}_key.pub")
        }
    }
}

/** Asks before Rexile starts a program on someone's computer, then waits with them until it's up. */
@Composable
internal fun StartRex(q: StartQuestion) {
    key(q) { Start(q) }
}

@Composable
private fun Start(q: StartQuestion) {
    // Like the question about a key, it can come up under a finger.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(800); ready = true }
    var always by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(q.answer.isCompleted) }
    if (starting) {
        var open by remember { mutableStateOf(!q.stopped.isCompleted) }
        fun stop() { open = false; q.stopped.complete(Unit) }
        if (open) RexDialog({}, "Starting Rex on ${q.host}", "This usually takes a few seconds.", dismiss = "Stop waiting", onDismiss = ::stop) {
            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), Alignment.Center) { Spinner(Modifier.size(28.dp), rx.accent, 2.5.dp) }
        }
        return
    }
    RexDialog(
        { q.answer.complete(StartAnswer.No) }, "Start Rex on ${q.host}?", "You’re signed in as ${q.login}, but Rex isn’t running there. Rexile can run this command for you:", Glyphs.Power, "Start", enabled = ready, dismiss = "Not now",
        onConfirm = { starting = true; q.answer.complete(if (always) StartAnswer.Always else StartAnswer.Once) },
    ) {
        Text(
            "rex server start", Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(rx.well).padding(horizontal = 14.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMono.current),
        )
        if (!q.staysOn) Text(
            "That computer can stop it once you’re signed out. To keep it running, use loginctl enable-linger there.",
            Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary,
        )
        val source = remember { MutableInteractionSource() }
        val feel = LocalFeel.current
        Row(
            Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).toggleable(always, source, LocalIndication.current, role = Role.Checkbox) { feel(if (it) Feel.On else Feel.Off); always = it }
                .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            TickBox(always)
            Text("Always start it on this host", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
