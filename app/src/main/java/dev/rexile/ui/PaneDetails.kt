package dev.rexile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** The same name and position identify a pane on the map, in a tab and in its details. */
internal fun paneName(pane: Pane, info: BlockInfo?): String =
    pane.displayName?.takeIf { it.isNotBlank() } ?: plainText(pane.label).ifBlank { Programs.find(info).name.ifBlank { "Terminal" } }

internal fun panePosition(tab: Tab, pane: Pane): String {
    val number = tab.panes.indexOfFirst { it.blockId == pane.blockId } + 1
    return listOfNotNull(
        "Pane $number of ${tab.panes.size}",
        when {
            pane.minimized -> "Minimized"
            pane.floating -> "Floating"
            tab.zoomedBlock == pane.blockId -> "Zoomed"
            else -> null
        },
    ).joinToString(" · ")
}

@Composable
internal fun MenuScope.PaneChoices(tab: Tab, state: HostState, current: String?, onPick: (Pane) -> Unit) {
    tab.panes.forEachIndexed { index, pane ->
        val info = state.blocks[pane.blockId]
        val status = info?.status
        val note = listOfNotNull(
            if (pane.blockId == current) "Selected" else null,
            when {
                pane.minimized -> "Minimized"
                pane.floating -> "Floating"
                else -> null
            },
            blockedText(status) ?: info?.cwd ?: info?.title?.let(::withoutMark),
        ).joinToString(" · ")
        item("${index + 1}. ${paneName(pane, info)}", note = note.ifBlank { null }, leading = {
            if (status != null) StatusMark(status.state, progress = status.progress, size = 18.dp)
            else if (pane.blockId == current) Icon(Glyphs.Check, null, tint = rx.accent)
            else ProgramTile(Programs.find(info), 20.dp, behind = rx.raised)
        }) { onPick(pane) }
    }
}

/** Resume records may also contain command lines and environment variables. Retain only display metadata. */
private data class ResumeInfo(val program: String, val chosen: Boolean, val trusted: Boolean)

@Composable
fun PaneDetails(c: Controller, at: Screen.Terminal) {
    val hub = c.graph.hub(at.hostId) ?: return
    val state by hub.state.collectAsStateWithLifecycle()
    val found = state.findBlock(at.blockId)
    val session = found?.first
    val tab = found?.second
    val pane = found?.third
    val info = state.blocks[at.blockId]
    val online = state.link == LinkState.Online
    val shell = pane?.creator == TERMINAL
    val sessionId = session?.id
    var grid by remember(at, sessionId, online) { mutableStateOf<String?>(null) }
    var records by remember(at, sessionId, online, shell) { mutableStateOf<List<ResumeInfo>?>(null) }
    val now = rememberNow()
    // A tab transfer keeps the block ID but changes the session to address.
    VisibleEffect(hub, at, sessionId, online, shell, pane?.isTerminal) {
        if (!online || sessionId == null || pane?.isTerminal != true) return@VisibleEffect
        launch {
            val size = runCatching {
                val result = hub.terminal(sessionId, at.blockId, "size")
                val cols = result.int("columns") ?: return@runCatching null
                val rows = result.int("rows") ?: return@runCatching null
                "$cols columns × $rows rows"
            }.getOrNull()
            currentCoroutineContext().ensureActive()
            grid = size
        }
        if (!shell) return@VisibleEffect
        hub.resumeChanges.filter { it == at.blockId }.onStart { emit(at.blockId) }.collectLatest {
            val display = runCatching {
                hub.terminal(sessionId, at.blockId, "program_resume_records").arr("records").objects().map {
                    ResumeInfo(plainText(it.str("program").orEmpty()), it.bool("chosen"), it.bool("trusted"))
                }
            }.getOrNull()
            currentCoroutineContext().ensureActive()
            records = display
        }
    }

    val program = Programs.find(info)
    val title = pane?.let { paneName(it, info) } ?: "Pane details"
    RexSheet(
        { c.details = null }, title, if (tab != null && pane != null) panePosition(tab, pane) else null,
        lead = { ProgramTile(program, 40.dp, behind = rx.raised) }, container = rx.page,
    ) {
        val hide = LocalSheet.current
        if (session == null || tab == null || pane == null) {
            EmptyState(if (online) "This pane is no longer available" else linkWord(hub.host.enabled, state.link), size = 76.dp)
            return@RexSheet
        }
        fun show(target: Pane, arrange: Boolean = false) {
            hide {
                val live = hub.state.value.findBlock(target.blockId) ?: return@hide
                if (c.current != at || target.blockId != at.blockId) {
                    c.open(hub, live.first.id, target.blockId)
                }
                if (arrange) c.arranging = true
            }
        }
        if (!online) Group {
            SettingRow(linkWord(hub.host.enabled, state.link), "Showing the last known activity.",
                icon = { Icon(Glyphs.WifiOff, null, Modifier.size(20.dp), tint = rx.secondary) })
        }
        val statuses = remember(info) {
            val reported = info?.statuses?.values.orEmpty()
            (reported + listOfNotNull(info?.status?.takeIf { reported.isEmpty() || it.inferred }))
                .sortedWith(compareByDescending<ProgramStatus> { it.state.priority }.thenByDescending { it.updatedAt }.thenBy { it.id })
        }
        if (statuses.isNotEmpty()) Group("Program activity") {
            statuses.forEachIndexed { i, status ->
                if (i > 0) RowDivider(52.dp)
                val label = activityLabel(status.state, status.kind)
                val detail = listOfNotNull(
                    "Detected on screen".takeIf { status.inferred }, status.message, status.progress?.let { "$label · $it%" } ?: label,
                    plainText(status.id).ifBlank { null }, status.updatedAt.takeIf { it > 0 }?.let { ago(it, now) },
                ).distinct().joinToString(" · ")
                SettingRow(status.title ?: status.app?.let(::plainText) ?: "Main program", detail,
                    icon = { StatusMark(status.state, progress = status.progress, size = 22.dp) })
            }
        }
        val said = info?.title?.let(::withoutMark)?.ifBlank { null }
        if (said != null && said != title) Text(said, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 14.dp),
            style = MaterialTheme.typography.bodyMedium, color = rx.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Group("Location") {
            val tabName = tab.label.takeUnless { it.isBlank() || generatedLabel.matches(it) }
                ?: "Tab ${session.tabs.indexOfFirst { it.id == tab.id } + 1}"
            val where = listOfNotNull(session.label.ifBlank { null }, hub.host.name).joinToString(" · ")
            val open: (() -> Unit)? = if (c.current != at) ({ show(pane) }) else null
            SettingRow(tabName, where, icon = { Icon(Glyphs.Terminal, null, Modifier.size(20.dp), tint = rx.secondary) },
                action = "Open pane", onClick = open)
            if (tab.panes.size > 1) {
                RowDivider(52.dp)
                var pick by remember { mutableStateOf(false) }
                Box {
                    SettingRow("Switch pane", icon = { Icon(Glyphs.Swap, null, Modifier.size(20.dp), tint = rx.secondary) }, onClick = { pick = true })
                    Menu(pick, { pick = false }) { PaneChoices(tab, state, pane.blockId) { show(it) } }
                }
            }
            if (online) {
                RowDivider(52.dp)
                SettingRow("Arrange panes", icon = { Icon(Glyphs.Panels, null, Modifier.size(20.dp), tint = rx.secondary) }, onClick = { show(pane, arrange = true) })
            }
        }
        if (pane.isTerminal) Group("Keyboard", "Only for this pane on this device, until the pane closes.") {
            val settings by c.graph.settings.collectAsStateWithLifecycle()
            ToggleRow("Keep size with the keyboard open", settings.isSteady(hub.host.id, at.blockId),
                "The view moves to the prompt. When off, the terminal shrinks to fit.") { c.keepSize(hub, at.blockId, it) }
        }
        val ports = info?.ports.orEmpty()
        if (ports.isNotEmpty()) Group("Listening ports") {
            ports.forEachIndexed { i, p ->
                if (i > 0) RowDivider(52.dp)
                val open: (() -> Unit)? = if (online) ({ c.openLink(hub, "http://localhost:$p") }) else null
                SettingRow("localhost:$p", if (online) "Open it in the browser" else null, icon = { Icon(Glyphs.Globe, null, Modifier.size(20.dp), tint = rx.secondary) }, chevron = false, onClick = open) {
                    if (online) Icon(Glyphs.External, null, Modifier.size(17.dp), tint = rx.tertiary)
                }
            }
        }
        Group("This pane") {
            val path = info?.process?.cwd ?: info?.pwd
            if (path != null) {
                CopyRow("Working directory", plainText(path)) { c.copy(path) }
                RowDivider()
            }
            CopyRow("Block ID", at.blockId) { c.copy(at.blockId) }
            RevealOf(grid) { RowDivider(); SettingRow("Size", it) }
        }
        RevealOf(records) { list ->
            Group("After a server restart", "Rex chooses which program can resume. Commands and environment variables stay hidden.") {
                if (list.isEmpty()) SettingRow("No resume records")
                list.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    SettingRow(r.program, if (!r.chosen) "Not selected" else if (r.trusted) "Resumes automatically" else "Asks before resuming")
                }
            }
        }
    }
}
