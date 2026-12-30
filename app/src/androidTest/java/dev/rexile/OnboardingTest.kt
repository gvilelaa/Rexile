package dev.rexile

import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.data.Settings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class OnboardingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.uiAutomation

    private val labels = mutableSetOf<String>()

    private fun match(node: AccessibilityNodeInfo, text: String, exact: Boolean): AccessibilityNodeInfo? {
        val said = node.text ?: node.contentDescription
        said?.let { labels.add("$it ${node.isVisibleToUser}") }
        if ((if (exact) said?.toString() == text else said?.contains(text) == true) && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            match(child, text, exact)?.let { return it }
        }
        return null
    }

    private fun find(text: String): AccessibilityNodeInfo {
        labels.clear()
        val until = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < until) {
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            val root = automation.rootInActiveWindow
            if (root?.packageName == context.packageName) {
                (match(root, text, exact = true) ?: match(root, text, exact = false))?.let { return it }
            }
            SystemClock.sleep(100)
        }
        error("Missing $text in $labels")
    }

    private fun waitUntilGone(text: String) {
        val until = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < until) {
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            val root = automation.rootInActiveWindow
            if (root?.packageName == context.packageName && match(root, text, exact = true) == null) return
            SystemClock.sleep(100)
        }
        error("$text is still there")
    }

    /** Scroll only the page or carousel that can reveal [text]. */
    private fun scrollTo(text: String, direction: AccessibilityNodeInfo.AccessibilityAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN): Unit = repeat(6) {
        SystemClock.sleep(400)
        if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
        val root = automation.rootInActiveWindow ?: return@repeat
        if (match(root, text, exact = true) != null) return
        fun page(n: AccessibilityNodeInfo): AccessibilityNodeInfo? = if (direction in n.actionList) n else
            (0 until n.childCount).firstNotNullOfOrNull { n.getChild(it)?.let(::page) }
        page(root)?.performAction(direction.id)
    }

    private fun click(text: String) {
        SystemClock.sleep(400)
        var node = find(text)
        while (!node.isClickable) {
            // What's already chosen can't be clicked, such as the colors that came with the server's theme.
            if (node.isSelected || node.isChecked) return
            node = checkNotNull(node.parent)
        }
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    /**
     * Waits for the header of a terminal in half a screen. Android opens the keyboard with a new window. In the bottom half
     * it leaves no room for the header until it's closed. In the top half it covers nothing, so the header stays and the
     * key bar doesn't know that the keyboard is up.
     */
    private fun findHeader() {
        labels.clear()
        val until = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < until) {
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            val root = automation.rootInActiveWindow?.takeIf { it.packageName == context.packageName }
            if (root != null && match(root, "More actions", exact = true) != null) return
            val hide = root?.let { match(it, "Hide keyboard", exact = true) }
            generateSequence(hide) { it.parent }.firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            SystemClock.sleep(100)
        }
        error("Missing the header in $labels")
    }

    private fun launch() = instrumentation.startActivitySync(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    private fun captureWorkspace(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureWorkspace") != "true") return
        SystemClock.sleep(600)
        val image = checkNotNull(automation.takeScreenshot())
        File(context.cacheDir, "workspace-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private fun capture(activity: android.app.Activity, name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureWelcome") != "true") return
        SystemClock.sleep(600)
        val latch = CountDownLatch(1)
        val view = activity.window.decorView
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            PixelCopy.request(activity.window, image, {
                if (it == PixelCopy.SUCCESS) latch.countDown()
            }, Handler(Looper.getMainLooper()))
        }
        assertTrue(latch.await(3, TimeUnit.SECONDS))
        File(context.cacheDir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private val store = context.graph.store
    private val server = InstrumentationRegistry.getArguments().getString("rexServer") ?: "http://10.0.2.2:7399"

    /** Runs [test] in an app that looks new, and puts everything back after it. Never on an app with hosts of its own. */
    private fun fresh(settings: Settings = Settings(defaults = 3), test: () -> Unit) {
        assumeTrue(store.hosts.value.isEmpty())
        val original = store.settings.value
        store.updateSettings { settings }
        try {
            test()
        } finally {
            opened?.let { a -> instrumentation.runOnMainSync { a.finish() } }
            store.hosts.value.forEach { store.removeHost(it.id) }
            store.updateSettings { original }
            SystemClock.sleep(400)
        }
    }

    private var opened: android.app.Activity? = null

    private fun open() {
        opened = launch()
    }

    private fun reopen() {
        instrumentation.runOnMainSync { opened?.finish() }
        SystemClock.sleep(600)
        open()
    }

    /** The field with the keyboard. The system's own search for it doesn't see into Compose. */
    private fun typing(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        if (node.isEditable && node.isFocused) node else (0 until node.childCount).firstNotNullOfOrNull { i -> node.getChild(i)?.let(::typing) }

    private fun type(text: String) {
        val until = SystemClock.uptimeMillis() + 4_000
        var field: AccessibilityNodeInfo? = null
        while (field == null && SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(150)
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            field = automation.rootInActiveWindow?.let(::typing)
        }
        val args = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        assertTrue(checkNotNull(field) { "No field has the keyboard" }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
    }

    /** The name of a field is on the first thing in it. */
    private fun field(node: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? =
        if (node.isEditable && node.isVisibleToUser && (0 until node.childCount).any { node.getChild(it)?.contentDescription?.toString() == label }) node
        else (0 until node.childCount).firstNotNullOfOrNull { i -> node.getChild(i)?.let { field(it, label) } }

    /** Types into the field called [label], further down the page if need be. */
    private fun fill(label: String, text: String) {
        repeat(8) {
            SystemClock.sleep(400)
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            val root = automation.rootInActiveWindow ?: return@repeat
            val field = field(root, label)
            if (field != null) {
                assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return type(text)
            }
            fun page(n: AccessibilityNodeInfo): AccessibilityNodeInfo? = if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN in n.actionList) n else
                (0 until n.childCount).firstNotNullOfOrNull { n.getChild(it)?.let(::page) }
            page(root)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id)
        }
        error("No field $label")
    }

    /** Opens nothing. */
    private fun throwawayKey() = java.io.ByteArrayOutputStream().also {
        com.jcraft.jsch.KeyPair.genKeyPair(com.jcraft.jsch.JSch(), com.jcraft.jsch.KeyPair.ECDSA, 256).writePrivateKey(it)
    }.toString()

    @Test fun eachHostKeepsItsOwnSshKeys() = fresh(Settings(onboardingComplete = true, opening = false, tipsRead = 100)) {
        store.readKeys()
        assumeTrue(store.sshKeys.value.isEmpty())
        try {
            val home = store.importKey("Home desk", throwawayKey(), "")
            val (studio, server) = listOf("Studio", "Server").map { name ->
                dev.rexile.data.Host(name = name, addresses = listOf("ssh://you@${name.lowercase()}.example"), enabled = false, ssh = dev.rexile.data.SshOptions().signingWith(listOf(home.id)))
            }
            store.putHost(studio)
            store.putHost(server)
            fun keysOf(host: dev.rexile.data.Host) = store.hosts.value.single { it.id == host.id }.ssh.identities
            open()
            val window = runBlocking { withTimeout(8_000) { context.graph.activeWindow.first { it != null }!! } }
            instrumentation.runOnMainSync { window.push(dev.rexile.ui.Screen.HostEditor(server.id)) }
            find("Addresses")
            scrollTo("SSH keys and trusted servers")
            click("SSH keys and trusted servers")
            find("This device’s key")
            fill("Private key", throwawayKey())
            fill("Name", "Work")
            scrollTo("Import")
            click("Import")
            runBlocking { withTimeout(8_000) { store.sshKeys.first { it.size == 2 } } }
            val work = store.sshKeys.value.last()
            assertEquals("Work", work.label)
            scrollTo("Work", AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
            captureWorkspace("ssh-keys")
            // Back in the host, the key that was imported for it is already chosen. Nothing is saved yet.
            instrumentation.runOnMainSync { window.back() }
            find("Work")
            captureWorkspace("ssh-host")
            assertEquals(listOf(home.id), keysOf(server))
            // The page that's on its way out has the same name on it, and no switch.
            var switch: AccessibilityNodeInfo? = null
            val until = SystemClock.uptimeMillis() + 4_000
            while (switch == null && SystemClock.uptimeMillis() < until) {
                SystemClock.sleep(150)
                switch = generateSequence(find("Home desk")) { it.parent }.firstOrNull { it.isCheckable }
            }
            checkNotNull(switch) { "No switch for the key" }
            assertTrue("The key is off in $switch", switch.isChecked)
            assertTrue("The key can’t be switched in $switch", switch.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            click("Save")
            runBlocking { withTimeout(4_000) { store.hosts.flow.first { l -> l.single { it.id == server.id }.ssh.keys != server.ssh.keys } } }
            assertEquals(listOf(work.id), keysOf(server))
            assertEquals(listOf(home.id), keysOf(studio))
            // Removing it says who loses it, and nobody else does.
            instrumentation.runOnMainSync { window.push(dev.rexile.ui.Screen.Settings("ssh")) }
            find("This device’s key")
            scrollTo("Actions for Work")
            find("Used by Server")
            click("Actions for Work")
            click("Remove…")
            find("Server signs in with it")
            captureWorkspace("ssh-remove")
            click("Remove")
            runBlocking { withTimeout(4_000) { store.sshKeys.first { it.size == 1 } } }
            assertEquals(emptyList<String>(), keysOf(server))
            assertEquals(listOf(home.id), keysOf(studio))
        } finally {
            store.sshKeys.value.forEach { store.removeKey(it.id) }
        }
    }

    /** Needs scripts/test-ssh.sh, whose rex is told here to be stopped. */
    @Test fun asksBeforeStartingAStoppedServer() = fresh(Settings(onboardingComplete = true, opening = false, tipsRead = 100, deviceLabel = "test")) {
        val args = InstrumentationRegistry.getArguments()
        val login = args.getString("sshAddress")?.removePrefix("ssh://")?.substringBefore('/')
        assumeTrue("No made-up rex", args.getString("sshFake") != null && login != null)
        val pem = String(java.util.Base64.getDecoder().decode(args.getString("sshKey")))
        fun onServer(command: String) {
            val at = dev.rexile.net.Address.parseSsh("ssh://$login")
            val session = com.jcraft.jsch.JSch().apply { addIdentity("test", pem.encodeToByteArray(), null, null) }.getSession(at.user, at.host, at.port)
            session.setConfig("StrictHostKeyChecking", "no")
            session.connect(10_000)
            (session.openChannel("exec") as com.jcraft.jsch.ChannelExec).run {
                setCommand("sh -lc '$command'")
                val out = inputStream
                connect(10_000)
                out.readBytes()
            }
            session.disconnect()
        }
        store.readKeys()
        val key = store.importKey("Test", pem, "")
        onServer("rm -f \"\$HOME/run/server.sock\"; echo slow > \"\$HOME/mode\"")
        try {
            val studio = dev.rexile.data.Host(name = "Studio", addresses = listOf("ssh://$login"), ssh = dev.rexile.data.SshOptions().signingWith(listOf(key.id)))
            open()
            val window = runBlocking { withTimeout(8_000) { context.graph.activeWindow.first { it != null }!! } }
            store.putHost(studio)
            find("This is the first connection to this server")
            // The buttons don't take a tap right away.
            SystemClock.sleep(900)
            click("Trust")
            find("Start Rex on Studio?")
            captureWorkspace("start-question")
            click("Not now")
            find("Try again if you want Rexile to start it")
            // The button is busy until the app has tried a few times by itself, which doesn't bring the question back.
            val hub = checkNotNull(context.graph.hub(studio.id))
            runBlocking { withTimeout(20_000) { hub.state.first { it.link == dev.rexile.core.LinkState.Failed } } }
            captureWorkspace("start-refused")
            click("Try again")
            find("Start Rex on Studio?")
            click("Always start it on this host")
            SystemClock.sleep(900)
            captureWorkspace("start-always")
            click("Start")
            find("Starting Rex on Studio")
            captureWorkspace("start-waiting")
            runBlocking { withTimeout(20_000) { hub.state.first { it.link == dev.rexile.core.LinkState.Online } } }
            assertTrue(store.hosts.value.single().startServer)
            instrumentation.runOnMainSync { window.push(dev.rexile.ui.Screen.HostEditor(studio.id)) }
            find("Addresses")
            scrollTo("Start Rex if it’s stopped")
            val switch = generateSequence(find("Start Rex if it’s stopped")) { it.parent }.first { it.isCheckable }
            assertTrue(switch.isChecked)
            captureWorkspace("start-setting")
            assertTrue(switch.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            click("Save")
            runBlocking { withTimeout(4_000) { store.hosts.flow.first { l -> !l.single().startServer } } }
        } finally {
            // The host goes first, with the server that it trusts. Without its key it would connect again, and ask again.
            store.hosts.value.forEach { store.removeHost(it.id) }
            SystemClock.sleep(400)
            context.graph.sshPrompts.pending.value.forEach { it.answer.complete(false) }
            store.removeKey(key.id)
            onServer("rm -f \"\$HOME/mode\" \"\$HOME/starts\" \"\$HOME/run/server.sock\"")
        }
    }

    @Test fun themeTapAppliesWhileHoldingOnlyCompares() = fresh(
        Settings(onboardingComplete = true, opening = false, tipsRead = 100,
            colorScheme = dev.rexile.data.ColorSchemePref.Light, lightTheme = "Catppuccin Latte"),
    ) {
        open()
        val window = runBlocking { withTimeout(8_000) { context.graph.activeWindow.first { it != null }!! } }
        instrumentation.runOnMainSync { window.palette = dev.rexile.ui.PalettePage.Themes }
        type("rexile li")
        click("Rexile Light")
        instrumentation.waitForIdleSync()
        assertEquals("Rexile Light", store.settings.value.lightTheme)
        instrumentation.runOnMainSync {
            assertEquals(null, window.palette)
            window.push(dev.rexile.ui.Screen.Settings("themes"))
        }
        find("Search themes")
        scrollTo("Catppuccin Latte")
        click("Catppuccin Latte")
        instrumentation.waitForIdleSync()
        assertEquals("Catppuccin Latte", store.settings.value.lightTheme)
        scrollTo("Rexile Light", AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
        var card = find("Rexile Light")
        while (!card.isLongClickable) card = checkNotNull(card.parent) { "Missing long press on $card" }
        assertTrue(card.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
        find("Compare themes")
        assertEquals("Catppuccin Latte", store.settings.value.lightTheme)
    }

    @Test fun paletteRanksDownwardAndOpensTheSecondMatch() = fresh(
        Settings(onboardingComplete = true, opening = false, tipsRead = 100, manualKeyboard = true),
    ) {
        open()
        val window = runBlocking { withTimeout(8_000) { context.graph.activeWindow.first { it != null }!! } }
        instrumentation.runOnMainSync { window.palette = dev.rexile.ui.PalettePage.Commands }
        type("term")
        val first = android.graphics.Rect()
        val second = android.graphics.Rect()
        find("Terminal").getBoundsInScreen(first)
        find("Terminal Notifications").getBoundsInScreen(second)
        assertTrue(first.top < second.top)
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        instrumentation.waitForIdleSync()
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
        find("Notifications")
        instrumentation.runOnMainSync {
            assertEquals("notifications", (window.current as dev.rexile.ui.Screen.Settings).page)
        }
    }

    @Test fun hardwareArrowsOpenTheChosenSearchResult() = fresh(
        Settings(onboardingComplete = true, opening = false, tipsRead = 100, manualKeyboard = true),
    ) {
        val host = dev.rexile.data.Host(name = "Workspace", addresses = listOf(server))
        store.putHost(host)
        open()
        val graph = context.graph
        runBlocking {
            withTimeout(25_000) {
                val window = graph.activeWindow.first { it != null }!!
                val hub = graph.hubs.first { it.any { h -> h.host.id == host.id } }.first { it.host.id == host.id }
                val (sid, _) = hub.newSession("Maintenance")
                try {
                    val last = hub.newTab(sid)
                    val tab = hub.state.first { it.findBlock(last) != null }.findBlock(last)!!.second
                    hub.setLabel(dev.rexile.core.LabelKind.Tab, sid, tab.id, "Metrics dashboard")
                    hub.state.first { it.findBlock(last)?.second?.label == "Metrics dashboard" }
                    click("Search and filter")
                    type("maintenance workspace")
                    find("2 tabs")
                    instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_UP)
                    SystemClock.sleep(250)
                    instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
                    find("More actions")
                    instrumentation.runOnMainSync {
                        assertEquals(last, window.place()?.pane?.blockId)
                        window.back()
                    }
                    // A correction, the arrow and Enter, all before the app can draw what the correction finds.
                    click("Search and filter")
                    type("maintenancee")
                    find("No matches")
                    instrumentation.runOnMainSync {
                        for (key in listOf(android.view.KeyEvent.KEYCODE_DEL, android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_ENTER)) {
                            for (action in 0..1) opened!!.dispatchKeyEvent(android.view.KeyEvent(action, key))
                        }
                    }
                    find("More actions")
                    instrumentation.runOnMainSync { assertEquals(last, window.place()?.pane?.blockId) }
                } finally {
                    hub.closeSession(sid)
                }
            }
        }
    }

    @Test fun aPinnedSearchResultReopensTheRightTab() = fresh(
        Settings(onboardingComplete = true, opening = false, tipsRead = 100, manualKeyboard = true),
    ) {
        val host = dev.rexile.data.Host(name = "Studio", addresses = listOf(server))
        store.putHost(host)
        open()
        val graph = context.graph
        runBlocking {
            withTimeout(35_000) {
                val c = graph.activeWindow.first { it != null }!!
                val hub = graph.hubs.first { it.any { h -> h.host.id == host.id } }.first { it.host.id == host.id }
                val (sid, bid) = hub.newSession("Billing", cwd = "/usr")
                try {
                    val tab = hub.state.first { it.findBlock(bid) != null }.findBlock(bid)!!.second
                    hub.setLabel(dev.rexile.core.LabelKind.Tab, sid, tab.id, "Invoice export")
                    hub.state.first { it.findBlock(bid)?.second?.label == "Invoice export" }
                    click("Search and filter")
                    type("studio billing invoice")
                    var hit = find("Invoice export")
                    while (!hit.isLongClickable) hit = checkNotNull(hit.parent)
                    assertTrue(hit.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                    click("Pin tab")
                    graph.settings.first { it.isPinned(host.id, tab.id) }
                    click("Stop searching")
                    scrollTo("Pinned")
                    find("Pinned")
                    captureWorkspace("pinned")
                    click("Invoice export")
                    find("More actions")
                    instrumentation.runOnMainSync {
                        assertEquals(bid, c.place()?.pane?.blockId)
                        c.pinTab(hub, tab, false)
                    }
                    graph.settings.first { !it.isPinned(host.id, tab.id) }
                } finally {
                    hub.closeSession(sid)
                }
            }
        }
    }

    @Test fun filesAndWindowFollowTheChosenPane() = fresh(Settings(onboardingComplete = true, opening = false, tipsRead = 100, manualKeyboard = true)) {
        val host = dev.rexile.data.Host(name = "Workspace", addresses = listOf(server))
        store.putHost(host)
        open()
        val graph = context.graph
        runBlocking {
            withTimeout(30_000) {
                val first = graph.activeWindow.first { it != null }!!
                val hub = graph.hubs.first { it.any { h -> h.host.id == host.id } }.first { it.host.id == host.id }
                val (sid, bid) = hub.newSession("Window test", cwd = "/usr")
                try {
                    hub.state.first { it.findBlock(bid) != null }
                    instrumentation.runOnMainSync { first.open(hub, sid, bid) }
                    click("More actions")
                    click("Pane details…")
                    find("Block ID")
                    captureWorkspace("details")
                    click("Close")
                    click("More actions")
                    click("Files")
                    find("bin")
                    captureWorkspace("files")
                    type("/usr/bi")
                    // The unfiltered list has a bin too, and its actions close when the filter arrives.
                    waitUntilGone("Open this folder in a new tab")
                    find("bin")
                    click("Actions for bin")
                    click("Copy path")
                    find("bin")
                    instrumentation.runOnMainSync {
                        first.palette = null
                        first.run("client.tab.move_to_new_window")
                    }
                    val second = graph.activeWindow.first { it != null && it !== first }!!
                    try {
                        findHeader()
                        captureWorkspace("window")
                        instrumentation.runOnMainSync {
                            assertEquals(dev.rexile.ui.Screen.Sessions, first.current)
                            assertEquals(bid, second.place()?.pane?.blockId)
                            assertTrue((second.context as android.app.Activity).taskId != opened!!.taskId)
                        }
                    } finally {
                        instrumentation.runOnMainSync { second.run("client.window.close") }
                    }
                    graph.activeWindow.first { it === first }
                    assertTrue(hub.state.value.findBlock(bid) != null)
                } finally {
                    hub.closeSession(sid)
                }
            }
        }
    }

    @Test fun tryItAnswersTheAgent() = fresh {
        open()
        capture(opened!!, "welcome")
        click("Get started")
        find("Claude Code needs you")
        capture(opened!!, "demo")
        click("Claude Code needs you")
        capture(opened!!, "demo-terminal")
        click("Yes")
        find("Nicely done")
        capture(opened!!, "demo-done")
        click("Play it again")
        click("Claude Code needs you")
        click("No")
        find("Nicely done")
        scrollTo("You have the last word", AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
        find("You have the last word")
        click("Connect your computer")
        find("Scan the code")
        capture(opened!!, "connect")
    }

    @Test fun skippedDemoStaysSkippedAndSshLoginCanBeReviewed() = fresh {
        open()
        click("Skip the tour")
        find("Step 1 of 3")
        click("Back")
        find("Get started")
        click("Skip the tour")
        click("Address")
        type("ssh -p 2222 jane@studio.local")
        click("Use SSH")
        find("jane@studio.local")
        assertTrue(store.hosts.value.isEmpty())
        capture(opened!!, "ssh")
        instrumentation.runOnMainSync {
            val setup = checkNotNull(context.graph.activeWindow.value?.setup)
            setup.password = "temporary"
            setup.login = "someone@another.local"
            assertEquals("", setup.password)
        }
        click("Address")
        type("rex://bad")
        click("Connect")
        find("That Rex link is incomplete")
        assertTrue(store.hosts.value.isEmpty())
    }

    @Test fun aKeyImportedDuringSetupGoesToTheNewHost() = fresh {
        store.readKeys()
        assumeTrue(store.sshKeys.value.isEmpty())
        try {
            // Someone else's, which stays off.
            store.importKey("Home desk", throwawayKey(), "")
            open()
            click("Skip the tour")
            click("SSH")
            type("jane@127.0.0.1:1")
            instrumentation.runOnMainSync { context.graph.activeWindow.value!!.push(dev.rexile.ui.Screen.Settings("ssh")) }
            find("This device’s key")
            fill("Private key", throwawayKey())
            scrollTo("Import")
            click("Import")
            val c = context.graph.activeWindow.value!!
            runBlocking { withTimeout(8_000) { while (c.setup!!.keys == null) kotlinx.coroutines.delay(50) } }
            instrumentation.runOnMainSync {
                c.back()
                c.setup!!.connect()
            }
            val host = runBlocking { withTimeout(4_000) { store.hosts.flow.first { it.isNotEmpty() }.single() } }
            assertEquals(listOf(dev.rexile.data.DEVICE_KEY, store.sshKeys.value.last().id), host.ssh.identities)
        } finally {
            store.sshKeys.value.forEach { store.removeKey(it.id) }
        }
    }

    @Test fun laterLeavesAWayBack() = fresh {
        open()
        click("Skip the tour")
        click("Not now")
        find("No computers yet")
        assertTrue(store.settings.value.onboardingComplete)
        assertFalse(store.settings.value.setupFinished)
        reopen()
        click("Connect a computer")
        find("Scan the code")
        click("Back")
        find("No computers yet")
    }

    /** Needs scripts/test-server.sh. */
    @Test fun connectsAndGoesOnAfterARestart() = fresh {
        open()
        click("Skip the tour")
        click("Address")
        type("http://127.0.0.1:1") // Refused at once, by the device itself.
        capture(opened!!, "address")
        click("Connect")
        find("Change the address")
        capture(opened!!, "failed")
        scrollTo("What went wrong")
        find("What went wrong")
        click("Change the address")
        // The failed one doesn't stay behind.
        assertTrue(store.hosts.value.isEmpty())
        type(server)
        click("Connect")
        find("You’re connected")
        capture(opened!!, "connected")
        assertEquals(1, store.hosts.value.size)
        click("Continue")
        find("Wherever I am")
        capture(opened!!, "alerts")
        reopen()
        scrollTo("Only while Rexile is open")
        click("Only while Rexile is open")
        click("Continue")
        find("Make it yours")
        capture(opened!!, "look")
        assertFalse(store.settings.value.keepConnected)
        scrollTo("Dark")
        click("Dark")
        scrollTo("Like Rex")
        scrollTo("Tokyo Night", AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT)
        click("Tokyo Night")
        SystemClock.sleep(300)
        assertEquals("TokyoNight", store.settings.value.darkTheme)
        assertFalse(store.settings.value.followRex)
        click(if (context.graph.hubs.value.first().state.value.sessions.isEmpty()) "Start a terminal" else "See my sessions")
        SystemClock.sleep(600)
        assertTrue(store.settings.value.setupFinished)
        assertEquals("", store.settings.value.setupStep)
    }

    /** Needs an app without permission for notifications. Dismisses only the request that it opened. */
    @Test fun refusedNotificationsKeepNothingRunning() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 33)
        assumeTrue(!context.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled())
        fresh(Settings(defaults = 3, onboardingComplete = true, setupFinished = true)) {
            open()
            click("Settings")
            scrollTo("Setup Guide")
            click("Setup Guide")
            click("Get started")
            click("Continue")
            click("Wherever I am")
            click("Continue")
            // Use Android's actual refusal action. A global Back can dismiss a lingering keyboard instead. The package in
            // the button's name isn't always the one that shows it.
            fun refusal(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
                if (":id/permission_deny" in node.viewIdResourceName.orEmpty() && node.isClickable && node.isVisibleToUser && node.isEnabled) node
                else (0 until node.childCount).firstNotNullOfOrNull { i -> node.getChild(i)?.let(::refusal) }
            var deny: AccessibilityNodeInfo? = null
            val until = SystemClock.uptimeMillis() + 5_000
            while (deny == null && SystemClock.uptimeMillis() < until) {
                SystemClock.sleep(100)
                if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
                deny = automation.rootInActiveWindow?.takeIf { it.packageName?.endsWith("permissioncontroller") == true }?.let(::refusal)
            }
            assumeTrue("Android no longer asks", automation.rootInActiveWindow?.packageName?.endsWith("permissioncontroller") == true)
            assertTrue(checkNotNull(deny) { "No button refuses" }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            find("Open Android’s settings")
            click("Continue")
            find("Make it yours")
            assertFalse(store.settings.value.keepConnected)
            click("Done")
            find("Setup Guide")
        }
    }
}
