package dev.rexile.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import dev.rexile.data.Settings
import dev.rexile.term.TermTheme

/** One thing that search can find. [spot] is what the row on the page is called, if that isn't its name here. */
internal class Found(val title: String, val page: String, val words: String = "", val spot: String? = title)

private class PageInfo(val id: String, val title: String, val icon: ImageVector, val words: String = "")

private val pages by lazy {
    listOf(
        PageInfo("general", "General", Glyphs.Smartphone), PageInfo("notifications", "Notifications", Glyphs.Bell, "alerts sound"), PageInfo("interface", "Interface", Glyphs.Contrast, "look"),
        PageInfo("themes", "Themes", Glyphs.Palette, "colors ghostty iterm import palette"), PageInfo("terminal", "Terminal", Glyphs.Terminal), PageInfo("keyboard", "Keyboard", Glyphs.Keyboard),
        PageInfo("shortcuts", "Keyboard Shortcuts", Glyphs.Command, "bindings keys hardware init.lua"), PageInfo("keybar", "Key Bar Layout", Glyphs.SlidersHorizontal, "keys esc ctrl reorder"),
        PageInfo("groups", "Shortcut Groups", Glyphs.Layers, "function control agents"), PageInfo("hosts", "Remote Hosts", Glyphs.Globe, "servers computers connect"), PageInfo("ssh", "SSH Key", Glyphs.KeyRound, "public private known hosts trust fingerprint"),
        PageInfo("tailscale", "Tailscale", Glyphs.Network, "vpn tailnet headscale"), PageInfo("developer", "Developer", Glyphs.Wrench), PageInfo("diagnostics", "Diagnostics", Glyphs.Activity, "debug log connection copy report"),
        PageInfo(GUIDE, "Setup Guide", Glyphs.Lightbulb, "onboarding welcome tour help start"), PageInfo("about", "About", Glyphs.Info, "version license open source"),
    )
}

/** Pages that aren't in the list, and the one that leads to them. */
internal val under = mapOf("shortcuts" to "keyboard", "keybar" to "keyboard", "groups" to "keyboard", "ssh" to "hosts", "diagnostics" to "developer")

internal val index = listOf(
    Found("Label", "general", "device name client phone"), Found("Remote Control", "general", "automation cli rex do"), Found("App Icon", "general", "launcher"),
    Found("Activity Notifications", "notifications", "alerts agents"), Found("Needs You", "notifications", "blocked question approval alerts"), Found("Failed", "notifications", "error alerts"), Found("Finished", "notifications", "done alerts"),
    Found("Terminal Notifications", "notifications", "osc 9 777"), Found("Keep Connected", "notifications", "background service battery"), Found("Test alert", "notifications", "try sample", "Alerts on this phone"), Found("Sounds and pop-ups", "notifications", "android channel"),
    Found("Color Scheme", "interface", "dark light auto"), Found("Tint with Theme", "interface"), Found("Closing Last Tab", "interface"), Found("Highlight Active Pane Edges", "interface", "border highlight focus tablet"), Found("Highlight Color", "interface", "border edge"),
    Found("Autobalance Splits", "interface", "panes even"), Found("Animation Style", "interface", "motion panes"), Found("Opening Animation", "interface", "splash"), Found("Match Program Backgrounds", "interface"),
    Found("Match Rex on Your Computer", "themes", "sync follow mac theme"),
    Found("Font", "terminal", "iosevka jetbrains geist import terminal"), Found("Font Size", "terminal", "text"), Found("Line Height", "terminal", "spacing"), Found("Improve Text Contrast", "terminal", "readable"), Found("Force Theme Palette for Text", "terminal"),
    Found("Bold Text Uses Bright Colors", "terminal"), Found("Cursor Style", "terminal", "block bar underline"), Found("Blink Speed", "terminal", "cursor", "Blink Speed, when programs ask for it"), Found("Cursor Shader", "terminal", "trail effect warp comet blaze rainbow"),
    Found("Cursor Thickness", "terminal", spot = "Thickness"), Found("Rounded Cursor", "terminal", "corners", "Rounded Corners"), Found("Smooth Cursor Movement", "terminal", spot = "Smooth Movement"), Found("Force Cursor Style", "terminal", spot = "Force Style"),
    Found("Smooth Scrolling", "terminal"), Found("Smooth Terminal Resizing", "terminal", "reflow preview"), Found("Pinch", "terminal", "zoom gesture two fingers"), Found("Fit Terminals to This Screen", "terminal", "resize size"), Found("Prefer Generated Titles", "terminal"),
    Found("Autocorrect", "keyboard"), Found("Incognito Keyboard", "keyboard", "private learning gboard"), Found("Keep Keyboard Open", "keyboard", "composer"), Found("Open Keyboard Manually", "keyboard"), Found("Suggested Keys", "keyboard", "context smart program"),
    Found("Use Symbols", "keyboard", "key bar labels"), Found("Characters", "keyboard", "symbols"), Found("Joystick", "keyboard", "arrows repeat delay interval"), Found("Haptic Feedback", "keyboard", "vibration"), Found("Key Repeat", "keyboard", "hardware bluetooth"),
    Found("Delay Until Repeat", "keyboard", "hardware"), Found("Repeat Held Letters", "keyboard", "hardware hold accents"),
    Found("Trusted servers", "ssh", "known hosts fingerprint"), Found("Import a private key", "ssh"), Found("Preferred hostname", "tailscale"), Found("Control server", "tailscale", "headscale"), Found("Send Logs to Tailscale", "tailscale"),
    Found("Developer Mode", "developer", "network diagnostics"), Found("Suggest Recent Screenshots", "developer", "composer attach experimental"), Found("Show Over the Screen", "developer", "network overlay"),
)

private fun search(q: String): List<Found> = (pages.map { Found(it.title, it.id, it.words, null) } + index).map { it to fuzzy(q, it.title) * 2 + fuzzy(q, "${it.title} ${it.words}") }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }

/** This phone and its connections, then the pages, each with how things stand. [on] is the page that's open beside the list. */
@Composable
internal fun ColumnScope.SettingsHome(c: Controller, s: Settings, on: String?, go: (page: String, find: String?) -> Unit) {
    var q by c.desk::query
    SearchField(q, { q = it }, "Search settings", Modifier.cascade().padding(bottom = 20.dp))
    if (q.isNotBlank()) return Results(q, go)
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    val links = hubs.map { it.watch { st -> st.link }.value }
    val access = rememberNotificationAccess(c)
    val theme = c.graph.theme(s)
    val blocked = !access.enabled && (s.notifyActivity || s.notifyTerminal)
    Column(Modifier.cascade().padding(bottom = 16.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(rx.card)) {
        Head(c, s, hubs, links, on == "general") { go("general", null) }
        RowDivider(66.dp)
        PageRow("Remote Hosts", hostsNow(hubs, links), on?.let { it == "hosts" }, dot = if (links.any { it == LinkState.Online }) rx.success else null, onClick = { go("hosts", null) }) { IconTile(Glyphs.Globe) }
        RowDivider(66.dp)
        PageRow(
            "Tailscale", when {
                !s.tailscaleEnabled -> "Built-in Tailscale is off"
                ts.error != null -> "Didn’t start"
                ts.connected -> "On your tailnet"
                ts.authUrl != null -> "Waits for you to sign in"
                ts.backend == "NeedsMachineAuth" -> "Waits for approval"
                else -> "Connecting"
            }, on?.let { it == "tailscale" },
            dot = if (!s.tailscaleEnabled) null else if (ts.connected) rx.success else if (ts.error != null) rx.danger else rx.warning, onClick = { go("tailscale", null) },
        ) { IconTile(Glyphs.Network) }
    }
    Pages {
        PageRow(
            "Notifications", when {
                blocked -> "Android blocks them on this phone"
                !s.notifyActivity && !s.notifyTerminal -> "Off"
                !s.notifyActivity -> "Only what programs send themselves"
                else -> listOfNotNull("needs you".takeIf { s.notifyBlocked }, "failed".takeIf { s.notifyError }, "finished".takeIf { s.notifyDone }).joinToString(", ").replaceFirstChar(Char::uppercase).ifEmpty { "On, but for no kind of alert" }
            }, on?.let { it == "notifications" }, dot = if (blocked) rx.warning else null, onClick = { go("notifications", null) },
        ) { IconTile(if (s.notifyActivity || s.notifyTerminal) Glyphs.Bell else Glyphs.BellOff) }
        RowDivider(66.dp)
        PageRow("Interface", if (s.colorScheme == dev.rexile.data.ColorSchemePref.Auto) "Light or dark, as Android is" else "Always ${s.colorScheme.name.lowercase()}", on?.let { it == "interface" }, onClick = { go("interface", null) }) { IconTile(Glyphs.Contrast) }
        RowDivider(66.dp)
        PageRow("Themes", if (s.followRex && s.rexFrom.isNotEmpty()) "${theme.name}, from ${s.rexFrom}" else theme.name, on?.let { it == "themes" }, onClick = { go("themes", null) }) { ThemeTile(theme) }
        RowDivider(66.dp)
        PageRow("Terminal", "${s.font}, ${"%.1f".format(s.fontSize).removeSuffix(".0").removeSuffix(",0")}", on?.let { it == "terminal" }, onClick = { go("terminal", null) }) { PromptTile(theme) }
        RowDivider(66.dp)
        PageRow("Keyboard", "${count(s.barKeys.count { it != BarKey.Palette.id }, "key")} on the bar", on?.let { it == "keyboard" }, onClick = { go("keyboard", null) }) { IconTile(Glyphs.Keyboard) }
    }
    Pages {
        PageRow("Developer", if (s.developerMode) "Developer Mode is on" else "Diagnostics", on?.let { it == "developer" }, onClick = { go("developer", null) }) { IconTile(Glyphs.Wrench) }
        RowDivider(66.dp)
        PageRow("Setup Guide", "Everything the app can do, once more", on?.let { false }, onClick = { go(GUIDE, null) }) { IconTile(Glyphs.Lightbulb) }
        RowDivider(66.dp)
        PageRow("About", "Rexile ${BuildConfig.VERSION_NAME}", on?.let { it == "about" }, onClick = { go("about", null) }) { Box(Modifier.size(34.dp), Alignment.Center) { Mascot(34.dp) } }
    }
}

@Composable
private fun Pages(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.cascade().padding(bottom = 16.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(rx.card), content = content)

private fun hostsNow(hubs: List<HostHub>, links: List<LinkState>): String {
    val on = hubs.indices.filter { hubs[it].host.enabled }
    val up = on.filter { links[it] == LinkState.Online }
    return when {
        hubs.isEmpty() -> "None yet"
        on.isEmpty() -> "All turned off"
        hubs.size == 1 -> if (up.size == 1) "${hubs[0].host.name} is online" else if (links[0] == LinkState.Failed) "${hubs[0].host.name} can’t be reached" else "Connecting to ${hubs[0].host.name}"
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
            Text(state, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

/** This phone, and lines to the computers it's connected to. */
@Composable
private fun Head(c: Controller, s: Settings, hubs: List<HostHub>, links: List<LinkState>, on: Boolean, onOpen: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val back by animateColorAsState(if (on) rx.accentSoft else rx.accentSoft.copy(alpha = 0f), moving(Motion.tint()), label = "page")
    val label = s.deviceLabel.ifBlank { Build.MODEL ?: "This phone" }
    val shown = hubs.take(3)
    val guard = LocalGuard.current
    val beside = LocalBeside.current
    fun open(h: HostHub) {
        val go = { if (beside) c.turnTo(Screen.Settings("hosts")); c.push(Screen.HostEditor(h.host.id)) }
        guard.ask?.invoke(go) ?: go()
    }
    Column(Modifier.padding(6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(back).clickable(source, LocalIndication.current, onClickLabel = "General", role = Role.Button, onClick = onOpen).semantics { selected = on }.padding(start = 10.dp, end = 6.dp, top = 12.dp, bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(s.appIcon, 62.dp, Modifier.springy(source, 0.92f))
            val tall = 40.dp
            Wires(links.take(3), tall, Modifier.weight(1f).height(tall * shown.size.coerceAtLeast(1)))
            Column(Modifier.widthIn(max = 190.dp)) {
                shown.forEachIndexed { i, h -> HostPeg(h, links[i], tall) { open(h) } }
                if (hubs.isEmpty()) Row(Modifier.height(tall).clip(CircleShape).clickable(role = Role.Button) { c.pairing = true }.padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(30.dp).border(1.25.dp, rx.stroke, CircleShape), Alignment.Center) { Icon(Glyphs.Plus, null, Modifier.size(15.dp), tint = rx.secondary) }
                    Text("Connect a host", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = rx.secondary)
                }
            }
        }
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Label, app icon, Remote Control", Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
            }
            if (!beside) Icon(Glyphs.ChevronRight, null, Modifier.leaning(source).padding(end = 4.dp).size(17.dp), tint = rx.tertiary)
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

@Composable
private fun Results(q: String, go: (String, String?) -> Unit) {
    val hits = remember(q) { search(q) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    if (hits.isEmpty()) return EmptyState("No setting matches “$q”", "Try another word, such as cursor, alerts or keys.")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(rx.card)) {
        hits.take(30).forEachIndexed { i, f ->
            key(f.page, f.title) {
                if (i > 0) RowDivider(66.dp)
                val page = pages.first { it.id == f.page }
                val way = listOfNotNull(under[f.page]?.let { u -> pages.first { it.id == u }.title }, page.title.takeIf { f.spot != null }).joinToString(" › ")
                SettingRow(f.title, way.ifEmpty { null }, { IconTile(page.icon) }, onClick = { focus.clearFocus(); go(f.page, f.spot) })
            }
        }
    }
}
