package dev.rexile.ui

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.rexile.Notifier
import dev.rexile.R
import dev.rexile.core.ActivityState
import dev.rexile.core.Programs
import dev.rexile.data.Settings

@Composable
internal fun NotificationsPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val access = rememberNotificationAccess(c)
    fun ask(on: Boolean) { if (on && !access.enabled) access.request() }
    fun openChannel(id: String) = c.context.startActivity(
        Intent(AndroidSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, c.context.packageName).putExtra(AndroidSettings.EXTRA_CHANNEL_ID, id),
    )
    // Changed in Android's settings, so it's looked at again on the way back.
    var silent by remember { mutableStateOf(emptySet<String>()) }
    LifecycleResumeEffect(Unit) {
        silent = listOf(Notifier.WAITING, Notifier.FAILED, Notifier.DONE, Notifier.MESSAGES).filterNot(c.graph.notifier::popsUp).toSet()
        onPauseOrDispose {}
    }
    AccessCard(access, s) { c.graph.notifier.sample() }
    @Composable fun kind(title: String, detail: String, on: Boolean, channel: String, change: (Boolean) -> Unit, picture: @Composable () -> Unit) {
        ToggleRow(title, on, detail, change)
        Reveal(on) {
            picture()
            if (access.enabled && channel in silent) SettingRow("$title doesn’t pop up", "Turn on pop-ups for it in Android’s settings", { Icon(Glyphs.BellOff, null, Modifier.size(20.dp), tint = rx.warning) }, onClick = { openChannel(channel) })
        }
    }
    Group("Agents and programs", footer = "Sent while Rexile is in the background. A tap opens the program’s tab.") {
        ToggleRow("Activity Notifications", s.notifyActivity, "When a program reports its status") { v -> set { it.copy(notifyActivity = v) }; ask(v) }
        Reveal(s.notifyActivity) {
            RowDivider()
            kind("Needs You", "It has a question or needs approval", s.notifyBlocked, Notifier.WAITING, { v -> set { it.copy(notifyBlocked = v) } }) { AlertPicture("Claude Code", ActivityState.Blocked, "Claude Code needs you", "Run the database migration?") }
            RowDivider()
            kind("Failed", "It stopped with an error", s.notifyError, Notifier.FAILED, { v -> set { it.copy(notifyError = v) } }) { AlertPicture("Codex", ActivityState.Error, "Codex failed", "The build stopped: 2 tests don’t pass") }
            RowDivider()
            kind("Finished", "It’s done, with the last thing it said", s.notifyDone, Notifier.DONE, { v -> set { it.copy(notifyDone = v) } }) { AlertPicture("Claude Code", ActivityState.Done, "Claude Code is done", "The login page works on small screens now") }
        }
    }
    Group("Terminals") {
        kind("Terminal Notifications", "Let programs send their own, with OSC 9 or OSC 777", s.notifyTerminal, Notifier.MESSAGES, { v -> set { it.copy(notifyTerminal = v) }; ask(v) }) { AlertPicture(null, null, "Terminal", "Backup finished in 4 min") }
    }
    Group("While you’re away") {
        ToggleRow("Keep Connected", s.keepConnected, "Needed for notifications while you’re away. Uses more battery.") { v -> set { it.copy(keepConnected = v) } }
        Swap(s.keepConnected, Modifier.fillMaxWidth(), 1f) { on ->
            Column(Modifier.padding(top = 2.dp, bottom = 12.dp)) {
                if (on) {
                    Note(Glyphs.BellRing, "Alerts arrive for as long as your computer is on and this phone has a network.")
                    Note(Glyphs.BatteryLow, "It costs battery, because the connection stays open all day.")
                    Note(Glyphs.Info, "Android requires a notice while Rexile stays connected. You can hide it, and the others still arrive.")
                } else {
                    Note(Glyphs.BellOff, "Without Keep Connected, notifications stop 20 seconds after you leave Rexile.")
                    Note(Glyphs.BatteryLow, "It costs no battery in the background.")
                }
            }
        }
        Reveal(s.keepConnected) {
            RowDivider()
            SettingRow("Hide the connection notice", "Turn off the Connection category in Android’s settings", onClick = { openChannel(Notifier.CONNECTION) })
        }
    }
    Group {
        SettingRow("Sounds and pop-ups", "In Android’s settings, for each kind", onClick = access.openSettings)
    }
}

/** Whether alerts can arrive at all, and what to do if they can't. */
@Composable
private fun AccessCard(access: NotificationAccess, s: Settings, onTest: () -> Unit) {
    val wanted = s.notifyActivity || s.notifyTerminal
    val on = access.enabled
    var sent by remember { mutableIntStateOf(0) }
    val back by animateColorAsState(if (!on) rx.warningSoft else rx.card, moving(Motion.tint()), label = "access")
    val icon = if (!on || !wanted) Glyphs.BellOff else Glyphs.BellRing
    Column(Modifier.cascade().padding(bottom = 24.dp).fillMaxWidth().spotted("Alerts on this phone").clip(RoundedCornerShape(26.dp)).background(back).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.ring(sent, sent > 0)) { Badge(icon, if (!on) rx.warning else if (wanted) rx.success else rx.secondary, if (!on) rx.card else if (wanted) rx.successSoft else rx.control, 48.dp) }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(if (!on) "Android blocks Rexile’s alerts" else if (wanted) "Alerts can reach you" else "All alerts are off", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (!on) "An agent that waits for you can’t say so." else if (!wanted) "Turn on a kind below." else if (s.keepConnected) "Also while Rexile is closed." else "Up to 20 seconds after you leave Rexile.",
                    Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary,
                )
            }
        }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (on) BigButton("Send a test alert", { sent++; onTest() }, Modifier.weight(1f), Glyphs.Bell, main = false, height = 46.dp)
            else {
                BigButton("Allow notifications", access.request, Modifier.weight(1f), height = 46.dp)
                BigButton("Settings", access.openSettings, main = false, height = 46.dp, quiet = rx.card)
            }
        }
    }
}

/** An alert as Android shows it. */
@Composable
private fun AlertPicture(program: String?, state: ActivityState?, title: String, text: String) = Row(
    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(rx.well).padding(9.dp).clip(RoundedCornerShape(16.dp)).background(rx.raised).border(0.75.dp, rx.sheen, RoundedCornerShape(16.dp))
        .padding(horizontal = 13.dp, vertical = 11.dp).clearAndSetSemantics {},
    verticalAlignment = Alignment.CenterVertically,
) {
    val p = program?.let(Programs::named) ?: Programs.find(null)
    Box {
        ProgramTile(p, 38.dp)
        if (state != null) Box(Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).clip(androidx.compose.foundation.shape.CircleShape).background(rx.raised).padding(1.5.dp)) { StatusMark(state, size = 17.dp) }
    }
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("now", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelSmall, color = rx.tertiary)
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Image(painterResource(R.drawable.ic_stat), null, Modifier.padding(start = 10.dp).size(15.dp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(rx.tertiary))
}
