package dev.rexile.ui

import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.data.Settings
import dev.rexile.net.DeviceKey
import dev.rexile.net.RexLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val PAIR = "rex server tailscale on\nrex server tailscale pair"

@Composable
internal fun ConnectStep(c: Controller, s: Setup) {
    val focus = LocalFocusManager.current
    val hinted = remember(s.address) { Hints.address(s.address) }
    val login = s.way == ConnectWay.Address && hinted?.ssh != null
    Feels(SetupStep.Connect, if (s.problem == null) Mood.Calm else Mood.Worried, Offset(0.1f, 0.9f))
    StepPage(
        "Connect your computer", "First, run Rex by Superlogical on your computer.",
        actions = {
            if (s.way == ConnectWay.Scan) BigButton("Scan the code", { c.push(Screen.Scanner) }, Modifier.fillMaxWidth(), Glyphs.Scan, height = 54.dp)
            else BigButton(if (login) "Use SSH" else "Connect", { s.connect() }, Modifier.fillMaxWidth(), enabled = (if (s.way == ConnectWay.Ssh) s.login else s.address).isNotBlank(), height = 54.dp)
            if (!cramped()) SideButton("I don’t have Rex yet") { c.visit("https://www.superlogical.com/rex/docs/installation") }
        },
    ) {
        Segments(ConnectWay.entries.map { it to it.label }, s.way, { way ->
            if (s.way != way) {
                focus.clearFocus()
                if (way == ConnectWay.Ssh && login) s.useSsh(s.address)
                s.way = way
                s.problem = null
            }
        }, Modifier.padding(bottom = 16.dp))
        val moving = animated()
        AnimatedContent(
            s.way, transitionSpec = {
                val d = if (targetState > initialState) 1 else -1
                if (!moving) EnterTransition.None togetherWith ExitTransition.None using null
                else (fadeIn(tween(200, 60)) + slideInHorizontally(tween(280, 30, swift)) { it / 10 * d }) togetherWith (fadeOut(tween(80)) + slideOutHorizontally(tween(160, easing = swift)) { -it / 12 * d }) using SizeTransform(clip = false)
            }, label = "way",
        ) { way ->
            Column(Modifier.fillMaxWidth()) {
                when (way) {
                    ConnectWay.Scan -> ScanWay(c, s)
                    ConnectWay.Ssh -> SshWay(c, s)
                    ConnectWay.Address -> AddressWay(c, s, hinted)
                }
            }
        }
    }
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)

/** Looks at the clipboard, and only because someone asked for it. */
private fun pasteLink(c: Controller, s: Setup) {
    val text = c.context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c.context)?.toString()?.trim().orEmpty()
    val link = RexLink.parse(text)
    val hint = Hints.address(text)
    when {
        link != null -> c.handle(link)
        hint?.ssh != null -> s.useSsh(hint.ssh)
        // Something else that could be an address goes where it can be looked at.
        text.length in 2..200 && '\n' !in text && hint != null -> { s.way = ConnectWay.Address; s.address = text; s.problem = null }
        else -> c.toast("Copy a Rex link or computer address first.")
    }
}

@Composable
private fun ScanWay(c: Controller, s: Setup) {
    var reading by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val pick = rememberCodePicker(
        reading = { reading = it; if (it) problem = null },
        onError = { problem = it },
        onCode = { text ->
            val link = RexLink.parse(text)
            if (link != null) c.handle(link, scanned = fromRex(text, link))
            link != null
        },
    )
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card).padding(16.dp)) {
        Numbered(1, "In your computer’s terminal")
        Commands(c, PAIR, Modifier.padding(top = 12.dp))
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Numbered(2, "Scan the QR code")
                Text("Rexile can sign you in to Tailscale next.", Modifier.padding(start = 35.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
            }
            if (LocalDensity.current.fontScale <= 1.4f) CodePicture(Modifier.padding(start = 12.dp))
        }
    }
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        QuietAction(Glyphs.Image, if (reading) "Reading…" else "From a picture") { if (!reading) pick() }
        QuietAction(Glyphs.Paste, "Paste a link instead") { pasteLink(c, s) }
    }
    RevealOf(problem) { Text(it, Modifier.padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = rx.danger, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun QuietAction(icon: ImageVector, text: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    Row(Modifier.springy(source, 0.95f).clip(CircleShape).clickable(source, LocalIndication.current, role = Role.Button) { tap(); onClick() }.heightIn(min = 44.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(16.dp), tint = rx.secondary)
        Text(text, Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** What to type on the computer, with the ways to get it there. */
@Composable
private fun Commands(c: Controller, text: String, modifier: Modifier = Modifier) {
    val t = LocalTermTheme.current
    val font = LocalMono.current
    val ink = Color(t.foreground)
    val feel = LocalFeel.current
    var copied by remember { mutableIntStateOf(0) }
    var said by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied > 0) { said = true; delay(1_800); said = false } }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(t.background)).border(0.75.dp, rx.strokeSubtle, RoundedCornerShape(16.dp))) {
        // The prompt stays on the first line, even when Android's large text wraps a command.
        Column(Modifier.padding(horizontal = 12.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            val mono = TextStyle(fontFamily = font, fontSize = if (LocalDensity.current.fontScale > 1.25f) 12.sp else 13.sp, lineHeight = 19.sp)
            text.lines().forEach { command ->
                Row {
                    Text("$ ", Modifier.clearAndSetSemantics {}, color = Color(t.ansi[2]), style = mono)
                    Text(command, color = ink, style = mono)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.75.dp).background(ink.copy(alpha = 0.12f)))
        Row(Modifier.height(IntrinsicSize.Min)) {
            @Composable fun action(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
                val source = remember { MutableInteractionSource() }
                Row(Modifier.weight(1f).clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick).springy(source, 0.94f).heightIn(min = 46.dp).padding(horizontal = 8.dp), Arrangement.Center, Alignment.CenterVertically) {
                    SwapIcon(icon, tint, Modifier.size(16.dp))
                    Swap(label, Modifier.padding(start = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, 0.94f) { Text(it, color = tint, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp)) }
                }
            }
            val done = if (said) Color(t.ansi[2]) else ink.copy(alpha = 0.8f)
            action(if (said) Glyphs.Check else Glyphs.Copy, if (said) "Copied" else "Copy", done) { feel(Feel.Confirm); c.copy(text); copied++ }
            Box(Modifier.width(0.75.dp).fillMaxHeight().background(ink.copy(alpha = 0.12f)))
            action(Glyphs.Share, "Send", ink.copy(alpha = 0.8f)) {
                feel(Feel.Key)
                c.context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            }
        }
    }
}

/** The code as it looks in a terminal, in the corners of the scanner. A light goes over it twice. */
@Composable
private fun CodePicture(modifier: Modifier = Modifier) {
    val t = LocalTermTheme.current
    val code = remember { com.google.zxing.qrcode.encoder.Encoder.encode("rex server tailscale pair", com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.L).matrix }
    val sweep = remember { Animatable(0f) }
    if (animated()) LaunchedEffect(Unit) { delay(700); repeat(2) { sweep.snapTo(0f); sweep.animateTo(1f, tween(1_100, easing = FastOutSlowInEasing)); delay(250) }; sweep.snapTo(0f) }
    val ink = Color(t.foreground)
    val back = Color(t.background)
    val light = rx.accent
    val corner = rx.content
    Canvas(modifier.size(72.dp).clearAndSetSemantics {}) {
        val out = 1.5.dp.toPx()
        val r = 13.dp.toPx()
        val arm = 9.dp.toPx()
        repeat(4) { i ->
            rotate(90f * i) {
                drawPath(Path().apply { moveTo(out, r + arm); lineTo(out, r); quadraticTo(out, out, r, out); lineTo(r + arm, out) }, corner, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        inset(9.dp.toPx()) {
            drawRoundRect(back, cornerRadius = CornerRadius(5.dp.toPx()))
            val edge = 5.dp.toPx()
            val cell = (size.width - edge * 2) / code.width
            for (y in 0 until code.height) for (x in 0 until code.width) if (code.get(x, y).toInt() == 1) drawRect(ink, Offset(edge + x * cell, edge + y * cell), Size(cell + 0.6f, cell + 0.6f))
            val k = sweep.value
            if (k > 0f && k < 1f) {
                val y = size.height * k
                val tail = 18.dp.toPx()
                clipRect { drawRect(Brush.verticalGradient(listOf(light.copy(alpha = 0f), light.copy(alpha = 0.55f)), y - tail, y), Offset(0f, y - tail), Size(size.width, tail)) }
                drawLine(light, Offset(-3.dp.toPx(), y), Offset(size.width + 3.dp.toPx(), y), 1.5.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun Numbered(n: Int, text: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.sizeIn(minWidth = 24.dp, minHeight = 24.dp).clip(CircleShape).background(rx.content), contentAlignment = Alignment.Center) { Text("$n", color = rx.page, style = MaterialTheme.typography.labelMedium) }
    Text(text, Modifier.padding(start = 11.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun AddressWay(c: Controller, s: Setup, seen: Hinted?) {
    SetupField(
        "Address", s.address, { s.address = it; s.problem = null }, "studio-rex.your-tailnet.ts.net", KeyboardType.Uri, s.problem, focused = true, onGo = { s.connect() },
        trailing = {
            if (s.address.isEmpty()) IconTap(Glyphs.Paste, "Paste a link or an address", { pasteLink(c, s) }, size = 18.dp)
            else IconTap(Glyphs.Close, "Clear", { s.address = ""; s.problem = null }, size = 16.dp)
        },
    )
    if (s.problem == null) {
        Understood(seen, "Enter a Rex link, a web address or a computer name. For a name, Rexile tries HTTPS first, then port 7297.")
        if (s.address.trim().startsWith("http://", ignoreCase = true) && seen?.kind != Hinted.Kind.Tailnet) {
            Hint("HTTP is unencrypted. Use it only on a network you trust.", Modifier.padding(top = 8.dp))
        }
    }
}

/** Says what someone seems to have typed, or [otherwise] while that's nothing yet. */
@Composable
private fun Understood(seen: Hinted?, otherwise: String) {
    Swap(seen, Modifier.fillMaxWidth().padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, 0.97f) { h ->
        if (h == null) Text(otherwise, style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        else Row(verticalAlignment = Alignment.CenterVertically) {
            val tone = when (h.kind) { Hinted.Kind.Tailnet, Hinted.Kind.Link -> rx.success; Hinted.Kind.Doubt -> rx.warning; else -> rx.accent }
            Icon(h.kind.icon, null, Modifier.size(18.dp), tint = tone)
            Text(h.text, Modifier.weight(1f).padding(start = 11.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        }
    }
}

@Composable
private fun SshWay(c: Controller, s: Setup) {
    SetupField("Login", s.login, { s.login = it; s.problem = null }, "you@studio.local", KeyboardType.Email, s.problem, next = true, focused = s.login.isBlank())
    val seen = remember(s.login) { Hints.login(s.login) }
    if (s.problem == null) Box(Modifier.padding(bottom = 12.dp)) { Understood(seen, "Use you@host, you@host:2222 or paste an ssh command.") }
    SetupField("Password", s.password, { s.password = it }, "Leave empty to use a key", KeyboardType.Password, secret = true, onGo = { s.connect() })
    var key by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { key = withContext(Dispatchers.IO) { runCatching { if (DeviceKey.exists()) DeviceKey.publicLine() else null }.getOrNull() } }
    Column(Modifier.padding(top = 4.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card)) {
        val line = key
        if (line == null) SettingRow("Create a key for this phone", "Safer than a password. It can’t leave this phone.", { IconTile(Glyphs.Lock) }, chevron = false, onClick = {
            c.attempt { key = withContext(Dispatchers.IO) { DeviceKey.create(); DeviceKey.publicLine() } }
        }) else SettingRow("Send this phone’s public key", "Add it to ~/.ssh/authorized_keys on the computer.", { IconTile(Glyphs.Lock) }, chevron = false, onClick = {
            c.context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, line), null))
        }) { Icon(Glyphs.Share, null, Modifier.padding(start = 8.dp).size(18.dp), tint = rx.tertiary) }
        val keys = s.keys.orEmpty()
        ImportedKeys(c, keys) { id, on -> s.keys = if (on) keys + id else keys - id }
        RowDivider()
        SettingRow("Import a key or see trusted servers", onClick = { c.push(Screen.Settings("ssh")) })
    }
    Hint("Rexile finds the Rex socket over SSH. Check the server fingerprint before you accept it.", Modifier.padding(top = 12.dp))
}

@Composable
private fun SetupField(
    label: String, value: String, onChange: (String) -> Unit, hint: String, keyboard: KeyboardType, error: String? = null, secret: Boolean = false, next: Boolean = false, focused: Boolean = false, trailing: @Composable (() -> Unit)? = null, onGo: () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val moving = animated()
    LaunchedEffect(Unit) { if (focused) { if (moving) delay(220); runCatching { focus.requestFocus() } } }
    RexField(
        label, value, onChange, Modifier.padding(bottom = 10.dp), hint, error, secret, keyboard = keyboard, action = if (next) ImeAction.Next else ImeAction.Go, focus = focus,
        // Next goes on by itself, unless something else is asked of it.
        onAction = if (next) ({ focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down); Unit }) else onGo, trailing = trailing,
    )
}
