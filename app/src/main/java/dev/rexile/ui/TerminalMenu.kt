package dev.rexile.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*

/** Something to do with the terminal on screen. */
private class Act(val title: String, val icon: ImageVector, val note: String? = null, val danger: Boolean = false, val run: () -> Unit)

/** All of it: what's used most as tiles, and the rest as rows in groups. */
private class Acts(val tiles: List<Act>, val rows: List<List<Act>>)

private fun acts(c: Controller, hub: HostHub, pane: Pane?, info: BlockInfo?, palette: ImageVector): Acts {
    fun act(title: String, icon: ImageVector, action: String, note: String? = null, danger: Boolean = false) = Act(title, icon, note, danger) { c.run(action) }
    val shell = pane?.creator == TERMINAL
    val ports = info?.ports.orEmpty()
    return Acts(
        listOfNotNull(
            act("New tab", Glyphs.NewTab, "client.tab.new"),
            act("Split right", Glyphs.SplitRight, "pane.split.right"),
            act("Split down", Glyphs.SplitDown, "pane.split.down"),
            act("Find", Glyphs.Search, "client.find.open"),
            if (shell) act("Compose", Glyphs.Compose, "client.composer.open") else null,
            if (shell) act("Files", Glyphs.Folder, "client.files.browse") else null,
            if (shell) act("Insert path", Glyphs.File, "pane.insert_path") else null,
            Act("Arrange", Glyphs.Panels) { c.arranging = true },
        ),
        listOf(
            // What the key bar holds, for as long as a hardware keyboard has its place.
            if (!c.keyBarSpare) emptyList() else if (c.keyBarAsked) listOf(act("Hide key bar", Glyphs.KeyboardHide, "client.key_bar.hide")) else listOfNotNull(
                act("Show key bar", Glyphs.Keyboard, "client.key_bar.show", "Until the keyboard disconnects"),
                act("Paste", Glyphs.Paste, "pane.paste"),
                if (shell) act("Insert photo…", Glyphs.Image, "pane.insert_photo") else null,
                if (shell) act("Insert file…", Glyphs.File, "pane.insert_file") else null,
            ),
            listOfNotNull(
                Act("Command palette…", palette, "Everything Rexile can do") { c.palette = PalettePage.Commands },
                if (pane?.flavor == BROWSER_FLAVOR || pane?.flavor == VIEWER_FLAVOR) act("Block shortcuts…", Glyphs.Keyboard, "client.block.shortcuts") else null,
                if (AgentMenus.offered(info)) act("Model and effort…", Glyphs.SlidersHorizontal, "client.agent.model", "For this session of ${info?.program?.name}") else null,
                act("Hand off…", Glyphs.Handoff, "pane.handoff", "Go on with this on another device"),
                act("Pane details…", Glyphs.Info, "client.pane.details", "Folder, size, activity and block ID"),
            ),
            if (ports.size > 4) listOf(Act("Listening ports…", Glyphs.Network, "${ports.size} on ${hub.host.name}") { c.palette = PalettePage.Ports })
            else ports.map { p -> Act("Open localhost:$p", Glyphs.External, "Served by this terminal") { c.openLink(hub, "http://localhost:$p") } },
            listOfNotNull(
                if (shell) act("Clear terminal", Glyphs.Eraser, "$TERMINAL.clear") else null,
                act("Close pane", Glyphs.Close, "pane.close", danger = true),
            ),
        ).filter { it.isNotEmpty() },
    )
}

/** The button at the end of the header. It opens a sheet within a thumb's reach, or a menu where there's room for one. */
@Composable
internal fun MoreActions(c: Controller, hub: HostHub, st: HostState, at: Screen.Terminal, s: SessionView?, pane: Pane?, ink: Ink) {
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(open, at, st.link) {
        if (open && st.link == LinkState.Online && pane?.creator == TERMINAL) runCatching { hub.refreshPorts(at.sessionId, at.blockId) }
    }
    val info = st.blocks[at.blockId]
    val sheet = LocalConfiguration.current.run { screenWidthDp < 600 && screenHeightDp > 560 }
    Box {
        RoundButton(Glyphs.More, "More actions", { open = true }, size = 44.dp, container = ink.chip, tint = ink.text)
        if (!sheet) Menu(open, { open = false }) {
            val all = acts(c, hub, pane, info, commandGlyph)
            all.tiles.chunked(4).forEach { row -> tiles { row.forEach { tile(it.title, it.icon, onClick = it.run) } } }
            all.rows.forEach { group ->
                line()
                group.forEach { item(it.title, it.icon, it.danger, note = it.note, onClick = it.run) }
            }
        }
    }
    if (sheet && open) {
        val program = Programs.find(info)
        val heading = st.findBlock(at.blockId)?.second?.let { TabRow(it, st, c.graph.settings.value.generatedTitles, at.blockId).title } ?: program.name.ifEmpty { "Terminal" }
        val columns = LocalConfiguration.current.run { if (screenWidthDp < 360 || fontScale > 1.25f) 3 else 4 }
        RexSheet({ open = false }, heading, listOfNotNull(s?.label?.ifEmpty { null }, info?.cwd).joinToString(" · ").ifEmpty { null }, lead = { ProgramTile(program, 38.dp, behind = rx.raised) }) {
            val hide = LocalSheet.current
            val all = acts(c, hub, pane, info, commandGlyph)
            all.tiles.chunked(columns).forEachIndexed { i, row ->
                Row(Modifier.fillMaxWidth().arrive(i).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { a -> ActionTile(a.title, a.icon, Modifier.weight(1f)) { hide(a.run) } }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            all.rows.forEachIndexed { i, group ->
                Column(Modifier.fillMaxWidth().arrive(i + 2).padding(bottom = 8.dp).clip(RoundedCornerShape(18.dp)).background(rx.control.copy(alpha = 0.5f))) {
                    group.forEachIndexed { n, a -> if (n > 0) RowDivider(52.dp); SheetRow(a) { hide(a.run) } }
                }
            }
        }
    }
}

@Composable
private fun SheetRow(a: Act, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val ink = if (a.danger) rx.danger else rx.content
    Row(Modifier.fillMaxWidth().clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(a.icon, null, Modifier.springy(source, 0.82f).size(20.dp), tint = if (a.danger) rx.danger else rx.secondary)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(a.title, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (a.note != null) Text(a.note, style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TabMenu(c: Controller, hub: HostHub, s: SessionView, tab: Tab, pane: Pane?, open: Boolean, onClose: () -> Unit) = Menu(open, onClose) {
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val pinned = settings.isPinned(hub.host.id, tab.id)
    tiles {
        tile("Rename", Glyphs.Pencil) { c.run("client.tab.rename") }
        tile("Copy link", Glyphs.Link) { c.run("session.copy_link") }
        tile("New window", Glyphs.External) { c.run("client.tab.move_to_new_window") }
    }
    item(if (pinned) "Unpin tab" else "Pin tab", Glyphs.Pin) { c.pinTab(hub, tab, !pinned) }
    item("Mark as unread", Glyphs.Eye, note = "And go back to the list") { (tab.primary ?: pane)?.let { hub.markUnread(it.blockId) }; c.home() }
    item("Rename session…", Glyphs.Pencil, note = s.label.ifEmpty { null }) { c.run("session.rename") }
    line()
    item("Close other tabs", Glyphs.Close, enabled = s.tabs.size > 1) { c.run("client.tab.close_others") }
    item("Close tab", Glyphs.Close, danger = true) { c.run("client.tab.close") }
}

/** What can be done with one pane, for its menus. */
@Composable
fun MenuScope.paneItems(c: Controller, p: Controller.Place, show: () -> Unit) {
    val split = p.tab.panes.size > 1
    val zoomed = p.tab.zoomedBlock == p.pane.blockId
    if (split) tiles {
        tile(if (zoomed) "Restore" else "Zoom", if (zoomed) Glyphs.Unzoom else Glyphs.Zoom) { c.toggleZoom(p) }
        tile(if (p.pane.floating) "Dock" else "Float", Glyphs.Float) { c.float(p) }
        tile("New tab", Glyphs.NewTab) { c.breakOut(p) }
    }
    item("Show", Glyphs.Eye, onClick = show)
    item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(p.hub, LabelKind.Pane, p.session.id, p.pane.blockId, p.pane.label) }
    line()
    item("Close pane", Glyphs.Close, danger = true) { c.closePane(p.hub, p.session.id, p.pane.blockId) }
}
