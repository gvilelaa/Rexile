package dev.rexile.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.BuildConfig
import dev.rexile.core.Event
import dev.rexile.core.HISTORY_LIMIT
import dev.rexile.core.HistoryEntry
import dev.rexile.core.HostHub
import dev.rexile.core.HostState
import dev.rexile.core.LinkState
import dev.rexile.core.Return
import dev.rexile.core.count
import dev.rexile.core.words
import dev.rexile.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun DeveloperPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    Group {
        SettingRow("Diagnostics", "Check connections, reconnect or copy a report", { IconTile(Glyphs.Activity) }, onClick = { c.push(Screen.Settings("diagnostics")) })
        RowDivider(64.dp)
        ToggleRow("Developer Mode", s.developerMode, "Show experimental features and the network overlay") { v -> set { it.copy(developerMode = v) } }
    }
    SearchHint(s.developerMode, "Developer Mode", "Suggest Recent Screenshots", "Show Over the Screen")
    Reveal(s.developerMode) {
        Group("Experimental") {
            ToggleRow("Suggest Recent Screenshots", s.suggestScreenshots, "Offers a screenshot you just took while the composer is open") { v -> set { it.copy(suggestScreenshots = v) } }
        }
        Group("Network diagnostics") {
            ToggleRow("Show Over the Screen", s.networkOverlay) { v -> set { it.copy(networkOverlay = v) } }
            hubs.forEach { h ->
                val st by h.state.collectAsStateWithLifecycle()
                RowDivider()
                SettingRow(h.host.name, listOfNotNull(st.link.name, st.route, st.error, count(st.drops, "drop"), h.clientId).joinToString("\n"))
            }
        }
    }
}

@Composable
internal fun DiagnosticsPage(c: Controller) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    val network by c.graph.network.collectAsStateWithLifecycle()
    val forwards by c.graph.activeForwards.collectAsStateWithLifecycle()
    Group(footer = "The report has versions, addresses and connection errors. It has no passwords, keys or terminal text.") {
        CopyRow("Copy debug info") { c.copy(c.debugInfo()) }
    }
    Group("This device") {
        SettingRow("Network", icon = { Icon(if (network) Glyphs.CircleCheck else Glyphs.WifiOff, null, Modifier.size(20.dp), tint = if (network) rx.success else rx.danger) }, value = if (network) "Available" else "None")
        RowDivider()
        SettingRow("Built-in Tailscale", ts.error, { Icon(Glyphs.Network, null, Modifier.size(20.dp), tint = if (ts.error != null) rx.danger else if (ts.connected) rx.success else rx.tertiary) }, value = if (ts.running) ts.backend else "Off")
    }
    hubs.forEach { h -> key(h.host.id) { HubFacts(c, h) } }
    if (forwards.isNotEmpty()) Group("Port forwards", "Tap one to close it.") {
        c.graph.forwards().forEachIndexed { i, f -> if (i > 0) RowDivider(); SettingRow("${f.remote} on ${f.host}", "localhost:${f.local} on this device", chevron = false, onClick = { c.graph.closeForward(f.key) }) { Icon(Glyphs.Close, null, Modifier.size(17.dp), tint = rx.secondary) } }
    }
    if (ts.log.isNotEmpty()) Group("Tailscale log") {
        Text(ts.log.takeLast(60).joinToString("\n"), Modifier.padding(14.dp), style = MaterialTheme.typography.labelSmall.copy(fontFamily = LocalMono.current, lineHeight = 16.sp), color = rx.secondary)
        RowDivider()
        CopyRow("Copy log") { c.copy(ts.log.joinToString("\n")) }
    }
}

@Composable
private fun HubFacts(c: Controller, h: HostHub) {
    val st by h.state.collectAsStateWithLifecycle()
    val keys by h.keymap.collectAsStateWithLifecycle()
    Group(h.host.name) {
        SettingRow(
            linkWord(h.host.enabled, st.link), st.route ?: st.error, { Box(Modifier.size(20.dp), Alignment.Center) { Box(Modifier.size(11.dp).clip(CircleShape).background(linkTone(h.host.enabled, st.link))) } },
            value = if (h.host.enabled && st.link == LinkState.Online && h.rttMs > 0) "${h.rttMs} ms" else null,
        )
        RowDivider()
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 14.dp)) {
            val columns = if (maxWidth < 352.dp * LocalDensity.current.fontScale) 2 else 4
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Fact(st.serverVersion ?: "–", "Rex", Modifier.weight(1f))
                Fact("${st.order.size}", if (st.order.size == 1) "session" else "sessions", Modifier.weight(1f))
                Fact("${st.blocks.size}", if (st.blocks.size == 1) "terminal" else "terminals", Modifier.weight(1f))
                Fact("${st.drops}", if (st.drops == 1) "drop" else "drops", Modifier.weight(1f))
            }
        }
        RowDivider()
        st.apiRevision?.let { SettingRow("API revision", value = "$it"); RowDivider() }
        keys?.let { k ->
            SettingRow("Config file", k.path, value = if (k.problems.isEmpty()) null else count(k.problems.size, "problem"), onClick = { c.push(Screen.Settings("shortcuts")) })
            RowDivider()
        }
        HistoryRow(c, h, st)
        RowDivider()
        SettingRow("Reconnect", icon = { Icon(Glyphs.Refresh, null, Modifier.size(20.dp), tint = rx.accent) }, chevron = false, onClick = { h.restart() })
    }
}

@Composable
private fun HistoryRow(c: Controller, h: HostHub, st: HostState) {
    val entries by h.history.entries.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    SettingRow("Connection History", icon = { Icon(Glyphs.History, null, Modifier.size(20.dp), tint = rx.accent) }, value = count(entries.size, "event"), onClick = { open = true })
    if (open) RexSheet({ open = false }, "Connection history", h.host.name, container = rx.page, scroll = false) {
        if (entries.isEmpty()) EmptyState("Nothing yet", "Network changes, trips to the background and reconnections show up here.")
        else LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth()) {
            item {
                Group(footer = "The last $HISTORY_LIMIT events since Rexile started, newest first. The copy has terminal numbers, and no names, addresses or terminal text.") {
                    CopyRow("Copy history") { c.copy(c.historyReport(h, entries)) }
                    RowDivider()
                    SettingRow("Clear history", icon = null, danger = true, chevron = false, onClick = { h.history.clear() }) { Icon(Glyphs.Trash, null, Modifier.size(19.dp), tint = rx.danger) }
                }
            }
            items(entries.asReversed(), { it.id }) { HistoryLine(it, st) }
        }
    }
}

@Composable
private fun HistoryLine(e: HistoryEntry, st: HostState) {
    val (what, facts) = remember(e) { e.event.words() }
    val (icon, tint) = when (val it = e.event) {
        is Event.Network -> if (it.now == null) Glyphs.WifiOff to rx.danger else Glyphs.Network to rx.secondary
        Event.Away -> Glyphs.Moon to rx.secondary
        is Event.Back -> Glyphs.Smartphone to rx.secondary
        is Event.Connected -> Glyphs.CircleCheck to rx.success
        is Event.Unreached, is Event.Stuck -> Glyphs.CircleX to rx.danger
        is Event.Lost -> Glyphs.Unplug to rx.danger
        is Event.Stopped -> Glyphs.Power to rx.secondary
        is Event.Returned -> if (it.how == Return.Resumed) Glyphs.CircleCheck to rx.success else Glyphs.Refresh to rx.accent
        is Event.Ended -> Glyphs.CircleStop to rx.secondary
    }
    // The name helps here, and only here. The report has the number alone.
    val name = e.block?.let { id -> st.findBlock(id)?.let { paneName(it.third, st.blocks[id]) } }
    val time = remember(e) {
        val day = if (android.text.format.DateUtils.isToday(e.at)) "" else "MMM d, "
        java.text.SimpleDateFormat("${day}HH:mm:ss", java.util.Locale.ENGLISH).format(java.util.Date(e.at))
    }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 9.dp)) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(18.dp), tint = tint)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(what, style = MaterialTheme.typography.bodyMedium)
            Text(listOfNotNull(time, name, facts).joinToString(" · "), Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        }
    }
}

@Composable
private fun Fact(value: String, name: String, modifier: Modifier) = Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
    Text(value, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    Text(name, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary, textAlign = TextAlign.Center)
}

// ---- About ----

/** Something that Rexile is built with. Its license is among the assets, or on the project's own page. */
private class Work(val name: String, val terms: String, val by: String, val text: List<String> = emptyList(), val link: String? = null)

private val works = listOf(
    Work("libghostty-vt", "MIT", "Mitchell Hashimoto, Ghostty contributors", link = "https://github.com/ghostty-org/ghostty/blob/main/LICENSE"),
    Work("Tailscale tsnet", "BSD-3-Clause", "Tailscale Inc", link = "https://github.com/tailscale/tailscale/blob/main/LICENSE"),
    Work("JSch", "BSD-3-Clause", "JCraft, Jeremy Norris, Matthias Wiedemann", link = "https://github.com/mwiede/jsch/blob/master/LICENSE.txt"),
    Work("OkHttp", "Apache-2.0", "Square", link = "https://github.com/square/okhttp/blob/master/LICENSE.txt"),
    Work("ZXing", "Apache-2.0", "ZXing authors", link = "https://github.com/zxing/zxing/blob/master/LICENSE"),
    Work("Bouncy Castle", "MIT", "Legion of the Bouncy Castle", link = "https://www.bouncycastle.org/about/license/"),
    Work("Inter, JetBrains Mono, Geist Mono, Iosevka", "SIL OFL 1.1", "Their authors", listOf("fonts/LICENSE-Inter.txt", "fonts/LICENSE-JetBrainsMono.txt", "fonts/LICENSE-GeistMono.txt", "fonts/LICENSE-IosevkaTerm.txt")),
    Work("Nerd Fonts symbols", "MIT", "Ryan L McIntyre", listOf("fonts/LICENSE-NerdFontsSymbolsOnly.txt")),
    Work("Lucide icons", "ISC", "Lucide contributors", listOf("fonts/LICENSE-Lucide.txt")),
    Work("Simple Icons", "CC0 1.0", "Marks belong to their owners", listOf("licenses/simple-icons-CC0.md")),
    Work("Program icons", "Their owners’ own", "Credits for each", listOf("licenses/program-icons.txt")),
    Work("iTerm2-Color-Schemes", "MIT", "Mark Badolato and contributors", listOf("licenses/iterm2-color-schemes-MIT.txt")),
)

@Composable
internal fun AboutPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    var reading by remember { mutableStateOf<Work?>(null) }
    Box(Modifier.cascade().fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(30.dp)), contentAlignment = Alignment.Center) {
        Aurora(rx.isDark, Modifier.matchParentSize(), moving = animated())
        Column(Modifier.padding(top = 30.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Pet(148.dp)
            Text("Rexile", Modifier.padding(top = 10.dp).semantics { heading() }, style = MaterialTheme.typography.displaySmall, color = Color.White)
            Text("Version ${BuildConfig.VERSION_NAME}", Modifier.padding(top = 9.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.26f)).padding(horizontal = 13.dp, vertical = 5.dp), style = MaterialTheme.typography.labelLarge, color = Color.White)
        }
    }
    Text(
        "Rexile is an independent Android client for Rex by Superlogical. Superlogical didn’t make or endorse Rexile. Rexile connects only to the servers you add, and to GitHub when you check for updates. It has no accounts, analytics or crash reporting.",
        Modifier.cascade().padding(horizontal = 16.dp).padding(bottom = 22.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, textAlign = TextAlign.Start,
    )
    UpdatesGroup(c, s, set)
    Group {
        CopyRow("Copy version info", "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}") { c.copy("Rexile ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE}), ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})") }
        RowDivider()
        SettingRow("Source code", "Under the Apache License 2.0", onClick = { c.visit("https://github.com/gvilelaa/Rexile") })
    }
    Group("Open source", "Tap one to read its license.") {
        works.forEachIndexed { i, w ->
            if (i > 0) RowDivider()
            SettingRow(w.name, w.by, value = w.terms, onClick = { if (w.link != null) c.visit(w.link) else reading = w })
        }
    }
    reading?.let { w ->
        val text by produceState<String?>(null, w) { value = withContext(Dispatchers.IO) { w.text.joinToString("\n\n\n") { p -> runCatching { c.context.assets.open(p).use { it.readBytes().decodeToString() } }.getOrDefault("") }.trim() } }
        RexSheet({ reading = null }, w.name, w.terms) {
            val t = text
            if (t == null) repeat(5) { Skeleton(Modifier.padding(vertical = 5.dp).fillMaxWidth(if (it == 4) 0.5f else 1f).height(14.dp)) }
            else Text(t, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(rx.well).padding(16.dp), style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current, lineHeight = 18.sp), color = rx.secondary)
        }
    }
}
