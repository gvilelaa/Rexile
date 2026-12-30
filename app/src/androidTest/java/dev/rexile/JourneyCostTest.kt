package dev.rexile

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.TypingProbe.Companion.at
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import dev.rexile.ui.Screen
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

private fun Double.round() = (this * 10).roundToInt() / 10.0

/**
 * What everyday use costs on a real screen: the frames, the waits and the memory of fixed journeys through the app, with
 * touches from the system. Pass `-e journeys all` or some of their names. The numbers go to the log as COST, one line for
 * each journey and round. See docs/testing.md.
 */
@RunWith(AndroidJUnit4::class)
class JourneyCostTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = context.graph.store
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val rounds = arguments.getString("rounds")?.toInt() ?: 3
    private val sessions = arguments.getString("sessions")?.toInt() ?: 24
    private val still = arguments.getString("still") == "true"

    /** Durations of the window's frames, from the moment each was due to when it was handed to the display. */
    private class Frames(private val period: Double) : Window.OnFrameMetricsAvailableListener {
        private class Taken(val total: Double, val ui: Double, val render: Double)
        private val taken = ArrayList<Taken>()
        private var lost = 0

        override fun onFrameMetricsAvailable(w: Window, m: FrameMetrics, dropped: Int) {
            fun ms(vararg ids: Int) = ids.sumOf { m.getMetric(it) } / 1e6
            // The first frame of a window includes its creation, which is the start and not a journey.
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
            val frame = Taken(
                ms(FrameMetrics.TOTAL_DURATION),
                ms(FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION, FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION),
                ms(FrameMetrics.SYNC_DURATION, FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION),
            )
            synchronized(taken) { taken += frame; lost += dropped }
        }

        fun reset() = synchronized(taken) { taken.clear(); lost = 0 }

        fun report(seconds: Double): String = synchronized(taken) {
            if (taken.isEmpty()) return "frames=0"
            val all = taken.map { it.total }.sorted()
            fun at(p: Double) = all[((all.size - 1) * p).roundToInt()].round()
            fun over(ms: Double) = (100.0 * all.count { it > ms } / all.size).round()
            "frames=${all.size} fps=${(all.size / seconds).round()} p50=${at(0.5)} p90=${at(0.9)} p95=${at(0.95)} p99=${at(0.99)} max=${all.last().round()}ms" +
                " ui=${taken.map { it.ui }.average().round()} render=${taken.map { it.render }.average().round()}" +
                " late=${over(period)}% over17=${over(1000 / 60.0)}% over50=${all.count { it > 50 }} over700=${all.count { it > 700 }} lost=$lost"
        }
    }

    private inner class Desk(val activity: MainActivity, val c: Controller, val hub: HostHub, val frames: Frames) {
        val made = ArrayList<Pair<String, String>>()
        private val wide = activity.window.decorView.width.toFloat()
        private val tall = activity.window.decorView.height.toFloat()

        suspend fun make(name: String, line: String? = null): Pair<String, String> = hub.newSession(name).also { (sid, bid) ->
            made += sid to bid
            hub.state.first { it.findBlock(bid) != null }
            if (line != null) run(line, sid to bid)
        }

        suspend fun run(line: String, at: Pair<String, String>) { hub.terminal(at.first, at.second, "write") { put("data", JsonPrimitive("$line\r")) } }

        fun terminal(block: String): TerminalView? {
            fun find(v: View): TerminalView? = if (v is TerminalView) v.takeIf { it.session()?.blockId == block && it.isAttachedToWindow }
                else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
            return find(activity.window.decorView)
        }

        /** Runs [f] on the main thread and gives how long it took until [done] was true at the start of a frame. */
        suspend fun until(done: () -> Boolean, f: () -> Unit): Double = withTimeout(20_000) {
            val end = CompletableDeferred<Long>()
            val began = System.nanoTime()
            withContext(Dispatchers.Main) {
                f()
                Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                    override fun doFrame(at: Long) { if (done()) end.complete(System.nanoTime()) else if (!end.isCompleted) Choreographer.getInstance().postFrameCallback(this) }
                })
            }
            (end.await() - began) / 1e6
        }

        /** Opens a pane and waits for its text to have been drawn. */
        suspend fun open(at: Pair<String, String>, go: () -> Unit = { c.open(hub, at.first, at.second) }) = until({ terminal(at.second)?.let { drawn(it) != null } == true }, go)

        private val painted = TerminalView::class.java.getDeclaredField("painterFor").apply { isAccessible = true }
        private val shown = TerminalView::class.java.getDeclaredField("frame").apply { isAccessible = true }
        private fun drawn(v: TerminalView) = painted.get(v)?.let { shown.get(v) as NativeTerminal.Frame }

        /** The time from each key to the frame after the one that drew its echo. */
        suspend fun echoes(block: String, count: Int): List<Double> {
            val v = withContext(Dispatchers.Main) { terminal(block)!! }
            val to = withContext(Dispatchers.Main) { v.onCreateInputConnection(EditorInfo())!! }
            return List(count) {
                delay(120)
                val x = withContext(Dispatchers.Main) { drawn(v)!!.cursorX }
                until({ drawn(v)!!.cursorX > x }) { to.commitText("x", 1) }
            }
        }

        /** A finger from one height or side to another, as shares of the window, with an event for every 8 ms. */
        fun swipe(x0: Float, y0: Float, x1: Float, y1: Float, ms: Int) {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, k: Float, at: Long) {
                SystemClock.sleep((at - SystemClock.uptimeMillis()).coerceAtLeast(0))
                val e = MotionEvent.obtain(down, at, action, (x0 + (x1 - x0) * k) * wide, (y0 + (y1 - y0) * k) * tall, 0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("The system refused a touch", instrumentation.uiAutomation.injectInputEvent(e, false))
                e.recycle()
            }
            send(MotionEvent.ACTION_DOWN, 0f, down)
            for (t in 8..ms step 8) send(MotionEvent.ACTION_MOVE, t / ms.toFloat(), down + t)
            send(MotionEvent.ACTION_UP, 1f, down + ms)
        }

        /** Flings up and down through a list or a history. */
        suspend fun fling(times: Int, down: Boolean) = repeat(times) { if (down) swipe(0.5f, 0.3f, 0.5f, 0.65f, 110) else swipe(0.5f, 0.65f, 0.5f, 0.3f, 110); delay(450) }

        fun keyboard() = ViewCompat.getRootWindowInsets(activity.window.decorView)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom

        suspend fun back() { withContext(Dispatchers.Main) { c.home() }; delay(600) }

        fun memory(): String {
            Runtime.getRuntime().gc()
            SystemClock.sleep(300)
            val m = Debug.MemoryInfo().also(Debug::getMemoryInfo)
            fun mb(name: String) = (m.getMemoryStat(name).toLong() / 1024)
            return "pss=${m.totalPss / 1024}MiB java=${mb("summary.java-heap")} native=${mb("summary.native-heap")} graphics=${mb("summary.graphics")} code=${mb("summary.code")} free=${free()}MiB"
        }
    }

    private fun List<Double>.spread() = sorted().let { "n=$size median=${it[size / 2].round()} min=${it.first().round()} max=${it.last().round()}ms" }

    private fun free() = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem / 1024 / 1024

    private fun condition(): String {
        val battery = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))!!
        val power = context.getSystemService(PowerManager::class.java)
        return "battery=${battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)}% ${battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0}C" +
            " plugged=${battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0} thermal=${power.currentThermalStatus} saver=${power.isPowerSaveMode}"
    }

    /**
     * Makes this process read Android's animation scale as 0, as with animations turned off, and leaves the device's own
     * setting alone. It needs `am instrument --no-hidden-api-checks`.
     */
    private fun stillness() {
        val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        fun read() = android.provider.Settings.Global.getFloat(context.contentResolver, key, 1f)
        read()
        val cache = android.provider.Settings.Global::class.java.getDeclaredField("sNameValueCache").apply { isAccessible = true }.get(null)!!
        val values = cache.javaClass.getDeclaredField("mValues").apply { isAccessible = true }.get(cache)!!
        @Suppress("UNCHECKED_CAST")
        synchronized(cache) { (values as MutableMap<String, String>)[key] = "0" }
        assertTrue("This Android doesn't let a test turn animations off", read() == 0f)
    }

    private fun cost(what: String) { Log.i("COST", what) }

    /** Leaves a host with open sessions behind, for `am start -W` to open the app on. `-e starts clear` takes it all away. */
    @Test fun preparesForStarts() = runBlocking {
        val what = arguments.getString("starts")
        assumeTrue("Pass -e starts terminal, list or clear", what != null)
        if (what != "clear") {
            assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
            store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, tipsRead = 100, defaults = it.defaults, opening = arguments.getString("opening") != "false") }
            store.putHost(Host(name = "Journeys", addresses = listOf(server)))
        }
        val host = store.hosts.value.first { it.name == "Journeys" }
        // Without a window the app doesn't connect.
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var first: Pair<String, String>? = null
        try {
            val hub = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
            withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
            hub.awaitViews()
            if (what == "clear") hub.state.value.views.values.filter { it.label.startsWith("project ") }.forEach { runCatching { hub.closeSession(it.id) } }
            else repeat(sessions) {
                val at = hub.newSession("project $it")
                hub.terminal(at.first, at.second, "write") { put("data", JsonPrimitive("seq 500\r")) }
                if (first == null) first = at
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
        delay(1_500)
        if (what == "clear") store.removeHost(host.id)
        // The window has written down its own by now.
        context.graph.lastPlace = first?.takeIf { what == "terminal" }?.let { Triple(host.id, it.first, it.second) }
        delay(1_500)
    }

    /** Opens the app with one computer and nothing else, and puts everything back afterwards. */
    private suspend fun onDesk(url: String = server, settings: (Settings) -> Settings = { it }, work: suspend Desk.() -> Unit) {
        assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
        if (still) stillness()
        val before = store.settings.value
        store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = before.defaults, manualKeyboard = true).let(settings) }
        val host = Host(name = "Journeys", addresses = listOf(url))
        store.putHost(host)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val display = @Suppress("DEPRECATION") activity.windowManager.defaultDisplay
        val period = 1000.0 / display.refreshRate
        val frames = Frames(period)
        val thread = HandlerThread("frames").apply { start() }
        instrumentation.runOnMainSync {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.window.addOnFrameMetricsAvailableListener(frames, Handler(thread.looper))
        }
        val metrics = activity.resources.displayMetrics
        val total = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem / 1024 / 1024
        cost(
            "device ${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT} ${Build.SUPPORTED_ABIS.first()} ${Runtime.getRuntime().availableProcessors()} cores" +
                " memory=$total free=${free()}MiB heap=${Runtime.getRuntime().maxMemory() / 1024 / 1024} window=${activity.window.decorView.width}x${activity.window.decorView.height} ${metrics.densityDpi}dpi font=${activity.resources.configuration.fontScale}" +
                " ${display.refreshRate}Hz app=${BuildConfig.VERSION_NAME} debuggable=${context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0} still=$still sessions=$sessions",
        )
        try {
            val c = context.graph.activeWindow.first { it != null }!!
            val hub = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
            withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
            val desk = Desk(activity, c, hub, frames)
            try {
                desk.work()
            } finally {
                desk.made.forEach { runCatching { hub.closeSession(it.first) } }
            }
        } finally {
            instrumentation.runOnMainSync {
                activity.window.removeOnFrameMetricsAvailableListener(frames)
                activity.finish()
            }
            thread.quitSafely()
            store.removeHost(host.id)
            store.updateSettings { before }
            delay(400)
        }
    }

    @Test fun journeys() = runBlocking {
        val chosen = arguments.getString("journeys").orEmpty().split(',')
        assumeTrue("Pass -e journeys all", chosen != listOf(""))
        onDesk {
            val list = List(sessions) { make("project $it", "for i in $(seq 300); do printf '\\033[3%dmline %d of session $it \\033[0m and some plain text\\n' $((i % 8)) \$i; done") }
            val long = make("history", "for i in $(seq 6000); do printf '\\033[3%dmline %d \\033[1mbold words\\033[22m and \\033[38;2;%d;120;200mtrue color\\033[0m then plain text to the end\\n' $((i % 8)) \$i $((i % 255)); done")
            val busy = make("busy")
            val typing = make("typing", "PS1='$ '; clear")
            val images = make("images")
            delay(4_000)
            cost("memory at the start: ${memory()}")

            suspend fun journey(name: String, work: suspend () -> String) {
                if ("all" !in chosen && name !in chosen) return
                // The first one fills caches and lets ART compile. It's logged as round 0 and left out of comparisons.
                for (round in 0..rounds) {
                    frames.reset()
                    val at = SystemClock.elapsedRealtime()
                    val more = work()
                    val took = (SystemClock.elapsedRealtime() - at) / 1000.0
                    delay(300)
                    cost("$name round=$round ${frames.report(took)} $more ${condition()}")
                }
                cost("memory after $name: ${memory()}")
            }

            journey("list") { fling(4, down = false); fling(4, down = true); "" }
            journey("open") {
                val waits = list.take(8).map { at -> open(at).also { delay(500); back() } }
                "first text ${waits.spread()}"
            }
            journey("sessions") {
                open(list[0])
                val waits = list.drop(1).map { at -> open(at) { c.switchTo(at.second, at.first) }.also { delay(350) } }
                val held = memory()
                back()
                "next session ${waits.spread()} held $held"
            }
            journey("overview") {
                withContext(Dispatchers.Main) { c.push(Screen.Overview(hub.host.id, list[0].first)) }
                delay(1_000)
                repeat(8) { swipe(0.85f, 0.45f, 0.15f, 0.45f, 120); delay(600) }
                back()
                ""
            }
            journey("history") {
                open(long); delay(800); frames.reset()
                fling(8, down = true); fling(8, down = false)
                ""
            }
            back()
            journey("busy") {
                open(busy); delay(500)
                // A full screen of changing colors about 30 times a second, as from an agent or a monitor.
                run("clear; for n in $(seq 240); do printf '\\033[H'; for y in $(seq 30); do printf '\\033[4%dm\\033[3%dm row %3d of frame %4d %s\\033[0m\\n' $(((n + y) % 8)) $(((n + y + 4) % 8)) \$y \$n 'some text here'; done; sleep 0.03; done", busy)
                delay(500); frames.reset(); delay(6_000)
                val seen = frames.report(6.0)
                delay(5_000)
                "during the output: $seen"
            }
            journey("flood") {
                frames.reset()
                run("timeout 5 awk 'BEGIN{for(;;){n++;printf \"\\033[3%dmflood %d and the rest of a line of output\\033[0m\\n\",n%8,n}}'", busy)
                delay(4_500)
                val seen = frames.report(4.5)
                delay(2_500)
                "during the output: $seen"
            }
            back()
            journey("keyboard") {
                open(typing); delay(600); frames.reset()
                repeat(4) {
                    for (up in listOf(true, false)) {
                        withContext(Dispatchers.Main) { terminal(typing.second)!!.run { if (up) showKeyboard() else hideKeyboard() } }
                        delay(900)
                        assertTrue("The keyboard didn't ${if (up) "open" else "close"}", withContext(Dispatchers.Main) { keyboard() > 0 } == up)
                    }
                }
                ""
            }
            journey("typing") {
                open(typing); delay(500)
                withContext(Dispatchers.Main) { terminal(typing.second)!!.showKeyboard() }
                run("\u0015clear", typing); delay(1_200); frames.reset()
                val waits = echoes(typing.second, 40)
                withContext(Dispatchers.Main) { terminal(typing.second)!!.hideKeyboard() }
                delay(500)
                "echo ${waits.spread()} p95=${waits.sorted()[(waits.size * 95) / 100].round()}"
            }
            back()
            if ("all" in chosen || "images" in chosen) {
                // Eight pictures of 1024 x 480, each between ten lines of text.
                run(
                    "LC_ALL=C awk 'BEGIN{A=\"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/\";x=1;for(p=0;p<16;p++){s=\"\";for(i=0;i<4096;i++){x=x*16807%2147483647;s=s substr(A,int(x/65536)%64+1,1)};c[p]=s};" +
                        "for(n=1;n<=8;n++){for(j=0;j<480;j++)printf \"\\033_G%sm=%d;%s\\033\\\\\",j?\"\":\"a=T,q=2,f=24,s=1024,v=480,c=40,r=10,i=\" n \",\",j<479,c[(n*7+j)%16];for(j=0;j<10;j++)printf \"\\npicture %d\",n}}'",
                    images,
                )
                delay(6_000)
            }
            journey("images") {
                val first = open(images); delay(1_500); frames.reset()
                fling(6, down = true); fling(6, down = false)
                back()
                "first text ${first.round()}ms"
            }
            delay(13_000)
            cost("memory at the end: ${memory()}")
        }
    }
    /**
     * What each part of the way from a key to its echo takes. A relay on the device adds the network's round trip, so
     * that the rest is what the app and the device add. See docs/testing.md.
     */
    @Test fun typing() = runBlocking {
        val chosen = arguments.getString("typing").orEmpty().split(',')
        assumeTrue("Pass -e typing all", chosen != listOf(""))
        val count = arguments.getString("keys")?.toInt() ?: 100
        // A round trip, or one with up to that much more after a ~.
        val trips = (arguments.getString("trips") ?: "0,80,250,80~60").split(',')
        val outputs = (arguments.getString("output") ?: "rest,busy").split(',')
        val net = java.net.URI(server).let { BadNetwork(it.host, it.port) }
        val thread = HandlerThread("typing").apply { start() }
        // One screen for all of it: Android's keyboard is open, and the bar has an arrow that repeats.
        try {
            onDesk(net.url, { it.copy(barKeys = listOf("down", "up", "esc"), incognito = true) }) { compare(net, Handler(thread.looper), chosen, trips, outputs, count) }
        } finally {
            net.close()
            thread.quitSafely()
        }
    }

    /** Presses keys at uneven times, so that they fall anywhere between two frames, and remembers which and when. */
    private class Presses(val probe: TypingProbe) {
        private val random = Random(40)
        val keys = ArrayList<ByteArray>()
        val events = ArrayList<Long>()

        /** How long each step took that never left the phone. */
        val local = ArrayList<Double>()

        suspend fun press(bytes: ByteArray, f: () -> Unit) {
            delay(random.nextLong(110, 190))
            keys += bytes
            events += System.nanoTime()
            f()
        }
    }

    private suspend fun Desk.compare(net: BadNetwork, clock: Handler, chosen: List<String>, trips: List<String>, outputs: List<String>, count: Int) {
        val at = make("typing", "PS1='$ '; clear")
        open(at)
        delay(1_500)
        suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }
        suspend fun view() = ui { terminal(at.second)!! }
        ui { terminal(at.second)!!.showKeyboard() }
        delay(1_500)
        val ime = ui { keyboard() }
        assertTrue("Android's keyboard didn't open", ime > 0)
        val physical = InputDevice.getDeviceIds().firstOrNull { InputDevice.getDevice(it)?.isVirtual == false } ?: 0
        val arrow = "\u001b[B".toByteArray()

        /** Runs the program, lets [type] press the keys and logs what each part took. */
        suspend fun measure(name: String, output: String, log: Boolean = true, type: suspend Presses.() -> Unit) {
            val view = view()
            val probe = ui { TypingProbe(view, activity.window, net, clock).also { it.start() } }
            val done = Presses(probe)
            try {
                run(EchoProgram.line(output), at)
                withTimeout(15_000) { while (ui { probe.answer() } != 0 to 0L) delay(50) }
                delay(400)
                frames.reset()
                val began = SystemClock.elapsedRealtime()
                done.type()
                val size = done.keys.sumOf { it.size }
                withTimeoutOrNull(20_000) { while ((ui { probe.answer() }?.first ?: 0) < size) delay(50) }
                val seconds = (SystemClock.elapsedRealtime() - began) / 1000.0
                delay(400)
                val more = if (done.local.isEmpty()) "" else " composing=${done.local.at(0.5)}/${done.local.at(0.95)}"
                if (log) cost("typing $name $output ${ui { probe.report(done.keys, done.events) }}$more ${frames.report(seconds)} ${condition()}")
            } finally {
                ui { probe.stop() }
                run(EchoProgram.END, at)
                delay(500 + net.delayMs * 2)
            }
        }

        val letters = "abcdefghijklmnopqrstuvwxyz"
        /** Types as Android's keyboard does. That one is open as well, and would finish the words of another if they shared a connection. */
        suspend fun asKeyboard(type: suspend (InputConnection) -> Unit) {
            type(ui { terminal(at.second)!!.onCreateInputConnection(EditorInfo())!! })
            ui { context.getSystemService(InputMethodManager::class.java).restartInput(terminal(at.second)!!) }
            delay(500)
        }
        fun touch(action: Int, x: Float, y: Float, down: Long) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            assertTrue("The system refused a touch", instrumentation.uiAutomation.injectInputEvent(e, false))
            e.recycle()
        }
        fun find(n: AccessibilityNodeInfo?, name: String): AccessibilityNodeInfo? =
            if (n == null || n.isVisibleToUser && n.contentDescription?.toString() == name) n else (0 until n.childCount).firstNotNullOfOrNull { find(n.getChild(it), name) }

        suspend fun corrections(on: Boolean) {
            store.updateSettings { it.copy(autocorrect = on) }
            // Android's keyboard starts over.
            delay(1_200)
        }

        suspend fun ways(output: String, trip: String) {
            suspend fun way(name: String, type: suspend Presses.() -> Unit) {
                if ("all" in chosen || name in chosen) measure("$name trip=$trip", output, type = type)
            }

            way("keyboard") {
                asKeyboard { to -> repeat(count) { i -> letters[i % 26].toString().let { press(it.toByteArray()) { instrumentation.runOnMainSync { to.commitText(it, 1) } } } } }
            }
            // A character that takes two steps. The first one stays on the phone.
            way("composed") {
                val steps = ArrayList<Long>()
                asKeyboard { to ->
                    repeat(count) { i ->
                        val (first, then) = if (i % 2 == 0) "a" to "ã" else "ni" to "你"
                        delay(100)
                        ui { steps += System.nanoTime(); to.setComposingText(first, 1) }
                        press(then.toByteArray()) { instrumentation.runOnMainSync { to.commitText(then, 1) } }
                    }
                }
                ui { steps.mapNotNullTo(local) { s -> probe.frameAfter(s)?.let { (it - s) / 1e6 } } }
            }
            way("hardware") {
                repeat(count) { i ->
                    press(byteArrayOf(letters[i % 26].code.toByte())) {
                        val now = SystemClock.uptimeMillis()
                        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                            val e = KeyEvent(now, now, action, KeyEvent.KEYCODE_A + i % 26, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
                            assertTrue("The system refused a key", instrumentation.uiAutomation.injectInputEvent(e, false))
                        }
                    }
                }
            }
            if (listOf("all", "bar", "held-bar").any { it in chosen }) {
                val key = Rect()
                // Android needs a moment before it describes the window for the first time.
                withTimeout(10_000) { while (find(instrumentation.uiAutomation.rootInActiveWindow, "Down")?.getBoundsInScreen(key) == null) delay(200) }
                val (x, y) = key.exactCenterX() to key.exactCenterY()
                way("bar") {
                    repeat(count) {
                        val down = SystemClock.uptimeMillis()
                        touch(MotionEvent.ACTION_DOWN, x, y, down)
                        // The bar sends when the finger leaves.
                        press(arrow) { touch(MotionEvent.ACTION_UP, x, y, down) }
                    }
                }
                way("held-bar") {
                    repeat(2) {
                        val down = SystemClock.uptimeMillis()
                        touch(MotionEvent.ACTION_DOWN, x, y, down)
                        delay(360L + 50 * count / 2)
                        touch(MotionEvent.ACTION_UP, x, y, down)
                        delay(300)
                    }
                    repeat(probe.sentKeys) { keys += arrow }
                }
            }
            // The app repeats keys itself, and only for a keyboard that isn't made up.
            way("held-key") {
                val view = view()
                suspend fun hold(action: Int) = ui { val now = SystemClock.uptimeMillis(); view.dispatchKeyEvent(KeyEvent(now, now, action, KeyEvent.KEYCODE_DPAD_DOWN, 0, 0, physical, 0)) }
                hold(KeyEvent.ACTION_DOWN)
                delay(400L + 40 * count)
                hold(KeyEvent.ACTION_UP)
                delay(300)
                repeat(probe.sentKeys) { keys += arrow }
            }
            // Touches on the middle of the letters of Android's keyboard. Whatever it types is the right answer.
            for (corrects in listOf(false, true)) way(if (corrects) "ime-word" else "ime") {
                corrections(corrects)
                val (x, y) = activity.window.decorView.run { width * 0.5f to height - ime * 0.55f }
                repeat(count) {
                    val down = SystemClock.uptimeMillis()
                    touch(MotionEvent.ACTION_DOWN, x, y, down)
                    press(ByteArray(0)) { touch(MotionEvent.ACTION_UP, x, y, down) }
                }
                delay(500 + net.delayMs * 2 + net.jitterMs)
                // A word that the keyboard still works on stays on the phone, so this goes from the finger to the letter in the view.
                val direct = probe.sentKeys
                ui {
                    val steps = probe.composedAt
                    if (direct < count) events.mapNotNullTo(local) { e -> steps.firstOrNull { it > e }?.let(probe::frameAfter)?.let { (it - e) / 1e6 } }
                    terminal(at.second)!!.commitTyping()
                }
                delay(500 + net.delayMs * 2 + net.jitterMs)
                val (size, sum) = ui { probe.answer() }!!
                val letter = letters.map { it.toString() }.firstOrNull { EchoProgram.answer(it.repeat(size).toByteArray()).second == sum }
                keys.clear()
                if (direct < count) events.clear()
                if (size == count && letter != null) if (direct == count) repeat(count) { keys += letter.toByteArray() } else keys += letter.repeat(count).toByteArray()
                corrections(true)
            }
        }

        measure("warm-up", "busy", log = false) { asKeyboard { to -> repeat(30) { press("x".toByteArray()) { instrumentation.runOnMainSync { to.commitText("x", 1) } } } } }
        for (trip in trips) {
            net.delayMs = trip.substringBefore('~').toLong() / 2
            net.jitterMs = trip.substringAfter('~', "0").toLong()
            delay(300)
            for (output in outputs) ways(output, trip)
        }
    }
}
