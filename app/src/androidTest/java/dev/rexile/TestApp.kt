package dev.rexile

import android.content.Intent
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.term.TerminalView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

// What the connected tests share. Each test sets up and cleans up by itself, so that the order of both stays in view.

/** The disposable server of scripts/test-server.sh, as an emulator reaches it. */
internal val rexServer: String get() = InstrumentationRegistry.getArguments().getString("rexServer") ?: "http://10.0.2.2:7399"

internal fun launchApp(): MainActivity = InstrumentationRegistry.getInstrumentation().run {
    startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
}

internal suspend fun <T> ui(f: () -> T): T = withContext(Dispatchers.Main) { f() }

/** The same for a test without coroutines. What [f] throws fails the test and not the app. */
internal fun <T> main(f: () -> T): T {
    if (Looper.getMainLooper().isCurrentThread) return f()
    var out: Result<T>? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync { out = runCatching(f) }
    return out!!.getOrThrow()
}

internal fun shell(command: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

/** The terminal below this view, or the one that shows [block]. */
internal fun View.terminal(block: String? = null): TerminalView? = when (this) {
    is TerminalView -> takeIf { block == null || it.session()?.blockId == block }
    is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).terminal(block) }
    else -> null
}

/** Waits until the window shows [block]. */
internal suspend fun View.awaitTerminal(block: String): TerminalView = withTimeout(8_000) {
    var v: TerminalView? = null
    while (v == null) { v = ui { terminal(block) }; if (v == null) delay(50) }
    v
}

/** What a screen reader finds under a name, if it's in view. */
internal fun node(n: AccessibilityNodeInfo?, name: String): AccessibilityNodeInfo? = when {
    n == null -> null
    n.isVisibleToUser && n.contentDescription?.toString() == name -> n
    else -> (0 until n.childCount).firstNotNullOfOrNull { node(n.getChild(it), name) }
}
