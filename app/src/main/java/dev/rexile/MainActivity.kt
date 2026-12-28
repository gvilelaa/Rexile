package dev.rexile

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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.SnackbarData
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import dev.rexile.data.ColorSchemePref
import dev.rexile.term.HardwareKeys
import dev.rexile.ui.BigButton
import dev.rexile.ui.Floating
import dev.rexile.ui.Opening
import dev.rexile.ui.Shortcuts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.rexile.core.LinkState
import dev.rexile.core.Programs
import dev.rexile.net.RexLink
import dev.rexile.ui.Controller
import dev.rexile.ui.Dialogs
import dev.rexile.ui.HostEditorScreen
import dev.rexile.ui.Mascot
import dev.rexile.ui.OverviewScreen
import dev.rexile.ui.RexileTheme
import dev.rexile.ui.rx
import dev.rexile.ui.ScannerScreen
import dev.rexile.ui.Screen
import dev.rexile.ui.SessionsScreen
import dev.rexile.ui.SettingsScreen
import dev.rexile.ui.SetupScreen
import dev.rexile.ui.TerminalScreen
import dev.rexile.ui.ThemeEditorScreen
import kotlinx.coroutines.delay
import kotlin.math.sqrt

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The opening draws over the system's splash screen in the same place, so there's nothing to animate away.
        if (Build.VERSION.SDK_INT >= 31) splashScreen.setOnExitAnimationListener { it.remove() }
        window.isNavigationBarContrastEnforced = false
        // The controller lives as long as the activity, whose config changes never recreate it.
        controller = Controller(graph, this, lifecycleScope)
        graph.systemDark.value = isNight(resources.configuration)
        graph.offer = Shortcuts.offer(controller.actions)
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
        setContent { Root(controller, opening = opening) }
        if (savedInstanceState == null) handle(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val pane = controller.stack.filterIsInstance<Screen.Terminal>().lastOrNull()
        pane?.let { outState.putStringArray("pane", arrayOf(it.hostId, it.sessionId, it.blockId)) }
        super.onSaveInstanceState(outState)
    }

    // Android may resume both halves of a split. Only one should answer a remote action or a prompt.
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) graph.activeWindow.value = controller
        else graph.activeWindow.compareAndSet(controller, null)
    }

    override fun onStart() {
        super.onStart()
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
        throw IllegalStateException("No host is connected.")
    }
}

@Composable
private fun Root(c: Controller, opening: Boolean) {
    val graph = c.graph
    val settings by graph.settings.collectAsStateWithLifecycle()
    val customs by graph.store.themes.flow.collectAsStateWithLifecycle()
    val system by graph.systemDark.collectAsStateWithLifecycle()
    val dark = remember(settings, system) { graph.isDark(settings) }
    val theme = remember(settings, system, customs) { graph.theme(settings) }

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

    RexileTheme(theme, dark, settings.tintWithTheme) {
        SystemBars(c)
        // The setup has its own way back, and with a new app there's nothing behind it.
        BackHandler(c.stack.size > 1 && c.current !is Screen.Setup) { c.back() }
        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val wide = maxWidth >= 840.dp
            val top = c.current
            val hosts by graph.hubs.collectAsStateWithLifecycle()
            if (wide && hosts.isNotEmpty() && (top is Screen.Sessions || top is Screen.Terminal)) {
                Row(Modifier.fillMaxSize()) {
                    AnimatedVisibility(settings.sidebar || top !is Screen.Terminal, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                        Row(Modifier.width(350.dp)) {
                            SessionsScreen(c, (top as? Screen.Terminal)?.blockId, Modifier.weight(1f).fillMaxHeight())
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        if (top is Screen.Terminal) TerminalScreen(c, top, embedded = true)
                        else Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                            Mascot(150.dp)
                            Text("Choose a tab to open it here", Modifier.padding(top = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                AnimatedContent(
                    top,
                    // Switching panes animates inside the terminal screen, not here.
                    contentKey = { if (it is Screen.Terminal) "terminal" else it },
                    transitionSpec = {
                        if (targetState is Screen.Overview || initialState is Screen.Overview) {
                            (fadeIn(tween(200)) + scaleIn(tween(220), 0.94f)) togetherWith (fadeOut(tween(150)) + scaleOut(tween(200), 1.04f))
                        } else {
                            val d = c.direction
                            (slideInHorizontally(tween(260)) { it / 4 * d } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(260)) { -it / 4 * d } + fadeOut(tween(160)))
                        }
                    },
                    label = "screen",
                ) { s ->
                    when (s) {
                        Screen.Sessions -> SessionsScreen(c)
                        is Screen.Terminal -> TerminalScreen(c, (c.current as? Screen.Terminal) ?: s)
                        is Screen.Overview -> OverviewScreen(c, s)
                        Screen.Scanner -> ScannerScreen(c)
                        Screen.Setup -> SetupScreen(c, intro = opening)
                        is Screen.HostEditor -> HostEditorScreen(c, s)
                        is Screen.Settings -> SettingsScreen(c, s.page)
                        is Screen.ThemeEditor -> ThemeEditorScreen(c, s)
                    }
                }
            }
            if (settings.developerMode && settings.networkOverlay) NetworkOverlay(graph, Modifier.align(Alignment.TopCenter))
            Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp).widthIn(max = 460.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                c.transfer?.let { (label, f) ->
                    Floating(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, elevation = 14.dp) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                                dev.rexile.ui.IconTap(dev.rexile.ui.Glyphs.Close, "Cancel transfer", c::cancelTransfer)
                            }
                            LinearProgressIndicator({ f }, Modifier.padding(top = 10.dp).fillMaxWidth())
                        }
                    }
                }
                SnackbarHost(c.snackbar) { Notice(it) }
            }
            Dialogs(c)
            var opened by remember { mutableStateOf(!opening) }
            // The setup starts with an opening of its own, which stays.
            if (!opened) if (c.current is Screen.Setup) opened = true else Opening(dark) { opened = true }
        }
    }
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
    var lift by remember(d) { mutableFloatStateOf(0f) }
    Floating(
        Modifier.graphicsLayer { translationY = lift; alpha = 1f + lift / 160.dp.toPx() }.pointerInput(d) {
            detectVerticalDragGestures(onDragEnd = { if (lift < -24.dp.toPx()) d.dismiss() else lift = 0f }, onDragCancel = { lift = 0f }) { change, y ->
                change.consume()
                lift = (lift + y).coerceAtMost(0f)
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
        val sm = c.context.getSystemService(SensorManager::class.java)
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (armed == null || sensor == null) return@LifecycleStartEffect onStopOrDispose {}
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
