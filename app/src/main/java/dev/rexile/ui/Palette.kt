package dev.rexile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.rexile.core.Program
import dev.rexile.core.arr
import dev.rexile.core.objects
import dev.rexile.core.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.put

private class Entry(val title: String, val detail: String, val search: String, val program: Program? = null, val run: () -> Unit)

/** Scores a fuzzy match: 0 for none, more for runs and word starts. */
fun fuzzy(query: String, text: String): Int {
    if (query.isBlank()) return 1
    val q = query.trim().lowercase()
    val t = text.lowercase()
    val at = t.indexOf(q)
    if (at >= 0) return 1000 - minOf(at, 400) + if (at == 0 || !t[at - 1].isLetterOrDigit()) 300 else 0
    var score = 1
    var i = 0
    var last = -2
    for (ch in q) {
        if (ch == ' ') continue
        val n = t.indexOf(ch, i)
        if (n < 0) return 0
        score += if (n == last + 1) 12 else if (n == 0 || !t[n - 1].isLetterOrDigit()) 8 else 1
        last = n
        i = n + 1
    }
    return score
}

@Composable
fun CommandPalette(c: Controller) {
    var query by remember { mutableStateOf("") }
    var index by remember { mutableIntStateOf(0) }
    var server by remember { mutableStateOf<List<Entry>>(emptyList()) }
    val focus = remember { FocusRequester() }
    fun close() { c.palette = false }

    LaunchedEffect(Unit) {
        focus.requestFocus()
        // Actions from the server's config file and from its blocks, which Rex shows here too.
        val p = c.place() ?: return@LaunchedEffect
        val list = runCatching { p.hub.call("client.keymap") { put("actions", JsonArray(emptyList())) } }.getOrNull()?.arr("actions")?.objects().orEmpty()
        server = list.mapNotNull { a ->
            val name = a.str("name") ?: return@mapNotNull null
            // Block methods without a title aren't meant for people, and the terminal's own are listed already.
            if (name.startsWith("com.superlogical.terminal.") || (a.str("title") == null && '.' in name)) return@mapNotNull null
            Entry(a.str("title") ?: name, a.str("category") ?: "Actions", "${a.str("title")} $name ${a.str("keywords").orEmpty()}") {
                c.attempt {
                    p.hub.call("client.action", 35_000) {
                        put("action", name)
                        put("origin", "palette")
                        put("session_id", p.session.id)
                        put("block_id", p.pane.blockId)
                    }
                }
            }
        }
    }
    val own = remember { c.actions.filter { it.enabled() }.map { a -> Entry(a.title, a.category, "${a.title} ${a.category} ${a.keywords}") { a.run(null) } } }
    val panes = remember {
        c.graph.hubs.value.flatMap { h ->
            val st = h.state.value
            st.sessions.flatMap { s ->
                s.tabs.map { TabRow(it, st, true) }.mapNotNull { r ->
                    val pane = r.pane ?: return@mapNotNull null
                    Entry("${r.title}  ${r.detail}".trim(), "${s.label} · ${h.host.name}", "${r.title} ${r.detail} ${s.label} ${h.host.name}", r.program) { c.open(h, s.id, pane.blockId) }
                }
            }
        }
    }
    val hits = remember(query, server) {
        (own + server + panes).map { it to fuzzy(query, it.search) }.filter { it.second > 0 }
            .let { l -> if (query.isBlank()) l else l.sortedByDescending { it.second } }.map { it.first }
    }
    fun run(e: Entry) { close(); e.run() }

    Dialog(::close, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = ::close).statusBarsPadding().imePadding().padding(14.dp), contentAlignment = Alignment.TopCenter) {
            Surface(Modifier.widthIn(max = 620.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 16.dp) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 17.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        BasicTextField(
                            query, { query = it; index = 0 }, singleLine = true, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { hits.getOrNull(index)?.let(::run) }),
                            modifier = Modifier.weight(1f).padding(start = 12.dp).focusRequester(focus).onPreviewKeyEvent {
                                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (it.key) {
                                    Key.DirectionDown -> { index = (index + 1).coerceAtMost(hits.lastIndex.coerceAtLeast(0)); true }
                                    Key.DirectionUp -> { index = (index - 1).coerceAtLeast(0); true }
                                    Key.Enter -> { hits.getOrNull(index)?.let(::run); true }
                                    Key.Escape -> { close(); true }
                                    else -> false
                                }
                            },
                            decorationBox = { inner -> if (query.isEmpty()) Text("Run a command or jump to a tab", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.outline); inner() },
                        )
                    }
                    RowDivider(0.dp)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp).padding(vertical = 6.dp)) {
                        itemsIndexed(hits) { i, e ->
                            Row(
                                Modifier.fillMaxWidth().background(if (i == index) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .clickable { run(e) }.padding(horizontal = 20.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                e.program?.let { Box(Modifier.padding(end = 12.dp).size(24.dp)) { ProgramTile(it, 24.dp) } }
                                Text(e.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(e.detail, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                        if (hits.isEmpty()) item { Text("Nothing matches “$query”.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}
