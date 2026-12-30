package dev.rexile

import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import dev.rexile.data.ColorSchemePref
import dev.rexile.term.HardwareKeys
import dev.rexile.ui.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.rexile.core.LinkState
import dev.rexile.core.Programs
import dev.rexile.net.RexLink
import kotlinx.coroutines.delay
import kotlin.math.sqrt
import kotlinx.coroutines.launch

class WorkspaceActivity : MainActivity() {
    companion object {
        fun launch(from: android.app.Activity, pane: Screen.Terminal?) {
            from.startActivity(Intent(from, WorkspaceActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
                pane?.let { putExtra("pane", arrayOf(it.hostId, it.sessionId, it.blockId)) }
            })
        }
    }
}

open class MainActivity : ComponentActivity() {
    private lateinit var controller: Controller
    private lateinit var windowId: String
    private val curtain = Curtain(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The opening draws over the system's splash screen in the same place, so there's nothing to animate away.
        if (Build.VERSION.SDK_INT >= 31) splashScreen.setOnExitAnimationListener { it.remove() }
        window.isNavigationBarContrastEnforced = false
        // The manifest keeps the activity through what a fold or a turn changes. Android can still make it again.
        windowId = savedInstanceState?.getString("window") ?: java.util.UUID.randomUUID().toString()
        controller = Controller(graph, this, lifecycleScope, graph.unfinished(windowId))
        graph.systemDark.value = isNight(resources.configuration)
        graph.prepareShortcuts(controller)
        val moving = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        val fresh = savedInstanceState == null && intent?.action == Intent.ACTION_MAIN
        val opening = fresh && moving && graph.settings.value.opening
        val pane = when {
            savedInstanceState != null -> savedInstanceState.getStringArray("pane")
            this is WorkspaceActivity -> intent.getStringArrayExtra("pane")
            else -> null
        }
        if (pane != null) controller.restore(Screen.Terminal(pane[0], pane[1], pane[2]))
        else if (fresh) graph.lastPlace?.let { (h, s, b) -> controller.restore(Screen.Terminal(h, s, b)) }
        controller.welcome()
        setContent { Root(controller, curtain, opening = opening) }
        if (savedInstanceState == null) handle(intent)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        controller.following.touched()
        if (e.actionMasked == MotionEvent.ACTION_DOWN) curtain.run { touched = Offset(e.x, e.y); touchedAt = SystemClock.uptimeMillis() }
        return super.dispatchTouchEvent(e)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val pane = controller.stack.filterIsInstance<Screen.Terminal>().lastOrNull()
        pane?.let { outState.putStringArray("pane", arrayOf(it.hostId, it.sessionId, it.blockId)) }
        outState.putString("window", windowId)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) graph.closeWindow(windowId)
    }

    // Android may resume both halves of a split. Only one should answer a remote action or a prompt.
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) graph.activeWindow.value = controller
        else graph.activeWindow.compareAndSet(controller, null)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        controller.attention.here()
        controller.following.touched()
    }

    override fun onStart() {
        super.onStart()
        controller.attention.here()
        graph.enterForeground()
    }

    override fun onStop() {
        graph.activeWindow.compareAndSet(controller, null)
        graph.leaveForeground()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        graph.systemDark.value = isNight(newConfig)
    }

    /** Shortcuts still work where no terminal has the keyboard, such as in the sessions list. */
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val k = HardwareKeys.translate(code, e)
        if (k != null && (k.ctrl || k.alt || k.meta) && (e.repeatCount == 0 || controller.repeats) && controller.onKey(k)) return true
        return super.onKeyDown(code, e)
    }

    /** What the system lists when someone holds the Meta key or presses Meta and slash. */
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        val mods = mapOf("ctrl" to KeyEvent.META_CTRL_ON, "alt" to KeyEvent.META_ALT_ON, "shift" to KeyEvent.META_SHIFT_ON, "cmd" to KeyEvent.META_META_ON)
        val keys = controller.keymap().keyFor
        controller.actions.filter { it.name in keys }.groupBy { it.category }.forEach { (category, list) ->
            data += KeyboardShortcutGroup(category, list.mapNotNull { a ->
                val spec = keys.getValue(a.name).singleOrNull() ?: return@mapNotNull null
                val key = spec.substringAfterLast('+')
                val flags = spec.split('+').sumOf { mods[it] ?: 0 }
                val code = KeyEvent.keyCodeFromString("KEYCODE_" + when (key) {
                    "left", "right", "up", "down" -> "DPAD_" + key.uppercase()
                    "pageup" -> "PAGE_UP"
                    "pagedown" -> "PAGE_DOWN"
                    "home" -> "MOVE_HOME"
                    "end" -> "MOVE_END"
                    else -> key.uppercase()
                })
                val title = a.title.trimEnd('…')
                if (code != KeyEvent.KEYCODE_UNKNOWN) KeyboardShortcutInfo(title, code, flags) else key.singleOrNull()?.let { KeyboardShortcutInfo(title, it, flags) }
            })
        }
    }

    private fun isNight(c: Configuration) = c.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun handle(i: Intent?) {
        when (i?.action) {
            Intent.ACTION_VIEW -> i.dataString?.let(RexLink::parse)?.let(controller::handle)
            "dev.rexile.SCAN" -> controller.push(Screen.Scanner)
            "dev.rexile.NEW" -> controller.whenOnline { controller.newSessionOn = it }
            "dev.rexile.WAITING" -> controller.whenOnline { controller.nextWaiting() }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val many = i.action == Intent.ACTION_SEND_MULTIPLE
                @Suppress("DEPRECATION")
                val uris: List<Uri> = if (many) i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty() else listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM))
                // Only content that another app handed over. A file:// link could point into this app's own storage.
                controller.shares = uris.filter { it.scheme == "content" && it.authority != "$packageName.files" }
                controller.sharedText = i.getStringExtra(Intent.EXTRA_TEXT)
                if (controller.current !is Screen.Terminal) controller.toast("Open a terminal to attach this")
            }
        }
    }

    private fun Controller.whenOnline(f: (dev.rexile.core.HostHub) -> Unit) = attempt {
        repeat(80) {
            graph.hubs.value.firstOrNull { it.state.value.link == LinkState.Online }?.let { return@attempt f(it) }
            delay(100)
        }
        throw IllegalStateException("No host is online. Check your hosts and try again.")
    }
}

@Composable
private fun Root(c: Controller, curtain: Curtain, opening: Boolean) {
    val graph = c.graph
    val settings by graph.settings.collectAsStateWithLifecycle()
    val customs by graph.store.themes.flow.collectAsStateWithLifecycle()
    val system by graph.systemDark.collectAsStateWithLifecycle()
    val next = remember(settings, system, customs) { Look(graph.theme(settings), graph.isDark(settings), settings.tintWithTheme) }
    // What's on screen, which is a moment behind while the curtain takes its picture.
    var look by remember { mutableStateOf(next) }
    var opened by remember { mutableStateOf(!opening) }
    val (motion, constrained) = displayPolicy()
    LaunchedEffect(next, motion) { if (next != look) curtain.change(motion && opened) { look = next } }
    val (theme, dark) = look

    LaunchedEffect(theme, settings.boldBright, settings.forcePalette, settings.improveContrast) { graph.restyle() }
    LaunchedEffect(settings.colorScheme) {
        // For what Android draws itself: the splash screen and the menu over selected text. It remembers this.
        if (android.os.Build.VERSION.SDK_INT >= 31) c.context.getSystemService(android.app.UiModeManager::class.java).setApplicationNightMode(
            when (settings.colorScheme) {
                ColorSchemePref.Auto -> android.app.UiModeManager.MODE_NIGHT_AUTO
                ColorSchemePref.Light -> android.app.UiModeManager.MODE_NIGHT_NO
                ColorSchemePref.Dark -> android.app.UiModeManager.MODE_NIGHT_YES
            },
        )
    }
    if (c.context !is WorkspaceActivity) LaunchedEffect(Unit) {
        // Settings and other screens over a terminal don't change where to come back to. The list of sessions does.
        androidx.compose.runtime.snapshotFlow { c.stack.lastOrNull { it is Screen.Terminal } as? Screen.Terminal }.collect { t -> graph.lastPlace = t?.let { Triple(it.hostId, it.sessionId, it.blockId) } }
    }
    ShakeToUndo(c)
    RecentShortcuts(c)

    val flight = remember { Flight() }
    KeyOs(c) { RexileTheme(theme, dark, look.tint) { CompositionLocalProvider(LocalMotion provides motion, LocalConstrained provides constrained, LocalTap provides rememberTap(c), LocalFeel provides rememberFeel(c), LocalFlight provides flight) {
        SystemBars(c)
        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { CompositionLocalProvider(LocalRoom provides IntSize(constraints.maxWidth, constraints.maxHeight)) {
            val wide = maxWidth >= 840.dp
            val roomy = maxWidth >= SETTINGS_WIDE
            LaunchedEffect(roomy) { c.settingsTurned(roomy) }
            val top = c.current
            val hosts by graph.hubs.collectAsStateWithLifecycle()
            val beside = wide && hosts.isNotEmpty() && (top is Screen.Sessions || top is Screen.Terminal)
            val listed = top is Screen.Sessions || beside && settings.sidebar
            SideEffect { c.listInView = listed }
            val screens = remember { SeekableTransitionState(top) }
            // Whether a finger is pulling the screen away. The one below it already shows then.
            var pulling by remember { mutableStateOf(false) }
            var settling by remember { mutableStateOf<Job?>(null) }
            val scope = rememberCoroutineScope()
            LaunchedEffect(top, beside, motion) {
                settling?.cancel()
                if (beside || !motion) {
                    pulling = false
                    screens.snapTo(top)
                } else if (screens.currentState != top || screens.targetState != top) screens.animateTo(top)
            }
            // The setup has its own way back, and with a new app there's nothing behind it.
            PredictiveBackHandler(c.stack.size > 1 && c.current !is Screen.Setup) { progress ->
                val under = c.stack.getOrNull(c.stack.lastIndex - 1) ?: return@PredictiveBackHandler
                settling?.cancel()
                val follows = !beside && motion && screens.currentState == top
                try {
                    // Only the start of the change, so that letting go still has something to show for it.
                    progress.collect { e -> if (follows) { pulling = true; screens.seekTo(e.progress * 0.26f, under) } }
                    if (c.current == top) c.back()
                    pulling = false
                } catch (e: CancellationException) {
                    // This coroutine is over by now, so the way back to where it was runs in another.
                    if (pulling) settling = scope.launch {
                        try {
                            // Serialize seeks so a late frame cannot pull the next screen backwards.
                            val from = screens.fraction
                            val start = withFrameNanos { it }
                            while (c.current == top) {
                                val elapsed = (withFrameNanos { it } - start) / 160_000_000f
                                if (elapsed >= 1f) break
                                screens.seekTo(from * (1f - swift.transform(elapsed)), under)
                            }
                            if (c.current == top) screens.snapTo(top)
                        } finally {
                            pulling = false
                        }
                    }
                    throw e
                }
            }
            FlyTiles(c, flight, top, beside)
            val change = rememberTransition(screens, "screen")
            if (!beside) Shelf(c, change)
            val visible = beside && (settings.sidebar || top !is Screen.Terminal)
            val rail = (maxWidth * 0.34f).coerceIn(350.dp, 416.dp)
            val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
            // The screens have the same place at every width. A phone that's turned or unfolded would otherwise start its
            // terminal over, and what someone is writing in the composer would go on in the shell.
            // Resize the actual remote PTY once. Animating Row width used to reflow it on every frame.
            Box(Modifier.fillMaxSize().padding(start = if (visible) rail else 0.dp)
                .play(visible, tween(205, easing = swift), on = beside) { k ->
                    translationX = (1f - k) * 22.dp.toPx() * if (visible != rtl) -1f else 1f
                    alpha = 0.84f + k * 0.16f
                }) {
                change.AnimatedContent(
                    // Switching panes animates inside the terminal screen, not here.
                    contentKey = { if (it is Screen.Terminal) "terminal" else if (roomy && c.inSettings(it)) "settings" else it },
                    transitionSpec = {
                        val move = if (!motion) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else if (targetState is Screen.Overview) {
                            // The view draws back from the terminal until its neighbors are in sight, and goes in again.
                            (fadeIn(tween(200)) + scaleIn(tween(260, easing = swift), 1.08f)) togetherWith (fadeOut(tween(160)) + scaleOut(tween(250, easing = swift), 0.83f))
                        } else if (initialState is Screen.Overview) {
                            (fadeIn(tween(200, 40)) + scaleIn(tween(250, easing = swift), 0.83f)) togetherWith (fadeOut(tween(160)) + scaleOut(tween(250, easing = swift), 1.08f))
                        } else if ((if (pulling) -1 else c.direction) > 0) {
                            // A screen comes over the last one, which gives way a little. Only the upper one is see-through, because
                            // each window full of that is a lot to draw.
                            (slideInHorizontally(tween(245, easing = swift)) { it / 5 } + fadeIn(tween(130))) togetherWith slideOutHorizontally(tween(245, easing = swift)) { -it / 14 }
                        } else {
                            slideInHorizontally(tween(245, easing = swift)) { -it / 14 } togetherWith (slideOutHorizontally(tween(245, easing = swift)) { it / 5 } + fadeOut(tween(150)))
                        }
                        // Both fill the window, so there's no size to animate. The one that's further in lies on top.
                        ContentTransform(move.targetContentEnter, move.initialContentExit, c.stack.size - (if (pulling) 1f else 0f), null)
                    },
                ) { s ->
                    // Pages come in part by part on the way to them, and are simply there on the way back.
                    val cascade = remember { if (!pulling && c.direction > 0 && (s is Screen.Settings || s is Screen.HostEditor || s is Screen.ThemeEditor)) Cascade() else null }
                    val leaving = transition.targetState == EnterExitState.PostExit
                    CompositionLocalProvider(LocalCascade provides cascade, LocalLeaving provides leaving) { when (s) {
                        // The list itself lies under all of these, on its shelf, or at the side.
                        Screen.Sessions -> if (beside) Dashboard(c)
                        is Screen.Terminal -> TerminalScreen(c, (c.current as? Screen.Terminal) ?: s, embedded = beside)
                        is Screen.Overview -> OverviewScreen(c, s)
                        Screen.Scanner -> ScannerScreen(c)
                        Screen.Setup -> SetupScreen(c, intro = opening && motion)
                        is Screen.HostEditor, is Screen.Settings, is Screen.ThemeEditor -> if (roomy && c.inSettings(s)) SettingsBeside(c, c.current.takeIf(c::inSettings) ?: s) else SettingsAlone(c, s)
                    } }
                }
            }
            if (beside) AnimatedVisibility(
                visible,
                enter = if (motion) slideInHorizontally(tween(225, easing = swift)) { if (rtl) it else -it } + fadeIn(tween(130)) else EnterTransition.None,
                exit = if (motion) slideOutHorizontally(tween(190, easing = swift)) { if (rtl) it else -it } + fadeOut(tween(160)) else ExitTransition.None,
            ) {
                Row(Modifier.width(rail)) {
                    SessionsScreen(c, top as? Screen.Terminal, Modifier.weight(1f).fillMaxHeight(), asks = top is Screen.Terminal)
                    VerticalDivider(thickness = 0.75.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            if (settings.developerMode && settings.networkOverlay) NetworkOverlay(graph, Modifier.align(Alignment.TopCenter))
            Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp).widthIn(max = 460.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Transfer(c)
                Notices(c.snackbar)
            }
            flight.Tile()
            Dialogs(c)
            curtain.Draw()
            // The setup starts with an opening of its own, which stays.
            if (!opened) if (!motion || c.current is Screen.Setup) opened = true else Opening(dark, c.current is Screen.Terminal) { opened = true }
        } }
    } } }
}

/**
 * The list of sessions, which stays while other screens lie over it. Making it anew took most of the first frame on every
 * way back. Out of sight its lifecycle stops, so it follows nothing, and it's neither placed nor drawn.
 */
@Composable
private fun Shelf(c: Controller, change: Transition<Screen>) {
    var needed by remember { mutableStateOf(false) }
    val near = change.currentState == Screen.Sessions || change.targetState == Screen.Sessions
    if (near) needed = true
    // After a start in a terminal it's made once that has settled, ahead of the way back.
    if (!needed && Screen.Setup !in c.stack) LaunchedEffect(Unit) { delay(1_500); needed = true }
    if (!needed) return
    val away = change.animateFloat({ tween(245, easing = swift) }, "list") { if (it == Screen.Sessions) 0f else 1f }
    CompositionLocalProvider(LocalLifecycleOwner provides rememberLifecycleOwner(if (near) Lifecycle.State.RESUMED else Lifecycle.State.CREATED)) {
        SessionsScreen(c, modifier = Modifier.layout { m, limits ->
            val s = m.measure(limits)
            layout(s.width, s.height) { if (near) s.placeWithLayer(0, 0) { translationX = -size.width / 14f * away.value } }
        })
    }
}

/** Sends the program's tile along when a terminal opens from the list, or closes to it. */
@Composable
private fun FlyTiles(c: Controller, flight: Flight, top: Screen, beside: Boolean) {
    var last by remember { mutableStateOf(top) }
    val allowed = animated() && !beside
    LaunchedEffect(top, allowed) {
        val from = last
        last = top
        val t = (if (from is Screen.Sessions) top else if (top is Screen.Sessions) from else null) as? Screen.Terminal ?: return@LaunchedEffect
        if (!allowed) return@LaunchedEffect
        val st = c.graph.hub(t.hostId)?.state?.value ?: return@LaunchedEffect
        val others = st.findBlock(t.blockId)?.second?.panes.orEmpty().filter { it.blockId != t.blockId }.map { Programs.find(st.blocks[it.blockId]) }
        val row = Flight.row(t.blockId)
        flight.go(if (top == t) row else Flight.HEADER, if (top == t) Flight.HEADER else row, Programs.find(st.blocks[t.blockId]), others)
    }
}

/** A file on its way, for as long as it takes. */
@Composable
private fun Transfer(c: Controller) {
    val now = c.transfer
    var last by remember { mutableStateOf(now) }
    if (now != null) last = now
    FromTop(now != null) {
        val (label, share) = last ?: return@FromTop
        Floating(Modifier.padding(bottom = 6.dp).fillMaxWidth(), MaterialTheme.shapes.large, elevation = 14.dp) {
            Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Badge(if (label.startsWith("Download")) Glyphs.ArrowDown else Glyphs.ArrowUp, size = 34.dp)
                    Text(label, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                    if (share > 0f) Text("${(share * 100).toInt()}%", style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current), color = rx.secondary)
                    IconTap(Glyphs.Close, "Cancel transfer", c::cancelTransfer, size = 17.dp)
                }
                ProgressLine(share.takeIf { it > 0f }, Modifier.padding(top = 8.dp, end = 8.dp))
            }
        }
    }
}

/** What drops in from the top edge, and goes back up there. */
@Composable
private fun FromTop(on: Boolean, content: @Composable () -> Unit) {
    val moving = animated()
    AnimatedVisibility(
        on, label = "from top",
        enter = if (moving) slideInVertically(spring(0.74f, 380f)) { -it * 3 / 2 } + fadeIn(tween(140)) + scaleIn(spring(0.74f, 380f), 0.92f) else EnterTransition.None,
        exit = if (moving) slideOutVertically(tween(200, easing = swift)) { -it * 3 / 2 } + fadeOut(tween(160)) else ExitTransition.None,
    ) { content() }
}

/** Shows messages one at a time, each for as long as it asks or as someone's accessibility settings say. */
@Composable
private fun Notices(host: SnackbarHostState) {
    val now = host.currentSnackbarData
    var last by remember { mutableStateOf(now) }
    if (now != null) last = now
    val reading = LocalAccessibilityManager.current
    LaunchedEffect(now) {
        val v = now?.visuals ?: return@LaunchedEffect
        val ms = when (v.duration) {
            SnackbarDuration.Short -> 4_000L
            SnackbarDuration.Long -> 10_000L
            SnackbarDuration.Indefinite -> return@LaunchedEffect
        }
        delay(reading?.calculateRecommendedTimeoutMillis(ms, containsIcons = true, containsText = true, containsControls = v.actionLabel != null) ?: ms)
        now.dismiss()
    }
    FromTop(now != null) { last?.let { Notice(it) } }
}

/** Tells the screens which system's keys to show. */
@Composable
private fun KeyOs(c: Controller, content: @Composable () -> Unit) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val saved by c.graph.store.hosts.flow.collectAsStateWithLifecycle()
    // Reading these redraws when a server connects or says what it runs on.
    val states by remember(hubs) { combine(hubs.map { h -> h.state.map { it.os to it.link }.distinctUntilChanged() }) { it.toList() } }.collectAsStateWithLifecycle(emptyList())
    val os = remember(states, saved, c.current) { c.keyOs() }
    CompositionLocalProvider(LocalServerOs provides os, content = content)
}

/** Android colors the icons of its bars for its own light or dark mode, and the app can be in the other one. */
@Composable
private fun SystemBars(c: Controller) {
    val view = androidx.compose.ui.platform.LocalView.current
    val light = !rx.isDark
    // Terminals and the overview look after their status bar.
    val own = c.current is Screen.Terminal || c.current is Screen.Overview
    val black = c.current is Screen.Overview
    LaunchedEffect(light, own, black) {
        val bars = (view.context as? android.app.Activity)?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) } ?: return@LaunchedEffect
        bars.isAppearanceLightNavigationBars = light && !black
        if (!own) bars.isAppearanceLightStatusBars = light
    }
}

/** A message at the top, out of the keyboard's way. Swipe it up to dismiss it. */
@Composable
private fun Notice(d: SnackbarData) {
    val lift = remember(d) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Floating(
        Modifier.play(d, spring(0.5f, 600f)) { k -> scaleX = 0.94f + 0.06f * k; scaleY = scaleX }
            .semantics { liveRegion = LiveRegionMode.Polite; dismiss { d.dismiss(); true } }
            .graphicsLayer { translationY = lift.value; alpha = (1f + lift.value / 160.dp.toPx()).coerceIn(0f, 1f) }.pointerInput(d) {
            fun back() = scope.launch { lift.animateTo(0f, spring(0.6f, 500f)) }
            detectVerticalDragGestures(onDragEnd = { if (lift.value < -24.dp.toPx()) d.dismiss() else back() }, onDragCancel = { back() }) { change, y ->
                change.consume()
                // It gives a little when pulled the wrong way.
                scope.launch { lift.snapTo((lift.value + if (lift.value + y > 0) y * 0.25f else y).coerceAtMost(14.dp.toPx())) }
            }
        }, elevation = 14.dp,
    ) {
        Row(Modifier.heightIn(min = 46.dp).padding(start = 20.dp, end = if (d.visuals.actionLabel != null) 6.dp else 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(d.visuals.message, Modifier.weight(1f, fill = false).padding(vertical = 10.dp), style = MaterialTheme.typography.labelLarge)
            d.visuals.actionLabel?.let { BigButton(it, { d.performAction() }, Modifier.padding(start = 14.dp), height = 34.dp) }
        }
    }
}

@Composable
private fun NetworkOverlay(g: Graph, modifier: Modifier) {
    val hubs by g.hubs.collectAsStateWithLifecycle()
    val ts by g.tailscale.state.collectAsStateWithLifecycle()
    Surface(modifier.statusBarsPadding().padding(top = 54.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.82f)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            for (h in hubs) {
                val s by h.state.collectAsStateWithLifecycle()
                Text("${h.host.name}: ${s.link} ×${s.drops} ${s.route ?: s.error.orEmpty()}", color = MaterialTheme.colorScheme.inverseOnSurface, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
            }
            if (ts.running) Text("tailscale: ${ts.backend}", color = MaterialTheme.colorScheme.inverseOnSurface, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

/** Listens for a shake only during the minute when a close can be undone. */
@Composable
private fun ShakeToUndo(c: Controller) {
    val armed = c.undoable
    androidx.lifecycle.compose.LifecycleStartEffect(armed) {
        if (armed == null) return@LifecycleStartEffect onStopOrDispose {}
        val sm = c.context.getSystemService(SensorManager::class.java)
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) return@LifecycleStartEffect onStopOrDispose {}
        var hits = 0
        var last = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / SensorManager.GRAVITY_EARTH
                val now = System.currentTimeMillis()
                if (g < 2.3f || now - last < 120) return
                hits = if (now - last < 600) hits + 1 else 1
                last = now
                if (hits >= 3) {
                    c.snackbar.currentSnackbarData?.dismiss()
                    c.undo()
                }
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onStopOrDispose { sm.unregisterListener(listener) }
    }
    LaunchedEffect(armed) {
        if (armed != null) {
            delay(60_000 - (System.currentTimeMillis() - armed.at).coerceAtLeast(0))
            c.expireUndo()
        }
    }
}

/** Puts the session on screen among the launcher's shortcuts, where search finds it too. */
@Composable
private fun RecentShortcuts(c: Controller) {
    val at = c.current as? Screen.Terminal ?: return
    LaunchedEffect(at.sessionId) {
        delay(3_000)
        val p = c.place() ?: return@LaunchedEffect
        val sm = c.context.getSystemService(ShortcutManager::class.java)
        val program = Programs.find(p.hub.state.value.blocks[p.pane.blockId])
        val uri = Uri.Builder().scheme("rex").authority("session").appendQueryParameter("host", p.hub.host.id).appendQueryParameter("session", p.session.id).build()
        val s = ShortcutInfo.Builder(c.context, "session:${p.session.id}")
            .setShortLabel(p.session.label.ifEmpty { program.name.ifEmpty { "Session" } }).setLongLabel("${p.session.label} on ${p.hub.host.name}")
            .setIcon(Icon.createWithResource(c.context, R.mipmap.ic_neon))
            .setIntent(Intent(Intent.ACTION_VIEW, uri, c.context, MainActivity::class.java)).build()
        runCatching {
            val open = c.graph.hubs.value.flatMap { it.state.value.order }.toSet()
            sm.removeDynamicShortcuts(sm.dynamicShortcuts.map { it.id }.filter { it.startsWith("session:") && it.removePrefix("session:") !in open })
            sm.pushCompat(s)
        }
    }
}

private fun ShortcutManager.pushCompat(s: ShortcutInfo) {
    if (Build.VERSION.SDK_INT >= 30) pushDynamicShortcut(s) else addDynamicShortcuts(listOf(s))
}
