package dev.rexile.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect

internal class NotificationAccess(
    val enabled: Boolean,
    val request: () -> Unit,
    val openSettings: () -> Unit,
)

@Composable
internal fun rememberNotificationAccess(c: Controller, onResult: (Boolean) -> Unit = {}): NotificationAccess {
    val context = c.context
    val manager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    var enabled by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    LifecycleResumeEffect(manager) {
        enabled = manager.areNotificationsEnabled()
        onPauseOrDispose {}
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        enabled = manager.areNotificationsEnabled()
        onResult(granted && enabled)
    }
    val open = {
        context.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName))
    }
    return NotificationAccess(enabled, {
        if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else open()
    }, open)
}
