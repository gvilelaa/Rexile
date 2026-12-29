package dev.rexile.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.BuildConfig
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.count
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.term.TermTheme

/** The search field stays in reach while the list scrolls. Returning from a result restores its position. */
@Composable
internal fun SettingsHome(c: Controller, s: Settings, selected: Screen?, onBack: () -> Unit, go: (String, String?) -> Unit) {
    val desk = c.desk
    val q = desk.query
    val focus = LocalFocusManager.current
    val hits = remember(q) { searchSettings(q) }
    fun change(text: String) {
        desk.query = text
        desk.results.requestScrollToItem(0)
    }
    fun clear() {
        change("")
        focus.clearFocus()
    }
    fun open(page: String, spot: String?) {
        focus.clearFocus()
        go(page, spot)
    }
    // Editors and deeper pages still own Back when the search is in the other pane.
    val top = c.current
    BackHandler(q.isNotEmpty() && top is Screen.Settings && (top.page == "root" || selected != null && !hasUnder(c))) { clear() }
    // A phone in landscape has little room for results above the keyboard.
    val inline = LocalConfiguration.current.run { screenHeightDp < 480 && screenWidthDp >= 520 } && selected == null
    @Composable fun search(modifier: Modifier) = SearchField(q, ::change, "Search settings", modifier, onAction = {
        hits.firstOrNull()?.let { open(it.page, it.spot) }
    })
    Page("Settings", { if (q.isNotEmpty()) clear() else onBack() }, scroll = false, actions = {
        if (inline) search(Modifier.widthIn(max = 280.dp))
    }) {
        if (!inline) search(Modifier.padding(top = 4.dp, bottom = 12.dp))
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp
        if (q.isBlank()) {
            Column(Modifier.fillMaxSize().imePadding().verticalScroll(desk.home).padding(bottom = bottom)) {
                Categories(c, s, selected?.let(::pageOf)) { open(it, null) }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().imePadding(), desk.results, contentPadding = PaddingValues(bottom = bottom)) {
                if (hits.isEmpty()) item {
                    EmptyState("No matching settings", "Try cursor, alerts or keys.", size = 72.dp) {
                        BigButton("Clear search", ::clear, main = false, quiet = rx.card)
                    }
                } else if (!inline) item {
                    Text(count(hits.size, "result"), Modifier.padding(start = 12.dp, bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelLarge, color = rx.secondary)
                }
                itemsIndexed(hits, key = { _, hit -> hit.title }) { i, hit ->
                    val topEdge = if (i == 0) 22.dp else 0.dp
                    val bottomEdge = if (i == hits.lastIndex) 22.dp else 0.dp
                    Column(Modifier.clip(RoundedCornerShape(topEdge, topEdge, bottomEdge, bottomEdge)).background(rx.card)) {
                        if (i > 0) RowDivider(66.dp)
                        val on = selected?.let { it == Screen.Settings(hit.page, hit.spot) || it == Screen.Settings() && hit.page == "general" && hit.spot == null }
                        PageRow(hit.title, hit.breadcrumb(), on, onClick = { open(hit.page, hit.spot) }) { IconTile(pageIcon(hit.page)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Categories(c: Controller, s: Settings, on: String?, go: (String) -> Unit) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    val links = hubs.map { it.watch { st -> st.link }.value }
    val access = rememberNotificationAccess(c)
    val alerts = alertSummary(s, access)
    val theme = c.graph.theme(s)

    @Composable fun entry(page: String, summary: String, dot: Color? = null, icon: @Composable () -> Unit = { IconTile(pageIcon(page)) }) {
        val active = on == page
        val bring = if (active) remember { BringIntoViewRequester() } else null
        if (bring != null) LaunchedEffect(bring) {
            withFrameNanos { }
            bring.bringIntoView()
        }
        Box(if (bring != null) Modifier.bringIntoViewRequester(bring) else Modifier) {
            PageRow(settingsPages.getValue(page).title, summary, on?.let { active }, dot, { go(page) }, icon)
        }
    }

    Group {
        if (on == null) Head(c, s, hubs, links) { go("general") }
        else entry("general", s.deviceLabel.ifBlank { Build.MODEL ?: "This device" }) { AppIcon(s.appIcon, 34.dp) }
        RowDivider(66.dp)
        entry("notifications", alerts.summary, if (alerts.blocked) rx.warning else null) {
            IconTile(if (alerts.enabled) Glyphs.Bell else Glyphs.BellOff)
        }
    }
    Group("Connections") {
        val online = hubs.indices.any { hubs[it].host.enabled && links[it] == LinkState.Online }
        val failed = hubs.indices.any { hubs[it].host.enabled && links[it] == LinkState.Failed }
        entry("hosts", hostsNow(hubs, links), if (failed) rx.danger else if (online) rx.success else null) { IconTile(Glyphs.Globe) }
        RowDivider(66.dp)
        entry("tailscale", when {
            !s.tailscaleEnabled -> "Off"
            ts.error != null -> "Couldn’t connect"
            ts.connected -> "On your tailnet"
            ts.authUrl != null -> "Sign in to continue"
            ts.backend == "NeedsMachineAuth" -> "Waiting for approval"
            else -> "Connecting"
        }, when {
            !s.tailscaleEnabled -> null
            ts.error != null -> rx.danger
            ts.connected -> rx.success
            ts.authUrl != null || ts.backend == "NeedsMachineAuth" -> rx.warning
            else -> rx.accent
        })
    }
    Group("Terminal and input") {
        entry("terminal", "${s.font} · ${"%.1f".format(s.fontSize).removeSuffix(".0").removeSuffix(",0")} sp") { PromptTile(theme) }
        RowDivider(66.dp)
        entry("keyboard", "${count(s.barKeys.count { it != BarKey.Palette.id }, "key")} on the bar · Shortcuts")
    }
    Group("Appearance") {
        entry("interface", when (s.colorScheme) {
            ColorSchemePref.Auto -> "Follows Android"
            ColorSchemePref.Light -> "Light mode"
            ColorSchemePref.Dark -> "Dark mode"
        }) { IconTile(Glyphs.Contrast) }
        RowDivider(66.dp)
        entry("themes", if (s.followRex && s.rexFrom.isNotEmpty()) "${theme.name} · ${s.rexFrom}" else theme.name) { ThemeTile(theme) }
    }
    Group("Help and more") {
        entry(GUIDE, "Take the Rexile tour")
        RowDivider(66.dp)
        entry("developer", if (s.developerMode) "Developer Mode on · Diagnostics" else "Diagnostics and experiments") { IconTile(Glyphs.Wrench) }
        RowDivider(66.dp)
        entry("about", "Rexile ${BuildConfig.VERSION_NAME}") { Box(Modifier.size(34.dp), Alignment.Center) { Mascot(34.dp) } }
    }
}

private fun hostsNow(hubs: List<HostHub>, links: List<LinkState>): String {
    val on = hubs.indices.filter { hubs[it].host.enabled }
    val up = on.filter { links[it] == LinkState.Online }
    return when {
        hubs.isEmpty() -> "Connect a computer"
        on.isEmpty() -> "All turned off"
        hubs.size == 1 -> "${linkWord(true, links[0])} · ${hubs[0].host.name}"
        else -> "${up.size} of ${hubs.size} online"
    }
}

/** A page in the list. [on] is null where the list is a page itself, and says otherwise whether this one is open beside it. */
@Composable
private fun PageRow(title: String, state: String, on: Boolean?, dot: Color? = null, onClick: () -> Unit, tile: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val back by animateColorAsState(if (on == true) rx.accentSoft else rx.accentSoft.copy(alpha = 0f), moving(Motion.tint()), label = "page")
    Row(
        // Beside its page the mark lies inside the card, and what's in the row stays where it was.
        Modifier.fillMaxWidth().then(if (on == null) Modifier else Modifier.padding(horizontal = 6.dp, vertical = 3.dp).clip(RoundedCornerShape(16.dp))).background(back).then(if (on == null) Modifier.clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick) else Modifier.selectable(on, source, LocalIndication.current, role = Role.Tab, onClick = onClick))
            .heightIn(min = if (on == null) 64.dp else 58.dp).padding(horizontal = if (on == null) 16.dp else 10.dp, vertical = if (on == null) 10.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.springy(source, 0.88f)) {
            tile()
            if (dot != null) Box(Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).pop(dot).size(13.dp).clip(CircleShape).background(rx.card).padding(2.dp).clip(CircleShape).background(dot))
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
            if (state.isNotEmpty()) Text(state, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (on == null) Icon(Glyphs.ChevronRight, null, Modifier.leaning(source).padding(start = 6.dp).size(17.dp), tint = rx.tertiary)
    }
}

/** The theme's own colors on its own background. */
@Composable
private fun ThemeTile(t: TermTheme) = Canvas(Modifier.size(34.dp).clip(RoundedCornerShape(34.dp * 0.3f)).background(Color(t.background)).border(0.75.dp, rx.stroke, RoundedCornerShape(34.dp * 0.3f))) {
    listOf(1, 3, 2, 4).forEachIndexed { i, n -> drawCircle(Color(t.ansi[n]), 4.dp.toPx(), center + Offset((i % 2 * 2 - 1) * 5.5.dp.toPx(), (i / 2 * 2 - 1) * 5.5.dp.toPx())) }
}

@Composable
private fun PromptTile(t: TermTheme) = Row(
    Modifier.size(34.dp).clip(RoundedCornerShape(34.dp * 0.3f)).background(Color(t.background)).border(0.75.dp, rx.stroke, RoundedCornerShape(34.dp * 0.3f)), Arrangement.Center, Alignment.CenterVertically,
) {
    Icon(Glyphs.ChevronRight, null, Modifier.size(15.dp), tint = Color(t.ansi[2]))
    Box(Modifier.size(6.dp, 13.dp).background(Color(t.cursor)))
}

@Composable
internal fun AppIcon(id: String, size: Dp, modifier: Modifier = Modifier) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val image = remember(id, resources) { resources.getDrawable((icons.firstOrNull { it.first == id } ?: icons[0]).second.second, null).toBitmap(288, 288).asImageBitmap() }
    Image(image, null, modifier.size(size))
}

/** This device and its most prominent connections on the single-pane home page. */
@Composable
private fun Head(c: Controller, s: Settings, hubs: List<HostHub>, links: List<LinkState>, onOpen: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val label = s.deviceLabel.ifBlank { Build.MODEL ?: "This device" }
    val shown = hubs.take(3)
    Column(Modifier.padding(6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(source, LocalIndication.current, onClickLabel = "General", role = Role.Button, onClick = onOpen).padding(start = 10.dp, end = 6.dp, top = 12.dp, bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(s.appIcon, 62.dp, Modifier.springy(source, 0.92f))
            val tall = 48.dp
            Wires(shown.mapIndexed { i, h -> if (h.host.enabled) links[i] else LinkState.Off }, tall, Modifier.weight(1f).height(tall * shown.size.coerceAtLeast(1)))
            Column(Modifier.widthIn(max = 230.dp).fillMaxWidth(0.8f)) {
                shown.forEachIndexed { i, h -> HostPeg(h, links[i], tall) { c.push(Screen.HostEditor(h.host.id)) } }
                if (hubs.isEmpty()) Row(Modifier.height(tall).clip(CircleShape).clickable(role = Role.Button) { c.pairing = true }.padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(30.dp).border(1.25.dp, rx.stroke, CircleShape), Alignment.Center) { Icon(Glyphs.Plus, null, Modifier.size(15.dp), tint = rx.secondary) }
                    Text("Add host", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelLarge, color = rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("General", style = MaterialTheme.typography.titleMedium)
                Text("$label · App icon and remote control", Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(Glyphs.ChevronRight, null, Modifier.leaning(source).padding(end = 4.dp).size(17.dp), tint = rx.tertiary)
        }
    }
}

@Composable
private fun HostPeg(h: HostHub, link: LinkState, tall: Dp, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val state = linkWord(h.host.enabled, link)
    Row(Modifier.height(tall).clip(CircleShape).clickable(source, null, role = Role.Button, onClick = onClick).padding(end = 6.dp).semantics { stateDescription = state }, verticalAlignment = Alignment.CenterVertically) {
        val tone = linkTone(h.host.enabled, link)
        Box(Modifier.springy(source, 0.86f).size(30.dp).clip(CircleShape).background(rx.control).border(1.5.dp, tone, CircleShape), Alignment.Center) { Icon(h.host.icon.vector(), null, Modifier.size(15.dp), tint = if (link == LinkState.Online) rx.content else rx.secondary) }
        Text(h.host.name, Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = if (link == LinkState.Online) rx.content else rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun linkWord(enabled: Boolean, link: LinkState) = if (!enabled) "Off" else when (link) {
    LinkState.Off -> "Not connected"
    LinkState.Connecting -> "Connecting"
    LinkState.Online -> "Online"
    LinkState.Reconnecting -> "Reconnecting"
    LinkState.Failed -> "Can’t be reached"
}

@Composable
internal fun linkTone(enabled: Boolean, link: LinkState): Color = if (!enabled) rx.stroke else when (link) {
    LinkState.Off -> rx.stroke
    LinkState.Connecting, LinkState.Reconnecting -> rx.accent
    LinkState.Online -> rx.success
    LinkState.Failed -> rx.danger
}

/** A line to each host: whole when it's online, on its way there while it connects, and broken when it can't. */
@Composable
private fun Wires(links: List<LinkState>, tall: Dp, modifier: Modifier) {
    val busy = links.any { it == LinkState.Connecting || it == LinkState.Reconnecting }
    var time by remember { mutableLongStateOf(0L) }
    if (busy && animated()) Ticks(40) { time = it }
    val tones = links.map { linkTone(true, it) }
    val none = rx.stroke
    val start = if (links.any { it == LinkState.Online }) rx.success else none
    val path = remember { Path() }
    Canvas(modifier.padding(horizontal = 6.dp)) {
        val w = 1.75.dp.toPx()
        val dash = 5.dp.toPx()
        val n = links.size.coerceAtLeast(1)
        repeat(n) { i ->
            val y = tall.toPx() * (i + 0.5f)
            path.rewind()
            path.moveTo(0f, center.y)
            path.cubicTo(size.width * 0.55f, center.y, size.width * 0.45f, y, size.width, y)
            val link = links.getOrNull(i)
            val effect = when (link) {
                LinkState.Online -> null
                LinkState.Connecting, LinkState.Reconnecting -> PathEffect.dashPathEffect(floatArrayOf(dash, dash), -(time % 800L) / 800f * dash * 2)
                else -> PathEffect.dashPathEffect(floatArrayOf(w * 0.1f, dash * 1.4f))
            }
            drawPath(path, tones.getOrElse(i) { none }, style = Stroke(w, cap = StrokeCap.Round, pathEffect = effect))
        }
        drawCircle(start, 3.dp.toPx(), Offset(0f, center.y))
    }
}
