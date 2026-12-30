package dev.rexile

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import dev.rexile.ui.Screen
import java.io.File
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** When a window asks Android to keep the screen on, as Android sees it. Needs an app without hosts and a Rex server. */
@RunWith(AndroidJUnit4::class)
class KeepScreenOnTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = context.graph.store
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val power = context.getSystemService(PowerManager::class.java)
    private val emulator = android.os.Build.HARDWARE in setOf("ranchu", "goldfish")

    private fun <T> main(f: () -> T): T {
        var out: Result<T>? = null
        instrumentation.runOnMainSync { out = runCatching(f) }
        return out!!.getOrThrow()
    }

    private fun shell(command: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    /** Which activities of the app have a window with the flag. */
    private fun flagged(): Set<String> = shell("dumpsys window windows").split(Regex("(?m)^  Window #")).drop(1).mapNotNull { w ->
        val name = Regex("""${Regex.escape(context.packageName)}/dev\.rexile\.(\w+)""").find(w.lineSequence().first())?.groupValues?.get(1)
        val flags = Regex("""(?m)^\s+fl=(.*)$""").find(w)?.groupValues?.get(1) ?: Regex("""mAttrs=\{.*""").find(w)?.value.orEmpty()
        // Some Samsung builds print the flags as a number.
        val number = Regex("""^[0-9a-f]+$""").find(flags.trim())?.value?.toLong(16) ?: 0
        name?.takeIf { "KEEP_SCREEN_ON" in flags || number and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.toLong() != 0L }
    }.toSet()

    /** Whether Android holds the screen for any window. It uses a wake lock of its own for that. Samsung also lists old ones, after a number. */
    private fun locked() = Regex("""(?m)^\s+SCREEN_BRIGHT_WAKE_LOCK\s+'WindowManager(/displayId:\d+)?'""").containsMatchIn(shell("dumpsys power"))

    private suspend fun expect(what: String, vararg windows: String) {
        val wanted = windows.toSet()
        val since = SystemClock.uptimeMillis()
        val met = withTimeoutOrNull(6_000) { while (flagged() != wanted || locked() != wanted.isNotEmpty()) delay(80) } != null
        if (!met) Log.i("SCREEN", "$what: failed at ${context.graph.activeWindow.value?.current}")
        assertTrue("$what: ${flagged()} instead of $wanted, lock ${locked()}", met)
        // It has to stay that way.
        delay(300)
        assertEquals(what, wanted, flagged())
        Log.i("SCREEN", "$what: $wanted after ${SystemClock.uptimeMillis() - since} ms")
    }

    private inner class Desk(val activity: MainActivity, val c: Controller, val hub: HostHub, val net: BadNetwork, val sid: String, val bid: String) {
        suspend fun say(line: String, session: String = sid, block: String = bid) {
            hub.terminal(session, block, "write") { put("data", kotlinx.serialization.json.JsonPrimitive("$line\r")) }
        }

        suspend fun report(state: String, session: String = sid, block: String = bid) = say("printf '\\033]7501;state=$state:app=claude\\007'", session, block)

        fun view(of: Activity = activity): TerminalView = main {
            fun all(v: View): List<TerminalView> = if (v is TerminalView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty()
            all(of.window.decorView).first { it.session() != null }
        }

        fun touch() = main {
            val at = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) MotionEvent.obtain(at, at, action, 300f, 700f, 0).let { activity.dispatchTouchEvent(it); it.recycle() }
        }
    }

    private fun desk(settings: Settings = Settings(keepScreenOn = true, manualKeyboard = true), test: suspend Desk.() -> Unit) = runBlocking {
        assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
        assumeTrue("Battery Saver is on", !power.isPowerSaveMode)
        val before = store.settings.value
        val at = URI(server)
        val net = BadNetwork(at.host, at.port)
        store.updateSettings { settings.copy(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = before.defaults) }
        val host = Host(name = "Screen", addresses = listOf(net.url))
        store.putHost(host)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            withTimeout(150_000) {
                val c = context.graph.activeWindow.first { it != null }!!
                val hub = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
                val (sid, bid) = hub.newSession("Screen test")
                try {
                    hub.state.first { it.findBlock(bid) != null }
                    main { c.open(hub, sid, bid) }
                    delay(1_500)
                    Desk(activity, c, hub, net, sid, bid).test()
                } finally {
                    withTimeoutOrNull(5_000) { hub.closeSession(sid) }
                }
            }
        } finally {
            main { activity.finish() }
            store.removeHost(host.id)
            store.updateSettings { before }
            net.close()
            delay(400)
        }
    }

    @Test fun offLeavesTheScreenToAndroid() = desk(Settings()) {
        report("working")
        hub.state.first { it.blocks[bid]?.working == true }
        expect("off")
        store.updateSettings { it.copy(keepScreenOn = true) }
        expect("turned on during the work", "MainActivity")
        store.updateSettings { it.copy(keepScreenOn = false) }
        expect("turned off again")
    }

    @Test fun followsWhatTheProgramReports() = desk {
        expect("at rest")
        report("working")
        expect("working", "MainActivity")
        report("blocked:kind=permission")
        expect("waiting for approval")
        report("working")
        expect("approved elsewhere", "MainActivity")
        report("done")
        expect("finished")
        report("working")
        expect("next turn", "MainActivity")
        report("error")
        expect("failed")
    }

    /** Programs without a status can still say how far they are. */
    @Test fun followsProgress() = desk {
        say("printf '\\033]9;4;1;40\\007'; read -rsn1; printf '\\033]9;4;4;40\\007'; read -rsn1; printf '\\033]9;4;3\\007'; read -rsn1; printf '\\033]9;4;0\\007'")
        expect("progress", "MainActivity")
        say("")
        expect("paused progress")
        say("")
        expect("busy without a percentage", "MainActivity")
        say("")
        expect("progress removed")
    }

    /** An agent that reports nothing. Its title and its screen tell. */
    @Test fun followsAnInferredAgent() = desk {
        val script = """
            printf '\033]0;⠸ Print a test | work\007'; read -rsn1 k
            printf '\033[2J\033[HWould you like to proceed?\n› 1. Yes (y)\n  2. No (esc)\n\033]0;[ ! ] Action Required | Print a test | work\007'; read -rsn1 k
            printf '\033[2J\033[H• Running the test\n\033]0;⠇ Print a test | work\007'; read -rsn1 k
            printf '\033[2J\033[H• Tests passed.\n\n  Worked for 10s • 19:41\n\033]0;Print a test | work\007'; read -rsn1 k
        """.trimIndent()
        val encoded = android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)
        say("(exec -a codex bash <(echo $encoded | base64 -d))")
        withTimeout(8_000) { hub.state.first { it.blocks[bid]?.program?.logo == "codex" } }
        expect("spinner in the title", "MainActivity")
        say("")
        expect("a question on screen")
        say("")
        expect("spinner again", "MainActivity")
        say("")
        expect("reply on screen")
    }

    @Test fun onlyThePaneInViewCounts() = desk {
        val tab = hub.newTab(sid)
        val (elsewhere, other) = hub.newSession("Screen test 2")
        try {
            hub.state.first { it.findBlock(tab) != null && it.findBlock(other) != null }
            main { c.open(hub, sid, bid) }
            report("working", elsewhere, other)
            report("working", sid, tab)
            hub.state.first { it.blocks[other]?.working == true && it.blocks[tab]?.working == true }
            expect("work in another tab and another session")
            main { c.switchTo(tab) }
            expect("moved to the tab that works", "MainActivity")
            // A pager that comes to rest just as someone moves on goes back to where it rests.
            delay(1_000)
            main { c.switchTo(bid) }
            expect("moved back")
            report("working")
            expect("works here too", "MainActivity")
            main { c.push(Screen.Settings()) }
            expect("settings over it")
            main { c.back() }
            expect("back from the settings", "MainActivity")
            main { c.home() }
            expect("list of sessions")
        } finally {
            hub.closeSession(elsewhere)
        }
    }

    /** All panes of a split are in view, whichever has the keyboard. */
    @Test fun everyPaneOfASplitCounts() = desk {
        assumeTrue("Needs a wide window", main { activity.resources.configuration.screenWidthDp } >= 600)
        val beside = hub.split(sid, bid, horizontal = true)
        hub.state.first { it.findBlock(beside) != null }
        main { c.switchTo(bid) }
        delay(1_500)
        expect("idle split")
        report("working", sid, beside)
        expect("work beside the active pane", "MainActivity")
        report("working")
        hub.state.first { it.blocks[bid]?.working == true }
        report("done", sid, beside)
        expect("one still works", "MainActivity")
        report("done")
        expect("both finished")
    }

    @Test fun leavingGivesTheScreenBack() = desk {
        report("working")
        expect("working", "MainActivity")
        shell("input keyevent KEYCODE_HOME")
        withTimeout(5_000) { while (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) delay(50) }
        expect("app in the background")
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        expect("back in the app", "MainActivity")
    }

    @Test fun theLimitEndsItAndTouchesAndKeysStartItAgain() = desk {
        // Five seconds in place of 15 minutes.
        c.attention.minute = 5_000 / 15
        touch()
        report("working")
        withTimeout(4_000) { while ("MainActivity" !in flagged()) delay(50) }
        repeat(4) {
            delay(2_000)
            touch()
            assertTrue("Held past the first limit", "MainActivity" in flagged())
        }
        expect("nobody touched it")
        // More work by itself doesn't bring it back.
        report("done")
        delay(300)
        report("working")
        delay(500)
        expect("a new turn without anyone")
        touch()
        withTimeout(3_000) { while ("MainActivity" !in flagged()) delay(50) }
        expect("nobody again")
        shell("input keyevent KEYCODE_A")
        withTimeout(3_000) { while ("MainActivity" !in flagged()) delay(50) }
        expect("nobody pressed a key again")
        // A word that the soft keyboard is still working on.
        val v = view()
        main { v.onCreateInputConnection(EditorInfo())!!.setComposingText("wor", 1) }
        withTimeout(3_000) { while ("MainActivity" !in flagged()) delay(50) }
    }

    /** What the host said last may be long over. */
    @Test fun aLostConnectionDoesNotHoldTheScreen() = desk {
        report("working")
        expect("working", "MainActivity")
        context.graph.network.value = false
        net.up = false
        net.cut()
        try {
            hub.state.first { it.link != LinkState.Online }
            expect("connection lost")
        } finally {
            net.up = true
            context.graph.network.value = true
        }
        hub.nudge()
        expect("connected again", "MainActivity")
    }

    @Test fun batterySaverWins() = desk {
        assumeTrue("Changes the battery of the device", emulator)
        report("working")
        expect("working", "MainActivity")
        try {
            shell("dumpsys battery unplug")
            // Android refuses until it has noticed that the charger is gone.
            withTimeout(15_000) {
                while (!power.isPowerSaveMode) {
                    shell("cmd power set-mode 1")
                    delay(300)
                }
            }
            expect("Battery Saver")
        } finally {
            shell("cmd power set-mode 0")
            shell("dumpsys battery reset")
        }
        expect("Battery Saver off", "MainActivity")
    }

    @Test fun aSleepingScreenStaysOff() = desk {
        assumeTrue("Turns the screen off", emulator)
        report("working")
        expect("working", "MainActivity")
        try {
            shell("input keyevent KEYCODE_SLEEP")
            withTimeout(5_000) { while (power.isInteractive) delay(50) }
            expect("asleep")
            report("done")
            delay(500)
            report("working")
            hub.state.first { it.blocks[bid]?.working == true }
            delay(1_500)
            assertFalse(power.isInteractive)
            assertEquals(emptySet<String>(), flagged())
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
        expect("awake again", "MainActivity")
    }

    /** With Android's own timeout, which this changes for a minute. */
    @Test fun theScreenOutlastsItsTimeoutOnlyDuringWork() = desk {
        assumeTrue("Opt in with sleepScreen=true on an emulator of your own", emulator && arguments.getString("sleepScreen") == "true")
        val timeout = shell("settings get system screen_off_timeout").trim()
        val stay = shell("settings get global stay_on_while_plugged_in").trim()
        try {
            report("working")
            expect("working", "MainActivity")
            shell("settings put global stay_on_while_plugged_in 0")
            shell("settings put system screen_off_timeout 10000")
            delay(25_000)
            assertTrue("The screen went off during the work", power.isInteractive)
            report("done")
            val since = SystemClock.uptimeMillis()
            withTimeout(30_000) { while (power.isInteractive) delay(100) }
            val took = SystemClock.uptimeMillis() - since
            Log.i("SCREEN", "off $took ms after the work")
            assertTrue("Android’s timeout starts when the work ends, not before: $took ms", took > 5_000)
        } finally {
            shell("settings put system screen_off_timeout $timeout")
            shell("settings put global stay_on_while_plugged_in $stay")
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
    }

    /** Side by side where the device can, one over the other where it can't. */
    @Test fun eachWindowAnswersForItself() = desk {
        val (elsewhere, other) = hub.newSession("Screen test 2")
        var second: Controller? = null
        try {
            hub.state.first { it.findBlock(other) != null }
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                shell("dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage ${activity.taskId} 0")
                delay(1_500)
            }
            main { WorkspaceActivity.launch(activity, Screen.Terminal(hub.host.id, elsewhere, other)) }
            second = context.graph.activeWindow.first { it != null && it !== c }!!
            val window = second.context as Activity
            withTimeout(8_000) { while (runCatching { view(window) }.isFailure) delay(50) }
            delay(1_500)
            val both = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            Log.i("SCREEN", "both windows in view: $both")
            expect("two idle windows")
            report("working")
            hub.state.first { it.blocks[bid]?.working == true }
            if (both) expect("work in the first", "MainActivity") else expect("work in the one that’s covered")
            report("working", elsewhere, other)
            if (both) expect("work in both", "MainActivity", "WorkspaceActivity") else expect("work in the second", "WorkspaceActivity")
            report("done")
            expect("work in the second alone", "WorkspaceActivity")
            capture("windows")
            report("done", elsewhere, other)
            expect("both finished")
        } finally {
            second?.let { main { (it.context as Activity).finishAndRemoveTask() } }
            hub.closeSession(elsewhere)
        }
    }

    @Test fun theSettingExplainsItself() = desk(Settings()) {
        assumeTrue("Takes pictures only", arguments.getString("captureScreen") == "true")
        for (on in listOf(false, true)) for (dark in listOf(false, true)) {
            store.updateSettings { it.copy(keepScreenOn = on, colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) }
            main { c.push(Screen.Settings("terminal", if (on) "Time Limit" else "Keep Screen On While Working")) }
            delay(2_500)
            shell("input swipe 500 1900 500 900 300")
            delay(1_200)
            capture("setting-${if (on) "on" else "off"}-${if (dark) "dark" else "light"}")
            main { c.back() }
            delay(500)
        }
        store.updateSettings { it.copy(keepScreenOn = false) }
        main { c.push(Screen.Settings("terminal", "Time Limit")) }
        delay(3_000)
        capture("setting-hint")
    }

    private fun capture(name: String) {
        if (arguments.getString("captureScreen") != "true") return
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(context.cacheDir, "screen-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
