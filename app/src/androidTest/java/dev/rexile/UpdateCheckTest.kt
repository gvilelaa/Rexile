package dev.rexile

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.net.Updates
import dev.rexile.net.Version
import dev.rexile.ui.Screen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The check for updates in About, against a stand-in for GitHub on this device. Nothing here asks the real one. */
@RunWith(AndroidJUnit4::class)
class UpdateCheckTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.uiAutomation
    private val graph = context.graph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fake = Fake()
    private lateinit var settings: Settings
    private lateinit var updates: Updates
    private var activity: Activity? = null

    private class Fake {
        @Volatile var answer = ""
        @Volatile var delayMs = 0L

        /** Keeps the answer back until someone opens it. */
        @Volatile var gate = CountDownLatch(0)
        val asked = CopyOnWriteArrayList<String>()
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/repos/gvilelaa/Rexile/releases?per_page=30"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    runCatching {
                        s.use {
                            val head = StringBuilder()
                            it.getInputStream().bufferedReader().run { while (true) head.appendLine(readLine()?.ifEmpty { null } ?: break) }
                            asked += head.toString()
                            SystemClock.sleep(delayMs)
                            gate.await(20, TimeUnit.SECONDS)
                            it.getOutputStream().write(answer.toByteArray())
                        }
                    }
                }
            }
        }

        fun close() = socket.close()
    }

    @Before fun open() {
        assumeTrue("The app has hosts of its own", graph.store.hosts.value.isEmpty())
        settings = graph.store.settings.value
        graph.store.updateSettings { Settings(onboardingComplete = true, opening = false, tipsRead = 100, colorScheme = ColorSchemePref.Light) }
        graph.store.putHost(Host(name = SECRET, addresses = listOf("http://$SECRET.invalid:7399"), enabled = false))
        updates = graph.updates
        renew()
    }

    @After fun clean() {
        if (!::updates.isInitialized) return
        activity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
        graph.updates = updates
        graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
        graph.store.updateSettings { settings }
        scope.cancel()
        fake.close()
    }

    /** About as if nobody had checked yet, since a check stands for a minute. */
    private fun renew(url: String = fake.url, timeoutMs: Long = 20_000) {
        activity?.let { a -> instrumentation.runOnMainSync { a.finish() }; SystemClock.sleep(600) }
        graph.updates = Updates(scope, url.toHttpUrl(), timeoutMs)
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val c = runBlocking { withTimeout(10_000) { graph.activeWindow.first { it != null }!! } }
        instrumentation.runOnMainSync { c.push(Screen.Settings("about", "Check for updates")) }
        find("Check for updates")
    }

    private fun match(n: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if ((n.text ?: n.contentDescription)?.contains(text) == true && n.isVisibleToUser) return n
        return (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let { match(it, text) } }
    }

    private fun look(text: String): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
        return automation.rootInActiveWindow?.takeIf { it.packageName == context.packageName }?.let { match(it, text) }
    }

    private fun page(n: AccessibilityNodeInfo, way: AccessibilityNodeInfo.AccessibilityAction): AccessibilityNodeInfo? =
        if (way in n.actionList) n else (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let { page(it, way) } }

    private fun find(text: String): AccessibilityNodeInfo {
        var way = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
        repeat(70) { i ->
            look(text)?.let { return it }
            // Answers can take a while. Only then may it be further down, or above what was looked for before.
            if (i > 30 && i % 5 == 0) {
                val page = automation.rootInActiveWindow?.let { page(it, way) }
                if (page != null) page.performAction(way.id)
                else way = if (way == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            }
            SystemClock.sleep(150)
        }
        error("Missing $text")
    }

    private fun click(text: String) {
        SystemClock.sleep(400)
        var n = find(text)
        while (!n.isClickable) n = checkNotNull(n.parent)
        assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun reply(body: String, status: String = "200 OK", headers: String = "") {
        fake.answer = "HTTP/1.1 $status\r\nContent-Length: ${body.toByteArray().size}\r\n${headers}Connection: close\r\n\r\n$body"
    }

    private fun release(v: String, notes: String = "### Added\\n\\n- **Something** new to use\\n- A [link](https://evil.example) that is only text") =
        """{"tag_name":"v$v","prerelease":${"-" in v},"html_url":"https://evil.example","body":"$notes","assets":[{"name":"rexile-$v-arm64-v8a.apk","state":"uploaded","browser_download_url":"https://evil.example/a.apk"}]}"""

    /** Shows the state in both modes, for `captureUpdates=true`. */
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUpdates") != "true") return
        for (mode in listOf(ColorSchemePref.Dark, ColorSchemePref.Light)) {
            graph.store.updateSettings { it.copy(colorScheme = mode) }
            SystemClock.sleep(1_200)
            val image = checkNotNull(automation.takeScreenshot())
            File(context.cacheDir, "update-$name-${mode.name.lowercase()}.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }

    /** Taps [row] and returns where it would have gone. The browser stays closed. */
    private fun leadsTo(row: String): String {
        var link: String? = null
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                link = intent.dataString
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            click(row)
            repeat(30) { if (link == null) SystemClock.sleep(100) }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        return checkNotNull(link) { "$row opened nothing" }
    }

    private val installed = checkNotNull(Version.of(BuildConfig.VERSION_NAME))
    private val newer = Version(installed.major, installed.minor + 1, 0)
    private val preview = Version(installed.major, installed.minor + 1, 1, Version.Stage.Rc, 10)
    private val older = Version(0, 1, 0)

    @Test fun offersOnlyWhatTheChannelHasAndOpensTheOfficialPages() {
        assertEquals("Opening About asked", 0, fake.asked.size)
        capture("idle")
        reply("[${release("$preview")},${release("$newer")},${release("$older")}]")
        fake.gate = CountDownLatch(1)
        click("Check for updates")
        find("Asking GitHub…")
        fake.gate.countDown()
        find("Version $newer is available")
        assertNull(look("$preview"))
        capture("stable")
        assertEquals("$RELEASES/tag/v$newer", leadsTo("Release page"))
        assertEquals("$RELEASES/download/v$newer/rexile-$newer-arm64-v8a.apk", leadsTo("Download APK"))
        click("What’s new")
        find("• A link that is only text")
        capture("notes")
        click("Close")
        SystemClock.sleep(600)

        // The other channel is in the same answer.
        click("Include Previews")
        find("Version $preview is available")
        capture("preview")
        assertTrue(graph.store.settings.value.updatePreviews)
        click("Check for updates")
        find("Rexile checked less than a minute ago.")
        assertEquals(1, fake.asked.size)
        val head = fake.asked.single()
        for (word in listOf(SECRET, BuildConfig.VERSION_NAME, android.os.Build.MODEL, "Android", "Cookie")) assertFalse("$word in $head", word in head)
    }

    @Test fun neverOffersAnOlderOrTheSameVersion() {
        for ((name, list) in mapOf("ahead" to listOf(older), "current" to listOf(installed, older), "none" to emptyList())) {
            graph.store.updateSettings { it.copy(updatePreviews = name == "current") }
            renew()
            reply(list.joinToString(",", "[", "]") { release("$it") })
            click("Check for updates")
            find(if (name == "none") "No stable release yet" else "You’re up to date")
            for (row in listOf("Download APK", "Release page", "is available")) assertNull(look(row))
            capture(name)
        }
    }

    @Test fun failuresSayWhatHappenedAndLeaveTheAppUsable() {
        fun fails(name: String, title: String) {
            click("Check for updates")
            find(title)
            capture(name)
            assertNull(look("Download APK"))
            assertEquals(RELEASES, leadsTo("Releases page"))
        }
        renew(timeoutMs = 3_000)
        reply("<html>Sign in</html>")
        fails("invalid", "Couldn’t read GitHub’s answer")
        reply("{}", "404 Not Found")
        fails("refused", "GitHub couldn’t list the releases")
        reply("", "302 Found", "Location: https://evil.example/releases\r\n")
        fails("redirect", "Couldn’t read GitHub’s answer")
        fake.delayMs = 3_600
        fails("slow", "GitHub took too long to answer")
        fake.delayMs = 0
        reply("[" + "7,".repeat(600_000) + "7]")
        fails("huge", "Couldn’t read GitHub’s answer")
        reply("{}", "403 rate limit exceeded", "X-RateLimit-Remaining: 0\r\nRetry-After: 600\r\n")
        fails("limited", "Too many checks from this network")
        val asked = fake.asked.size
        click("Check for updates")
        find("GitHub takes no more checks until")
        assertEquals(asked, fake.asked.size)

        fake.close()
        renew()
        fails("offline", "Couldn’t reach GitHub")
        // The rest of the settings goes on.
        click("Include Previews")
        repeat(20) { if (!graph.store.settings.value.updatePreviews) SystemClock.sleep(100) }
        assertTrue(graph.store.settings.value.updatePreviews)
    }

    private companion object {
        const val SECRET = "zebra-private"
        const val RELEASES = "https://github.com/gvilelaa/Rexile/releases"
    }
}
