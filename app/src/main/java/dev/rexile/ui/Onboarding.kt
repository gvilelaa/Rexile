package dev.rexile.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.rexile.data.Settings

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

private enum class Step { Intro, Alerts, Connect }

/** Only the empty sessions screen starts the tour. Settings can reopen the alert choices independently. */
@Composable
fun Welcome(c: Controller, settings: Settings, review: Boolean = false) {
    var step by rememberSaveable {
        mutableStateOf(when {
            review -> Step.Alerts
            settings.onboardingComplete -> Step.Connect
            else -> Step.Intro
        })
    }
    var keep by rememberSaveable { mutableStateOf(settings.keepConnected) }
    var notify by rememberSaveable { mutableStateOf(settings.notifyActivity) }
    var denied by rememberSaveable { mutableStateOf(false) }

    fun finish(save: Boolean) {
        if (save) c.graph.store.updateSettings {
            it.copy(onboardingComplete = true, keepConnected = keep, notifyActivity = notify)
        } else if (!review) c.graph.store.updateSettings { it.copy(onboardingComplete = true) }
        if (review) c.back() else step = Step.Connect
    }

    val access = rememberNotificationAccess(c) { granted ->
        if (granted) finish(true) else denied = true
    }
    BackHandler(!review && step == Step.Alerts) { step = Step.Intro }

    Box(Modifier.fillMaxSize()) {
        Aurora(rx.isDark, Modifier.matchParentSize(), moving = animated())
        Crossfade(step, animationSpec = tween(if (animated()) 240 else 0), label = "Welcome") { page ->
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                val height = maxHeight
                Column(
                    Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                        .heightIn(min = height).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.weight(1f).heightIn(min = 84.dp), contentAlignment = Alignment.Center) {
                        Mascot(if (page == Step.Alerts) 122.dp else 174.dp, lively = true)
                    }
                    Floating(Modifier.fillMaxWidth(), MaterialTheme.shapes.extraLarge, elevation = 14.dp) {
                        Column(Modifier.padding(22.dp)) {
                            if (!review) Progress(page)
                            when (page) {
                                Step.Intro -> {
                                    Text("Meet Rexile.", style = MaterialTheme.typography.headlineLarge)
                                    Text("Your terminals, still running.", style = MaterialTheme.typography.headlineLarge, color = rx.secondary)
                                    Text("Leave a task running on your computer. Check in from your phone, answer your agents and pick up where you left off.",
                                        Modifier.padding(vertical = 18.dp), style = MaterialTheme.typography.bodyLarge, color = rx.secondary)
                                    BigButton("Get started", { step = Step.Alerts }, Modifier.fillMaxWidth(), Glyphs.ArrowRight)
                                    TextButton({ finish(false) }, Modifier.align(Alignment.CenterHorizontally)) { Text("Skip to connection") }
                                }
                                Step.Alerts -> {
                                    Text("Stay in the loop", style = MaterialTheme.typography.headlineLarge)
                                    AlertPreview()
                                    AlertOption("Keep Connected", keep, "Stay online in the background. Uses more battery and shows an ongoing notification.") { keep = it }
                                    RowDivider()
                                    AlertOption("Activity Notifications", notify, "Get an alert when an agent needs approval or finishes a task.") { notify = it }
                                    val blocked = notify && !access.enabled && (denied || Build.VERSION.SDK_INT < 33)
                                    val ask = notify && !access.enabled && !blocked
                                    val hint = when {
                                        blocked -> "Android notifications are off. You can continue and allow them later in Settings."
                                        !notify -> "You can still check agent activity inside Rexile."
                                        !keep -> "When you leave, Rexile disconnects after 20 seconds. Turn on Keep Connected for alerts after that."
                                        ask -> "Android will ask you to allow notifications."
                                        else -> "Tap an alert to open the right terminal."
                                    }
                                    Text(hint, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                                    if (blocked) TextButton(access.openSettings) { Text("Open Android settings") }
                                    BigButton(if (ask) "Allow notifications" else if (review) "Save" else "Continue",
                                        { if (ask) access.request() else finish(true) }, Modifier.fillMaxWidth())
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        TextButton({ if (review) c.back() else step = Step.Intro }) { Text(if (review) "Cancel" else "Back") }
                                        if (!review) TextButton({ finish(false) }) { Text("Skip setup") }
                                    }
                                }
                                Step.Connect -> {
                                    Text("Connect to Rex", style = MaterialTheme.typography.headlineLarge)
                                    Text("Scan the pairing code from your Rex server, or enter its address to get started.",
                                        Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyLarge, color = rx.secondary)
                                    BigButton("Scan a QR code", { c.push(Screen.Scanner) }, Modifier.fillMaxWidth(), Glyphs.Scan)
                                    BigButton("Enter address", { c.push(Screen.HostEditor(null)) }, Modifier.padding(top = 8.dp).fillMaxWidth(), main = false)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        TextButton({ c.push(Screen.Settings("tailscale")) }) { Text("Tailscale") }
                                        TextButton({ c.push(Screen.Settings("alerts")) }) { Text("Alert setup") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertOption(title: String, checked: Boolean, detail: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        }
        Toggle(checked, null)
    }
}

@Composable
private fun Progress(page: Step) {
    Row(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        for (step in Step.entries) {
            Spacer(Modifier.size(if (step == page) 26.dp else 8.dp, 6.dp)
                .background(if (step == page) rx.accent else rx.pressed, CircleShape))
        }
    }
}

@Composable
private fun AlertPreview() {
    Row(Modifier.padding(top = 16.dp, bottom = 8.dp).fillMaxWidth().background(rx.control, MaterialTheme.shapes.medium).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(36.dp).background(rx.accentSoft, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Glyphs.Terminal, null, Modifier.size(20.dp), tint = rx.accent)
        }
        Column {
            Text("Rexile  ·  Preview", style = MaterialTheme.typography.labelMedium, color = rx.secondary)
            Text("Agent needs approval", style = MaterialTheme.typography.titleSmall)
            Text("Allow the tests to run?", style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
        }
    }
}
