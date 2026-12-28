package dev.rexile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.SessionView
import dev.rexile.core.int
import dev.rexile.term.Fonts
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay

/** Every tab of a session as a live miniature. Swipe sideways for other sessions. */
@Composable
fun OverviewScreen(c: Controller, at: Screen.Overview) {
    val hub = c.graph.hub(at.hostId) ?: return
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val st by hub.state.collectAsStateWithLifecycle()
    val sessions = st.sessions
    val currentBlock = (c.stack.getOrNull(c.stack.size - 2) as? Screen.Terminal)?.blockId
    val pager = rememberPagerState(sessions.indexOfFirst { it.id == at.sessionId }.coerceAtLeast(0)) { sessions.size }
    var pick by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest).statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Rounded.Close, "Close overview", { c.back() })
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(sessions.getOrNull(pager.currentPage)?.label.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sessions.getOrNull(pager.currentPage)?.tabs?.size.let { if (it == 1) "1 tab" else "${it ?: 0} tabs" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RoundButton(Icons.Rounded.Add, "New tab", { sessions.getOrNull(pager.currentPage)?.let { c.newTab(hub, it.id) } })
        }
        HorizontalPager(pager, Modifier.weight(1f), key = { sessions.getOrNull(it)?.id ?: it }) { page ->
            val s = sessions.getOrNull(page) ?: return@HorizontalPager
            LazyVerticalGrid(
                GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
            ) { items(s.tabs, key = { it.id }) { TabCard(c, hub, s, TabRow(it, st, true), it.panes.any { p -> p.blockId == currentBlock }) } }
        }
        Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (sessions.size in 2..12) repeat(sessions.size) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (it == pager.currentPage) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant))
            }
        }
        Box(Modifier.padding(bottom = 14.dp)) {
            Surface(onClick = { pick = true }, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(hub.host.icon.vector(), null, Modifier.size(18.dp))
                    Text(hub.host.name, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleSmall)
                    Icon(Icons.Rounded.UnfoldMore, "Switch host", Modifier.size(16.dp))
                }
            }
            DropdownMenu(pick, { pick = false }) {
                hubs.forEach { h ->
                    val other by h.state.collectAsStateWithLifecycle()
                    DropdownMenuItem({ Text(h.host.name) }, {
                        pick = false
                        other.order.firstOrNull()?.let { c.stack[c.stack.lastIndex] = Screen.Overview(h.host.id, it) }
                    }, enabled = other.order.isNotEmpty())
                }
            }
        }
    }
}

@Composable
private fun TabCard(c: Controller, hub: HostHub, s: SessionView, r: TabRow, current: Boolean) {
    val shape = RoundedCornerShape(20.dp)
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.82f)
                .border(if (current) 2.5.dp else 1.dp, if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
                .padding(if (current) 4.dp else 1.dp).clip(RoundedCornerShape(16.dp)).background(Color(LocalTermTheme.current.background)),
        ) {
            r.pane?.let { Preview(c, hub, s.id, it.blockId) }
            // Sits over the preview, which is a plain view, to catch the tap.
            Box(Modifier.fillMaxSize().clickable(onClickLabel = "Open ${r.title}") { r.pane?.let { c.open(hub, s.id, it.blockId) } })
            RoundButton(Icons.Rounded.Close, "Close ${r.title}", { c.closeTab(hub, s, r.tab) }, Modifier.align(Alignment.TopEnd).padding(6.dp), size = 28.dp)
        }
        Row(Modifier.padding(top = 9.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ProgramTile(r.program, 22.dp, r.others, r.unread)
            Text(r.title, Modifier.padding(start = 9.dp).weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.detail, Modifier.padding(start = 6.dp).weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Draws a terminal's screen without attaching to it, refreshed every few seconds. */
@Composable
private fun Preview(c: Controller, hub: HostHub, sessionId: String, blockId: String) {
    val context = LocalContext.current
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val theme = LocalTermTheme.current
    val fonts = remember(settings.font) { Fonts.load(context, c.graph.store.fontDir, settings.font) }
    var term by remember(blockId) { mutableStateOf<NativeTerminal?>(null) }
    LaunchedEffect(blockId, theme) {
        while (true) {
            val size = runCatching { hub.terminal(sessionId, blockId, "size") }.getOrNull()
            val text = hub.preview(sessionId, blockId)
            val cols = size?.int("columns") ?: 80
            val rows = size?.int("rows") ?: 24
            if (text != null) {
                val t = NativeTerminal()
                t.openLocal(cols, rows)
                t.setTheme(theme)
                t.writeLocal(text.replace(Regex("(?<!\r)\n"), "\r\n").encodeToByteArray())
                val old = term
                term = t
                old?.free()
            }
            delay(4_000)
        }
    }
    DisposableEffect(blockId) { onDispose { term?.free(); term = null } }
    AndroidView(
        factory = { TerminalView(it) },
        update = { v ->
            v.configure(settings.copy(fontSize = 8f), theme, fonts)
            v.showPreview(term)
        },
        modifier = Modifier.fillMaxSize(),
    )
}
