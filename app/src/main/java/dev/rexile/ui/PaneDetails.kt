package dev.rexile.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.LinkState
import dev.rexile.core.TERMINAL
import dev.rexile.core.activityLabel
import dev.rexile.core.ago
import dev.rexile.core.arr
import dev.rexile.core.bool
import dev.rexile.core.int
import dev.rexile.core.objects
import dev.rexile.core.plainText
import dev.rexile.core.str
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** Resume records may also contain command lines and environment variables. Retain only display metadata. */
private data class ResumeInfo(val program: String, val chosen: Boolean, val trusted: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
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

    ModalBottomSheet({ c.details = null }, shape = Sheet, containerColor = rx.page, dragHandle = null) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Pane details", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconTap(Glyphs.Close, "Close", { c.details = null })
            }
            Group(hub.host.name) {
                SettingRow(pane?.displayName ?: info?.program?.name ?: "Terminal", info?.title, value = grid)
                val path = info?.process?.cwd ?: info?.pwd
                if (path != null) {
                    RowDivider()
                    SettingRow("Working directory", plainText(path), chevron = false, onClick = { c.copy(path) }) {
                        androidx.compose.material3.Icon(Glyphs.Copy, "Copy working directory", tint = rx.secondary)
                    }
                }
                RowDivider()
                SettingRow("Copy block ID", at.blockId, chevron = false, onClick = { c.copy(at.blockId) }) {
                    androidx.compose.material3.Icon(Glyphs.Copy, null, tint = rx.secondary)
                }
            }
            val statuses = info?.statuses?.values.orEmpty().sortedBy { it.id }
            if (statuses.isNotEmpty()) Group("Program activity") {
                statuses.forEachIndexed { i, status ->
                    if (i > 0) RowDivider()
                    val label = activityLabel(status.state, status.kind)
                    val detail = listOfNotNull(
                        plainText(status.id).ifEmpty { null }, status.message,
                        status.updatedAt.takeIf { it > 0 }?.let { ago(it, now) },
                    ).joinToString(" · ")
                    SettingRow(status.title ?: status.app?.let(::plainText) ?: "Main program", detail.ifEmpty { null },
                        value = status.progress?.let { "$label · $it%" } ?: label)
                }
            }
            records?.let { list ->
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
}
