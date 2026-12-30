package dev.rexile.ui

import android.content.ClipDescription
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.net.RexLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Everything that can appear over any screen. */
@Composable
fun Dialogs(c: Controller) {
    c.palette?.let { CommandPalette(c, it) }
    if (c.pairing) ConnectSheet(c)
    c.rename?.let { r ->
        TextDialog("Rename ${r.kind.name.lowercase()}", r.current, "Name", "Rename", { c.rename = null }) { v -> c.attempt { r.hub.setLabel(r.kind, r.sessionId, r.id, v) } }
    }
    c.newSessionOn?.let { NewSession(c, it) }
    c.relayNotice?.let { RelayNotice(c, it) }
    c.details?.let { PaneDetails(c, it) }
    c.handoff?.let { HandoffSheet(c, it) }
    c.agentMenu?.let { key(it) { AgentMenuSheet(c, it) } }
    c.confirm?.let { q ->
        RexDialog({ c.confirm = null }, q.title, q.text, icon = confirmIcon(q), confirm = q.button, danger = q.danger, onConfirm = { c.confirm = null; q.run() })
    }
    c.ask?.let { q -> TextDialog(q.title, q.value, q.hint, q.button, { c.ask = null }, number = q.number, onDone = q.onDone) }
    c.photoAsk?.let { PhotoDialog(it) }
    Picker(c)
    val active by c.graph.activeWindow.collectAsStateWithLifecycle()
    if (active !== c) return
    SshQuestions(c)

    val prompts by c.graph.prompts.collectAsStateWithLifecycle()
    prompts.firstOrNull()?.let { ServerPrompt(c, it) }

    val keys by c.graph.sshPrompts.pending.collectAsStateWithLifecycle()
    keys.firstOrNull()?.let { SshTrust(c, it) }

    val stopped by c.graph.sshPrompts.starts.questions.collectAsStateWithLifecycle()
    stopped.firstOrNull()?.let { StartRex(it) }
}

@Composable
private fun PhotoDialog(ask: PhotoAsk) {
    var smaller by remember(ask) { mutableStateOf(false) }
    RexDialog(
        { ask.answer.complete(null) }, if (ask.files == 1) "Send this photo?" else "Send ${ask.files} files?", ask.problem, Glyphs.Image, "Send", onConfirm = { ask.answer.complete(smaller) },
    ) { PhotoSize(ask.photos, ask.files, smaller) { smaller = it } }
}

/** The questions come from all over the app, and what the button says is what they're about. */
private fun confirmIcon(q: Confirm): ImageVector = q.button.lowercase().let { b ->
    when {
        "remove" in b || "delete" in b || "forget" in b -> Glyphs.Trash
        "close" in b -> Glyphs.CircleX
        "download" in b -> Glyphs.ArrowDown
        "open" in b -> if (q.danger) Glyphs.TriangleAlert else Glyphs.External
        "reset" in b -> Glyphs.RotateCcw
        else -> if (q.danger) Glyphs.TriangleAlert else Glyphs.Ask
    }
}

// ---- Typing something short ----

/** Puts the cursor in a field of a sheet once the sheet is on its way, so that the keyboard comes up with it. */
@Composable
internal fun FocusSoon(focus: FocusRequester, on: Boolean = true) = LaunchedEffect(focus) { if (on) { delay(90); runCatching { focus.requestFocus() } } }

/** Asks for one line of text, right above the keyboard. */
@Composable
fun TextDialog(title: String, initial: String, hint: String, confirm: String, onClose: () -> Unit, allowEmpty: Boolean = false, number: Boolean = false, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    FocusSoon(focus)
    val ready = allowEmpty || text.isNotBlank()
    fun done() { if (ready) { onClose(); onDone(text.trim()) } }
    RexSheet(onClose, title) {
        Column(Modifier.imePadding()) {
            // A long hint is an example, and stands where the text goes.
            val example = hint.length > 24 || number
            RexField(
                if (number) "Port" else if (example) "Text" else hint, text, { text = if (number) it.filter(Char::isDigit).take(5) else it }, hint = if (example) hint else "", mono = number, container = rx.control, whole = true,
                keyboard = if (number) KeyboardType.Number else KeyboardType.Text, action = ImeAction.Done, onAction = ::done, focus = focus,
                trailing = if (text.isNotEmpty()) ({ IconTap(Glyphs.Close, "Clear", { text = "" }, size = 16.dp) }) else null,
            )
            BigButton(confirm, ::done, Modifier.fillMaxWidth().padding(top = 12.dp), enabled = ready)
        }
    }
}

// ---- A new session ----

/** What can be started in a new session: a shell, or an agent by the command that everyone types for it. */
private val starters = listOf("claude", "codex", "gemini", "opencode", "pi", "cursor-agent", "amp", "copilot")

@Composable
private fun NewSession(c: Controller, hub: HostHub) {
    val st = remember(hub) { hub.state.value }
    // Where the panes of this host are. A project that's open now is the likeliest one to start something else in.
    val folders = remember(st) {
        val seen = c.recent.filter { it.hostId == hub.host.id }.mapNotNull { st.blocks[it.blockId] } + st.blocks.values
        seen.mapNotNull { b -> b.process?.cwd?.trimEnd('/')?.takeIf { it.isNotEmpty() && it != b.home?.trimEnd('/') }?.let { it to shortenHome(it, b.home) } }.distinctBy { it.first }.take(8)
    }
    // Those that this host is known to have come first.
    val agents = remember(st) {
        val here = st.blocks.values.map { Programs.find(it) }.filter { it.agent }.toSet()
        starters.map { it to Programs.find(BlockInfo(process = ProcessInfo(it, it, null, null, null))) }.sortedByDescending { it.second in here }.take(maxOf(5, here.size))
    }
    var name by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf<String?>(null) }
    var command by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    FocusSoon(focus)
    val called = folder?.let { browserPath(it).substringAfterLast('/') }
    fun start() { c.newSessionOn = null; c.createSession(hub, name.trim().ifEmpty { called.orEmpty() }, command, folder) }
    RexSheet({ c.newSessionOn = null }, "New session", "On ${hub.host.name}", lead = { Badge(hub.host.icon.vector()) }) {
        Column(Modifier.imePadding()) {
            RexField("Name", name, { name = it }, hint = called ?: "Such as a project", container = rx.control, action = ImeAction.Go, onAction = ::start, focus = focus)
            Legend("Start with")
            Side {
                Pick("Shell", command == null, { command = null }) { ProgramTile(Programs.shell, 22.dp, behind = rx.control) }
                agents.forEach { (run, p) -> Pick(p.name, command == run, { command = run }) { ProgramTile(p, 22.dp, behind = rx.control) } }
            }
            if (folders.isNotEmpty()) {
                Legend("In the folder")
                Side {
                    Pick("Home", folder == null, { folder = null }) { Icon(Glyphs.FolderOpen, null, Modifier.size(16.dp), tint = rx.secondary) }
                    folders.forEach { (path, short) -> Pick(short, folder == path, { folder = path }, mono = true) { Icon(Glyphs.Folder, null, Modifier.size(16.dp), tint = rx.secondary) } }
                }
            }
            BigButton("Start", ::start, Modifier.fillMaxWidth().padding(top = 18.dp))
        }
    }
}

@Composable
internal fun Legend(text: String) = Text(text, Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.labelMedium, color = rx.secondary)

/** Choices in a line that goes on past the edge of the sheet. */
@Composable
private fun Side(content: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(7.dp), Alignment.CenterVertically, content)

@Composable
private fun Pick(text: String, on: Boolean, onClick: () -> Unit, mono: Boolean = false, lead: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    val back by animateColorAsState(if (on) rx.accentSoft else rx.control, moving(Motion.tint()), label = "pick")
    val ink by animateColorAsState(if (on) rx.accent else rx.content, moving(Motion.tint()), label = "pick ink")
    Row(
        Modifier.springy(source, 0.94f).clip(CircleShape).background(back).selectable(on, source, null, role = Role.RadioButton) { if (!on) feel(Feel.Tick); onClick() }.heightIn(min = 44.dp).padding(start = 11.dp, end = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lead()
        Text(text, Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelLarge.let { if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalMono.current) else it }, color = ink, maxLines = 1)
    }
}

// ---- Connecting ----

@Composable
private fun ConnectSheet(c: Controller) {
    val clip = c.context.getSystemService(android.content.ClipboardManager::class.java)
    // Only whether there's text. Reading it makes Android tell the person so, and that should follow their tap.
    val pastes = remember { clip.primaryClipDescription?.let { it.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) || it.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) || it.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST) } == true }
    RexSheet({ c.pairing = false }) {
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(148.dp).clip(RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
            Aurora(rx.isDark, Modifier.matchParentSize(), moving = animated())
            Pet(104.dp)
        }
        Text("Connect to a host", Modifier.fillMaxWidth().padding(top = 20.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text("Scan the code from your Rex server, or enter its address.", Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 20.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, textAlign = TextAlign.Center)
        BigButton("Scan a QR code", { c.pairing = false; c.push(Screen.Scanner) }, Modifier.fillMaxWidth(), Glyphs.Scan)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("Address", { c.pairing = false; c.push(Screen.HostEditor(null)) }, Modifier.weight(1f), Glyphs.Keyboard, main = false)
            BigButton("Paste link", {
                val link = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c.context)?.toString()?.let(RexLink::parse)
                if (link != null) c.handle(link) else c.toast("There’s no Rex link on the clipboard")
            }, Modifier.weight(1f), Glyphs.Paste, main = false, enabled = pastes)
        }
    }
}

@Composable
private fun RelayNotice(c: Controller, name: String) = RexDialog(
    { c.relayNotice = null }, "Rexile can’t use this code",
    "The code pairs directly with $name through Superlogical’s relays. How a device proves itself inside that connection isn’t published, so only Rex’s own apps can use it.",
    Glyphs.Unplug, "Use SSH", dismiss = "Close", onConfirm = { c.relayNotice = null; c.openSetup(SetupStep.Connect).offer("ssh://", name, connect = false) },
) {
    Text("You can still connect. Turn on Tailscale for the server, and scan the code from the second command:", style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
    Command(c, "rex server tailscale on")
    Command(c, "rex server tailscale pair")
    Text("Or add the machine with its ssh:// address.", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
}

/** Something to type on a computer, which a tap copies. */
@Composable
internal fun Command(c: Controller, text: String, modifier: Modifier = Modifier) {
    var times by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    LaunchedEffect(times) { if (times > 0) { done = true; delay(1_500); done = false } }
    Row(
        modifier.padding(top = 8.dp).fillMaxWidth().springy(source, 0.98f).clip(RoundedCornerShape(14.dp)).background(rx.well).clickable(source, LocalIndication.current, onClickLabel = "Copy", role = Role.Button) { feel(Feel.Key); c.copy(text); times++ }
            .heightIn(min = 48.dp).padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMono.current), color = rx.content)
        SwapIcon(if (done) Glyphs.Check else Glyphs.Copy, if (done) rx.success else rx.secondary, Modifier.padding(start = 12.dp).size(17.dp))
    }
}

// ---- Handing off ----

private enum class Sending { No, Going, Done, Half }

@Composable
private fun HandoffSheet(c: Controller, at: Screen.Terminal) {
    val hub = c.graph.hub(at.hostId) ?: return
    var clients by remember { mutableStateOf<List<HostHub.PeerClient>?>(null) }
    var look by remember { mutableIntStateOf(0) }
    LaunchedEffect(at, look) { clients = null; clients = runCatching { hub.clients().filter { it.kind == "app" && it.id != hub.clientId } }.getOrElse { if (it is CancellationException) throw it; emptyList() } }
    var to by remember { mutableStateOf<HostHub.PeerClient?>(null) }
    var state by remember { mutableStateOf(Sending.No) }
    var problem by remember { mutableStateOf<String?>(null) }
    val feel = LocalFeel.current
    fun close() { if (c.handoff == at) c.handoff = null }
    fun send(p: HostHub.PeerClient) {
        if (state != Sending.No) return
        to = p
        state = Sending.Going
        problem = null
        c.attempt {
            try {
                hub.focusBlock(at.sessionId, at.blockId)
            } catch (e: Exception) {
                if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                state = Sending.No
                problem = "${hub.host.name} didn’t answer, so nothing was handed off. Try again."
                feel(Feel.Reject)
                return@attempt
            }
            c.home()
            c.graph.closeTerminal(at.hostId, at.blockId)
            // Focus alone doesn't bring the session up there. The other app does that itself, if it lets this one ask.
            val asked = runCatching { hub.handoff(p.id, at.sessionId, at.blockId, "session.select", buildJsonObject { put("session_id", at.sessionId); put("block_id", at.blockId) }) }
            state = if (asked.isSuccess) Sending.Done else Sending.Half
            feel(Feel.Confirm)
            if (asked.isSuccess) { delay(1_300); close() }
        }
    }
    RexSheet(::close, "Hand off this pane", "The other device gets focus on this pane in its session, and its size back.", lead = { Badge(Glyphs.Handoff) }) {
        val list = clients
        when {
            state == Sending.Done || state == Sending.Half -> Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                var drawn by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { drawn = true }
                Box(Modifier.popIn().size(64.dp).clip(CircleShape).background(rx.successSoft), contentAlignment = Alignment.Center) { Tick(drawn, 30.dp, rx.success) }
                val name = to?.name.orEmpty()
                Text(if (state == Sending.Done) "$name is showing it now" else "Focused on $name", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                if (state == Sending.Half) {
                    Text("To bring it up there too, turn on Remote Control in $name.", Modifier.padding(top = 4.dp, bottom = 18.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, textAlign = TextAlign.Center)
                    BigButton("Done", ::close, Modifier.fillMaxWidth(), main = false)
                }
            }
            list == null -> WaitingRows(2)
            list.isEmpty() -> EmptyState("No other device is here", "Open Rex on another computer, phone or tablet and connect it to ${hub.host.name}.", size = 84.dp) { BigButton("Look again", { look++ }, main = false, height = 44.dp, icon = Glyphs.Refresh) }
            else -> {
                Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.control)) {
                    list.forEachIndexed { i, p ->
                        if (i > 0) RowDivider(66.dp)
                        val mine = to?.id == p.id && state == Sending.Going
                        val source = remember(p.id) { MutableInteractionSource() }
                        Row(
                            Modifier.fillMaxWidth().clickable(source, LocalIndication.current, state == Sending.No, onClickLabel = "Hand off", role = Role.Button) { feel(Feel.Key); send(p) }.heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.springy(source, 0.9f)) { Badge(deviceIcon(p), rx.secondary, rx.pressed, 38.dp) }
                            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                (if (mine) "Handing off…" else p.platform?.let(::platformName))?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (mine) rx.accent else rx.secondary) }
                            }
                            if (mine) Spinner(Modifier.size(20.dp), rx.accent, 2.dp) else Icon(Glyphs.ArrowUpRight, null, Modifier.leaning(source).size(18.dp), tint = rx.tertiary)
                        }
                    }
                }
                RevealOf(problem) { Text(it, Modifier.padding(horizontal = 6.dp, vertical = 10.dp).shake(it), style = MaterialTheme.typography.bodySmall, color = rx.danger) }
            }
        }
    }
}

private fun deviceIcon(p: HostHub.PeerClient): ImageVector = "${p.platform} ${p.name}".lowercase().let { s ->
    when {
        "ipad" in s || "tablet" in s -> Glyphs.MonitorSmartphone
        "ios" in s || "iphone" in s || "android" in s || "phone" in s -> Glyphs.Smartphone
        "book" in s || "laptop" in s -> Glyphs.Laptop
        else -> Glyphs.Desktop
    }
}

/** Platforms come as a server names them, such as darwin_arm64. */
private fun platformName(s: String) = when (s.substringBefore('_').substringBefore('-').lowercase()) {
    "darwin", "macos" -> "macOS"
    "ios" -> "iOS"
    "ipados" -> "iPadOS"
    "windows" -> "Windows"
    "linux" -> "Linux"
    "android" -> "Android"
    else -> s
}
