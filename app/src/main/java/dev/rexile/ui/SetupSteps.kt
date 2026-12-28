package dev.rexile.ui

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostState
import dev.rexile.core.LinkState
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.net.DeviceKey
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ---- Connect ----

private const val PAIR = "rex server tailscale on\nrex server tailscale pair"

@Composable
internal fun ConnectStep(c: Controller, s: Setup) {
    StepPage(
        "Connect your computer", "Rex keeps your terminals running there. This phone is a window onto them.",
        actions = {
            if (s.way == ConnectWay.Scan) BigButton("Scan the code", { c.push(Screen.Scanner) }, Modifier.fillMaxWidth(), Glyphs.Scan, height = 54.dp)
            else BigButton("Connect", { s.connect() }, Modifier.fillMaxWidth(), enabled = (if (s.way == ConnectWay.Ssh) s.login else s.address).isNotBlank(), height = 54.dp)
            SideButton("I don't have Rex yet") { c.visit("https://www.superlogical.com/rex/docs/installation") }
        },
    ) {
        Segments(ConnectWay.entries.map { it to it.label }, s.way, { s.way = it; s.problem = null }, Modifier.padding(bottom = 18.dp))
        AnimatedContent(s.way, transitionSpec = { fadeIn(tween(200, 60)) togetherWith fadeOut(tween(80)) }, label = "way") { way ->
            Column(Modifier.fillMaxWidth()) {
                when (way) {
                    ConnectWay.Scan -> ScanWay(c)
                    ConnectWay.Ssh -> SshWay(c, s)
                    ConnectWay.Address -> {
                        SetupField("Address", s.address, { s.address = it; s.problem = null }, "studio-rex.your-tailnet.ts.net", KeyboardType.Uri, s.problem, focused = true, onGo = { s.connect() })
                        Hint("A web address or the name of the computer. Rexile tries HTTPS first, and then Rex's own port, 7297.")
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)

@Composable
private fun ScanWay(c: Controller) {
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card).padding(18.dp)) {
        Numbered(1, "In a terminal on your computer, run") {
            val font = terminalFont(c, "JetBrains Mono")
            val t = LocalTermTheme.current
            Row(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(t.background)).border(0.75.dp, rx.strokeSubtle, RoundedCornerShape(14.dp)).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildAnnotatedString {
                        PAIR.lines().forEachIndexed { i, l ->
                            if (i > 0) append("\n")
                            withStyle(SpanStyle(Color(t.ansi[2]))) { append("$ ") }
                            append(l)
                        }
                    }, Modifier.weight(1f).padding(vertical = 13.dp), color = Color(t.foreground), style = TextStyle(fontFamily = font, fontSize = 12.sp, lineHeight = 20.sp),
                )
                IconTap(Glyphs.Share, "Send these commands to your computer", {
                    c.context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, PAIR), null))
                }, tint = Color(t.foreground).copy(alpha = 0.7f), size = 18.dp, reach = 48.dp)
            }
        }
        Spacer(Modifier.height(20.dp))
        Numbered(2, "Scan the code that it shows")
    }
    Hint("They meet over Tailscale. If this phone isn't on your tailnet yet, Rexile helps with that next.", Modifier.padding(top = 12.dp))
}

@Composable
private fun Numbered(n: Int, text: String, content: @Composable () -> Unit = {}) = Column {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(rx.content), contentAlignment = Alignment.Center) { Text("$n", color = rx.page, style = MaterialTheme.typography.labelMedium) }
        Text(text, Modifier.padding(start = 11.dp), style = MaterialTheme.typography.titleSmall)
    }
    content()
}

@Composable
private fun SshWay(c: Controller, s: Setup) {
    SetupField("Login", s.login, { s.login = it; s.problem = null }, "you@studio.local", KeyboardType.Email, s.problem, next = true)
    SetupField("Password", s.password, { s.password = it }, "Leave empty to use a key", KeyboardType.Password, secret = true, onGo = { s.connect() })
    var key by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { key = withContext(Dispatchers.IO) { runCatching { if (DeviceKey.exists()) DeviceKey.publicLine() else null }.getOrNull() } }
    Column(Modifier.padding(top = 4.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card)) {
        val line = key
        if (line == null) SettingRow("Create a key for this phone", "Safer than a password. It can't leave this phone.", { IconTile(Glyphs.Lock, 0xFF6C8CF0, 0xFF3B57C4) }, chevron = false, onClick = {
            c.attempt { key = withContext(Dispatchers.IO) { DeviceKey.create(); DeviceKey.publicLine() } }
        }) else SettingRow("Send this phone's public key", "Add it to ~/.ssh/authorized_keys on the computer.", { IconTile(Glyphs.Lock, 0xFF6C8CF0, 0xFF3B57C4) }, chevron = false, onClick = {
            c.context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, line), null))
        }) { Icon(Glyphs.Share, null, Modifier.padding(start = 8.dp).size(18.dp), tint = rx.tertiary) }
        RowDivider()
        SettingRow("Import a key or see trusted servers", onClick = { c.push(Screen.Settings("ssh")) })
    }
    Hint("If you can already use ssh to get to the computer, this works without setting up anything there but Rex.", Modifier.padding(top = 12.dp))
}

@Composable
private fun SetupField(
    label: String, value: String, onChange: (String) -> Unit, hint: String, keyboard: KeyboardType, error: String? = null, secret: Boolean = false, next: Boolean = false, focused: Boolean = false, onGo: () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focused) { delay(220); runCatching { focus.requestFocus() } } }
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().padding(bottom = 10.dp).focusRequester(focus), label = { Text(label) }, placeholder = { Text(hint, color = rx.tertiary) },
        singleLine = true, shape = MaterialTheme.shapes.medium, isError = error != null, supportingText = error?.let { { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = keyboard, imeAction = if (next) ImeAction.Next else ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onGo() }),
        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = rx.stroke, focusedContainerColor = rx.card, unfocusedContainerColor = rx.card, errorContainerColor = rx.card),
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
        LaunchedEffect(Unit) { delay(1_500); s.go(SetupStep.Connect) }
        return
    }
    val st by hub.state.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val network by c.graph.network.collectAsStateWithLifecycle()
    val name = hub.host.name
    val onTailnet = remember(hub.host.addresses) { hub.host.addresses.any(c.graph::needsTailscale) }
    val vpn = remember(network) { c.context.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true } }
    val leg = when {
        st.link == LinkState.Online -> Leg.Online
        onTailnet && settings.tailscaleEnabled && !ts.connected && ts.error == null -> if (ts.backend == "NeedsMachineAuth") Leg.Approval else Leg.SigningIn
        onTailnet && !settings.tailscaleEnabled && !vpn && !s.ownTailnet -> Leg.Tailnet
        st.link == LinkState.Failed || st.error != null || ts.error != null -> Leg.Failed
        else -> Leg.Trying
    }
    val tap = rememberTap(c)
    LaunchedEffect(leg) { if (leg == Leg.Online) tap(true) }
    // Someone who asked to sign in gets the page as soon as Tailscale has one.
    LaunchedEffect(ts.authUrl, s.signingIn) {
        val url = ts.authUrl
        if (s.signingIn && url != null) {
            s.signingIn = false
            c.visit(url)
        }
    }
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(leg) { slow = false; delay(8_000); slow = true }

    StepPage(
        when (leg) {
            Leg.Online -> "You're connected"
            Leg.Tailnet -> "Join your tailnet"
            Leg.SigningIn -> "Signing in to Tailscale"
            Leg.Approval -> "Waiting for approval"
            Leg.Failed -> if (network) "Can't reach $name" else "No internet connection"
            Leg.Trying -> "Connecting to $name"
        },
        when (leg) {
            Leg.Online -> arrival(name, st, s.brief)
            Leg.Tailnet -> "$name is on a private Tailscale network. Sign in once, and Rexile can reach it from anywhere. It needs no VPN and no other app."
            Leg.SigningIn -> if (ts.authUrl != null) "Finish on the page that opened, and come back. Rexile connects by itself." else "One moment. The sign-in page opens by itself."
            Leg.Approval -> "You're signed in. Someone who runs the tailnet has to let this phone join, and then Rexile connects by itself."
            Leg.Failed -> if (network) "Check that the computer is on and that Rex is running there." else "Rexile goes on as soon as this phone is back online."
            Leg.Trying -> if (slow) "This is taking longer than usual. Is the computer awake?" else "This only takes a moment."
        },
        actions = {
            val wide = Modifier.fillMaxWidth()
            when (leg) {
                Leg.Online -> BigButton(if (s.brief) "Done" else "Continue", { s.next() }, wide, height = 54.dp)
                Leg.Tailnet -> {
                    BigButton("Sign in to Tailscale", s::signIn, wide, height = 54.dp)
                    SideButton("I use the Tailscale app") { s.ownTailnet = true; hub.restart() }
                }
                Leg.SigningIn -> {
                    BigButton("Open the sign-in page", { ts.authUrl?.let(c::visit) }, wide, enabled = ts.authUrl != null, height = 54.dp)
                    SideButton("Cancel") { s.cancelSignIn() }
                }
                Leg.Approval -> {
                    if (settings.tailscaleControlUrl.isBlank()) BigButton("Open the admin console", { c.visit("https://login.tailscale.com/admin/machines") }, wide, height = 54.dp)
                    SideButton("Change the address") { s.back() }
                }
                Leg.Failed -> {
                    BigButton("Try again", { hub.restart() }, wide, height = 54.dp)
                    SideButton(if (s.way == ConnectWay.Ssh) "Change the login" else "Change the address") { s.back() }
                }
                Leg.Trying -> {
                    BigButton("Connecting…", {}, wide, enabled = false, height = 54.dp)
                    SideButton("Cancel") { s.back() }
                }
            }
        },
    ) {
        Wire(leg, hub.host.icon.vector(), name)
        AnimatedVisibility(leg == Leg.Failed, enter = expandVertically(spring(1f, 400f)) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(top = 20.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card)) {
                // Kept while the card leaves, so that it doesn't empty first.
                var said by remember { mutableStateOf("") }
                (ts.error ?: st.error)?.let { said = it }
                SettingRow("What went wrong", said.ifEmpty { "Nothing answered." }, { Icon(Glyphs.Info, null, Modifier.size(20.dp), tint = rx.warning) })
                if (st.blockedByRules && settings.tailscaleControlUrl.isBlank()) { RowDivider(); SettingRow("Open the tailnet's access rules", onClick = { c.visit("https://login.tailscale.com/admin/acls") }) }
                if (onTailnet && !settings.tailscaleEnabled) { RowDivider(); SettingRow("Use Rexile's own Tailscale", "Instead of the Tailscale app", onClick = s::signIn) }
                RowDivider()
                SettingRow("More options", "Jump hosts, proxies and other addresses", onClick = { c.push(Screen.HostEditor(hub.host.id)) })
            }
        }
    }
}

private fun arrival(name: String, st: HostState, brief: Boolean): String = when (val n = st.sessions.size) {
    0 -> if (brief) "$name is ready. Nothing is running there yet." else "$name is ready. Nothing is running there yet, so your first terminal comes right after this."
    1 -> "One session is running on $name. It's here now too."
    else -> "$n sessions are running on $name. They're all here now too."
}

/** The phone, the computer and what goes on between them, with the dinosaur looking on. */
@Composable
private fun Wire(leg: Leg, icon: ImageVector, name: String) {
    val moving = animated()
    val online = leg == Leg.Online
    val busy = leg == Leg.Trying || leg == Leg.SigningIn || leg == Leg.Approval
    var time by remember { mutableLongStateOf(0L) }
    if (moving && busy) Ticks(32) { time = it }
    val joined by animateFloatAsState(if (online) 1f else 0f, if (moving) tween(420, easing = swift) else tween(0), label = "joined")
    val burst = remember { Animatable(1f) }
    LaunchedEffect(online) { if (online && moving) { burst.snapTo(0f); burst.animateTo(1f, tween(900, 260, easing = swift)) } }
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Mascot(
            132.dp, Modifier.padding(top = 8.dp), lively = true, mood = when (leg) { Leg.Online -> Mood.Happy; Leg.Failed -> Mood.Asleep; else -> Mood.Calm },
            look = if (busy) Offset(0.6f, 1f) else Offset.Zero,
        )
        Row(Modifier.padding(top = 26.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
            End(Glyphs.Phone, "This phone", true)
            val rest = rx.stroke
            val lit = if (online) rx.success else rx.accent
            Canvas(Modifier.weight(1f).height(66.dp).padding(horizontal = 4.dp)) {
                val y = size.height / 2
                val gap = 11.dp.toPx()
                val r = 2.dp.toPx()
                val n = (size.width / gap).toInt()
                val inset = (size.width - (n - 1) * gap) / 2
                // A pulse that runs from the phone to the computer and back.
                val at = ((time % 1_800L) / 900f).let { if (it > 1f) 2f - it else it } * (n + 2) - 1
                repeat(n) { i ->
                    val near = if (busy && moving) (1f - kotlin.math.abs(i - at) / 2.6f).coerceIn(0f, 1f) else 0f
                    drawCircle(androidx.compose.ui.graphics.lerp(rest, lit, near), r * (1f + 0.7f * near), Offset(inset + i * gap, y), alpha = 1f - joined)
                }
                if (joined > 0f) drawLine(lit, Offset(center.x - size.width / 2 * joined, y), Offset(center.x + size.width / 2 * joined, y), 3.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                if (burst.value < 1f) drawCircle(lit, 15.dp.toPx() + 34.dp.toPx() * burst.value, center, alpha = 0.7f * (1f - burst.value), style = Stroke(2.5.dp.toPx()))
                if (joined > 0f) {
                    val k = 15.dp.toPx() * joined
                    drawCircle(lit, k, center)
                    val p = androidx.compose.ui.graphics.Path().apply { moveTo(center.x - k * 0.38f, y + k * 0.02f); lineTo(center.x - k * 0.1f, y + k * 0.3f); lineTo(center.x + k * 0.4f, y - k * 0.28f) }
                    drawPath(p, Color.White, style = Stroke(2.4.dp.toPx() * joined, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                }
            }
            End(icon, name, online)
        }
    }
}

@Composable
private fun End(icon: ImageVector, label: String, on: Boolean) = Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val tint by animateColorAsState(if (on) rx.content else rx.tertiary, label = "end")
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
        if (granted) { save(true); s.next() } else { denied = true; away = false }
    }
    // Allowed after all, in Android's settings.
    LaunchedEffect(access.enabled) { if (denied && access.enabled) { denied = false; away = true } }
    StepPage(
        "Know when you're needed", "An agent can work for an hour, and then wait for one word from you.",
        actions = {
            BigButton("Continue", { if (away && !access.enabled) access.request() else { save(away); s.next() } }, Modifier.fillMaxWidth(), height = 54.dp)
        },
    ) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Option(
                "Wherever I am", "When an agent needs you, fails or finishes. Rexile stays connected, which uses more battery and shows a quiet notice.",
                Glyphs.Bell, away,
            ) { away = true }
            Option("Only while Rexile is open", "You'll see who's waiting when you come back.", Glyphs.Eye, !away) { away = false }
        }
        AnimatedVisibility(denied) {
            Column(Modifier.padding(top = 14.dp)) {
                Hint("Android doesn't let Rexile send notifications. You can allow them in Android's settings, now or later.")
                BigButton("Open Android's settings", access.openSettings, Modifier.padding(top = 10.dp), main = false, height = 44.dp)
            }
        }
        if (!denied) Hint(if (away && !access.enabled) "Android asks for your permission next." else "You can change this at any time in Settings.", Modifier.padding(top = 14.dp))
    }
}

/** One of a few answers, with enough said about it to choose. */
@Composable
private fun Option(title: String, detail: String, icon: ImageVector, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (on) rx.content else rx.strokeSubtle, label = "edge")
    val shape = MaterialTheme.shapes.large
    Row(
        Modifier.fillMaxWidth().springy(source, 0.98f).clip(shape).background(rx.card).border(if (on) 2.dp else 1.dp, edge, shape)
            .selectable(on, source, null, role = Role.RadioButton, onClick = onClick).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(22.dp), tint = if (on) rx.content else rx.secondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
        }
        val mark by animateFloatAsState(if (on) 1f else 0f, spring(0.55f, Spring.StiffnessMedium), label = "mark")
        Box(Modifier.size(24.dp).clip(CircleShape).border(1.5.dp, if (on) rx.content else rx.stroke, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).graphicsLayer { scaleX = mark; scaleY = mark; alpha = mark.coerceIn(0f, 1f) }.clip(CircleShape).background(rx.content), contentAlignment = Alignment.Center) {
                Icon(Glyphs.Check, null, Modifier.size(15.dp), tint = rx.page)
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
    StepPage(
        "Make it yours", "Rexile wears the theme of the terminal. This is how yours will look.",
        actions = { BigButton(if (s.tour || hubs.isEmpty()) "Done" else if (empty) "Start a terminal" else "See my sessions", { s.next() }, Modifier.fillMaxWidth(), height = 54.dp) },
    ) {
        Sample(c, settings)
        Segments(listOf(ColorSchemePref.Auto to "Automatic", ColorSchemePref.Light to "Light", ColorSchemePref.Dark to "Dark"), settings.colorScheme, { v -> set { it.copy(colorScheme = v) } }, Modifier.padding(top = 16.dp))
        val themes by produceState(emptyList<TermTheme>(), dark) { value = withContext(Dispatchers.Default) { picks.getValue(dark).mapNotNull(Themes::find) } }
        val tap = rememberTap(c)
        LazyRow(Modifier.padding(top = 14.dp).height(92.dp).selectableGroup(), contentPadding = PaddingValues(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                else -> "Takes the theme that Rex has on your computer, once a terminal is open there."
            }, Modifier.padding(top = 10.dp).heightIn(min = 36.dp),
        )
        Column(Modifier.padding(top = 16.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card)) {
            SliderRow("Text size", settings.fontSize.coerceIn(8f, 20f), 8f..20f, 11, { "%.0f".format(it) }, live = true) { v -> set { it.copy(fontSize = v) } }
        }
    }
}

private fun short(name: String) = name.removePrefix("iTerm2 ").removePrefix("Catppuccin ").removeSuffix(" Med").replace("TokyoNight", "Tokyo Night")

@Composable
private fun Swatch(t: TermTheme?, name: String, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (on) rx.content else Color.Transparent, label = "edge")
    Column(Modifier.width(77.dp).springy(source, 0.95f).selectable(on, source, null, role = Role.RadioButton, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.border(2.dp, edge, RoundedCornerShape(17.dp)).padding(4.dp).fillMaxWidth().height(54.dp).clip(RoundedCornerShape(13.dp)).background(t?.let { Color(it.background) } ?: rx.control).border(0.75.dp, rx.strokeSubtle, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
            if (t == null) Icon(Glyphs.Desktop, null, Modifier.size(22.dp), tint = rx.content)
            else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(1, 2, 3).forEach { Box(Modifier.size(9.dp).clip(CircleShape).background(Color(t.ansi[it]))) } }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(4, 5, 6).forEach { Box(Modifier.size(9.dp).clip(CircleShape).background(Color(t.ansi[it]))) } }
            }
        }
        Text(name, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelSmall, color = if (on) rx.content else rx.secondary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** A few lines in the real font, size and colors, as a terminal draws them. */
@Composable
private fun Sample(c: Controller, settings: Settings) {
    val t = LocalTermTheme.current
    val font: FontFamily = terminalFont(c, settings.font)
    val size by animateFloatAsState(settings.fontSize.coerceIn(8f, 20f), spring(0.8f, Spring.StiffnessMediumLow), label = "size")
    fun ink(i: Int) = SpanStyle(Color(t.ansi[i]))
    val text = remember(t) {
        buildAnnotatedString {
            withStyle(ink(4)) { append("~/shop") }; withStyle(ink(5)) { append(" main") }; withStyle(ink(2)) { append(" ❯ ") }; append("git status -s\n")
            withStyle(ink(3)) { append(" M ") }; append("cart.ts\n")
            withStyle(ink(2)) { append("A  ") }; append("cart.test.ts\n")
            withStyle(ink(1)) { append(" D ") }; append("old-cart.ts\n")
            withStyle(ink(4)) { append("~/shop") }; withStyle(ink(5)) { append(" main") }; withStyle(ink(2)) { append(" ❯ ") }
            withStyle(SpanStyle(background = Color(t.cursor))) { append(" ") }
        }
    }
    Box(
        Modifier.fillMaxWidth().height(156.dp).clip(MaterialTheme.shapes.large).background(Color(t.background)).border(0.75.dp, rx.stroke, MaterialTheme.shapes.large).padding(16.dp).clearAndSetSemantics {},
        contentAlignment = Alignment.TopStart,
    ) { Text(text, color = Color(t.foreground), style = TextStyle(fontFamily = font, fontSize = size.sp, lineHeight = (size * 1.36f).sp), softWrap = false) }
}
