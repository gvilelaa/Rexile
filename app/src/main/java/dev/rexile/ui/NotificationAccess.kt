package dev.rexile.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.compose.LifecycleResumeEffect

internal class NotificationAccess(
    val enabled: Boolean,
    /** Asks in the way that still works: Android's own question, or its settings once it no longer asks. */
    val request: () -> Unit,
    val openSettings: () -> Unit,
    /** The kinds of alert, by channel, that someone has turned off in Android's settings. */
    val off: Set<String> = emptySet(),
    val openChannel: (String) -> Unit = {},
)

@Composable
internal fun rememberNotificationAccess(c: Controller, onResult: (Boolean) -> Unit = {}): NotificationAccess {
    val context = c.context
    val activity = LocalActivity.current
    val manager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    var enabled by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    var off by remember { mutableStateOf(emptySet<String>()) }
    fun look() {
        enabled = manager.areNotificationsEnabled()
        off = manager.notificationChannels.filter { it.importance == NotificationManager.IMPORTANCE_NONE }.map { it.id }.toSet()
    }
    LifecycleResumeEffect(manager) {
        look()
        onPauseOrDispose {}
    }
    /** Some phones lack one of these pages, but all have the app's own. */
    fun show(vararg pages: Intent) {
        for (page in pages) if (runCatching { context.startActivity(page) }.isSuccess) return
    }
    val details = appDetails(context)
    val page = Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
    val open = { show(page, details) }
    fun explains() = Build.VERSION.SDK_INT >= 33 && activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
    var asked by remember { mutableLongStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        look()
        onResult(granted && enabled)
        // After two refusals Android answers for the person, faster than anyone could, and shows nothing.
        if (!granted && !explains() && SystemClock.elapsedRealtime() - asked < 400) open()
    }
    return NotificationAccess(enabled, {
        val permitted = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (permitted) open() else {
            asked = SystemClock.elapsedRealtime()
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }, open, off, { id ->
        show(Intent(AndroidSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName).putExtra(AndroidSettings.EXTRA_CHANNEL_ID, id), page, details)
    })
}

/** Android's page for this app, where a permission that was refused for good can still be given. */
internal fun appDetails(context: Context) = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
