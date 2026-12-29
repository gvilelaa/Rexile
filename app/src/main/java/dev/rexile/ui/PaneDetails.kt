package dev.rexile.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** Resume records may also contain command lines and environment variables. Retain only display metadata. */
private data class ResumeInfo(val program: String, val chosen: Boolean, val trusted: Boolean)

@Composable
fun PaneDetails(c: Controller, at: Screen.Terminal) {
    val hub = c.graph.hub(at.hostId) ?: return
    val state by hub.state.collectAsStateWithLifecycle()
    val pane = state.findBlock(at.blockId)?.third
    val info = state.blocks[at.blockId]
    val shell = pane?.creator == TERMINAL
    var grid by remember(at) { mutableStateOf<String?>(null) }
    var records by remember(at) { mutableStateOf<List<ResumeInfo>?>(null) }
    val now = rememberNow()
    LaunchedEffect(at, state.link, shell) {
        if (state.link != LinkState.Online) return@LaunchedEffect
        launch {
            grid = runCatching {
                val size = hub.terminal(at.sessionId, at.blockId, "size")
                val cols = size.int("columns") ?: return@runCatching null
                val rows = size.int("rows") ?: return@runCatching null
                "$cols × $rows"
            }.getOrNull()
        }
        if (!shell) return@LaunchedEffect
        hub.resumeChanges.filter { it == at.blockId }.onStart { emit(at.blockId) }.collectLatest {
            records = runCatching {
                hub.terminal(at.sessionId, at.blockId, "program_resume_records").arr("records").objects().map {
                    ResumeInfo(plainText(it.str("program").orEmpty()), it.bool("chosen"), it.bool("trusted"))
                }
            }.getOrNull()
        }
    }

    val program = Programs.find(info)
    val session = state.findBlock(at.blockId)?.first
    RexSheet(
        { c.details = null }, pane?.displayName ?: program.name.ifEmpty { info?.program?.name ?: "Terminal" }, listOfNotNull(session?.label?.ifEmpty { null }, hub.host.name).joinToString(" · "),
        lead = { ProgramTile(program, 40.dp, behind = rx.raised) }, container = rx.page,
    ) {
        val said = info?.title?.let(::withoutMark)?.ifBlank { null }
        if (said != null && said != program.name) Text(said, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 14.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
        val statuses = info?.statuses?.values.orEmpty().sortedBy { it.id }
        if (statuses.isNotEmpty()) Group("Program activity") {
            statuses.forEachIndexed { i, status ->
                if (i > 0) RowDivider(52.dp)
                val label = activityLabel(status.state, status.kind)
                val detail = listOfNotNull(
                    plainText(status.id).ifEmpty { null }, status.message,
                    status.updatedAt.takeIf { it > 0 }?.let { ago(it, now) },
                ).joinToString(" · ")
                SettingRow(status.title ?: status.app?.let(::plainText) ?: "Main program", detail.ifEmpty { null }, icon = { StatusMark(status.state, progress = status.progress, size = 22.dp) },
                    value = status.progress?.let { "$label · $it%" } ?: label)
            }
        }
        val ports = info?.ports.orEmpty()
        if (ports.isNotEmpty()) Group("Listening ports") {
            ports.forEachIndexed { i, p ->
                if (i > 0) RowDivider(52.dp)
                SettingRow("localhost:$p", "Open it in the browser", icon = { Icon(Glyphs.Globe, null, Modifier.size(20.dp), tint = rx.secondary) }, chevron = false, onClick = { c.openLink(hub, "http://localhost:$p") }) { Icon(Glyphs.External, null, Modifier.size(17.dp), tint = rx.tertiary) }
            }
        }
        Group("This pane") {
            val path = info?.process?.cwd ?: info?.pwd
            if (path != null) {
                CopyRow("Working directory", plainText(path)) { c.copy(path) }
                RowDivider()
            }
            CopyRow("Block ID", at.blockId) { c.copy(at.blockId) }
            RevealOf(grid) { RowDivider(); SettingRow("Size", "Columns and rows", value = it) }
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
