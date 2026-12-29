package dev.rexile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.SessionView
import dev.rexile.data.Settings

/** The session is looked up again after a move. A local pin must never change Rex's window order. */
internal data class QuickTab(val hub: HostHub, val session: SessionView, val row: TabRow, val where: String) {
    val key get() = "${hub.host.id}/${row.tab.id}"
}

internal fun pinnedRows(states: List<SessionRows>, settings: Settings, host: String?): List<QuickTab> {
    val wanted = settings.pinnedTabs.toSet()
    val found = HashMap<String, QuickTab>()
    for ((hub, st, sessions) in states) {
        if (st.link != LinkState.Online || host != null && hub.host.id != host) continue
        for ((session, rows) in sessions) for (row in rows) {
            val id = "${hub.host.id}/${row.tab.id}"
            if (row.pane == null || id !in wanted) continue
            val title = session.label.ifBlank { "Session" }
            found[id] = QuickTab(hub, session, row, if (states.size > 1) "${hub.host.name} · $title" else title)
        }
    }
    return settings.pinnedTabs.distinct().mapNotNull(found::get)
}

@Composable
internal fun PinnedTabs(c: Controller, tabs: List<QuickTab>, selected: Screen.Terminal?, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)) {
        Row(Modifier.padding(start = 10.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Pin, null, Modifier.size(15.dp), tint = rx.secondary)
            Text("Pinned", Modifier.padding(start = 7.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            items(tabs, key = { it.key }) { entry ->
                val row = entry.row
                val source = remember { MutableInteractionSource() }
                val active = selected?.hostId == entry.hub.host.id && row.tab.panes.any { it.blockId == selected.blockId }
                val color = if (active) rx.accentSoft else rx.card
                val shape = RoundedCornerShape(19.dp)
                var options by remember { mutableStateOf(false) }
                val open = { row.pane?.let { c.open(entry.hub, entry.session.id, it.blockId) }; Unit }
                Box(Modifier.fillParentMaxWidth(if (tabs.size == 1) 1f else 0.74f).widthIn(max = 280.dp)) {
                    Row(
                        Modifier.fillMaxWidth().springy(source, 0.97f).clip(shape).background(color)
                            .combinedClickable(source, LocalIndication.current, role = Role.Button, onLongClickLabel = "Pinned tab options", onLongClick = { options = true }, onClick = open)
                            .semantics { this.selected = active }.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProgramTile(row.program, 30.dp, row.others, row.unread, behind = color)
                        Column(Modifier.padding(start = 11.dp).weight(1f)) {
                            Text(row.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(entry.where, style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (row.status != null) StatusMark(row.state, Modifier.padding(start = 6.dp), row.status.progress, 18.dp)
                    }
                    Menu(options, { options = false }) {
                        item("Open tab", Glyphs.Terminal, onClick = open)
                        item("Unpin tab", Glyphs.Pin) { c.pinTab(entry.hub, row.tab, false) }
                    }
                }
            }
        }
    }
}
