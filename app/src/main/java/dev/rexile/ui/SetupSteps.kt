package dev.rexile.ui

import android.content.ClipboardManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.Choice
import dev.rexile.core.HostState
import dev.rexile.core.LinkState
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.net.DeviceKey
import dev.rexile.net.RexLink
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---- Connect ----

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
private fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)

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
private fun QuietAction(icon: ImageVector, text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    Row(modifier.springy(source, 0.95f).clip(CircleShape).clickable(source, LocalIndication.current, role = Role.Button) { tap(false); onClick() }.heightIn(min = 44.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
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
private fun Numbered(n: Int, text: String, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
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
private fun Understood(seen: Hinted?, otherwise: String?) {
    if (seen == null && otherwise == null) return
    Swap(seen, Modifier.fillMaxWidth().padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, 0.97f) { h ->
        if (h == null) Text(otherwise.orEmpty(), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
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
        if (line == null) SettingRow("Create a key for this phone", "Safer than a password. It can’t leave this phone.", { IconTile(Glyphs.Lock, 0xFF6C8CF0, 0xFF3B57C4) }, chevron = false, onClick = {
            c.attempt { key = withContext(Dispatchers.IO) { DeviceKey.create(); DeviceKey.publicLine() } }
        }) else SettingRow("Send this phone’s public key", "Add it to ~/.ssh/authorized_keys on the computer.", { IconTile(Glyphs.Lock, 0xFF6C8CF0, 0xFF3B57C4) }, chevron = false, onClick = {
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

// ---- Link ----

/** Where a connection is, in the terms of someone who waits for it. */
private enum class Leg { Trying, Tailnet, SigningIn, Approval, Failed, Online }

@Composable
internal fun LinkStep(c: Controller, s: Setup) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val hub = hubs.firstOrNull { it.host.id == s.hostId }
    if (hub == null) {
        // The list follows a moment after the host is saved. If it doesn't, the host is gone.
        LaunchedEffect(s.hostId) { delay(1_500); if (s.step == SetupStep.Link) s.go(SetupStep.Connect) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(Modifier.size(26.dp), rx.accent, 2.dp) }
        return
    }
    val st by hub.state.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val network by c.graph.network.collectAsStateWithLifecycle()
    val name = hub.host.name.ifBlank { "your computer" }
    val onTailnet = remember(hub.host.addresses) { hub.host.addresses.any(c.graph::needsTailscale) }
    val vpn = remember(network) { c.context.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true } }
    val through = onTailnet && settings.tailscaleEnabled
    val tailError = ts.error.takeIf { through }
    val leg = when {
        st.link == LinkState.Online -> Leg.Online
        !network -> Leg.Failed
        through && !ts.connected && tailError == null -> if (ts.backend == "NeedsMachineAuth") Leg.Approval else Leg.SigningIn
        onTailnet && !settings.tailscaleEnabled && !vpn && !s.ownTailnet -> Leg.Tailnet
        st.link == LinkState.Failed || st.error != null || tailError != null -> Leg.Failed
        else -> Leg.Trying
    }
    val reached by remember(hub) { hub.reached }.collectAsStateWithLifecycle(false)
    val stages = if (through) listOf("Joining" to "Joined", "Looking" to "Found", "Signing in" to "Ready") else listOf("Looking" to "Found", "Signing in" to "Signed in", "Loading" to "Ready")
    val stage = when {
        leg == Leg.Online -> 3
        leg == Leg.Failed -> 0
        through -> if (!ts.connected) 0 else if (reached) 2 else 1
        !reached -> 0
        else -> if (st.serverHostId != null) 2 else 1
    }
    val feel = LocalFeel.current
    val guide = LocalGuide.current
    val moves = animated()
    LaunchedEffect(leg) {
        if (s.step != SetupStep.Link) return@LaunchedEffect
        guide?.sky = 0f
        if (leg == Leg.Failed) feel(Feel.Reject)
        if (leg != Leg.Online) return@LaunchedEffect
        s.connected()
        feel(Feel.Confirm)
        if (!moves) return@LaunchedEffect
        delay(260)
        guide?.sky = 0.55f
        launch { guide?.petting?.bounce?.hop(0.16f) }
        guide?.call()
        guide?.sky = 0.12f
    }
    DisposableEffect(guide) { onDispose { guide?.sky = 0f; guide?.signal = null } }
    // Someone who asked to sign in gets the page as soon as Tailscale has one.
    LaunchedEffect(ts.authUrl, s.signingIn, leg) {
        val url = ts.authUrl
        if (s.step == SetupStep.Link && leg == Leg.SigningIn && s.signingIn && url != null) {
            s.signingIn = false
            c.visit(url)
        }
    }
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(leg) { slow = false; if (leg == Leg.Trying) { delay(8_000); slow = true } }
    val ssh = hub.host.addresses.any { it.startsWith("ssh://") }
    val problem = if (!network) "This device is offline." else tailError ?: st.error ?: "Nothing answered."
    val advice = remember(problem, ssh, onTailnet, st.blockedByRules) {
        Hints.advice(problem, ssh, onTailnet, st.blockedByRules)
    }
    val titleName = if (name.length > 28) name.take(25) + "…" else name

    StepPage(
        when (leg) {
            Leg.Online -> "You’re connected"
            Leg.Tailnet -> "Join your tailnet"
            Leg.SigningIn -> "Signing in to Tailscale"
            Leg.Approval -> "Waiting for approval"
            Leg.Failed -> if (network) "Can’t reach $titleName" else "No network connection"
            Leg.Trying -> "Connecting to $titleName"
        },
        when (leg) {
            Leg.Online -> arrival(name, st, s.brief)
            Leg.Tailnet -> "$name is on a private Tailscale network. Sign in with the same account here, or use the Tailscale app."
            Leg.SigningIn -> if (ts.authUrl != null) "Sign in using your browser, then come back. Rexile connects automatically." else "Getting the Tailscale sign-in page ready."
            Leg.Approval -> "Ask your tailnet administrator to approve this device. Rexile will connect automatically."
            Leg.Failed -> if (network) advice.firstOrNull() ?: "Review the server’s identity before trying again." else "Rexile will try again as soon as you’re back online."
            Leg.Trying -> if (slow) "This is taking longer than usual. Is the computer awake?" else "Looking for the Rex server and your sessions."
        },
        actions = {
            val wide = Modifier.fillMaxWidth()
            when (leg) {
                Leg.Online -> {
                    BigButton(if (s.brief) "Done" else "Continue", { s.next(SetupStep.Link) }, wide, height = 54.dp)
                    if (!s.brief) SideButton(if (st.sessions.isEmpty()) "Start a terminal now" else "See my sessions now") { s.finish() }
                }
                Leg.Tailnet -> {
                    BigButton("Sign in to Tailscale", s::signIn, wide, height = 54.dp)
                    SideButton("I use the Tailscale app") { s.ownTailnet = true; hub.restart() }
                }
                Leg.SigningIn -> {
                    BigButton("Open the sign-in page", { ts.authUrl?.let(c::visit) }, wide, enabled = ts.authUrl != null, height = 54.dp)
                    SideButton("Cancel") { s.back() }
                }
                Leg.Approval -> {
                    if (settings.tailscaleControlUrl.isBlank()) BigButton("Open the admin console", { c.visit("https://login.tailscale.com/admin/machines") }, wide, height = 54.dp)
                    SideButton("Change the address") { s.back() }
                }
                Leg.Failed -> {
                    BigButton("Try again", {
                        if (tailError != null) c.attempt { c.graph.tailscale.start(settings); hub.restart() }
                        else hub.restart()
                    }, wide, enabled = network, height = 54.dp)
                    SideButton(if (s.way == ConnectWay.Ssh) "Change the login" else "Change the address") { s.back() }
                }
                Leg.Trying -> {
                    BigButton("Connecting…", {}, wide, busy = true, height = 54.dp)
                    SideButton("Cancel") { s.back() }
                }
            }
        },
    ) {
        Wire(leg, stage, hub.host.icon.vector(), name)
        if (leg != Leg.Failed && leg != Leg.Tailnet) Stages(stages, stage, leg)
        if (leg == Leg.Failed) {
            Column(Modifier.padding(top = 14.dp).fillMaxWidth().arrive(0).clip(MaterialTheme.shapes.large).background(rx.card)) {
                SettingRow("What went wrong", problem, { Icon(if (network) Glyphs.TriangleAlert else Glyphs.WifiOff, null, Modifier.size(20.dp), tint = rx.danger) })
                if (advice.size > 1 && network) Column(Modifier.padding(start = 50.dp, end = 16.dp, bottom = 13.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    advice.drop(1).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
                if (st.blockedByRules && settings.tailscaleControlUrl.isBlank()) { RowDivider(); SettingRow("Open the tailnet’s access rules", onClick = { c.visit("https://login.tailscale.com/admin/acls") }) }
                if (onTailnet && !settings.tailscaleEnabled) { RowDivider(); SettingRow("Use Rexile’s own Tailscale", "Instead of the Tailscale app", onClick = s::signIn) }
                RowDivider()
                SettingRow("More options", "Jump hosts, proxies and other addresses", onClick = { c.push(Screen.HostEditor(hub.host.id)) })
            }
        }
    }
}

private fun arrival(name: String, st: HostState, brief: Boolean): String = when (val n = st.sessions.size) {
    0 -> if (brief) "$name is ready for your first terminal." else "$name is ready. Choose alerts and a theme, or start a terminal now."
    1 -> "One session is running on $name." + if (brief) "" else " Choose alerts and a theme, or open your sessions now."
    else -> "$n sessions are running on $name." + if (brief) "" else " Choose alerts and a theme, or open your sessions now."
}

/** What a success throws up, as an angle, a distance and a size. */
private val sparks = List(18) { i -> Triple(i * 20f + (i * 37 % 13) - 6f, 0.55f + (i * 29 % 17) / 34f, 1.6f + (i * 11 % 7) / 3.5f) }

/** The phone, the computer and what goes on between them, with the dinosaur looking on. The line is as long as the connection is far. */
@Composable
private fun Wire(leg: Leg, stage: Int, icon: ImageVector, name: String) {
    val moving = animated()
    val guide = LocalGuide.current
    val online = leg == Leg.Online
    val failed = leg == Leg.Failed
    val busy = leg == Leg.Trying || leg == Leg.SigningIn || leg == Leg.Approval
    val time = remember { mutableLongStateOf(0L) }
    if (moving && busy) Ticks(32) { time.longValue = it }
    // The dinosaur calls out while something is being looked for.
    LaunchedEffect(busy, moving) { guide?.signal = if (busy && moving) ({ ((time.longValue % 1_800L) / 900f).let { if (it > 1f) 2f - it else it }.let { it * it * 0.9f } }) else null }
    Feels(SetupStep.Link, when (leg) { Leg.Online -> Mood.Happy; Leg.Failed -> Mood.Worried; Leg.Tailnet -> Mood.Calm; else -> Mood.Curious }, if (busy || failed) Offset(if (stage == 0) 0.7f else 0.5f, 1f) else Offset.Zero)
    val far = animateFloatAsState(if (online) 1f else if (failed) 0f else stage / 3.4f, moving(tween(460, easing = swift)), label = "far")
    val broken = animateFloatAsState(if (failed) 1f else 0f, moving(spring(0.6f, 420f)), label = "broken")
    val done = animateFloatAsState(if (online) 1f else 0f, if (moving) spring(0.55f, 380f) else snap(), label = "done")
    val burst = remember { Animatable(1f) }
    LaunchedEffect(online) { if (online && moving) { burst.snapTo(0f); burst.animateTo(1f, tween(820, 200, easing = LinearOutSlowInEasing)) } }
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
        val flat = roomHeight() < 600.dp || LocalDensity.current.fontScale > 1.3f
        if (!failed) Box(Modifier.padding(top = if (flat) 0.dp else 10.dp).size(if (flat) 90.dp else 132.dp).nest(SetupStep.Link))
        Row(Modifier.padding(top = if (failed) 0.dp else if (flat) 14.dp else 24.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
            End(Glyphs.Phone, "This phone", true)
            val rest = rx.stroke
            val lit = if (online) rx.success else rx.accent
            val red = rx.danger
            val onLit = if (rx.isDark) rx.page else Color.White
            val check = remember { Path() }
            Canvas(Modifier.weight(1f).height(66.dp).padding(horizontal = 4.dp)) {
                val y = size.height / 2
                val gap = 11.dp.toPx()
                val r = 2.dp.toPx()
                val n = (size.width / gap).toInt()
                val inset = (size.width - (n - 1) * gap) / 2
                // A pulse that runs from the phone to the computer and back.
                val at = ((time.longValue % 1_800L) / 900f).let { if (it > 1f) 2f - it else it } * (n + 2) - 1
                val solid = size.width * far.value
                repeat(n) { i ->
                    val x = inset + i * gap
                    if (x < solid) return@repeat
                    val near = if (busy && moving) (1f - kotlin.math.abs(i - at) / 2.6f).coerceIn(0f, 1f) else 0f
                    // A broken line leaves room for what says so.
                    val gone = broken.value * (1f - (kotlin.math.abs(x - center.x) - 18.dp.toPx()) / 6.dp.toPx()).coerceIn(0f, 1f)
                    drawCircle(lerp(rest, lit, near), r * (1f + 0.7f * near), Offset(x, y), alpha = 1f - gone.coerceIn(0f, 1f))
                }
                if (solid > 1f) {
                    drawLine(lit, Offset(0f, y), Offset(solid, y), 3.dp.toPx(), StrokeCap.Round)
                    if (!online) drawCircle(lit, 4.5.dp.toPx(), Offset(solid, y))
                }
                val b = burst.value
                if (b < 1f && b > 0f) {
                    drawCircle(lit, 15.dp.toPx() + 30.dp.toPx() * b, center, alpha = 0.6f * (1f - b), style = Stroke(2.dp.toPx()))
                    sparks.forEachIndexed { i, (angle, share, big) ->
                        val a = angle * (Math.PI.toFloat() / 180f)
                        val d = 16.dp.toPx() + 74.dp.toPx() * share * b
                        // They fall a little on the way.
                        val o = center + Offset(kotlin.math.cos(a) * d, kotlin.math.sin(a) * d + 16.dp.toPx() * b * b)
                        drawCircle(trail[i % trail.size], big.dp.toPx() * (1f - 0.5f * b), o, alpha = ((1f - b) * 2.2f).coerceAtMost(1f))
                    }
                }
                fun mark(k: Float, color: Color, lines: List<List<Offset>>) {
                    val s = 15.dp.toPx() * k
                    drawCircle(color, s, center)
                    check.reset()
                    lines.forEach { l -> l.forEachIndexed { i, p -> val o = center + p * s; if (i == 0) check.moveTo(o.x, o.y) else check.lineTo(o.x, o.y) } }
                    drawPath(check, onLit, style = Stroke(2.4.dp.toPx() * k, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                if (done.value > 0.01f) mark(done.value, lit, listOf(listOf(Offset(-0.38f, 0.02f), Offset(-0.1f, 0.3f), Offset(0.4f, -0.28f))))
                if (broken.value > 0.01f) mark(broken.value, red, listOf(listOf(Offset(-0.28f, -0.28f), Offset(0.28f, 0.28f)), listOf(Offset(0.28f, -0.28f), Offset(-0.28f, 0.28f))))
            }
            End(icon, name, online)
        }
    }
}

/** What there is to get through, with its name while that's going on and after. They fill in one after another, also when it all happens at once. */
@Composable
private fun Stages(names: List<Pair<String, String>>, at: Int, leg: Leg) {
    var shown by remember { mutableIntStateOf(0) }
    val moving = animated()
    LaunchedEffect(at) { if (at < shown || !moving) shown = at; while (shown < at) { delay(130); shown++ } }
    val busy = leg == Leg.Trying || leg == Leg.SigningIn || leg == Leg.Approval
    val said = names.mapIndexedNotNull { i, label -> if (i < at) label.second else if (i == at && busy) label.first else null }.joinToString()
    FlowRow(
        Modifier.padding(top = if (roomHeight() < 480.dp) 12.dp else 22.dp).fillMaxWidth().clearAndSetSemantics { contentDescription = said; liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        names.forEachIndexed { i, name ->
            val done = i < shown
            val now = i == shown && busy
            val ink by animateColorAsState(if (done || now) rx.content else rx.tertiary, moving(Motion.tint()), label = "stage")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.pop(done, done).size(18.dp).clip(CircleShape).then(if (done) Modifier.background(rx.success) else if (now) Modifier else Modifier.border(1.5.dp, rx.stroke, CircleShape)), contentAlignment = Alignment.Center) {
                    if (now) Spinner(Modifier.fillMaxSize(), rx.accent, 2.dp) else Tick(done, 12.dp, if (rx.isDark) rx.page else Color.White)
                }
                Swap(if (now) name.first else name.second, Modifier.padding(start = 7.dp), 0.94f) { Text(it, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = ink) }
            }
        }
    }
}

@Composable
private fun End(icon: ImageVector, label: String, on: Boolean) = Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val tint by animateColorAsState(if (on) rx.content else rx.tertiary, moving(Motion.tint()), label = "end")
    Floating(shape = RoundedCornerShape(20.dp), elevation = 4.dp) { Box(Modifier.size(66.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(28.dp), tint = tint) } }
    Text(label, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

// ---- Alerts ----

@Composable
internal fun AlertsStep(c: Controller, s: Setup) {
    val settings = remember { c.graph.settings.value }
    var away by rememberSaveable { mutableStateOf(!s.tour || settings.keepConnected && settings.notifyActivity) }
    var denied by rememberSaveable { mutableStateOf(false) }
    fun save(on: Boolean) = c.graph.store.updateSettings { if (on) it.copy(keepConnected = true, notifyActivity = true) else it.copy(keepConnected = false) }
    val access = rememberNotificationAccess(c) { granted ->
        if (granted) { save(true); s.next(SetupStep.Alerts) } else { denied = true; away = false }
    }
    // Allowed after all, in Android's settings.
    LaunchedEffect(access.enabled) { if (denied && access.enabled) { denied = false; away = true } }
    Feels(SetupStep.Alerts, if (away) Mood.Curious else Mood.Calm, Offset(0.1f, 1f))
    StepPage(
        "Know when you’re needed", "Choose when to get alerts if an agent needs an answer, finishes or fails.",
        actions = {
            BigButton("Continue", { if (away && !access.enabled) access.request() else { save(away); s.next(SetupStep.Alerts) } }, Modifier.fillMaxWidth(), height = 54.dp)
        },
    ) {
        val preview = roomHeight() >= 700.dp && LocalDensity.current.fontScale <= 1.25f
        if (preview) Preview(away)
        Column(Modifier.padding(top = if (preview) 14.dp else 0.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Option(
                "Wherever I am", "Rexile stays connected in the background. This uses more battery and shows a quiet notice.",
                Glyphs.Bell, away,
            ) { away = true }
            Option("Only while Rexile is open", "Check who’s waiting when you come back.", Glyphs.Eye, !away) { away = false }
        }
        Reveal(denied) {
            Column(Modifier.padding(top = 14.dp)) {
                Hint("Notifications are off. Continue without them or allow them in Android’s settings.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                BigButton("Open Android’s settings", access.openSettings, Modifier.padding(top = 10.dp), main = false, height = 44.dp)
            }
        }
        if (!denied) Hint(if (away && !access.enabled) "Android asks for your permission next." else "You can change this at any time in Settings.", Modifier.padding(top = 14.dp))
    }
}

/** What each choice looks like on the phone: the alert and the notice that stays, or nothing at all. */
@Composable
private fun Preview(away: Boolean) {
    val moving = animated()
    val shape = MaterialTheme.shapes.large
    var given by remember { mutableStateOf<Choice?>(null) }
    val feel = LocalFeel.current
    LaunchedEffect(given) { if (given != null) { delay(2_600); given = null } }
    Box(Modifier.fillMaxWidth().heightIn(min = 178.dp).clip(shape).border(1.dp, rx.strokeSubtle, shape)) {
        Aurora(rx.isDark, Modifier.matchParentSize(), moving = false)
        Pictured {
            val ink = if (rx.isDark) Color.White else Color(0xFF1B1B2F)
            androidx.compose.animation.AnimatedVisibility(!away, Modifier.align(Alignment.Center), enter = if (moving) fadeIn(tween(220, 120)) else EnterTransition.None, exit = if (moving) fadeOut(tween(90)) else ExitTransition.None) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Glyphs.BellOff, null, Modifier.size(24.dp), tint = ink.copy(alpha = 0.75f))
                    Text("Quiet until you open Rexile", Modifier.padding(top = 9.dp), color = ink.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge)
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                away, Modifier.padding(horizontal = 12.dp), enter = if (moving) slideInVertically(spring(0.72f, 260f)) { -it } + fadeIn(tween(160)) else EnterTransition.None,
                exit = if (moving) slideOutVertically(tween(220, easing = swift)) { -it } + fadeOut(tween(160)) else ExitTransition.None,
            ) {
                Column(Modifier.padding(vertical = 12.dp)) {
                    Alert("Claude Code needs you", "May I run the tests?", given) { n -> feel(Feel.Confirm); given = Choice(n, if (n == 1) "Yes" else "No") }
                    Row(Modifier.padding(top = 8.dp).clip(CircleShape).background(rx.raised.copy(alpha = 0.72f)).padding(start = 9.dp, end = 14.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(androidx.compose.ui.res.painterResource(dev.rexile.R.drawable.ic_stat), null, Modifier.size(17.dp), tint = rx.secondary)
                        Text("Connected to your computer", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary)
                    }
                }
            }
        }
    }
}

/** One of a few answers, with enough said about it to choose. */
@Composable
private fun Option(title: String, detail: String, icon: ImageVector, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (on) rx.accent else rx.strokeSubtle, moving(Motion.tint()), label = "edge")
    val tap = LocalTap.current
    val shape = MaterialTheme.shapes.large
    Row(
        Modifier.fillMaxWidth().springy(source, 0.98f).clip(shape).background(rx.card).border(if (on) 2.dp else 1.dp, edge, shape)
            .selectable(on, source, null, role = Role.RadioButton) { if (!on) tap(false); onClick() }.padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val mine = if (icon === Glyphs.Bell) Modifier.ring(on, on) else Modifier.blink(on)
        Icon(icon, null, Modifier.padding(top = 1.dp).then(mine).size(22.dp), tint = if (on) rx.content else rx.secondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
        }
        val mark by animateFloatAsState(if (on) 1f else 0f, moving(spring(0.55f, Spring.StiffnessMedium)), label = "mark")
        Box(Modifier.size(24.dp).clip(CircleShape).border(1.5.dp, if (on) rx.accent else rx.stroke, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).graphicsLayer { scaleX = mark; scaleY = mark; alpha = mark.coerceIn(0f, 1f) }.clip(CircleShape).background(rx.accent), contentAlignment = Alignment.Center) {
                Tick(on, 15.dp, rx.onAccent, Modifier.clearAndSetSemantics {})
            }
        }
    }
}

// ---- Look ----

/** A few themes that differ, rather than the whole collection, which is in the settings. */
private val picks = mapOf(
    true to listOf("Rexile Dark", "Catppuccin Mocha", "TokyoNight", "Gruvbox Dark", "Nord", "Dracula", "Rose Pine", "Everforest Dark Med", "Black"),
    false to listOf("Rexile Light", "Catppuccin Latte", "TokyoNight Day", "Gruvbox Light", "Nord Light", "Rose Pine Dawn", "Everforest Light Med", "iTerm2 Solarized Light"),
)

@Composable
internal fun LookStep(c: Controller, s: Setup) {
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    fun set(f: (Settings) -> Settings) = c.graph.store.updateSettings(f)
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val here = hubs.firstOrNull { it.host.id == s.hostId }
    val empty = here?.state?.collectAsStateWithLifecycle()?.value?.let { it.link == LinkState.Online && it.sessions.isEmpty() } == true
    val dark = rx.isDark
    val compact = roomHeight() < 740.dp || LocalDensity.current.fontScale > 1.25f
    Feels(SetupStep.Look, Mood.Happy)
    StepPage(
        "Make it yours", if (compact) "Try a theme and text size." else "Match Rex on your computer or try a new theme. Your terminal updates as you choose.",
        actions = { BigButton(if (s.tour || hubs.isEmpty()) "Done" else if (empty) "Start a terminal" else "See my sessions", { s.next(SetupStep.Look) }, Modifier.fillMaxWidth(), height = 54.dp) },
    ) {
        Sample(c, settings, compact)
        Segments(listOf(ColorSchemePref.Auto to if (compact) "Auto" else "Automatic", ColorSchemePref.Light to "Light", ColorSchemePref.Dark to "Dark"), settings.colorScheme, { v -> set { it.copy(colorScheme = v) } }, Modifier.padding(top = if (compact) 10.dp else 16.dp))
        val themes by produceState(emptyList<TermTheme>(), dark) { value = withContext(Dispatchers.Default) { picks.getValue(dark).mapNotNull(Themes::find) } }
        val tap = LocalTap.current
        LazyRow(Modifier.padding(top = if (compact) 8.dp else 14.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            item("rex") {
                Swatch(if (settings.followRex && settings.rexFrom.isNotEmpty()) c.graph.theme(settings) else null, "Like Rex", settings.followRex) { tap(false); c.attempt { c.graph.followRex() } }
            }
            items(themes, key = { it.name }) { t ->
                val on = !settings.followRex && (if (dark) settings.darkTheme else settings.lightTheme) == t.name
                Swatch(t, short(t.name), on) { tap(false); set { it.withTheme(t) } }
            }
        }
        Hint(
            when {
                !settings.followRex -> "There are more than 800 themes in Settings, and you can bring your own."
                settings.rexFrom.isNotEmpty() -> "This is the theme of Rex on ${settings.rexFrom}. It changes when you change it there."
                else -> "Rexile will match your computer’s theme once a terminal is open there."
            }, Modifier.padding(top = 10.dp).heightIn(min = 36.dp),
        )
        Column(Modifier.padding(top = 16.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card)) {
            SliderRow("Text size", settings.fontSize.coerceIn(8f, 20f), 8f..20f, 11, { "%.0f".format(it) }, live = true) { v -> set { it.copy(fontSize = v) } }
        }
    }
}

private fun short(name: String) = name.removePrefix("iTerm2 ").removePrefix("Catppuccin ").removeSuffix(" Med").replace("TokyoNight", "Tokyo Night")

/** A theme as a small terminal with something on its screen. */
@Composable
private fun Swatch(t: TermTheme?, name: String, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "edge")
    val shape = RoundedCornerShape(14.dp)
    val scale = LocalDensity.current.fontScale
    Column(Modifier.width(if (scale > 1.25f) 112.dp else 92.dp).springy(source, 0.95f).selectable(on, source, null, role = Role.RadioButton, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.border(2.dp, edge, RoundedCornerShape(18.dp)).padding(4.dp).fillMaxWidth().height(68.dp).clip(shape).background(t?.let { Color(it.background) } ?: rx.control).border(0.75.dp, rx.strokeSubtle, shape)) {
            if (t == null) Icon(Glyphs.MonitorSmartphone, null, Modifier.align(Alignment.Center).size(24.dp), tint = rx.content)
            else Canvas(Modifier.fillMaxSize()) {
                val u = 1.dp.toPx()
                var y = 14 * u
                fun line(from: Float, vararg parts: Pair<Int, Int>) {
                    var x = from * u
                    parts.forEach { (color, wide) -> drawLine(Color(color), Offset(x, y), Offset(x + wide * u, y), 4 * u, StrokeCap.Round); x += (wide + 8) * u }
                    y += 10.5f * u
                }
                fun prompt() {
                    drawPath(Path().apply { moveTo(10 * u, y - 3 * u); lineTo(13.5f * u, y); lineTo(10 * u, y + 3 * u) }, Color(t.ansi[2]), style = Stroke(1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                prompt()
                line(21f, t.ansi[4] to 14, t.foreground to 26)
                line(12f, t.ansi[3] to 5, t.foreground to 34)
                line(12f, t.ansi[1] to 5, t.foreground to 22, t.ansi[5] to 12)
                line(12f, t.ansi[6] to 24, t.ansi[2] to 10)
                prompt()
                drawRoundRect(Color(t.cursor), Offset(19 * u, y - 4 * u), Size(5 * u, 8 * u), CornerRadius(1.2f * u))
            }
            androidx.compose.animation.AnimatedVisibility(on, Modifier.align(Alignment.BottomEnd).padding(6.dp), enter = if (animated()) scaleIn(Motion.pop()) + fadeIn(tween(90)) else EnterTransition.None, exit = if (animated()) fadeOut(tween(90)) else ExitTransition.None) {
                Box(Modifier.size(19.dp).clip(CircleShape).background(rx.accent), contentAlignment = Alignment.Center) { Tick(true, 12.dp, rx.onAccent, Modifier.clearAndSetSemantics {}) }
            }
        }
        Text(name, Modifier.padding(top = 5.dp, bottom = 2.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = if (on) rx.content else rx.secondary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** A terminal in the app, small: its head, a few lines in the real font, size and colors, and the keys under it. */
@Composable
private fun Sample(c: Controller, settings: Settings, compact: Boolean) {
    val t = LocalTermTheme.current
    val font: FontFamily = terminalFont(c, settings.font)
    val size by animateFloatAsState(settings.fontSize.coerceIn(8f, 20f), moving(spring(0.8f, Spring.StiffnessMediumLow)), label = "size")
    fun ink(i: Int) = SpanStyle(Color(t.ansi[i]))
    val text = remember(t, compact) {
        buildAnnotatedString {
            fun prompt() {
                withStyle(ink(4)) { append("~/shop") }
                if (!compact) withStyle(ink(5)) { append(" main") }
                withStyle(ink(2)) { append(" ❯ ") }
            }
            prompt()
            append(if (compact) "ls\n" else "git status -s\n")
            if (compact) {
                withStyle(ink(5)) { append("src") }
                append("  cart.ts\n")
            } else {
                withStyle(ink(3)) { append(" M ") }; append("cart.ts\n")
                withStyle(ink(2)) { append("A  ") }; append("cart.test.ts\n")
                withStyle(ink(1)) { append(" D ") }; append("old-cart.ts\n")
            }
            prompt()
            withStyle(SpanStyle(background = Color(t.cursor))) { append(" ") }
        }
    }
    val shape = MaterialTheme.shapes.large
    val front = Color(t.foreground)
    Column(Modifier.fillMaxWidth().clip(shape).background(Color(t.background)).border(0.75.dp, rx.stroke, shape).clearAndSetSemantics {}) {
        if (!compact) Pictured {
            Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                ProgramTile(dev.rexile.core.Programs.shell, 24.dp, behind = Color(t.background))
                Text("shop", Modifier.padding(start = 9.dp).weight(1f), color = front, style = MaterialTheme.typography.labelLarge)
                Icon(Glyphs.More, null, Modifier.size(18.dp), tint = front.copy(alpha = 0.6f))
            }
        }
        Box(Modifier.fillMaxWidth().height(if (compact) 92.dp else 116.dp).clipToBounds().padding(horizontal = 14.dp, vertical = 9.dp), contentAlignment = Alignment.CenterStart) {
            Text(text, Modifier.wrapContentHeight(Alignment.Bottom, unbounded = true), color = front, style = TextStyle(fontFamily = font, fontSize = size.sp, lineHeight = (size * 1.36f).sp), softWrap = false)
        }
        if (!compact) Pictured {
            Row(Modifier.background(rx.raised).padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("esc", "tab", "ctrl", "↑", "↓").forEach {
                    Box(Modifier.weight(1f).height(26.dp).clip(RoundedCornerShape(8.dp)).background(rx.control), contentAlignment = Alignment.Center) { Text(it, style = MaterialTheme.typography.labelMedium, color = rx.content) }
                }
            }
        }
    }
}
