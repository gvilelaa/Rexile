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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*

private class Recent(val hub: HostHub, val s: SessionView, val row: TabRow) { val key get() = "${hub.host.id}:${row.tab.id}" }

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
    val recent = remember(states) {
        val all = states.filter { it.state.link == LinkState.Online }.flatMap { r -> r.sessions.flatMap { (s, tabs) -> tabs.map { Recent(r.hub, s, it) } } }
        val been = c.recent.mapNotNull { t -> all.firstOrNull { r -> r.hub.host.id == t.hostId && r.row.tab.panes.any { it.blockId == t.blockId } } }
        // Those that nobody was in yet fill up the row, the ones with something to say first.
        (been + all.sortedByDescending { it.row.status?.updatedAt ?: 0 }).distinctBy { it.key }.take(6)
    }
    val connecting = states.isNotEmpty() && states.all { it.state.views.isEmpty() && (it.state.link == LinkState.Connecting || it.state.link == LinkState.Reconnecting) }
    BoxWithConstraints(modifier.fillMaxSize().background(rx.page)) {
        val columns = if (maxWidth < 620.dp) 2 else 3
        // On a phone that's held sideways the question comes before anything else.
        val low = maxHeight < 480.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().padding(horizontal = if (low) 20.dp else 36.dp, vertical = if (low) 6.dp else 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 860.dp).fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(bottom = if (low) 10.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pet(if (low) 44.dp else 84.dp, Modifier.arrive(0))
                    Column(Modifier.arrive(1).padding(start = if (low) 14.dp else 22.dp).weight(1f)) {
                        Text(
                            when {
                                connecting -> "Connecting…"
                                asks.any { !it.failed } -> if (tally.needs == 1) "One agent needs you" else "${tally.needs} agents need you"
                                else -> "Nothing is waiting on you"
                            }, Modifier.semantics { heading() }, style = if (low) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge,
                        )
                        if (!low) Text(if (asks.any { !it.failed }) "Answer here, or open the tab to read more." else "Choose a tab to open it here", Modifier.padding(top = 5.dp), color = rx.secondary)
                    }
                }
                val open = (asks.firstOrNull { it.key == desk.open && !it.failed } ?: asks.firstOrNull { !it.failed })?.key
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { asks.forEach { a -> key(a.key) { AskCard(c, a, a.key == open, ago(a.status.updatedAt, now), desk, large = !low) } } }
                if (recent.isNotEmpty() || connecting) {
                    Text(if (c.recent.isEmpty()) "Open tabs" else "Where you were", Modifier.arrive(2).padding(top = if (asks.isEmpty()) 4.dp else 30.dp, start = 4.dp, bottom = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
                    if (connecting) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { repeat(columns) { Skeleton(Modifier.weight(1f).height(190.dp), 22.dp) } }
                    Column(Modifier.arrive(3), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        recent.chunked(columns).forEach { line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                line.forEach { r -> key(r.key) { RecentCard(c, r, Modifier.weight(1f)) } }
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
private fun RecentCard(c: Controller, r: Recent, modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val open = { r.row.pane?.let { c.open(r.hub, r.s.id, it.blockId) } }
    val shape = RoundedCornerShape(22.dp)
    Column(modifier.springy(source, 0.97f).clip(shape).background(rx.card).border(0.75.dp, rx.strokeSubtle, shape)) {
        Box(Modifier.fillMaxWidth().height(132.dp).background(Color(LocalTermTheme.current.background)).clearAndSetSemantics {}) {
            r.row.pane?.takeIf { it.isTerminal }?.let { Preview(c, r.hub, r.s.id, it.blockId) }
            // Over the preview, which is a plain view, to catch the tap.
            Box(Modifier.matchParentSize().clickable(source, LocalIndication.current) { open() })
        }
        HorizontalDivider(thickness = 0.75.dp, color = rx.strokeSubtle)
        Row(Modifier.fillMaxWidth().clickable(source, LocalIndication.current) { open() }.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProgramTile(r.row.program, 28.dp, r.row.others, r.row.unread)
            Column(Modifier.padding(start = 11.dp).weight(1f)) {
                Text(r.row.title, style = MaterialTheme.typography.titleSmall.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(r.s.label.ifEmpty { "Session" }, style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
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
