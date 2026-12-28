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

    private fun match(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        node.text?.let { labels.add("$it ${node.isVisibleToUser}") }
        if (node.text?.contains(text) == true && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            match(child, text)?.let { return it }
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
                match(root, text)?.let { return it }
            }
            SystemClock.sleep(100)
        }
        error("Missing $text in $labels")
    }

    private fun click(text: String) {
        SystemClock.sleep(400)
        var node = find(text)
        while (!node.isClickable) node = checkNotNull(node.parent)
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun launch() = instrumentation.startActivitySync(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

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

    /** Run on an empty debug install. Dismiss only the Android permission request we just opened. */
    @Test fun dismissPermissionAndContinue() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testPermission") == "true")
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 33)
        val store = context.graph.store
        val original = store.settings.value
        assumeTrue(store.hosts.value.isEmpty() && !original.onboardingComplete && original.notifyActivity)
        assumeTrue(!context.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled())
        val activity = launch()
        try {
            click("Get started")
            click("Keep Connected")
            click("Allow notifications")
            SystemClock.sleep(900)
            val controller = automation.rootInActiveWindow?.packageName?.toString()
            assertTrue(controller == "com.android.permissioncontroller" || controller == "com.google.android.permissioncontroller")
            assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
            find("Open Android settings")
            click("Continue")
            find("Scan a QR code")
            assertTrue(store.settings.value.keepConnected)
            assertTrue(store.settings.value.onboardingComplete)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            store.updateSettings { original }
            SystemClock.sleep(350)
        }
    }

    @Test fun skipReviewAndReturn() {
        val store = context.graph.store
        val original = store.settings.value
        assumeTrue(store.hosts.value.isEmpty() && !original.onboardingComplete)
        assumeTrue(!original.keepConnected && original.notifyActivity)
        var activity = launch()
        try {
            capture(activity, "intro")
            find("Get started")
            click("Get started")
            capture(activity, "alerts")
            find("Keep Connected")
            click("Keep Connected")
            click("Skip setup")
            find("Scan a QR code")
            capture(activity, "connect")
            assertTrue(store.settings.value.onboardingComplete)
            assertFalse(store.settings.value.keepConnected)
            assertTrue(store.settings.value.notifyActivity)
            click("Alert setup")
            click("Keep Connected")
            click("Activity Notifications")
            click("Save")
            find("Scan a QR code")
            assertTrue(store.settings.value.keepConnected)
            assertFalse(store.settings.value.notifyActivity)
            instrumentation.runOnMainSync { activity.finish() }
            SystemClock.sleep(600)
            activity = launch()
            find("Scan a QR code")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            store.updateSettings { original }
            SystemClock.sleep(350)
        }
    }
}
