package dev.rexile.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.count
import dev.rexile.BuildConfig
import dev.rexile.Notifier
import dev.rexile.R
import dev.rexile.core.KeyInput
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.net.Address
import dev.rexile.data.*
import dev.rexile.net.DeviceKey
import dev.rexile.net.SshLink
import dev.rexile.net.TailStatus
import dev.rexile.net.defaultTailnetName
import dev.rexile.term.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Not a page of its own, but the setup without the connection. */
private const val GUIDE = "guide"

private class Found(val title: String, val page: String, val words: String = "")

private val index = listOf(
    Found("Label", "general", "device name client"), Found("Remote Control", "general", "automation cli rex do"), Found("App Icon", "general"),
    Found("Setup Guide", GUIDE, "onboarding welcome tour help start"), Found("Notifications", "notifications", "alerts blocked error done sound"), Found("Terminal Notifications", "notifications", "osc 9 777"),
    Found("Keep Connected", "notifications", "background service notifications"), Found("Activity Notifications", "notifications", "alerts agents"),
    Found("Color Scheme", "interface", "dark light auto"), Found("Tint with Theme", "interface"), Found("Closing Last Tab", "interface"), Found("Highlight Active Pane Edges", "interface", "border highlight color focus tablet"), Found("Autobalance Splits", "interface", "panes even"), Found("Animation Style", "interface", "motion panes"), Found("Opening Animation", "interface", "splash"), Found("Match Program Backgrounds", "interface"),
    Found("Themes", "themes", "colors ghostty iterm import palette"), Found("Match Rex on Your Computer", "themes", "sync follow mac theme"), Found("Terminal Font", "terminal", "iosevka jetbrains geist import"), Found("Font Size", "terminal"), Found("Line Height", "terminal"),
    Found("Improve Text Contrast", "terminal"), Found("Force Theme Palette for Text", "terminal"), Found("Bold Text Uses Bright Colors", "terminal"), Found("Cursor Style", "terminal", "block bar underline"),
    Found("Blink Speed", "terminal", "cursor"), Found("Cursor Shader", "terminal", "trail effect warp comet blaze rainbow"), Found("Smooth Scrolling", "terminal"), Found("Smooth Terminal Resizing", "terminal", "reflow preview"), Found("Pinch", "terminal", "zoom gesture two fingers"), Found("Fit Terminals to This Screen", "terminal", "resize size"),
    Found("Prefer Generated Titles", "terminal"), Found("Autocorrect", "keyboard"), Found("Incognito Keyboard", "keyboard", "private learning gboard"), Found("Keyboard Shortcuts", "shortcuts", "bindings keys hardware init.lua"), Found("Suggested Keys", "keyboard", "context smart program"), Found("Open Keyboard Manually", "keyboard"), Found("Key Repeat", "keyboard", "hardware bluetooth"), Found("Repeat Held Letters", "keyboard", "hardware hold accents"),
    Found("Key Bar Layout", "keybar", "keys esc ctrl"), Found("Shortcut Groups", "groups", "function control agents"), Found("Characters", "keyboard", "symbols"), Found("Joystick", "keyboard", "arrows repeat"),
    Found("Haptic Feedback", "keyboard", "vibration"), Found("Remote Hosts", "hosts", "servers"), Found("SSH Key", "ssh", "public private known hosts trust"), Found("Tailscale", "tailscale", "vpn tailnet headscale"),
    Found("Developer Mode", "developer", "network diagnostics"), Found("Diagnostics", "diagnostics", "debug log connection copy report"), Found("Suggest Recent Screenshots", "developer", "composer attach experimental"), Found("About", "about", "version license"),
)

/** The name, the page and other words of everything in the settings, for the palette. */
internal fun settingsFound(): List<Triple<String, String, String>> = index.map { Triple(it.title, it.page, it.words) }

@Composable
fun SettingsScreen(c: Controller, page: String) {
    val s by c.graph.settings.collectAsStateWithLifecycle()
    fun set(f: (Settings) -> Settings) = c.graph.store.updateSettings(f)
    fun go(p: String) { if (p == GUIDE) c.openSetup(SetupStep.Welcome, tour = true) else c.push(Screen.Settings(p)) }
    when (page) {
        "general" -> Page("General", { c.back() }) { General(c, s, ::set) }
        "notifications" -> Page("Notifications", { c.back() }) { NotificationsPage(c, s, ::set) }
        "interface" -> Page("Interface", { c.back() }) { Interface(s, ::set) }
        "themes" -> ThemesPage(c, s, ::set)
        "terminal" -> Page("Terminal", { c.back() }) { TerminalPage(c, s, ::set) }
        "keyboard" -> Page("Keyboard", { c.back() }) { KeyboardPage(s, ::set, ::go) }
        "shortcuts" -> Page("Keyboard Shortcuts", { c.back() }) { ShortcutsPage(c) }
        "keybar" -> Page("Key Bar Layout", { c.back() }) { KeyBarPage(s, ::set) }
        "groups" -> Page("Shortcut Groups", { c.back() }) { GroupsPage(c, s, ::set) }
        "hosts" -> Page("Remote Hosts", { c.back() }) { HostsPage(c, ::go) }
        "ssh" -> Page("SSH Key", { c.back() }) { SshPage(c) }
        "tailscale" -> Page("Tailscale", { c.back() }) { TailscalePage(c, s, ::set) }
        "developer" -> Page("Developer", { c.back() }) { DeveloperPage(c, s, ::set) }
        "diagnostics" -> Page("Diagnostics", { c.back() }) { DiagnosticsPage(c) }
        "about" -> Page("About", { c.back() }) { AboutPage(c) }
        else -> Page("Settings", { c.back() }) { Home(c, s, ::go) }
    }
}

@Composable
private fun ColumnScope.Home(c: Controller, s: Settings, go: (String) -> Unit) {
    val hosts by c.graph.store.hosts.flow.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    var q by rememberSaveable { mutableStateOf("") }
    SearchField(q, { q = it }, "Search settings")
    if (q.isNotBlank()) {
        val hits = index.map { it to fuzzy(q, "${it.title} ${it.words}") }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        if (hits.isEmpty()) Text("No setting matches “$q”.", Modifier.padding(16.dp), color = rx.secondary)
        else Group { hits.forEachIndexed { i, f -> if (i > 0) RowDivider(); SettingRow(f.title, onClick = { go(f.page) }) } }
        return
    }
    Group {
        SettingRow("General", icon = { IconTile(Glyphs.Settings, 0xFF8E9AA3, 0xFF5E6A73) }, onClick = { go("general") })
        RowDivider(58.dp)
        SettingRow("Notifications", icon = { IconTile(Glyphs.Bell, 0xFFF0705D, 0xFFC0392F) }, value = if (s.notifyActivity) null else "Off", onClick = { go("notifications") })
        RowDivider(58.dp)
        SettingRow("Remote Hosts", icon = { IconTile(Glyphs.Globe, 0xFF4FA3E3, 0xFF2467B8) }, value = hosts.size.takeIf { it > 0 }?.toString(), onClick = { go("hosts") })
        RowDivider(58.dp)
        SettingRow("Tailscale", icon = { IconTile(Glyphs.Network, 0xFF51565C, 0xFF22262A) }, value = if (!s.tailscaleEnabled) "Off" else if (ts.connected) "Connected" else "Not connected", onClick = { go("tailscale") })
    }
    Group {
        SettingRow("Interface", icon = { IconTile(Glyphs.Contrast, 0xFF6C8CF0, 0xFF3B57C4) }, value = s.colorScheme.name, onClick = { go("interface") })
        RowDivider(58.dp)
        SettingRow("Themes", icon = { IconTile(Glyphs.Palette, 0xFFF08A5D, 0xFFB8437E) }, value = c.graph.theme(s).name, onClick = { go("themes") })
    }
    Group {
        SettingRow("Terminal", icon = { IconTile(Glyphs.Terminal, 0xFF2C6B4C, 0xFF12382A) }, value = s.font, onClick = { go("terminal") })
        RowDivider(58.dp)
        SettingRow("Keyboard", icon = { IconTile(Glyphs.Keyboard, 0xFFA3ADB5, 0xFF6F7A83) }, onClick = { go("keyboard") })
    }
    Group {
        SettingRow("Developer", icon = { IconTile(Glyphs.Wrench, 0xFF7F93A6, 0xFF4B5C6D) }, onClick = { go("developer") })
        RowDivider(58.dp)
        SettingRow("Setup Guide", icon = { IconTile(Glyphs.Star, 0xFFF2B34C, 0xFFD0782A) }, onClick = { go(GUIDE) })
        RowDivider(58.dp)
        SettingRow("About", icon = { IconTile(Glyphs.Info, 0xFF3FB27F, 0xFF1F7A58) }, value = BuildConfig.VERSION_NAME, onClick = { go("about") })
    }
}

@Composable
private fun General(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    var label by rememberSaveable { mutableStateOf(s.deviceLabel) }
    Field("Label", label, { label = it.take(40); set { o -> o.copy(deviceLabel = label.trim()) } }, Build.MODEL ?: "Android")
    Group(footer = "The label is how this phone appears to Rex servers and in rex client ls.") {
        ToggleRow("Remote Control", s.remoteControl, "Let your other Rex clients run actions in this app, as with rex do") { v -> set { it.copy(remoteControl = v) } }
    }
    Group("App Icon") {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            icons.forEach { (id, icon) ->
                val on = s.appIcon == id
                val source = remember { MutableInteractionSource() }
                val tap = LocalTap.current
                val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "icon")
                Column(Modifier.springy(source, 0.9f).pop(on, on).selectable(on, source, null, role = Role.RadioButton) { tap(false); setIcon(c, id); set { it.copy(appIcon = id) } }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val image = remember(id) { c.context.getDrawable(icon.second)!!.toBitmap(180, 180).asImageBitmap() }
                    Box(Modifier.border(2.5.dp, edge, CircleShape).padding(4.dp)) { Image(image, icon.first, Modifier.size(50.dp)) }
                    Text(icon.first, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelSmall, color = if (on) rx.accent else rx.secondary)
                }
            }
        }
    }
}

@Composable
private fun NotificationsPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val access = rememberNotificationAccess(c)
    fun ask(on: Boolean) { if (on && !access.enabled) access.request() }
    Reveal(!access.enabled) { Group {
        SettingRow("Allow notifications in Android", "Rexile’s notifications are blocked on this device.", onClick = access.openSettings)
    } }
    fun openChannel(id: String) = c.context.startActivity(
        Intent(AndroidSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, c.context.packageName).putExtra(AndroidSettings.EXTRA_CHANNEL_ID, id),
    )
    // Changed in Android's settings, so it's looked at again on the way back.
    var silent by remember { mutableStateOf(emptySet<String>()) }
    LifecycleResumeEffect(Unit) {
        silent = listOf(Notifier.WAITING, Notifier.FAILED, Notifier.DONE, Notifier.MESSAGES).filterNot(c.graph.notifier::popsUp).toSet()
        onPauseOrDispose {}
    }
    @Composable fun kind(title: String, detail: String, on: Boolean, channel: String, change: (Boolean) -> Unit) {
        ToggleRow(title, on, detail, change)
        Reveal(on && access.enabled && channel in silent) { SettingRow("$title doesn’t pop up", "Turn on pop-ups for it in Android’s settings", { Icon(Glyphs.Info, null, Modifier.size(20.dp), tint = rx.warning) }, onClick = { openChannel(channel) }) }
    }
    Group("Agents and programs", footer = "Sent while Rexile is in the background. A tap opens the program’s tab.") {
        ToggleRow("Activity Notifications", s.notifyActivity, "When a program reports its status") { v -> set { it.copy(notifyActivity = v) }; ask(v) }
        Reveal(s.notifyActivity) {
            RowDivider()
            kind("Needs You", "It has a question or needs approval", s.notifyBlocked, Notifier.WAITING) { v -> set { it.copy(notifyBlocked = v) } }
            RowDivider()
            kind("Failed", "It stopped with an error", s.notifyError, Notifier.FAILED) { v -> set { it.copy(notifyError = v) } }
            RowDivider()
            kind("Finished", "It’s done, with the last thing it said", s.notifyDone, Notifier.DONE) { v -> set { it.copy(notifyDone = v) } }
        }
    }
    Group("Terminals") {
        kind("Terminal Notifications", "Let programs send their own, with OSC 9 or OSC 777", s.notifyTerminal, Notifier.MESSAGES) { v -> set { it.copy(notifyTerminal = v) }; ask(v) }
    }
    Group("While you’re away", footer = if (s.keepConnected) "Android requires a notice while Rexile stays connected. You can hide it, and the others still arrive."
        else "Without Keep Connected, notifications stop 20 seconds after you leave Rexile.") {
        ToggleRow("Keep Connected", s.keepConnected, "Needed for notifications while you’re away. Uses more battery.") { v -> set { it.copy(keepConnected = v) } }
        Reveal(s.keepConnected) {
            RowDivider()
            SettingRow("Hide the connection notice", "Turn off the Connection category in Android’s settings", onClick = { openChannel(Notifier.CONNECTION) })
        }
    }
    Group("On this phone") {
        SettingRow("Send a test alert", "See how it looks on this phone", chevron = false, onClick = { if (access.enabled) c.graph.notifier.sample() else access.request() })
        RowDivider()
        SettingRow("Sounds and pop-ups", "In Android’s settings, for each kind", onClick = access.openSettings)
    }
}

/** Launcher entries by the end of their component name. Each has a title and an icon. */
private val icons = listOf(
    "Fern" to ("Neon" to R.mipmap.ic_neon), "Prism" to ("Prism" to R.mipmap.ic_prism), "Light" to ("Light" to R.mipmap.ic_light),
    "Dusk" to ("Dusk" to R.mipmap.ic_dusk), "Moss" to ("Moss" to R.mipmap.ic_moss),
)

private fun setIcon(c: Controller, name: String) {
    val pm = c.context.packageManager
    // Turn the new entry on before the old one goes, so the launcher always has one.
    fun state(n: String, on: Boolean) = pm.setComponentEnabledSetting(
        ComponentName(c.context, "dev.rexile.Icon$n"), if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
    )
    state(name, true)
    icons.map { it.first }.filter { it != name }.forEach { state(it, false) }
}

@Composable
private fun Interface(s: Settings, set: ((Settings) -> Settings) -> Unit) {
    Group {
        SegmentRow("Color Scheme", ColorSchemePref.entries.map { it to it.name }, s.colorScheme) { v -> set { it.copy(colorScheme = v) } }
        RowDivider()
        ToggleRow("Tint with Theme", s.tintWithTheme, "Color the app to match the terminal") { v -> set { it.copy(tintWithTheme = v) } }
        RowDivider()
        ToggleRow("Match Program Backgrounds", s.matchProgramBackground, "Color the whole screen like a full-screen program") { v -> set { it.copy(matchProgramBackground = v) } }
        RowDivider()
        ToggleRow("Opening Animation", s.opening, "When the app starts from scratch") { v -> set { it.copy(opening = v) } }
    }
    Group("Panes on wide screens", "Tablets and unfolded phones show a tab’s panes side by side.") {
        ToggleRow("Highlight Active Pane Edges", s.activeEdge) { v -> set { it.copy(activeEdge = v) } }
        Reveal(s.activeEdge) {
            RowDivider()
            MenuRow("Highlight Color", EdgeColor.entries.map { it to it.name }, s.activeEdgeColor) { v -> set { it.copy(activeEdgeColor = v) } }
            RowDivider()
            SliderRow("Highlight Opacity", s.activeEdgeOpacity, 0.1f..1f, 8, { "${(it * 100).roundToInt()}%" }) { v -> set { it.copy(activeEdgeOpacity = v) } }
            RowDivider()
            SegmentRow("Animate Highlight", EdgeMotion.entries.map { it to it.name }, s.activeEdgeMotion) { v -> set { it.copy(activeEdgeMotion = v) } }
        }
        RowDivider()
        ToggleRow("Autobalance Splits", s.autobalance, "Give panes equal shares when one opens or closes") { v -> set { it.copy(autobalance = v) } }
        RowDivider()
        SegmentRow("Animation Style", PaneMotion.entries.map { it to it.name }, s.paneMotion) { v -> set { it.copy(paneMotion = v) } }
    }
    Group("Closing Last Tab") {
        ChoiceRows(listOf(CloseLastTab.CloseSession to "Closes the session", CloseLastTab.KeepSession to "Keeps the session open, with no tabs"), s.closeLastTab) { v -> set { it.copy(closeLastTab = v) } }
    }
}

// ---- Themes ----

@Composable
private fun ThemesPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val customs by c.graph.store.themes.flow.collectAsStateWithLifecycle()
    var add by remember { mutableStateOf(false) }
    var dark by rememberSaveable(s.rexScheme) { mutableStateOf(c.graph.isDark(s)) }
    var query by rememberSaveable { mutableStateOf("") }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importTheme(c, uri) }
    Page("Themes", { c.back() }, scroll = false, actions = {
        Box {
            RoundButton(Glyphs.Plus, "Add a theme", { add = true }, size = 44.dp)
            Menu(add, { add = false }) {
                item("New from current", Glyphs.Copy) { c.push(Screen.ThemeEditor(if (dark) s.darkTheme else s.lightTheme, duplicate = true)) }
                item("Import Ghostty or iTerm", Glyphs.File) { import.launch(arrayOf("*/*")) }
                item("Paste a Ghostty theme", Glyphs.Paste) {
                    val clip = c.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c.context)?.toString().orEmpty()
                    save(c, Themes.fromGhostty(freeName(c, "Pasted theme"), text))
                }
            }
        }
    }) {
        val all by produceState<List<TermTheme>?>(null, customs) { value = withContext(Dispatchers.Default) { c.graph.themes() } }
        val words = remember(query) { query.trim().lowercase().split(' ').filter(String::isNotEmpty) }
        val chosen = if (dark) s.darkTheme else s.lightTheme
        val list = remember(all, dark, words) {
            all.orEmpty().filter { it.isDark == dark && (words.isEmpty() || it.name.lowercase().let { name -> words.all { it in name } }) }
        }
        val (own, bundled) = remember(list) { list.partition { it.custom } }
        val (known, rest) = remember(bundled) { bundled.partition { t -> t.name in Themes.popular || Themes.builtIn.any { it.name == t.name } } }
        LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp)) {
            item {
                Group(footer = "Uses the theme that Rex has on your Mac or PC, each time Rexile connects. Choosing one below turns this off.") {
                    ToggleRow("Match Rex on Your Computer", s.followRex, if (s.followRex && s.rexFrom.isNotEmpty()) "Now from ${s.rexFrom}" else null) { on ->
                        if (!on) set { it.copy(followRex = false) } else c.attempt {
                            if (c.graph.followRex()) dark = c.graph.isDark()
                            else c.toast("No theme found yet. Open a terminal in Rex on your computer.")
                        }
                    }
                }
                Segments(listOf(false to "Light", true to "Dark"), dark, { dark = it }, Modifier.padding(bottom = 12.dp))
                Field("Search themes", query, { query = it })
            }
            fun section(title: String, themes: List<TermTheme>) {
                if (themes.isEmpty()) return
                item(key = "title $title") { Text(title, Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = rx.secondary) }
                itemsIndexed(themes, key = { _, t -> "$title ${t.name}" }) { i, t ->
                    // Each row draws its part of the group's card, so that only the rows in sight are made.
                    val top = if (i == 0) 22.dp else 0.dp
                    val end = if (i == themes.lastIndex) 22.dp else 0.dp
                    Column(Modifier.clip(RoundedCornerShape(top, top, end, end)).background(rx.card)) {
                        if (i > 0) RowDivider()
                        ThemeRow(c, t, selected = t.name == chosen) { set { it.withTheme(t) } }
                    }
                }
            }
            section("Selected", list.filter { it.name == chosen })
            section("Your themes", own)
            section("Popular", known)
            section("All themes", rest)
            if (all != null && list.isEmpty()) item { Text("No theme matches that search.", Modifier.padding(16.dp), color = rx.secondary) }
        }
    }
}

private fun freeName(c: Controller, base: String): String {
    val taken = c.graph.themes().map { it.name }.toSet()
    return if (base !in taken) base else (2..999).map { "$base $it" }.first { it !in taken }
}

private fun save(c: Controller, t: TermTheme?) {
    if (t == null) {
        c.attempt { throw IllegalArgumentException("That isn’t a theme. It needs at least a background and a foreground color.") }
        return
    }
    c.graph.store.themes.update { it + t }
    c.graph.store.updateSettings { it.withTheme(t) }
    c.toast("Added ${t.name}")
}

private fun importTheme(c: Controller, uri: Uri) {
    val r = c.context.contentResolver
    val name = r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Imported theme"
    val data = runCatching { r.openInputStream(uri)?.use { it.readNBytesCompat(1 shl 20) } }.getOrNull() ?: return
    val base = freeName(c, name.removeSuffix(".itermcolors").removeSuffix(".conf"))
    save(c, if (name.endsWith(".itermcolors") || data.decodeToString(0, minOf(200, data.size)).contains("<plist") || data.decodeToString(0, minOf(200, data.size)).startsWith("<?xml")) Themes.fromIterm(base, data) else Themes.fromGhostty(base, data.decodeToString()))
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

@Composable
private fun ThemeRow(c: Controller, t: TermTheme, selected: Boolean, onPick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    Row(Modifier.fillMaxWidth().clickable(source, LocalIndication.current) { tap(false); onPick() }.padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        ThemeSwatch(t, Modifier.springy(source, 0.94f).width(112.dp))
        Text(t.name, Modifier.padding(start = 14.dp).weight(1f), style = MaterialTheme.typography.bodyLarge)
        Tick(selected)
        Box {
            IconTap(Glyphs.More, "Options for ${t.name}", { menu = true }, size = 18.dp)
            Menu(menu, { menu = false }) {
                if (t.custom) item("Edit", Glyphs.Pencil) { c.push(Screen.ThemeEditor(t.name, duplicate = false)) }
                item("Duplicate and edit", Glyphs.Copy) { c.push(Screen.ThemeEditor(t.name, duplicate = true)) }
                item("Copy as Ghostty theme", Glyphs.External) { c.copy(Themes.toGhostty(t)) }
                if (t.custom) item("Delete", Glyphs.Trash, danger = true) { c.graph.store.themes.update { l -> l.filterNot { it.name == t.name } } }
            }
        }
    }
}

@Composable
private fun ThemeSwatch(t: TermTheme, modifier: Modifier = Modifier, whole: Boolean = false) = Column(
    modifier.clip(RoundedCornerShape(9.dp)).background(Color(t.background)).border(0.5.dp, rx.strokeSubtle, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 7.dp),
) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = Color(t.ansi[2]))) { append("~/code ") }
            withStyle(SpanStyle(color = Color(t.accent))) { append("❯ ") }
            withStyle(SpanStyle(color = Color(t.foreground))) { append("ls") }
            if (whole) {
                append(" ")
                withStyle(SpanStyle(background = Color(t.selectionFill), color = Color(t.selectionText ?: t.foreground))) { append("selected") }
                append(" ")
            }
            withStyle(SpanStyle(background = Color(t.cursor), color = Color(t.cursorText ?: t.background))) { append(if (whole) "c" else " ") }
        },
        fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
    )
    Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) { (1..6).forEach { Box(Modifier.size(9.dp).clip(CircleShape).background(Color(t.ansi[it]))) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemeEditorScreen(c: Controller, at: Screen.ThemeEditor) {
    val source = remember { c.graph.themes().firstOrNull { it.name == at.name } ?: Themes.builtIn[0] }
    var name by rememberSaveable { mutableStateOf(if (at.duplicate) freeName(c, "${source.name} copy") else source.name) }
    val colors = remember {
        mutableStateMapOf<String, String>().apply {
            put("Background", hex(source.background)); put("Foreground", hex(source.foreground)); put("Cursor", hex(source.cursor)); put("Selection", hex(source.selection))
            put("Cursor text", hex(source.cursorText ?: source.background)); put("Selected text", hex(source.selectionText ?: source.foreground))
            source.ansi.forEachIndexed { i, v -> put(names[i], hex(v)) }
        }
    }
    var picked by remember { mutableStateOf("Background") }
    fun of(k: String) = parseHex(colors[k].orEmpty()) ?: 0xFF888888.toInt()
    val draft = TermTheme(name.trim(), of("Background"), of("Foreground"), of("Cursor"), of("Selection"), names.map(::of), custom = true, cursorText = of("Cursor text"), selectionText = of("Selected text"), extended = source.extended)
    fun done() {
        val clash = c.graph.themes().any { it.name == draft.name && (at.duplicate || it.name != at.name) }
        if (draft.name.isEmpty() || clash) {
            c.toast(if (clash) "Another theme already has that name" else "Give the theme a name")
            return
        }
        c.graph.store.themes.update { l -> if (at.duplicate) l + draft else l.map { if (it.name == at.name) draft else it } }
        c.graph.store.updateSettings { s ->
            val was = if (at.duplicate) null else at.name
            when {
                at.duplicate -> s.withTheme(draft)
                was != s.darkTheme && was != s.lightTheme -> s
                // An edit can turn a dark theme into a light one, which then belongs to the other mode.
                else -> s.copy(
                    darkTheme = if (was == s.darkTheme) Settings().darkTheme else s.darkTheme, lightTheme = if (was == s.lightTheme) Settings().lightTheme else s.lightTheme,
                ).withTheme(draft)
            }
        }
        c.back()
    }
    Page(if (at.duplicate) "New theme" else "Edit theme", { c.back() }, actions = { BigButton("Save", ::done, height = 42.dp) }) {
        Column(Modifier.imePadding()) {
            ThemeSwatch(draft, Modifier.fillMaxWidth().padding(bottom = 16.dp), whole = true)
            Field("Name", name, { name = it })
            FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                (listOf("Background", "Foreground", "Cursor", "Cursor text", "Selection", "Selected text") + names).forEach { k ->
                    val source = remember { MutableInteractionSource() }
                    val on = picked == k
                    val wide by animateDpAsState(if (on) 3.dp else 0.5.dp, moving(Motion.tint()), label = "swatch")
                    val edge by animateColorAsState(if (on) rx.accent else rx.tertiary, moving(Motion.tint()), label = "swatch edge")
                    Box(
                        Modifier.springy(source, 0.88f).pop(on, on).size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color(of(k)))
                            .border(wide, edge, RoundedCornerShape(12.dp)).clickable(source, null, onClickLabel = k) { picked = k },
                    )
                }
            }
            Swap(picked, Modifier.padding(top = 10.dp, bottom = 6.dp), 0.95f) { Text(it, style = MaterialTheme.typography.titleMedium) }
            Field("Hex color", colors[picked].orEmpty(), { colors[picked] = it }, "#1f8a56", error = if (parseHex(colors[picked].orEmpty()) == null) "Six hex digits, such as #1f8a56" else null)
            val v = of(picked)
            listOf("Red" to 16, "Green" to 8, "Blue" to 0).forEach { (label, shift) ->
                SliderRow(label, ((v shr shift) and 255).toFloat(), 0f..255f, show = { it.toInt().toString() }) { x -> colors[picked] = hex((v and (255 shl shift).inv()) or (x.toInt() shl shift)) }
            }
        }
    }
}

private val names = listOf("Black", "Red", "Green", "Yellow", "Blue", "Magenta", "Cyan", "White").let { l -> l + l.map { "Bright $it" } }

// ---- Terminal ----

@Composable
private fun TerminalPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val dir = c.graph.store.fontDir
    var fonts by remember { mutableStateOf(Fonts.names(dir)) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        c.attempt {
            val r = c.context.contentResolver
            val name = r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().substringAfterLast('/')
            require(name.lowercase().endsWith(".ttf") || name.lowercase().endsWith(".otf")) { "Choose a .ttf or .otf file." }
            val file = File(dir, name)
            withContext(Dispatchers.IO) { r.openInputStream(uri)!!.use { i -> file.outputStream().use { i.copyTo(it) } } }
            if (runCatching { android.graphics.fonts.Font.Builder(file).build() }.isFailure) {
                file.delete()
                throw IllegalArgumentException("Android can’t read that font. Try another .ttf or .otf file.")
            }
            Fonts.forget(file.nameWithoutExtension)
            fonts = Fonts.names(dir)
            set { it.copy(font = file.nameWithoutExtension) }
        }
    }
    Group("Font", "For the best fit, import a monospaced font. Icons from Nerd Fonts always work.") {
        ChoiceRows(fonts.map { it to it }, s.font) { v -> set { it.copy(font = v) } }
        RowDivider()
        SettingRow("Import a font", chevron = false, onClick = { import.launch(arrayOf("font/*", "application/octet-stream", "application/x-font-ttf")) })
    }
    Group {
        SliderRow("Font Size", s.fontSize, 6f..28f, 43, { "%.1f".format(it) }) { v -> set { it.copy(fontSize = v) } }
        RowDivider()
        SliderRow("Line Height", s.lineHeight.toFloat(), -15f..50f, 12, { "%+d%%".format(it.toInt()) }) { v -> set { it.copy(lineHeight = v.toInt()) } }
    }
    Group("Colors") {
        ToggleRow("Improve Text Contrast", s.improveContrast, "Adjust text that’s hard to read") { v -> set { it.copy(improveContrast = v) } }
        RowDivider()
        ToggleRow("Force Theme Palette for Text", s.forcePalette, "Use the nearest theme color for every text color") { v -> set { it.copy(forcePalette = v) } }
    }
    Group("Bold Text Uses Bright Colors") {
        ChoiceRows(listOf(BoldBrightPref.Off to "Never", BoldBrightPref.Always to "Always", BoldBrightPref.LightThemes to "In light themes", BoldBrightPref.DarkThemes to "In dark themes"), s.boldBright) { v -> set { it.copy(boldBright = v) } }
    }
    Group("Cursor") {
        SegmentRow("Style", CursorPref.entries.map { it to it.name }, s.cursor) { v -> set { it.copy(cursor = v) } }
        RowDivider()
        SegmentRow("Blink Speed, when programs ask for it", BlinkPref.entries.map { it to it.name }, s.cursorBlink) { v -> set { it.copy(cursorBlink = v) } }
        RowDivider()
        MenuRow("Cursor Shader", CursorTrail.entries.map { it to it.title }, s.cursorTrail, "A trail behind the cursor as it moves") { v -> set { it.withTrail(v) } }
        RowDivider()
        SliderRow("Thickness", s.cursorThickness, 0.5f..3f, 9, { "%.2g dp".format(it) }) { v -> set { it.copy(cursorThickness = v) } }
        RowDivider()
        ToggleRow("Rounded Corners", s.cursorRounded) { v -> set { it.copy(cursorRounded = v) } }
        RowDivider()
        ToggleRow("Smooth Movement", s.cursorSmooth) { v -> set { it.copy(cursorSmooth = v) } }
        RowDivider()
        ToggleRow("Force Style", s.cursorForce, "Keep this style when programs ask for another") { v -> set { it.copy(cursorForce = v) } }
    }
    Group {
        ToggleRow("Smooth Scrolling", s.smoothScroll, "Move by pixels instead of lines") { v -> set { it.copy(smoothScroll = v) } }
        RowDivider()
        SegmentRow("Pinch", listOf(PinchPref.TextSize to "Text size", PinchPref.Overview to "Tab overview"), s.pinch) { v -> set { it.copy(pinch = v) } }
        RowDivider()
        ToggleRow("Smooth Terminal Resizing", s.smoothResize, "Preview wrapped text while the server catches up") { v -> set { it.copy(smoothResize = v) } }
        ToggleRow("Fit Terminals to This Screen", s.resizeOnOpen, "When off, keeps the desktop’s size and scales it down") { v -> set { it.copy(resizeOnOpen = v) } }
        RowDivider()
        ToggleRow("Prefer Generated Titles", s.generatedTitles, "Show the program and its folder instead of shell titles") { v -> set { it.copy(generatedTitles = v) } }
    }
}

// ---- Keyboard ----

@Composable
private fun KeyboardPage(s: Settings, set: ((Settings) -> Settings) -> Unit, go: (String) -> Unit) {
    Group("On-screen keyboard") {
        ToggleRow("Autocorrect", s.autocorrect, "Lets the keyboard suggest and correct words") { v -> set { it.copy(autocorrect = v) } }
        RowDivider()
        ToggleRow("Incognito Keyboard", s.incognito, "Asks the keyboard not to learn from what you type here") { v -> set { it.copy(incognito = v) } }
        RowDivider()
        ToggleRow("Keep Keyboard Open", s.keepKeyboardOpen, "Open it again after the composer") { v -> set { it.copy(keepKeyboardOpen = v) } }
        RowDivider()
        ToggleRow("Open Keyboard Manually", s.manualKeyboard, "Tapping a terminal leaves the keyboard closed") { v -> set { it.copy(manualKeyboard = v) } }
    }
    Group("Key bar") {
        SettingRow("Key Bar Layout", value = count(s.barKeys.size, "key"), onClick = { go("keybar") })
        RowDivider()
        SettingRow("Shortcut Groups", value = "${s.shortcutGroups.size}", onClick = { go("groups") })
        RowDivider()
        ToggleRow("Suggested Keys", s.suggestedKeys, "A second row that fits the program on screen") { v -> set { it.copy(suggestedKeys = v) } }
        RowDivider()
        ToggleRow("Use Symbols", s.keySymbols, "⎋ instead of esc") { v -> set { it.copy(keySymbols = v) } }
        RowDivider()
        ToggleRow("Haptic Feedback", s.haptics) { v -> set { it.copy(haptics = v) } }
    }
    Field("Characters", s.characters, { v -> set { it.copy(characters = v.filterNot(Char::isWhitespace)) } })
    Group("Joystick") {
        SliderRow("Repeat Delay", s.joystickDelay.toFloat(), 100f..800f, 13, { "${it.toInt()} ms" }) { v -> set { it.copy(joystickDelay = v.toInt()) } }
        RowDivider()
        SliderRow("Up and Down Interval", s.joystickVertical.toFloat(), 30f..300f, 26, { "${it.toInt()} ms" }) { v -> set { it.copy(joystickVertical = v.toInt()) } }
        RowDivider()
        SliderRow("Left and Right Interval", s.joystickHorizontal.toFloat(), 20f..300f, 27, { "${it.toInt()} ms" }) { v -> set { it.copy(joystickHorizontal = v.toInt()) } }
    }
    Group("Hardware keyboard") {
        SettingRow("Keyboard Shortcuts", onClick = { go("shortcuts") })
        RowDivider()
        ToggleRow("Key Repeat", s.keyRepeat) { v -> set { it.copy(keyRepeat = v) } }
        RowDivider()
        SliderRow("Delay Until Repeat", s.keyRepeatDelay.toFloat(), 150f..1000f, 16, { "${it.toInt()} ms" }) { v -> set { it.copy(keyRepeatDelay = v.toInt()) } }
        RowDivider()
        SliderRow("Key Repeat Interval", s.keyRepeatInterval.toFloat(), 15f..200f, 36, { "${it.toInt()} ms" }) { v -> set { it.copy(keyRepeatInterval = v.toInt()) } }
        RowDivider()
        ToggleRow("Repeat Held Letters", s.repeatLetters, "When off, only keys such as arrows and Delete repeat") { v -> set { it.copy(repeatLetters = v) } }
    }
}

@Composable
private fun KeyBarPage(s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val height = 52.dp
    var keys by remember(s.barKeys) { mutableStateOf(s.barKeys) }
    var held by remember { mutableStateOf<String?>(null) }
    var pull by remember { mutableFloatStateOf(0f) }
    var landing by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val still = !animated()
    val haptics = LocalView.current
    // The held row goes the rest of the way by itself, and stays on top until it's there.
    fun letGo() {
        landing = scope.launch {
            if (!still) animate(pull, 0f, animationSpec = spring(0.7f, 600f)) { v, _ -> pull = v }
            pull = 0f
            held = null
        }
    }
    Group("On the bar", "Drag to reorder. Double-tap Control, Alt or Shift on the bar to lock it, and slide up on a key for what its corner shows.", fluid = true) {
        keys.forEachIndexed { i, id ->
            val k = BarKey.of(id)?.takeIf { it != BarKey.Palette } ?: return@forEachIndexed
            androidx.compose.runtime.key(id) {
                val on = held == id
                // The others make room for it at their own pace.
                val place = animateFloatAsState(i.toFloat(), if (on) snap() else moving(Motion.settle()), label = "place")
                val lift = animateFloatAsState(if (on) 1f else 0f, moving(spring(0.7f, 600f)), label = "lift")
                val back by animateColorAsState(if (on) rx.raised else rx.card, moving(Motion.tint()), label = "row")
                Row(
                    Modifier.zIndex(if (on) 1f else 0f).graphicsLayer {
                        translationY = if (on) pull else (place.value - i) * height.toPx()
                        scaleX = 1f + 0.025f * lift.value
                        scaleY = scaleX
                        shadowElevation = 12.dp.toPx() * lift.value.coerceIn(0f, 1f)
                    }.fillMaxWidth().height(height)
                        .background(back).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconTap(Glyphs.Minus, "Remove ${k.title}", { set { it.copy(barKeys = it.barKeys - id) } }, tint = rx.danger, size = 18.dp)
                    Text(k.title, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.bodyLarge)
                    if (k.label.isNotEmpty()) Text(k.labelOn(LocalServerOs.current), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium, color = rx.tertiary)
                    Box(
                        Modifier.size(44.dp).semantics {
                            contentDescription = "Reorder ${k.title}"
                            customActions = listOf(-1 to "Move earlier", 1 to "Move later").filter { i + it.first in keys.indices }.map { (by, label) ->
                                CustomAccessibilityAction(label) { set { o -> o.copy(barKeys = o.barKeys.toMutableList().apply { add(i + by, removeAt(i)) }) }; true }
                            }
                        }.pointerInput(id) {
                            detectDragGestures({ landing?.cancel(); held = id; pull = 0f }, { letGo(); set { it.copy(barKeys = keys) } }, { letGo(); keys = s.barKeys }) { change, d ->
                                change.consume()
                                pull += d.y
                                val step = height.toPx()
                                val at = keys.indexOf(id)
                                val by = if (pull > step * 0.6f) 1 else if (pull < -step * 0.6f) -1 else 0
                                if (by != 0 && at + by in keys.indices) {
                                    keys = keys.toMutableList().apply { add(at + by, removeAt(at)) }
                                    pull -= by * step
                                    haptics.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Glyphs.UpDown, null, Modifier.size(18.dp), tint = rx.tertiary) }
                }
            }
        }
    }
    val more = BarKey.entries.filter { it.id !in s.barKeys && it != BarKey.Palette }
    if (more.isNotEmpty()) Group("More keys", fluid = true) {
        more.forEachIndexed { i, k -> if (i > 0) RowDivider(); key(k) { SettingRow(k.title, chevron = false, onClick = { set { it.copy(barKeys = it.barKeys + k.id) } }) { Icon(Glyphs.Plus, "Add", Modifier.size(19.dp), tint = rx.accent) } } }
    }
    Group { SettingRow("Reset to default", chevron = false, onClick = { set { it.copy(barKeys = Settings().barKeys) } }) }
}

/** Every key binding as the server resolved it, with the ones from its config file marked. */
@Composable
private fun ShortcutsPage(c: Controller) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val map = (hubs.firstNotNullOfOrNull { it.keymap.collectAsStateWithLifecycle().value } ?: Shortcuts.keymap).on(LocalServerOs.current)
    var q by rememberSaveable { mutableStateOf("") }
    SearchField(q, { q = it }, "Search shortcuts")
    if (map.problems.isNotEmpty()) Group("Problems in init.lua") { map.problems.forEachIndexed { i, p -> if (i > 0) RowDivider(); Text(p, Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = rx.warning) } }
    fun title(name: String) = c.action(name)?.title?.trimEnd('…') ?: map.actions.firstOrNull { it.name == name }?.title ?: name
    val rows = map.bindings.groupBy { Triple(it.mode, it.action, it.args) }.entries.filter { (k, _) -> fuzzy(q, "${title(k.second)} ${k.second}") > 0 }
    rows.groupBy { (k, _) -> k.first?.let { "$it mode" } ?: c.action(k.second)?.category ?: "Actions" }.forEach { (section, list) ->
        Group(section) {
            list.forEachIndexed { i, (k, bindings) ->
                if (i > 0) RowDivider()
                val args = k.third?.values?.joinToString(" ") { it.toString().trim('"') }.orEmpty()
                val file = bindings.first().source?.takeIf { it != "default" }
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${title(k.second)} $args".trim(), style = MaterialTheme.typography.bodyLarge)
                        if (file != null) Text(file, style = MaterialTheme.typography.labelMedium, color = rx.accent)
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) { bindings.take(3).forEach { Keycaps(it.keys) } }
                }
            }
        }
    }
    Text("Rexile also follows the shortcuts, sequences and modes in your server’s init.lua. Bind keys there with rex.bind, then run rex config reload.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = rx.tertiary)
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, hint: String) = Row(
    Modifier.cascade().fillMaxWidth().padding(bottom = 22.dp).clip(CircleShape).background(rx.card).height(46.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Glyphs.Search, null, Modifier.size(18.dp), tint = rx.secondary)
    BasicTextField(
        value, onChange, Modifier.weight(1f).padding(horizontal = 11.dp), singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content), cursorBrush = SolidColor(rx.accent),
        decorationBox = { inner -> if (value.isEmpty()) Text(hint, color = rx.tertiary); inner() },
    )
    if (value.isNotEmpty()) IconTap(Glyphs.Close, "Clear", { onChange("") }, Modifier.popIn(), size = 16.dp, reach = 40.dp)
}

@Composable
private fun GroupsPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    var adding by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    fun edit(id: String, f: (ShortcutGroup) -> ShortcutGroup) = set { o -> o.copy(shortcutGroups = o.shortcutGroups.map { if (it.id == id) f(it) else it }) }
    s.shortcutGroups.forEach { g ->
        Group(g.name, fluid = true) {
            g.items.forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                SettingRow(item.label, value = if (item.text) "Types “${item.send}”${if (item.enter) " ⏎" else ""}" else item.send) {
                    IconTap(Glyphs.Close, "Remove ${item.label}", { edit(g.id) { it.copy(items = it.items - item) } }, size = 16.dp)
                }
            }
            RowDivider()
            SettingRow("Add a shortcut", chevron = false, onClick = { adding = g.id })
            RowDivider()
            SettingRow("Delete group", chevron = false, danger = true, onClick = { set { o -> o.copy(shortcutGroups = o.shortcutGroups.filterNot { it.id == g.id }) } })
        }
    }
    Group {
        SettingRow("New group", chevron = false, onClick = { naming = true })
        RowDivider()
        SettingRow("Reset to default", chevron = false, onClick = { set { it.copy(shortcutGroups = Settings.defaultGroups) } })
    }
    if (naming) TextDialog("New group", "", "Name", "Add", { naming = false }) { n -> set { it.copy(shortcutGroups = it.shortcutGroups + ShortcutGroup(name = n, items = emptyList())) } }
    adding?.let { id ->
        TextDialog("Add a shortcut", "", "ctrl+x, f5, /review or “yes⏎”", "Add", { adding = null }) { v ->
            // A leading quote means text, and a trailing return sign presses Enter after it.
            val quoted = v.startsWith("“") || v.startsWith("\"") || v.startsWith("/")
            val enter = v.endsWith("⏎") || v.startsWith("/")
            val body = v.removePrefix("“").removePrefix("\"").removeSuffix("⏎").removeSuffix("”").removeSuffix("\"")
            if (!quoted && KeyInput.parse(v) == null) c.toast("Rexile doesn’t know the key “$v”")
            else edit(id) { it.copy(items = it.items + if (quoted) ShortcutItem(body, body, text = true, enter = enter) else ShortcutItem(v, v)) }
        }
    }
}

// ---- Hosts, SSH and Tailscale ----

@Composable
private fun HostsPage(c: Controller, go: (String) -> Unit) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val states = hubs.map { it.state.collectAsStateWithLifecycle().value }
    if (hubs.isNotEmpty()) Group {
        hubs.forEachIndexed { i, h ->
            val st = states[i]
            if (i > 0) RowDivider(54.dp)
            SettingRow(
                h.host.name, if (st.link == LinkState.Online) listOfNotNull(st.route, st.serverVersion?.let { "Rex $it" }).joinToString(" · ") else st.error ?: h.host.addresses.firstOrNull(),
                icon = { Icon(h.host.icon.vector(), null, Modifier.size(24.dp)) }, value = if (!h.host.enabled) "Off" else st.link.name.takeIf { st.link != LinkState.Online }, onClick = { c.push(Screen.HostEditor(h.host.id)) },
            )
        }
    }
    Group { SettingRow("Connect to a host…", chevron = false, onClick = { c.pairing = true }) }
    val ids = states.mapNotNull { it.serverHostId }.toSet()
    val mine = hubs.flatMap { it.host.addresses }.map(::plainHost).toSet()
    hubs.forEachIndexed { i, h -> key(h.host.id) { ListedHosts(c, h, states[i].link, states[i].hostsRevision, ids, mine) } }
    Group { SettingRow("SSH Key", "The key for ssh:// hosts, and the servers you trust", icon = { Icon(Glyphs.Lock, null, Modifier.size(22.dp), tint = rx.secondary) }, onClick = { go("ssh") }) }
}

private fun plainHost(a: String) = a.trim().trimEnd('/').substringAfter("://").substringBefore(':').lowercase()

/** The servers that a connected one knows about and this phone doesn't, such as those its init.lua declares. */
@Composable
private fun ListedHosts(c: Controller, hub: HostHub, link: LinkState, revision: Long, ids: Set<String>, mine: Set<String>) {
    var listed by remember { mutableStateOf<List<HostHub.ListedHost>>(emptyList()) }
    LaunchedEffect(link, revision) { if (link == LinkState.Online) listed = runCatching { hub.listedHosts() }.getOrDefault(emptyList()) }
    val new = listed.mapNotNull { l ->
        // A socket's path only means something on the computer that has it.
        val usable = l.endpoints.filter { a -> !a.startsWith("unix:") && runCatching { Address.candidates(a) }.isSuccess }
        if (usable.isEmpty() || l.hostId in ids || usable.any { plainHost(it) in mine }) null else l.label to usable
    }
    if (new.isNotEmpty()) Group("Also known to ${hub.host.name}", "Tap one to add it here.") {
        new.forEachIndexed { i, (label, addresses) ->
            if (i > 0) RowDivider()
            SettingRow(label, addresses.first(), onClick = { c.push(Screen.HostEditor(null, addresses.joinToString("\n"), label)) })
        }
    }
}

@Composable
private fun SshPage(c: Controller) {
    val store = c.graph.store
    var version by remember { mutableStateOf(0) }
    val device = remember(version) { DeviceKey.exists() }
    val known by store.knownHosts.flow.collectAsStateWithLifecycle()
    var pem by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var curve by remember { mutableStateOf(DeviceKey.Curve.P256) }
    var creating by remember { mutableStateOf(false) }
    Group("This device’s key", "Android Keystore holds the private key. P-384 is available on devices that support it.") {
        if (device) {
            val line = remember(version) { DeviceKey.publicLine() }
            Text(line, Modifier.padding(16.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
            RowDivider()
            CopyRow("Copy public key", "Add it to ~/.ssh/authorized_keys on the server") { c.copy(line) }
            RowDivider()
            SettingRow("Delete key", chevron = false, danger = true, onClick = {
                c.confirm = Confirm("Delete this SSH key?", "You’ll need another way to sign in to computers that use this key.", "Delete") {
                    DeviceKey.delete()
                    version++
                }
            })
        } else {
            MenuRow("Key type", DeviceKey.Curve.entries.map { it to "ECDSA P-${it.bits}" }, curve) { curve = it }
            RowDivider()
            SettingRow(if (creating) "Creating key…" else "Create a key", chevron = false, onClick = {
                if (!creating) {
                    creating = true
                    val chosen = curve
                    c.attempt {
                        try {
                            withContext(Dispatchers.IO) { DeviceKey.create(chosen) }
                            version++
                        } finally {
                            creating = false
                        }
                    }
                }
            })
        }
    }
    val imported = remember(version) { store.secret("ssh-key") }
    if (imported != null) Group("Imported key", "Encrypted on this phone.") {
        val line = remember(version) { runCatching { SshLink.inspectKey(imported, store.secret("ssh-passphrase")) }.getOrNull() }
        if (line != null) {
            Text(line, Modifier.padding(16.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
            RowDivider()
        }
        SettingRow("Remove imported key", chevron = false, danger = true, onClick = {
            c.confirm = Confirm("Remove the imported key?", "Make sure you have a copy before removing it from this phone.", "Remove") {
                store.setSecret("ssh-key", null)
                store.setSecret("ssh-passphrase", null)
                version++
            }
        })
    } else {
        Text("Import a private key", Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = rx.secondary)
        Field("Private key", pem, { pem = it; error = null }, "-----BEGIN OPENSSH PRIVATE KEY-----", lines = 4, error = error)
        Field("Passphrase", pass, { pass = it }, "If the key has one", secret = true)
        BigButton("Import", {
            c.attempt {
                val problem = withContext(Dispatchers.Default) { runCatching { SshLink.inspectKey(pem, pass) }.exceptionOrNull() }
                if (problem != null) error = problem.message else {
                    store.setSecret("ssh-key", pem.trim() + "\n")
                    store.setSecret("ssh-passphrase", pass)
                    pem = ""
                    pass = ""
                    version++
                }
            }
        }, Modifier.padding(bottom = 22.dp), enabled = pem.isNotBlank())
    }
    if (known.isNotEmpty()) Group("Trusted servers") {
        known.keys.sorted().forEachIndexed { i, h ->
            if (i > 0) RowDivider()
            SettingRow(h) { IconTap(Glyphs.Trash, "Forget $h", { store.knownHosts.update { it - h } }) }
        }
    }
}

@Composable
private fun TailscalePage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    var status by remember { mutableStateOf(TailStatus()) }
    VisibleEffect(ts.connected) { while (ts.connected) { status = c.graph.tailscale.status(); delay(4_000) } }
    Group(footer = "Rexile joins your tailnet on its own, without the Tailscale app and without a VPN. Only Rexile’s connections use it. If the Tailscale app already runs on this phone, you don’t need this.") {
        ToggleRow("Use Built-in Tailscale", s.tailscaleEnabled) { v -> set { it.copy(tailscaleEnabled = v) } }
    }
    if (s.tailscaleEnabled) {
        val url = ts.authUrl
        when {
            ts.error != null -> Text(ts.error.orEmpty(), Modifier.padding(16.dp), color = rx.danger)
            ts.connected -> {
                Group("This device") {
                    SettingRow("Name", value = status.dnsName.ifEmpty { "…" })
                    RowDivider()
                    SettingRow("Address", value = status.ip.ifEmpty { "…" }, chevron = false, onClick = { c.copy(status.ip) })
                    RowDivider()
                    SettingRow("Account", value = status.user)
                    if (status.relay.isNotEmpty()) { RowDivider(); SettingRow("Relay", value = status.relay) }
                }
                val peers = status.peers.sortedWith(compareBy({ !it.online }, { it.name }))
                if (peers.isNotEmpty()) Group("Devices", "Tap one to add it as a host.") {
                    peers.take(40).forEachIndexed { i, p ->
                        if (i > 0) RowDivider()
                        SettingRow(
                            p.name, if (!p.online) "Offline" else if (p.direct.isNotEmpty()) "Direct · ${p.direct}" else if (p.relay.isNotEmpty()) "Relay ${p.relay}" else p.dnsName,
                            value = p.os, onClick = { c.push(Screen.HostEditor(null, p.dnsName.ifEmpty { p.ip }, p.name)) },
                        )
                    }
                }
                Group { SettingRow("Sign out", chevron = false, danger = true, onClick = { c.attempt { c.graph.tailscale.logout(); set { it.copy(tailscaleEnabled = false) } } }) }
            }
            url != null -> {
                Text("Sign in to add this phone to your tailnet.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                BigButton("Sign in to Tailscale", { CustomTabsIntent.Builder().build().launchUrl(c.context, Uri.parse(url)) }, Modifier.fillMaxWidth().padding(bottom = 22.dp))
            }
            ts.backend == "NeedsMachineAuth" -> Group(footer = "An admin of the tailnet approves new devices in the Tailscale admin console. Rexile connects on its own after that.") {
                SettingRow("Needs approval", "This phone signed in, but the tailnet hasn’t let it join yet.")
                RowDivider()
                SettingRow("Open the admin console", onClick = { c.visit("https://login.tailscale.com/admin/machines") })
            }
            else -> {
                var slow by remember { mutableStateOf(false) }
                LaunchedEffect(ts.backend) { slow = false; delay(15_000); slow = true }
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spinner(Modifier.size(18.dp), rx.accent, 2.dp)
                    Text(if (ts.backend == "Starting") "Connecting to your tailnet…" else "Starting…", Modifier.padding(start = 12.dp), color = rx.secondary)
                }
                Reveal(slow) {
                    val network by c.graph.network.collectAsStateWithLifecycle()
                    Group {
                        SettingRow("This is taking a while", if (!network) "The phone has no internet connection." else ts.log.lastOrNull() ?: "Tailscale hasn’t said why.")
                        RowDivider()
                        SettingRow("Diagnostics", onClick = { c.push(Screen.Settings("diagnostics")) })
                    }
                }
            }
        }
    }
    Text("Advanced", Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = rx.secondary)
    Field("Preferred hostname", s.tailscaleHostname, { v -> set { it.copy(tailscaleHostname = v.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }) } }, remember { defaultTailnetName(c.context) })
    Field("Control server", s.tailscaleControlUrl, { v -> set { it.copy(tailscaleControlUrl = v.trim()) } }, "Tailscale’s own, or a Headscale URL")
    Group(footer = "These apply the next time the built-in Tailscale starts. Tailscale’s log upload is off unless you turn it on.") {
        ToggleRow("Send Logs to Tailscale", s.tailscaleLogs) { v -> set { it.copy(tailscaleLogs = v) } }
    }
}

// ---- Developer and About ----

@Composable
private fun DeveloperPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    Group {
        SettingRow("Diagnostics", "Connections, and a report to copy", onClick = { c.push(Screen.Settings("diagnostics")) })
        RowDivider()
        ToggleRow("Developer Mode", s.developerMode) { v -> set { it.copy(developerMode = v) } }
    }
    if (!s.developerMode) return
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

@Composable
private fun DiagnosticsPage(c: Controller) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    val network by c.graph.network.collectAsStateWithLifecycle()
    val forwards by c.graph.activeForwards.collectAsStateWithLifecycle()
    Group(footer = "The report has versions, addresses and connection errors. It has no passwords, keys or terminal text.") {
        CopyRow("Copy debug info") { c.copy(c.debugInfo()) }
    }
    Group("This phone") {
        SettingRow("Network", value = if (network) "Available" else "None")
        RowDivider()
        SettingRow("Built-in Tailscale", value = if (ts.running) ts.backend else "Off")
        ts.error?.let { Text(it, Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = rx.danger) }
    }
    hubs.forEach { h ->
        val st by h.state.collectAsStateWithLifecycle()
        val keys by h.keymap.collectAsStateWithLifecycle()
        Group(h.host.name) {
            SettingRow("Connection", st.route ?: st.error, value = if (h.host.enabled) st.link.name else "Turned off")
            RowDivider()
            SettingRow("Server", st.apiRevision?.let { "API revision $it" }, value = st.serverVersion?.let { "Rex $it" } ?: "Unknown")
            RowDivider()
            SettingRow("Holding", value = "${count(st.order.size, "session")}, ${count(st.blocks.size, "terminal")}")
            RowDivider()
            SettingRow("Connection Drops", value = "${st.drops}")
            keys?.let { k ->
                RowDivider()
                SettingRow("Config file", k.path, value = if (k.problems.isEmpty()) null else count(k.problems.size, "problem"), onClick = { c.push(Screen.Settings("shortcuts")) })
            }
            RowDivider()
            SettingRow("Reconnect", chevron = false, onClick = { h.restart() })
        }
    }
    if (forwards.isNotEmpty()) Group("Port forwards", "Tap one to close it.") {
        c.graph.forwards().forEachIndexed { i, f -> if (i > 0) RowDivider(); SettingRow("${f.remote} on ${f.host}", "localhost:${f.local} on this phone", chevron = false, onClick = { c.graph.closeForward(f.key) }) }
    }
    if (ts.log.isNotEmpty()) Group("Tailscale log") {
        Text(ts.log.takeLast(60).joinToString("\n"), Modifier.padding(14.dp), fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp)
        RowDivider()
        CopyRow("Copy log") { c.copy(ts.log.joinToString("\n")) }
    }
}

@Composable
private fun AboutPage(c: Controller) {
    Box(Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(MaterialTheme.shapes.extraLarge).height(210.dp), contentAlignment = Alignment.Center) {
        Aurora(rx.isDark, Modifier.matchParentSize(), moving = animated())
        Pet(140.dp)
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Rexile", style = MaterialTheme.typography.headlineMedium)
        Text("${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}", style = MaterialTheme.typography.bodySmall, color = rx.secondary)
    }
    Group(footer = "Rexile is an independent client for Rex servers. Superlogical didn’t make it and doesn’t endorse it. It has no account, no analytics and no crash reporting, and connects only to the servers you add.") {
        CopyRow("Copy version info") { c.copy("Rexile ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE}), ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})") }
    }
    Group("Open source") {
        listOf(
            "libghostty-vt" to "MIT · Mitchell Hashimoto, Ghostty contributors", "Tailscale tsnet" to "BSD-3-Clause · Tailscale Inc", "JSch" to "BSD-3-Clause · JCraft, Jeremy Norris, Matthias Wiedemann",
            "OkHttp" to "Apache-2.0 · Square", "ZXing" to "Apache-2.0 · ZXing authors", "Bouncy Castle" to "MIT · Legion of the Bouncy Castle",
            "Inter, JetBrains Mono, Geist Mono, Iosevka" to "SIL OFL 1.1", "Lucide icons" to "ISC · Lucide contributors", "Simple Icons" to "CC0 1.0 · Marks belong to their owners", "Nerd Fonts symbols" to "MIT · Ryan L McIntyre",
        ).forEachIndexed { i, (n, l) -> if (i > 0) RowDivider(); SettingRow(n, l) }
    }
}
