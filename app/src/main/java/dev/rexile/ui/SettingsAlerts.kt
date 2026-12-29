package dev.rexile.ui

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

/** Reflect both the kinds Rexile sends and Android's per-channel switches. */
internal class AlertSummary(val enabled: Boolean, val blocked: Boolean, val summary: String)

internal fun alertSummary(s: Settings, access: NotificationAccess): AlertSummary {
    val active = buildMap {
        if (s.notifies(ActivityState.Blocked)) put(Notifier.WAITING, "Needs You")
        if (s.notifies(ActivityState.Error)) put(Notifier.FAILED, "Failed")
        if (s.notifies(ActivityState.Done)) put(Notifier.DONE, "Finished")
        if (s.notifyTerminal) put(Notifier.MESSAGES, "Terminal")
    }
    val blocked = active.keys.count { !access.enabled || it in access.off }
    val summary = when {
        active.isEmpty() -> "Off"
        blocked == active.size -> "Blocked by Android"
        blocked > 0 -> "Some alerts blocked by Android"
        active.size == 4 -> "All alerts"
        else -> active.values.joinToString(", ")
    }
    return AlertSummary(active.isNotEmpty(), blocked > 0, summary)
}

@Composable
internal fun NotificationsPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val access = rememberNotificationAccess(c)
    fun ask(on: Boolean) { if (on && !access.enabled) access.request() }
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
            if (access.enabled && (channel in access.off || channel in silent)) {
                val blocked = channel in access.off
                SettingRow(
                    if (blocked) "$title is blocked" else "$title doesn’t pop up",
                    if (blocked) "Allow these alerts in Android settings" else "Turn on pop-ups in Android settings",
                    { Icon(Glyphs.BellOff, null, Modifier.size(20.dp), tint = rx.warning) },
                    onClick = { access.openChannel(channel) },
                )
            }
        }
    }
    Group("Agents and programs", footer = "When you’re away from a program, tap its alert to open the tab.") {
        ToggleRow("Activity Notifications", s.notifyActivity, "When a program reports its status") { v -> set { it.copy(notifyActivity = v) }; ask(v) }
        SearchHint(s.notifyActivity, "Activity Notifications", "Needs You", "Failed", "Finished")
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
        ToggleRow("Keep Connected", s.keepConnected, "Keep host connections open in the background") { v -> set { it.copy(keepConnected = v) } }
        Swap(s.keepConnected, Modifier.fillMaxWidth(), 1f) { on ->
            Column(Modifier.padding(top = 2.dp, bottom = 12.dp)) {
                if (on) {
                    Note(Glyphs.BellRing, "Your computer and this device both need to stay online.")
                    Note(Glyphs.BatteryLow, "Keeping connections open uses more battery.")
                    Note(Glyphs.Info, "Android requires a notice while Rexile stays connected. You can hide it, and the others still arrive.")
                } else {
                    Note(Glyphs.BellOff, "Without Keep Connected, notifications stop 20 seconds after you leave Rexile.")
                }
            }
        }
        SearchHint(s.keepConnected, "Keep Connected", "Hide the connection notice")
        Reveal(s.keepConnected) {
            RowDivider()
            SettingRow("Hide the connection notice", "Turn off the Connection category in Android’s settings", onClick = { access.openChannel(Notifier.CONNECTION) })
        }
    }
    Group {
        SettingRow("Sounds and pop-ups", "Choose sounds and pop-ups for each alert in Android settings", onClick = access.openSettings)
    }
}

/** Whether alerts can arrive at all, and what to do if they can't. */
@Composable
private fun AccessCard(access: NotificationAccess, s: Settings, onTest: () -> Unit) {
    val alerts = alertSummary(s, access)
    val on = access.enabled
    val warning = !on || alerts.blocked
    var sent by remember { mutableIntStateOf(0) }
    val back by animateColorAsState(if (warning) rx.warningSoft else rx.card, moving(Motion.tint()), label = "access")
    val icon = if (warning || !alerts.enabled) Glyphs.BellOff else Glyphs.BellRing
    Column(Modifier.cascade().padding(bottom = 24.dp).fillMaxWidth().spotted("Alerts on this device").clip(RoundedCornerShape(26.dp)).background(back).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.ring(sent, sent > 0)) { Badge(icon, if (warning) rx.warning else if (alerts.enabled) rx.success else rx.secondary, if (warning) rx.card else if (alerts.enabled) rx.successSoft else rx.control, 48.dp) }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(if (!on) "Android blocks Rexile’s alerts" else if (alerts.blocked) alerts.summary else if (alerts.enabled) "Alerts are on" else "All alerts are off", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        !on -> "Allow notifications to see when an agent needs you."
                        alerts.blocked -> "Open a blocked category below to allow its alerts."
                        !alerts.enabled -> "Choose which alerts to receive below."
                        s.keepConnected -> "Rexile stays connected in the background."
                        else -> "Alerts stop 20 seconds after you leave Rexile."
                    },
                    Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary,
                )
            }
        }
        val action = Modifier.padding(top = 16.dp).fillMaxWidth()
        when {
            !on -> BigButton("Allow alerts", access.request, action, height = 48.dp)
            Notifier.WAITING in access.off -> {
                Spacer(Modifier.height(12.dp))
                RowDivider(0.dp)
                SettingRow("Test alert unavailable", "Allow the Needs You category in Android settings to send a test alert.",
                    onClick = { access.openChannel(Notifier.WAITING) })
            }
            else -> BigButton("Send test alert", { sent++; onTest() }, action, Glyphs.Bell, main = false, height = 48.dp)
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
