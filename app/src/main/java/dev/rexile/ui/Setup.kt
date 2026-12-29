package dev.rexile.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import dev.rexile.R
import dev.rexile.core.LinkState
import dev.rexile.data.Host
import dev.rexile.data.HostIcon
import dev.rexile.net.Address
import dev.rexile.net.RexLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class SetupStep(val title: String) {
    Welcome("Welcome to Rexile"), Try("Try it"), Connect("Connect your computer"), Link("Connection"), Alerts("Alerts"), Look("Appearance"),
}

/** The ways to say where a computer is. */
enum class ConnectWay(val label: String) { Scan("QR code"), Ssh("SSH"), Address("Address") }

/**
 * The way from a new app to a first terminal. It shows what the app is for before it asks for anything, asks for each
 * thing when there's a use for it, and has a default for all of it. With [tour] there is a computer already, and it
 * leaves out the connection.
 */
@Stable
class Setup(private val c: Controller, first: SetupStep, val tour: Boolean) {
    private val store = c.graph.store

    /** Whether this only adds a computer, for someone who has been through the rest. */
    val brief = !tour && store.settings.value.setupFinished
    private val leavable = store.settings.value.onboardingComplete

    var step by mutableStateOf(first)
        private set
    var forward by mutableStateOf(true)
        private set

    // What has been typed stays while someone goes back and forth.
    var way by mutableStateOf(ConnectWay.Scan)
    var login by mutableStateOf("")
    var password by mutableStateOf("")
    var address by mutableStateOf("")
    var problem by mutableStateOf<String?>(null)

    /** The address from a code or link and the name that came with it, for as long as nobody edits the address. */
    private var offered: Pair<String, String>? = null

    var hostId by mutableStateOf<String?>(null)

    /** Whether [hostId] was made here, and so goes away again when the person turns back. In a new app every host is. */
    private var made = !leavable

    /** Set by someone who reaches the tailnet through the Tailscale app. */
    var ownTailnet by mutableStateOf(false)

    /** Whether the person asked to sign in to Tailscale, so that its page may open as soon as there is one. */
    var signingIn by mutableStateOf(false)

    /** Whether built-in Tailscale was turned on here, so that cancelling turns it off again. */
    private var joining = false

    fun signIn() {
        signingIn = true
        if (!store.settings.value.tailscaleEnabled) joining = true
        store.updateSettings { it.copy(tailscaleEnabled = true) }
    }

    fun cancelSignIn() {
        signingIn = false
        if (joining) store.updateSettings { it.copy(tailscaleEnabled = false) }
        joining = false
        back()
    }

    val canGoBack get() = when (step) {
        SetupStep.Welcome -> leavable
        SetupStep.Connect -> leavable || !brief
        else -> true
    }

    fun go(to: SetupStep) {
        forward = to > step
        step = to
        problem = null
        store.updateSettings { if (it.onboardingComplete) it else it.copy(setupStep = to.name) }
    }

    fun next() = when (step) {
        SetupStep.Welcome -> go(SetupStep.Try)
        SetupStep.Try -> go(if (tour) SetupStep.Alerts else SetupStep.Connect)
        SetupStep.Connect -> go(SetupStep.Link)
        SetupStep.Link -> if (brief) finish() else go(SetupStep.Alerts)
        SetupStep.Alerts -> go(SetupStep.Look)
        SetupStep.Look -> finish()
    }

    fun back() {
        when (step) {
            SetupStep.Welcome -> c.closeSetup()
            SetupStep.Try -> go(SetupStep.Welcome)
            SetupStep.Connect -> if (leavable) c.closeSetup() else go(SetupStep.Try)
            SetupStep.Link -> {
                val hub = c.graph.hub(hostId)
                if (made && hub != null && hub.state.value.link != LinkState.Online) {
                    store.removeHost(hub.host.id)
                    hostId = null
                }
                go(SetupStep.Connect)
            }
            SetupStep.Alerts -> go(if (tour) SetupStep.Try else SetupStep.Link)
            SetupStep.Look -> go(SetupStep.Alerts)
        }
    }

    /** Leaves with nothing connected. The list of sessions offers to go on from there. */
    fun later() {
        store.updateSettings { it.copy(onboardingComplete = true, setupStep = "") }
        c.closeSetup()
    }

    private fun finish() {
        store.updateSettings { it.copy(onboardingComplete = true, setupStep = "", setupFinished = true) }
        c.closeSetup()
        val hub = c.graph.hub(hostId) ?: return
        val st = hub.state.value
        // With nothing running yet, a first terminal is what comes next.
        if (!tour && !brief && st.link == LinkState.Online && st.sessions.isEmpty()) c.createSession(hub, "")
    }

    /** Takes an address from a code or a link. Without [connect] the person looks at it first. */
    fun offer(at: String, called: String, connect: Boolean) {
        offered = at.trimEnd('/') to called
        way = if (at.startsWith("ssh://")) ConnectWay.Ssh.also { login = at.removePrefix("ssh://") } else ConnectWay.Address.also { address = at }
        if (connect) connect() else go(SetupStep.Connect)
    }

    fun connect() {
        val ssh = way == ConnectWay.Ssh
        // A whole link from Rex, typed or pasted where the address goes.
        if (!ssh && address.trim().startsWith("rex://")) when (val link = RexLink.parse(address)) {
            null -> {}
            is RexLink.Server -> { address = link.address; offered = link.address.trimEnd('/') to link.name }
            else -> return c.handle(link)
        }
        val at = try {
            if (ssh) Address.fromLogin(login) else address.trim().also { Address.candidates(it) }
        } catch (e: Exception) {
            problem = e.message?.takeIf { e is IllegalArgumentException } ?: "That doesn’t look like an address."
            return
        }
        val known = store.hosts.value.firstOrNull { h -> h.addresses.any { it.trimEnd('/') == at.trimEnd('/') } }
        val host = known ?: Host(name = offered?.takeIf { it.first == at.trimEnd('/') }?.second ?: RexLink.nameOf(at), addresses = listOf(at), icon = if (ssh) HostIcon.Server else HostIcon.Desktop)
        if (ssh && password.isNotEmpty()) store.setSecret("ssh-password:${host.id}", password)
        made = known == null || made && known.id == hostId
        if (known == null) store.putHost(host) else c.graph.hub(known.id)?.restart()
        hostId = host.id
        go(SetupStep.Link)
    }

    /** Goes on with a host that was edited in full. */
    fun follow(id: String) {
        hostId = id
        go(SetupStep.Link)
    }
}

/** A light tap for something that worked, or [strong] for a moment worth noticing. */
@Composable
internal fun rememberTap(c: Controller): (Boolean) -> Unit {
    val view = LocalView.current
    return remember(view, c) {
        { strong ->
            if (c.graph.settings.value.haptics) view.performHapticFeedback(
                if (strong && android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP,
            )
        }
    }
}

@Composable
fun SetupScreen(c: Controller, intro: Boolean) {
    // Kept while the screen leaves, when the controller has let go of it.
    val s = remember { c.setup } ?: return
    val moving = animated()
    // Only for a start that this is a part of, and not when someone comes back from another screen.
    var fresh by rememberSaveable { mutableStateOf(intro && s.step == SetupStep.Welcome) }
    val opens = remember { fresh && moving }
    LaunchedEffect(Unit) { fresh = false }
    val guide = remember { Guide(s, opens) }
    BackHandler(s.canGoBack) { s.back() }
    CompositionLocalProvider(LocalGuide provides guide) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(rx.page).onPlaced { guide.room = it }
                .watched(moving, { guide.now.run { Offset(left + width * 0.58f, top + height * 0.34f) } }, 160.dp) { guide.look = it },
        ) {
            // One sky for every step. It fills the welcome, and draws back once there's something to read.
            val sky by animateFloatAsState(if (s.step == SetupStep.Welcome) 1f else guide.sky, moving(tween(620, easing = swift)), label = "sky")
            val page = rx.page
            val quiet = if (rx.isDark) 0.55f else 0.62f
            Aurora(
                rx.isDark,
                Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithCache {
                    val end = size.height * (0.24f + 0.48f * sky)
                    val veil = quiet * (1f - sky)
                    val fade = Brush.verticalGradient(0f to page.copy(alpha = veil), 0.45f to page.copy(alpha = veil + (1f - veil) * 0.22f), 1f to page, endY = end)
                    // The rest is opaque page color, already painted by the parent.
                    onDrawWithContent {
                        clipRect(bottom = end) {
                            this@onDrawWithContent.drawContent()
                            drawRect(fade)
                        }
                    }
                },
                moving = s.step == SetupStep.Welcome,
            )
            AnimatedContent(
                s.step, Modifier.fillMaxSize(),
                // The parts of a step move by themselves, see [passing]. What two steps have in common stays where it is.
                transitionSpec = { if (moving) fadeIn(tween(1)) togetherWith fadeOut(tween(1, 260)) else fadeIn(tween(120)) togetherWith fadeOut(tween(120)) }, label = "setup",
            ) { step ->
                val pass = remember(this) { Passing(this, moving) }
                pass.forward = s.forward
                CompositionLocalProvider(LocalPassing provides pass) {
                    Box(Modifier.fillMaxSize().semantics { paneTitle = step.title }) {
                        when (step) {
                            SetupStep.Welcome -> WelcomeStep(s, opens)
                            SetupStep.Try -> TryStep(c, s)
                            SetupStep.Connect -> ConnectStep(c, s)
                            SetupStep.Link -> LinkStep(c, s)
                            SetupStep.Alerts -> AlertsStep(c, s)
                            SetupStep.Look -> LookStep(c, s)
                        }
                    }
                }
            }
            // The bar stays where it is while the steps go by.
            AnimatedVisibility(s.step != SetupStep.Welcome || s.canGoBack, enter = fadeIn(), exit = fadeOut()) { SetupBar(s, guide) }
            Companion(guide, opens, IntSize(constraints.maxWidth, constraints.maxHeight))
        }
    }
}

/** How the parts of a step come and go. */
@Stable
internal class Passing(val scope: AnimatedVisibilityScope, val moving: Boolean) { var forward = true }

internal val LocalPassing = staticCompositionLocalOf<Passing?> { null }

/** Comes in from the side that someone goes to, each part [i] a little after the one above it. */
@Composable
internal fun Modifier.passing(i: Int): Modifier {
    val p = LocalPassing.current?.takeIf { it.moving } ?: return this
    val d = if (p.forward) 1 else -1
    return with(p.scope) {
        this@passing.animateEnterExit(
            slideInHorizontally(tween(340, 30 + 35 * i, swift)) { it / 6 * d } + fadeIn(tween(220, 50 + 35 * i)),
            slideOutHorizontally(tween(200, easing = swift)) { -it / 8 * d } + fadeOut(tween(110)), label = "part",
        )
    }
}

/** For the buttons, which are in the same place in each step. The new ones cover the old, so that only the words change. */
@Composable
private fun Modifier.staying(): Modifier {
    val p = LocalPassing.current?.takeIf { it.moving } ?: return this
    return with(p.scope) { this@staying.animateEnterExit(fadeIn(tween(200)), fadeOut(tween(1, 220)), label = "buttons") }
}

private val counted = listOf(SetupStep.Try, SetupStep.Connect, SetupStep.Alerts, SetupStep.Look)

/** The colors of the dinosaur, from its neck to its nose. */
internal val trail = listOf(Color(0xFF18B8F2), Color(0xFF7A5CF5), Color(0xFFF03AC8), Color(0xFFFF7A2E))

@Composable
private fun SetupBar(s: Setup, g: Guide) {
    Box(Modifier.fillMaxWidth().safeDrawingPadding().height(56.dp).padding(horizontal = 12.dp)) {
        if (s.canGoBack) RoundButton(Glyphs.ChevronLeft, "Back", { s.back() }, Modifier.align(Alignment.CenterStart), size = 44.dp)
        val steps = if (s.tour) counted - SetupStep.Connect else counted
        val at = steps.indexOf(if (s.step == SetupStep.Link) SetupStep.Connect else s.step) + 1
        val along = animateFloatAsState((at - 1).coerceAtLeast(0) / (steps.size - 1f), moving(spring(0.8f, 170f)), label = "progress")
        val shown by animateFloatAsState(if (!s.brief && at > 0) 1f else 0f, moving(Motion.tint()), label = "line")
        // It hops to the next stop.
        val moving = animated()
        var last by remember { mutableIntStateOf(at) }
        LaunchedEffect(at) {
            if (moving && at != last && last > 0 && at > 0 && g.home == null) g.petting.bounce.hop(0.3f)
            last = at
        }
        val rest = rx.content
        // Without a line to walk on, it sits in the middle.
        val brief = s.brief
        SideEffect { g.along = { if (brief) 0.5f else along.value } }
        Canvas(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(if (steps.size > 3) 132.dp else 96.dp, 8.dp)
                .onGloballyPositioned { c -> g.room?.takeIf { it.isAttached }?.let { g.line = Rect(it.localPositionOf(c, Offset.Zero), c.size.toSize()) } }
                .then(if (!s.brief && at > 0) Modifier.semantics { contentDescription = "Step $at of ${steps.size}" } else Modifier),
        ) {
            if (shown == 0f) return@Canvas
            val y = center.y
            val to = size.width * along.value
            val paint = Brush.horizontalGradient(trail)
            drawLine(rest, Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), StrokeCap.Round, alpha = 0.14f * shown)
            if (to > 0f) drawLine(paint, Offset(0f, y), Offset(to, y), 3.dp.toPx(), StrokeCap.Round, alpha = shown)
            repeat(steps.size) { i ->
                val stop = size.width * i / (steps.size - 1)
                val reached = 1f - ((stop - to) / 10.dp.toPx()).coerceIn(0f, 1f)
                drawCircle(rest, 2.5.dp.toPx(), Offset(stop, y), alpha = 0.3f * (1f - reached) * shown)
                if (reached > 0f) drawCircle(paint, (2.5f + 1.5f * reached).dp.toPx(), Offset(stop, y), alpha = reached * shown)
            }
        }
        if (s.step == SetupStep.Connect && !s.brief) TextButton({ s.later() }, Modifier.align(Alignment.CenterEnd)) { Text("Not now", color = rx.secondary) }
    }
}

/**
 * A step: what it's about, something to do, and the way on. The way on stays at the bottom, within reach of a thumb and
 * above the keyboard. Where there's width and little height, the two halves lie side by side.
 */
@Composable
internal fun StepPage(title: String, lead: String, actions: @Composable ColumnScope.() -> Unit, body: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(top = 56.dp), contentAlignment = Alignment.TopCenter) {
        val heading = @Composable {
            StepText(title, Modifier.passing(0).semantics { heading() }) { Text(it, style = MaterialTheme.typography.headlineLarge) }
            StepText(lead, Modifier.passing(1).padding(top = 8.dp)) { Text(it, style = MaterialTheme.typography.bodyLarge, color = rx.secondary) }
        }
        // By the window, because the keyboard takes so much of a small phone that what's left lies on its side.
        val room = LocalWindowInfo.current.containerSize
        if (maxWidth >= 720.dp || room.width > room.height && roomHeight() < 560.dp) {
            Row(Modifier.widthIn(max = 1040.dp).fillMaxSize().padding(horizontal = 28.dp), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                    heading()
                    Column(Modifier.staying().padding(top = 28.dp).widthIn(max = 400.dp), content = actions)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).passing(2).padding(vertical = 16.dp), content = body)
            }
        } else Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(top = 16.dp, bottom = 24.dp)) {
                    heading()
                    Spacer(Modifier.height(22.dp))
                    Column(Modifier.passing(2), content = body)
                }
                Fade(20.dp, Modifier.align(Alignment.BottomCenter))
            }
            // The same height with one button or two, so that the main one stays put.
            Column(Modifier.staying().fillMaxWidth().padding(horizontal = 22.dp).padding(top = 4.dp, bottom = 8.dp).heightIn(min = if (cramped()) 0.dp else 104.dp), content = actions)
        }
    }
}

/** Whether the keyboard leaves so little of a small phone that only what matters should stay. */
@Composable
internal fun cramped(): Boolean {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val up by remember(density) { derivedStateOf { ime.getBottom(density) > 0 } }
    return up && roomHeight() < 700.dp
}

/** Words that a step changes as it goes along. The old ones make way upward. */
@Composable
private fun StepText(text: String, modifier: Modifier, content: @Composable (String) -> Unit) {
    val moving = animated()
    AnimatedContent(
        text, modifier, transitionSpec = {
            if (!moving) EnterTransition.None togetherWith ExitTransition.None using null
            else (fadeIn(tween(220, 90)) + slideInVertically(tween(280, 60, swift)) { it / 3 }) togetherWith (fadeOut(tween(90)) + slideOutVertically(tween(140)) { -it / 4 }) using SizeTransform(clip = false)
        }, label = "text",
    ) { content(it) }
}

/** The quiet choice under the main button. */
@Composable
internal fun ColumnScope.SideButton(text: String, onClick: () -> Unit) =
    TextButton(onClick, Modifier.align(Alignment.CenterHorizontally).padding(top = 2.dp).heightIn(min = 48.dp)) { Text(text, color = rx.content, style = MaterialTheme.typography.labelLarge) }

// ---- Welcome ----

@Composable
private fun WelcomeStep(s: Setup, opens: Boolean) {
    val bloom = remember { Animatable(if (opens) 0f else 1f) }
    val words = remember { List(3) { Animatable(if (opens) 0f else 1f) } }
    LaunchedEffect(Unit) {
        if (!opens) return@LaunchedEffect
        steady()
        launch { bloom.animateTo(1f, tween(620, easing = swift)) }
        words.forEachIndexed { i, w -> launch { delay(240L + 80 * i); w.animateTo(1f, tween(420, easing = swift)) } }
    }
    val launch = colorResource(R.color.launch)
    fun Modifier.enter(i: Int) = graphicsLayer {
        alpha = words[i].value
        translationY = (1f - words[i].value) * 18.dp.toPx()
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight && maxHeight < 520.dp
        val big = minOf(maxWidth * 0.56f, maxHeight * (if (wide) 0.5f else 0.27f), 260.dp)
        // The splash screen's color gives way to the sky.
        if (bloom.value < 1f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - bloom.value }.background(launch))
        val mascot = @Composable { modifier: Modifier -> Box(modifier, contentAlignment = Alignment.Center) { Box(Modifier.size(big).nest(SetupStep.Welcome)) } }
        val text = @Composable { modifier: Modifier ->
            Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Welcome to Rexile", Modifier.passing(0).enter(0).semantics { heading() }, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
                Text(
                    "Start something on your computer. Check on it, answer it and pick it up again from here.",
                    Modifier.passing(1).enter(1).padding(top = 12.dp).widthIn(max = 360.dp), style = MaterialTheme.typography.bodyLarge, color = rx.secondary, textAlign = TextAlign.Center,
                )
                Column(Modifier.passing(2).enter(2).padding(top = 30.dp).widthIn(max = 420.dp).fillMaxWidth()) {
                    BigButton("Get started", { s.next() }, Modifier.fillMaxWidth(), height = 54.dp)
                    if (s.tour) SideButton("Close") { s.back() } else SideButton("Skip the tour") { s.go(SetupStep.Connect) }
                }
                Row(Modifier.passing(3).enter(2).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Lock, null, Modifier.padding(end = 7.dp).size(13.dp), tint = rx.secondary)
                    Text("No account. No tracking. Only your computers.", style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                }
            }
        }
        if (wide) Row(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            mascot(Modifier.weight(1f))
            text(Modifier.weight(1f).verticalScroll(rememberScrollState()))
        } else BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
                // The dinosaur floats in the middle of what the text leaves, and keeps its size when that's nothing.
                Spacer(Modifier.height(16.dp))
                mascot(Modifier.fillMaxWidth().padding(vertical = 16.dp))
                text(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 14.dp))
            }
        }
    }
}
