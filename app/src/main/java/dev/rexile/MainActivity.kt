package dev.rexile

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.lifecycleScope
import dev.rexile.core.LinkState
import dev.rexile.net.RexLink
import dev.rexile.term.HardwareKeys
import dev.rexile.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class WorkspaceActivity : MainActivity() {
    companion object {
        fun launch(from: Activity, pane: Screen.Terminal?) {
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
