package dev.rexile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*

private class Recent(val hub: HostHub, val s: SessionView, val row: TabRow, val blockId: String? = row.pane?.blockId) { val key get() = "${hub.host.id}:${row.tab.id}" }

/**
 * What a tablet has beside the list while no terminal is open: the questions in full, the tabs that someone was in last,
 * and the keys that lead on for whoever has a keyboard.
 */
@Composable
internal fun Dashboard(c: Controller, modifier: Modifier = Modifier) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val states = rememberRows(hubs, settings.generatedTitles)
    val scope = rememberCoroutineScope()
    val desk = remember { AskDesk(scope) }
    val now = rememberNow()
    val several = hubs.size > 1
    val asks = desk.shown(remember(states, settings.generatedTitles) { asks(states, settings.generatedTitles, several) })
    val tally = remember(states) { Tally.of(states) }
    val online = states.filter { it.state.link == LinkState.Online }
    val recent = remember(states, settings.generatedTitles, settings.pinnedTabs) {
        val all = online.flatMap { r -> r.sessions.flatMap { (s, tabs) -> tabs.map { Recent(r.hub, s, it) } } }
        // Returning to a split should restore the pane actually visited, even if another now needs attention.
        val been = c.recent.mapNotNull { t ->
            val host = online.firstOrNull { it.hub.host.id == t.hostId } ?: return@mapNotNull null
            val (session, tab, pane) = host.state.findBlock(t.blockId) ?: return@mapNotNull null
            Recent(host.hub, session, TabRow(tab, host.state, settings.generatedTitles, pane.blockId), pane.blockId)
        }
        val pins = if (settings.pinnedTabs.isEmpty()) emptyList() else pinnedRows(states, settings, null).map { Recent(it.hub, it.session, it.row) }
        (pins + been + all.sortedByDescending { it.row.status?.updatedAt ?: 0 }).distinctBy { it.key }.take(6)
    }
    val connecting = states.isNotEmpty() && states.all { it.state.views.isEmpty() && (it.state.link == LinkState.Connecting || it.state.link == LinkState.Reconnecting) }
    BoxWithConstraints(modifier.fillMaxSize().background(rx.page)) {
        val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
        val columns = when {
            maxWidth >= 685.dp * scale -> 3
            maxWidth >= 440.dp * scale -> 2
            else -> 1
        }
        // On a phone that's held sideways the question comes before anything else.
        val low = maxHeight < 480.dp || maxWidth < 510.dp * scale
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).padding(horizontal = if (low) 20.dp else 36.dp, vertical = if (low) 6.dp else 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 860.dp).fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(bottom = if (low) 10.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pet(if (low) 44.dp else 84.dp, Modifier.arrive(0))
                    Column(Modifier.arrive(1).padding(start = if (low) 14.dp else 22.dp).weight(1f)) {
                        Text(
                            when {
                                connecting -> "Connecting…"
                                online.isEmpty() -> "No computers online"
                                asks.any { !it.failed } -> if (tally.needs == 1) "One agent needs you" else "${tally.needs} agents need you"
                                asks.any { it.failed } -> if (asks.size == 1) "One agent failed" else "${asks.size} agents failed"
                                tally.working > 0 -> if (tally.working == 1) "One agent is working" else "${tally.working} agents are working"
                                recent.isEmpty() -> "Ready for a terminal"
                                else -> "Nothing is waiting on you"
                            }, Modifier.semantics { heading() }, style = if (low) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge,
                        )
                        if (!low && !connecting) Text(when {
                            online.isEmpty() -> "Check your connections to see live activity."
                            asks.any { !it.failed } -> "Tap the tab name to see the full terminal."
                            recent.isEmpty() -> "Start a session on a connected computer."
                            else -> "${count(tally.tabs, "tab")} across ${count(online.size, "computer")}"
                        }, Modifier.padding(top = 5.dp), color = rx.secondary)
                    }
                }
                if (online.isEmpty() && !connecting) BigButton("Manage hosts", { c.push(Screen.Settings("hosts")) }, icon = Glyphs.Server)
                else if (recent.isEmpty() && online.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    online.forEach { h -> BigButton(if (online.size > 1) "Start on ${h.hub.host.name}" else "Start a session", { c.newSessionOn = h.hub }, icon = Glyphs.Plus) }
                }
                val open = (asks.firstOrNull { it.key == desk.open && !it.failed } ?: asks.firstOrNull { !it.failed })?.key
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { asks.forEach { a -> key(a.key) { AskCard(c, a, a.key == open, ago(a.status.updatedAt, now), desk, large = !low) } } }
                if (recent.isNotEmpty() || connecting) {
                    Row(Modifier.arrive(2).fillMaxWidth().padding(top = if (asks.isEmpty()) 4.dp else 18.dp, start = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val title = when {
                            recent.any { settings.isPinned(it.hub.host.id, it.row.tab.id) } -> "Pinned and recent"
                            c.recent.isEmpty() -> "Open tabs"
                            else -> "Where you were"
                        }
                        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
                        if (tally.tabs > recent.size) {
                            Row(Modifier.clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button) { c.palette = PalettePage.Anywhere }
                                .heightIn(min = 44.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("All ${tally.tabs} tabs", style = MaterialTheme.typography.labelLarge, color = rx.accent)
                                Icon(Glyphs.ChevronRight, null, Modifier.padding(start = 4.dp).size(16.dp), tint = rx.accent)
                            }
                        }
                    }
                    if (connecting) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { repeat(columns) { Skeleton(Modifier.weight(1f).height(190.dp), 22.dp) } }
                    Column(Modifier.arrive(3), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        recent.chunked(columns).forEach { line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                line.forEach { r -> key(r.key) { RecentCard(c, r, settings.isPinned(r.hub.host.id, r.row.tab.id), several, Modifier.weight(1f)) } }
                                repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                if (hasKeyboard()) Keys(c, Modifier.arrive(4).padding(top = 30.dp))
            }
        }
        Fade(WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 8.dp, down = false)
    }
}

/** A tab as a small live window. */
@Composable
private fun RecentCard(c: Controller, r: Recent, pinned: Boolean, several: Boolean, modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val open: () -> Unit = { r.blockId?.let { c.open(r.hub, r.s.id, it) } }
    val touch = Modifier.combinedClickable(source, LocalIndication.current, role = Role.Button,
        onLongClickLabel = if (pinned) "Unpin tab" else "Pin tab", onLongClick = { c.pinTab(r.hub, r.row.tab, !pinned) },
        onClickLabel = "Open tab", onClick = open)
    val shape = RoundedCornerShape(22.dp)
    Column(modifier.springy(source, 0.97f).clip(shape).background(rx.card).border(0.75.dp, rx.strokeSubtle, shape)) {
        Box(Modifier.fillMaxWidth().height(132.dp).background(Color(LocalTermTheme.current.background)).clearAndSetSemantics {}) {
            r.row.pane?.takeIf { it.isTerminal }?.let { Preview(c, r.hub, r.s.id, it.blockId) }
            // Over the preview, which is a plain view, to catch the tap.
            Box(Modifier.matchParentSize().then(touch))
        }
        HorizontalDivider(thickness = 0.75.dp, color = rx.strokeSubtle)
        Row(Modifier.fillMaxWidth().then(touch).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProgramTile(r.row.program, 28.dp, r.row.others, r.row.unread)
            Column(Modifier.padding(start = 11.dp).weight(1f)) {
                Text(r.row.title, style = MaterialTheme.typography.titleSmall.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(r.s.label.ifEmpty { "Session" }, r.hub.host.name.takeIf { several }).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (pinned) Icon(Glyphs.Pin, "Pinned", Modifier.padding(start = 5.dp).size(14.dp), tint = rx.secondary)
            if (r.row.status != null) StatusMark(r.row.state, Modifier.padding(start = 8.dp), r.row.status.progress, 19.dp)
        }
    }
}

@Composable
private fun Keys(c: Controller, modifier: Modifier) {
    val keys = remember(LocalServerOs.current) { c.keymap().keyFor }
    val some = listOf("client.palette.toggle" to "Do anything", "client.activity.next" to "Next waiting agent", "client.sidebar.filter.focus" to "Search tabs", "client.sidebar.activity.toggle" to "Sessions or agents")
        .mapNotNull { (name, words) -> keys[name]?.let { Triple(name, words, it) } }
    if (some.isEmpty()) return
    Column(modifier) {
        Text("From your keyboard", Modifier.padding(start = 4.dp, bottom = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            some.forEach { (name, words, spec) ->
                Row(Modifier.clip(RoundedCornerShape(14.dp)).background(rx.card).clickable { c.run(name) }.heightIn(min = 44.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(words, Modifier.padding(end = 11.dp), style = MaterialTheme.typography.bodyMedium)
                    Keycaps(spec)
                }
            }
        }
    }
}
