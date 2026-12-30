package dev.rexile

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.unit.Density
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ActivityState
import dev.rexile.core.LinkState
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.TerminalView
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Whether an agent's question can be answered with real touches on a small screen with large text, with and without the
 * keyboard. The text size and a width of 320 dp are given to this window only. The device's settings stay as they are.
 */
@RunWith(AndroidJUnit4::class)
class LargeTextTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext
    private val store = context.graph.store
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private lateinit var activity: MainActivity
    private val ownDpi = context.resources.configuration.densityDpi
    private val ownText = context.resources.configuration.fontScale

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    private suspend fun keyboard() = ui { ViewCompat.getRootWindowInsets(activity.window.decorView)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom }

    /** Tells the views of this window about other settings, as Android does when someone changes them. */
    private suspend fun scale(text: Float, width: Int?) = ui {
        val c = Configuration(activity.resources.configuration)
        val d = activity.window.decorView
        c.fontScale = text
        c.densityDpi = if (width != null) minOf(d.width, d.height) * 160 / width else ownDpi
        c.screenWidthDp = d.width * 160 / c.densityDpi
        c.screenHeightDp = d.height * 160 / c.densityDpi
        // Compose reads the resources again after a layout on Android 12L and 13, so they have to agree. Both are this window's own.
        @Suppress("DEPRECATION") activity.resources.updateConfiguration(c, null)
        activity.window.decorView.dispatchConfigurationChanged(c)
    }

    private suspend fun textScale() = ui {
        fun find(v: View): View? = if (v.javaClass.simpleName == "AndroidComposeView") v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        find(activity.window.decorView)!!.let { it.javaClass.getMethod("getDensity").invoke(it) as Density }.fontScale
    }

    private suspend fun bounds(match: (AccessibilityNodeInfo) -> Boolean): Rect? {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = when {
            n == null -> null
            n.isVisibleToUser && match(n) -> n
            else -> (0 until n.childCount).firstNotNullOfOrNull { find(n.getChild(it)) }
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
        var n = find(automation.rootInActiveWindow?.takeIf { it.packageName == context.packageName }) ?: return null
        while (!n.isClickable) n = n.parent ?: return null
        return Rect().also(n::getBoundsInScreen)
    }

    /** What Android leaves for touches: the window without the keyboard and the navigation bar, which can be at a side. */
    private suspend fun free() = ui {
        val d = activity.window.decorView
        val taken = ViewCompat.getRootWindowInsets(d)!!.getInsets(WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.navigationBars())
        Rect(taken.left, 0, d.width - taken.right, d.height - taken.bottom)
    }

    /** The part of a node that a finger can reach. */
    private suspend fun reachable(match: (AccessibilityNodeInfo) -> Boolean): Rect? = free().let { free -> bounds(match)?.takeIf { it.intersect(free) && it.height() > 0 } }

    private suspend fun await(ms: Long = 5_000, match: (AccessibilityNodeInfo) -> Boolean): Rect? = withTimeoutOrNull(ms) {
        var at = reachable(match)
        while (at == null) { delay(100); at = reachable(match) }
        // It may still be on its way in.
        delay(500)
        reachable(match)
    }

    private fun tap(at: Rect) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.exactCenterX(), at.exactCenterY(), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(e, true))
            e.recycle()
            SystemClock.sleep(60)
        }
    }

    private suspend fun capture(name: String) {
        if (arguments.getString("captureLarge") != "true") return
        val image = ui { activity.window.decorView.run { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) } }
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        android.view.PixelCopy.request(activity.window, image, { done.complete(Unit) }, android.os.Handler(android.os.Looper.getMainLooper()))
        done.await()
        File(context.getExternalFilesDir("large"), "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private fun terminal(v: View, block: String): TerminalView? = if (v is TerminalView) v.takeIf { it.session()?.blockId == block }
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { terminal(g.getChildAt(it), block) } }

    @Test fun questionsCanBeAnswered() = runBlocking {
        assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
        val before = store.settings.value
        store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = before.defaults, manualKeyboard = true) }
        val host = Host(name = "Large text", addresses = listOf(server))
        store.putHost(host)
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val failures = ArrayList<String>()
        try {
            val c = context.graph.activeWindow.first { it != null }!!
            val hub = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
            withTimeout(10_000) { hub.state.first { it.link == LinkState.Online } }
            val (sid, bid) = hub.newSession("Large text")
            suspend fun screen() = hub.previewEnd(sid, bid, 9_000, "text").orEmpty()
            try {
                withTimeout(8_000) { hub.state.first { it.findBlock(bid) != null } }
                ui { c.open(hub, sid, bid) }
                delay(1_500)
                // The second answer is long, as when an agent offers to remember it.
                val script = """
                    i=0
                    while :; do
                    i=${'$'}((i+1))
                    printf '\033[2J\033[H'
                    cat <<'X'

                    ${"─".repeat(30)}
                     Bash command

                       npm test

                     Do you want to proceed?
                     ❯ 1. Yes
                       2. Yes, and don't ask again for npm test commands in this folder
                       3. No, and tell Claude what to do differently
                    X
                    printf '\033]7501;state=blocked:app=claude:kind=permission\033\\'
                    read -rsn1 k
                    printf '\033]7501;state=working:app=claude\033\\'
                    printf "\033[2J\033[HGOT-${'$'}i-${'$'}k\n"
                    sleep 2
                    done
                """.trimIndent()
                hub.terminal(sid, bid, "write") {
                    put("data", JsonPrimitive("exec -a claude bash <(echo ${Base64.encodeToString(script.toByteArray(), Base64.NO_WRAP)} | base64 -d)\r"))
                }
                var asked = 0
                for (land in listOf(false, true)) {
                    ui { activity.requestedOrientation = if (land) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                    delay(2_000)
                    for ((text, width) in listOf(1f to null, 1.35f to null, 1.35f to 320, 2f to 320)) for (open in listOf(false, true)) {
                        val name = "${if (land) "side" else "upright"}-${(text * 100).roundToInt()}-${width ?: "own"}-${if (open) "keyboard" else "bare"}"
                        scale(text, width)
                        withTimeout(10_000) { hub.state.first { it.blocks[bid]?.status?.state == ActivityState.Blocked } }
                        asked++
                        ui { terminal(activity.window.decorView, bid)!!.run { if (open) showKeyboard() else hideKeyboard() } }
                        val up = withTimeoutOrNull(4_000) { while ((keyboard() > 0) != open) delay(50); true } == true
                        delay(1_200)
                        assertEquals("The text size of $name", text, textScale())
                        capture(name)
                        for (control in listOf("More actions", if (up && open) "Hide keyboard" else "Show keyboard")) {
                            val at = bounds { it.contentDescription?.toString() == control } ?: continue
                            if (!free().contains(at)) failures += "$name: $control at $at is outside ${free()}"
                        }
                        val density = activity.resources.configuration.densityDpi / 160f
                        fun Rect.dp() = "${(width() / density).roundToInt()}x${(height() / density).roundToInt()}@${(top / density).roundToInt()}"
                        val yes = { n: AccessibilityNodeInfo -> n.text?.toString() == "Yes" }
                        val last = reachable { it.text?.startsWith("No, and tell") == true }
                        // In a low window with the keyboard open the question folds to a line, which makes room for the answers.
                        var folded = false
                        if (reachable(yes) == null) reachable { it.text?.toString() == "3 answers" || it.contentDescription?.toString() == "Waiting on you" }?.let { folded = true; tap(it) }
                        val at = await(match = yes)
                        val height = ui { terminal(activity.window.decorView, bid)!!.height / density }.roundToInt()
                        if (at != null) tap(at)
                        val answered = withTimeoutOrNull(4_000) { while ("GOT-$asked-1" !in screen()) delay(100); true } == true
                        val line = "$name keyboard=${if (up) keyboard() else "wrong"} terminal=${height}dp yes=${at?.dp()} last=${last?.dp()} folded=$folded answered=$answered"
                        Log.i("COST", "question $line")
                        if (!answered) {
                            failures += line
                            // Go on to the next one.
                            hub.terminal(sid, bid, "write") { put("data", JsonPrimitive("1")) }
                        }
                        withTimeout(6_000) { while ("GOT-$asked-" !in screen()) delay(100) }
                    }
                }
            } finally {
                hub.closeSession(sid)
            }
        } finally {
            scale(ownText, null)
            ui { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED; activity.finish() }
            store.removeHost(host.id)
            store.updateSettings { before }
            delay(400)
        }
        assertTrue("Out of reach: ${failures.joinToString("; ")}", failures.isEmpty())
    }
}
