package dev.rexile.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
        val at = try {
            if (ssh) Address.fromLogin(login) else address.trim().also { Address.candidates(it) }
        } catch (e: Exception) {
            problem = e.message?.takeIf { e is IllegalArgumentException } ?: "That doesn't look like an address."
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
    BackHandler(s.canGoBack) { s.back() }
    Box(Modifier.fillMaxSize().background(rx.page)) {
        // One sky for every step. It fills the welcome, and draws back once there's something to read.
        val sky by animateFloatAsState(if (s.step == SetupStep.Welcome) 1f else 0f, if (moving) tween(620, easing = swift) else snap(), label = "sky")
        val page = rx.page
        val quiet = if (rx.isDark) 0.55f else 0.62f
        Aurora(
            rx.isDark,
            Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithContent {
                drawContent()
                val end = size.height * (0.24f + 0.48f * sky)
                val veil = quiet * (1f - sky)
                drawRect(Brush.verticalGradient(0f to page.copy(alpha = veil), 0.45f to page.copy(alpha = veil + (1f - veil) * 0.22f), 1f to page, endY = end))
            },
            moving = s.step == SetupStep.Welcome,
        )
        AnimatedContent(
            s.step, Modifier.fillMaxSize(),
            transitionSpec = {
                val d = if (s.forward) 1 else -1
                if (!moving) fadeIn(tween(120)) togetherWith fadeOut(tween(120))
                else (slideInHorizontally(spring(1f, 420f)) { it / 7 * d } + fadeIn(tween(220, 60))) togetherWith (slideOutHorizontally(spring(1f, 420f)) { -it / 7 * d } + fadeOut(tween(110)))
            }, label = "setup",
        ) { step ->
            Box(Modifier.fillMaxSize().semantics { paneTitle = step.title }) {
                when (step) {
                    SetupStep.Welcome -> WelcomeStep(c, s, intro)
                    SetupStep.Try -> TryStep(c, s)
                    SetupStep.Connect -> ConnectStep(c, s)
                    SetupStep.Link -> LinkStep(c, s)
                    SetupStep.Alerts -> AlertsStep(c, s)
                    SetupStep.Look -> LookStep(c, s)
                }
            }
        }
        // The bar stays where it is while the steps go by.
        AnimatedVisibility(s.step != SetupStep.Welcome || s.canGoBack, enter = fadeIn(), exit = fadeOut()) { SetupBar(s) }
    }
}

private val counted = listOf(SetupStep.Try, SetupStep.Connect, SetupStep.Alerts, SetupStep.Look)

@Composable
private fun SetupBar(s: Setup) {
    Box(Modifier.fillMaxWidth().safeDrawingPadding().height(56.dp).padding(horizontal = 12.dp)) {
        if (s.canGoBack) RoundButton(Glyphs.ChevronLeft, "Back", { s.back() }, Modifier.align(Alignment.CenterStart), size = 44.dp)
        val steps = if (s.tour) counted - SetupStep.Connect else counted
        val at = steps.indexOf(if (s.step == SetupStep.Link) SetupStep.Connect else s.step) + 1
        if (!s.brief && at > 0) {
            val share by animateFloatAsState(at / steps.size.toFloat(), if (animated()) spring(0.9f, Spring.StiffnessLow) else snap(), label = "progress")
            Box(Modifier.align(Alignment.Center).size(72.dp, 5.dp).clip(CircleShape).background(rx.content.copy(alpha = 0.13f)).semantics { contentDescription = "Step $at of ${steps.size}" }) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(share).clip(CircleShape).background(rx.content))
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
            StepText(title, Modifier.semantics { heading() }) { Text(it, style = MaterialTheme.typography.headlineLarge) }
            StepText(lead, Modifier.padding(top = 8.dp)) { Text(it, style = MaterialTheme.typography.bodyLarge, color = rx.secondary) }
        }
        if (maxWidth >= 720.dp || maxWidth > maxHeight && maxHeight < 480.dp) {
            Row(Modifier.widthIn(max = 1040.dp).fillMaxSize().padding(horizontal = 28.dp), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                    heading()
                    Column(Modifier.padding(top = 28.dp).widthIn(max = 400.dp), content = actions)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp), content = body)
            }
        } else Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(top = 12.dp, bottom = 24.dp)) {
                    heading()
                    Spacer(Modifier.height(22.dp))
                    body()
                }
                Fade(20.dp, Modifier.align(Alignment.BottomCenter))
            }
            // The same height with one button or two, so that the main one stays put.
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(top = 4.dp, bottom = 8.dp).heightIn(min = 104.dp), content = actions)
        }
    }
}

/** Text that a step changes as it goes along. */
@Composable
private fun StepText(text: String, modifier: Modifier, content: @Composable (String) -> Unit) = AnimatedContent(
    text, modifier, transitionSpec = { fadeIn(tween(220, 90)) togetherWith fadeOut(tween(90)) }, label = "text",
) { content(it) }

/** The quiet choice under the main button. */
@Composable
internal fun ColumnScope.SideButton(text: String, onClick: () -> Unit) =
    TextButton(onClick, Modifier.align(Alignment.CenterHorizontally).padding(top = 2.dp).heightIn(min = 48.dp)) { Text(text, color = rx.content, style = MaterialTheme.typography.labelLarge) }

// ---- Welcome ----

@Composable
private fun WelcomeStep(c: Controller, s: Setup, intro: Boolean) {
    val moving = animated()
    // Only the first time it's on screen, and not when someone comes back to it.
    var fresh by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(intro) }
    val bloom = remember { Animatable(if (fresh) 0f else 1f) }
    val rise = remember { Animatable(if (fresh) 0f else 1f) }
    val words = remember { List(3) { Animatable(if (fresh) 0f else 1f) } }
    val hop = remember { Animatable(0f) }
    var happy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val tap = rememberTap(c)
    LaunchedEffect(Unit) {
        if (!fresh) return@LaunchedEffect
        steady()
        launch { bloom.animateTo(1f, tween(620, easing = swift)) }
        launch { delay(60); rise.animateTo(1f, spring(0.72f, 190f)) }
        words.forEachIndexed { i, w -> launch { delay(240L + 80 * i); w.animateTo(1f, tween(420, easing = swift)) } }
        delay(700)
        fresh = false
    }
    val launch = colorResource(R.color.launch)
    fun Modifier.enter(i: Int) = graphicsLayer {
        alpha = words[i].value
        translationY = (1f - words[i].value) * 18.dp.toPx()
    }
    // Until its place is known, the dinosaur is where the system's splash screen had it.
    var from by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight && maxHeight < 520.dp
        val big = minOf(maxWidth * 0.56f, maxHeight * (if (wide) 0.5f else 0.27f), 260.dp)
        val middleY = constraints.maxHeight / 2f
        val middleX = constraints.maxWidth / 2f
        var fromX by remember { mutableFloatStateOf(0f) }
        // The splash screen's color gives way to the sky.
        if (bloom.value < 1f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - bloom.value }.background(launch))
        val mascot = @Composable { modifier: Modifier ->
            Box(modifier.clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                Mascot(
                    big,
                    Modifier.onGloballyPositioned { val at = it.positionInRoot(); from = middleY - at.y - it.size.height / 2f; fromX = middleX - at.x - it.size.width / 2f }.graphicsLayer {
                        val left = 1f - rise.value
                        translationY = from * left - 26.dp.toPx() * hop.value
                        translationX = fromX * left
                        val scale = 1f + (SPLASH_ICON.dp / big - 1f) * left
                        scaleX = scale
                        scaleY = scale
                    }.pointerInput(Unit) {
                        // It likes to be petted.
                        detectTapGestures {
                            tap(false)
                            scope.launch {
                                happy = true
                                if (moving) {
                                    hop.animateTo(1f, tween(150, easing = swift))
                                    hop.animateTo(0f, spring(0.42f, 420f))
                                }
                                delay(900)
                                happy = false
                            }
                        }
                    },
                    lively = !fresh, mood = if (happy) Mood.Happy else Mood.Calm,
                )
            }
        }
        val text = @Composable { modifier: Modifier ->
            Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Welcome to Rexile", Modifier.enter(0).semantics { heading() }, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
                Text(
                    "Start something on your computer. Check on it, answer it and pick it up again from here.",
                    Modifier.enter(1).padding(top = 12.dp).widthIn(max = 360.dp), style = MaterialTheme.typography.bodyLarge, color = rx.secondary, textAlign = TextAlign.Center,
                )
                Column(Modifier.enter(2).padding(top = 30.dp).widthIn(max = 420.dp).fillMaxWidth()) {
                    BigButton("Get started", { s.next() }, Modifier.fillMaxWidth(), height = 54.dp)
                    if (s.tour) SideButton("Close") { s.back() } else SideButton("Skip the tour") { s.go(SetupStep.Connect) }
                }
                Row(Modifier.enter(2).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
