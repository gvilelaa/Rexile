package dev.rexile.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostState
import dev.rexile.core.LinkState
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
                    val near = if (busy && moving) (1f - abs(i - at) / 2.6f).coerceIn(0f, 1f) else 0f
                    // A broken line leaves room for what says so.
                    val gone = broken.value * (1f - (abs(x - center.x) - 18.dp.toPx()) / 6.dp.toPx()).coerceIn(0f, 1f)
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
    Text(label, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
