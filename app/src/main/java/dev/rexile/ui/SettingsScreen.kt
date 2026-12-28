package dev.rexile.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RemoveCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.BuildConfig
import dev.rexile.R
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.data.BlinkPref
import dev.rexile.data.BoldBrightPref
import dev.rexile.data.CloseLastTab
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.CursorPref
import dev.rexile.data.CursorTrail
import dev.rexile.data.Settings
import dev.rexile.data.ShortcutGroup
import dev.rexile.data.ShortcutItem
import dev.rexile.net.DeviceKey
import dev.rexile.net.SshLink
import dev.rexile.net.TailStatus
import dev.rexile.term.Fonts
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import dev.rexile.term.hex
import dev.rexile.term.parseHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private class Found(val title: String, val page: String, val words: String = "")

private val index = listOf(
    Found("Label", "general", "device name client"), Found("Remote Control", "general", "automation cli rex do"), Found("App Icon", "general"),
    Found("Keep Connected", "general", "background service notifications"), Found("Activity Notifications", "general", "alerts agents"),
    Found("Color Scheme", "interface", "dark light auto"), Found("Tint with Theme", "interface"), Found("Closing Last Tab", "interface"), Found("Match Program Backgrounds", "interface"),
    Found("Themes", "themes", "colors ghostty iterm import palette"), Found("Terminal Font", "terminal", "iosevka jetbrains geist import"), Found("Font Size", "terminal"), Found("Line Height", "terminal"),
    Found("Improve Text Contrast", "terminal"), Found("Force Theme Palette for Text", "terminal"), Found("Bold Text Uses Bright Colors", "terminal"), Found("Cursor Style", "terminal", "block bar underline"),
    Found("Blink Speed", "terminal", "cursor"), Found("Cursor Trail", "terminal", "shader effect"), Found("Smooth Scrolling", "terminal"), Found("Fit Terminals to This Screen", "terminal", "resize size"),
    Found("Prefer Generated Titles", "terminal"), Found("Autocorrect", "keyboard"), Found("Open Keyboard Manually", "keyboard"), Found("Key Repeat", "keyboard", "hardware bluetooth"),
    Found("Key Bar Layout", "keybar", "keys esc ctrl"), Found("Shortcut Groups", "groups", "function control agents"), Found("Characters", "keyboard", "symbols"), Found("Joystick", "keyboard", "arrows repeat"),
    Found("Haptic Feedback", "keyboard", "vibration"), Found("Remote Hosts", "hosts", "servers"), Found("SSH Key", "ssh", "public private known hosts trust"), Found("Tailscale", "tailscale", "vpn tailnet headscale"),
    Found("Developer Mode", "developer", "network diagnostics"), Found("About", "about", "version license"),
)

@Composable
fun SettingsScreen(c: Controller, page: String) {
    val s by c.graph.settings.collectAsStateWithLifecycle()
    fun set(f: (Settings) -> Settings) = c.graph.store.updateSettings(f)
    fun go(p: String) = c.push(Screen.Settings(p))
    when (page) {
        "general" -> Page("General", { c.back() }) { General(c, s, ::set) }
        "interface" -> Page("Interface", { c.back() }) { Interface(s, ::set) }
        "themes" -> ThemesPage(c, s, ::set)
        "terminal" -> Page("Terminal", { c.back() }) { TerminalPage(c, s, ::set) }
        "keyboard" -> Page("Keyboard", { c.back() }) { KeyboardPage(s, ::set, ::go) }
        "keybar" -> Page("Key Bar Layout", { c.back() }) { KeyBarPage(s, ::set) }
        "groups" -> Page("Shortcut Groups", { c.back() }) { GroupsPage(c, s, ::set) }
        "hosts" -> Page("Remote Hosts", { c.back() }) { HostsPage(c, ::go) }
        "ssh" -> Page("SSH Key", { c.back() }) { SshPage(c) }
        "tailscale" -> Page("Tailscale", { c.back() }) { TailscalePage(c, s, ::set) }
        "developer" -> Page("Developer", { c.back() }) { DeveloperPage(c, s, ::set) }
        "about" -> Page("About", { c.back() }) { AboutPage(c) }
        else -> Page("Settings", { c.back() }) { Home(c, s, ::go) }
    }
}

@Composable
private fun ColumnScope.Home(c: Controller, s: Settings, go: (String) -> Unit) {
    val hosts by c.graph.store.hosts.flow.collectAsStateWithLifecycle()
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    var q by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(bottom = 22.dp), placeholder = { Text("Search settings") }, singleLine = true, shape = CircleShape)
    if (q.isNotBlank()) {
        val hits = index.map { it to fuzzy(q, "${it.title} ${it.words}") }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        if (hits.isEmpty()) Text("No setting matches “$q”.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Group { hits.forEachIndexed { i, f -> if (i > 0) RowDivider(); SettingRow(f.title, onClick = { go(f.page) }) } }
        return
    }
    Group {
        SettingRow("General", icon = { IconTile(Icons.Rounded.Settings, 0xFF8E9AA3, 0xFF5E6A73) }, onClick = { go("general") })
        RowDivider(58.dp)
        SettingRow("Remote Hosts", icon = { IconTile(Icons.Rounded.Public, 0xFF4FA3E3, 0xFF2467B8) }, value = hosts.size.takeIf { it > 0 }?.toString(), onClick = { go("hosts") })
        RowDivider(58.dp)
        SettingRow("Tailscale", icon = { IconTile(Icons.Rounded.Hub, 0xFF51565C, 0xFF22262A) }, value = if (!s.tailscaleEnabled) "Off" else if (ts.connected) "Connected" else "Not connected", onClick = { go("tailscale") })
    }
    Group {
        SettingRow("Interface", icon = { IconTile(Icons.Rounded.Contrast, 0xFF6C8CF0, 0xFF3B57C4) }, value = s.colorScheme.name, onClick = { go("interface") })
        RowDivider(58.dp)
        SettingRow("Themes", icon = { IconTile(Icons.Rounded.Palette, 0xFFF08A5D, 0xFFB8437E) }, value = c.graph.theme(s).name, onClick = { go("themes") })
    }
    Group {
        SettingRow("Terminal", icon = { IconTile(Icons.Rounded.Terminal, 0xFF2C6B4C, 0xFF12382A) }, value = s.font, onClick = { go("terminal") })
        RowDivider(58.dp)
        SettingRow("Keyboard", icon = { IconTile(Icons.Rounded.Keyboard, 0xFFA3ADB5, 0xFF6F7A83) }, onClick = { go("keyboard") })
    }
    Group {
        SettingRow("Developer", icon = { IconTile(Icons.Rounded.Build, 0xFF7F93A6, 0xFF4B5C6D) }, onClick = { go("developer") })
        RowDivider(58.dp)
        SettingRow("About", icon = { IconTile(Icons.Rounded.Info, 0xFF3FB27F, 0xFF1F7A58) }, value = BuildConfig.VERSION_NAME, onClick = { go("about") })
    }
}

@Composable
private fun General(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    var label by rememberSaveable { mutableStateOf(s.deviceLabel) }
    Field("Label", label, { label = it.take(40); set { o -> o.copy(deviceLabel = label.trim()) } }, Build.MODEL ?: "Android")
    Group(footer = "The label is how this phone appears to Rex servers. A new one applies the next time it connects.") {
        ToggleRow("Remote Control", s.remoteControl, "Let your other Rex clients run actions in this app, as with rex do") { v -> set { it.copy(remoteControl = v) } }
    }
    Group(footer = "Keep Connected holds a connection while the app is in the background, so notifications can arrive. It shows a permanent notification and uses more battery.") {
        ToggleRow("Activity Notifications", s.notifyActivity, "When an agent needs you or finishes") { v -> set { it.copy(notifyActivity = v) } }
        RowDivider()
        ToggleRow("Keep Connected", s.keepConnected) { v -> set { it.copy(keepConnected = v) } }
    }
    Group("App icon") {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            icons.forEach { (id, icon) ->
                val on = s.appIcon == id
                Column(Modifier.clip(MaterialTheme.shapes.medium).clickable { setIcon(c, id); set { it.copy(appIcon = id) } }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val image = remember(id) { c.context.getDrawable(icon.second)!!.toBitmap(180, 180).asImageBitmap() }
                    Box(Modifier.border(2.5.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape).padding(4.dp)) { Image(image, icon.first, Modifier.size(50.dp)) }
                    Text(icon.first, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelSmall, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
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
    Group("Color scheme") { ChoiceRows(ColorSchemePref.entries.map { it to it.name }, s.colorScheme) { v -> set { it.copy(colorScheme = v) } } }
    Group {
        ToggleRow("Tint with Theme", s.tintWithTheme, "Color the app to match the terminal") { v -> set { it.copy(tintWithTheme = v) } }
        RowDivider()
        ToggleRow("Match Program Backgrounds", s.matchProgramBackground, "Color the whole screen like a full-screen program") { v -> set { it.copy(matchProgramBackground = v) } }
    }
    Group("Closing the last tab") {
        ChoiceRows(listOf(CloseLastTab.CloseSession to "Closes the session", CloseLastTab.KeepSession to "Keeps the session open, with no tabs"), s.closeLastTab) { v -> set { it.copy(closeLastTab = v) } }
    }
}

// ---- Themes ----

@Composable
private fun ThemesPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val customs by c.graph.store.themes.flow.collectAsStateWithLifecycle()
    var add by remember { mutableStateOf(false) }
    var dark by rememberSaveable { mutableStateOf(c.graph.isDark(s)) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importTheme(c, uri) }
    Page("Themes", { c.back() }, actions = {
        Box {
            RoundButton(Icons.Rounded.Add, "Add a theme", { add = true })
            DropdownMenu(add, { add = false }) {
                DropdownMenuItem({ Text("New from current") }, { add = false; c.push(Screen.ThemeEditor(if (dark) s.darkTheme else s.lightTheme, duplicate = true)) })
                DropdownMenuItem({ Text("Import a Ghostty or iTerm file") }, { add = false; import.launch(arrayOf("*/*")) })
                DropdownMenuItem({ Text("Paste a Ghostty theme") }, {
                    add = false
                    val clip = c.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c.context)?.toString().orEmpty()
                    save(c, Themes.fromGhostty(freeName(c, "Pasted theme"), text))
                })
            }
        }
    }) {
        Group { ChoiceRows(listOf(false to "Used in light mode: ${s.lightTheme}", true to "Used in dark mode: ${s.darkTheme}"), dark) { dark = it } }
        val list = (customs + Themes.builtIn).sortedBy { it.isDark != dark }
        Group(if (dark) "Choose for dark mode" else "Choose for light mode") {
            list.forEachIndexed { i, t ->
                if (i > 0) RowDivider()
                ThemeRow(c, t, selected = t.name == if (dark) s.darkTheme else s.lightTheme) { set { if (dark) it.copy(darkTheme = t.name) else it.copy(lightTheme = t.name) } }
            }
        }
    }
}

private fun freeName(c: Controller, base: String): String {
    val taken = c.graph.themes().map { it.name }.toSet()
    return if (base !in taken) base else (2..999).map { "$base $it" }.first { it !in taken }
}

private fun save(c: Controller, t: TermTheme?) {
    if (t == null) {
        c.attempt { throw IllegalArgumentException("That isn't a theme. It needs at least a background and a foreground color.") }
        return
    }
    c.graph.store.themes.update { it + t }
    c.graph.store.updateSettings { if (t.isDark) it.copy(darkTheme = t.name) else it.copy(lightTheme = t.name) }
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
    Row(Modifier.fillMaxWidth().clickable(onClick = onPick).padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        ThemeSwatch(t, Modifier.width(112.dp))
        Text(t.name, Modifier.padding(start = 14.dp).weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (selected) Icon(Icons.Rounded.CheckCircle, "Selected", tint = MaterialTheme.colorScheme.primary)
        Box {
            IconButton({ menu = true }) { Icon(androidx.compose.material.icons.Icons.Rounded.Palette, "Options for ${t.name}", Modifier.size(19.dp), tint = MaterialTheme.colorScheme.outline) }
            DropdownMenu(menu, { menu = false }) {
                if (t.custom) DropdownMenuItem({ Text("Edit") }, { menu = false; c.push(Screen.ThemeEditor(t.name, duplicate = false)) })
                DropdownMenuItem({ Text("Duplicate and edit") }, { menu = false; c.push(Screen.ThemeEditor(t.name, duplicate = true)) })
                DropdownMenuItem({ Text("Copy as Ghostty theme") }, { menu = false; c.copy(Themes.toGhostty(t)) })
                if (t.custom) DropdownMenuItem({ Text("Delete", color = MaterialTheme.colorScheme.error) }, {
                    menu = false
                    c.graph.store.themes.update { l -> l.filterNot { it.name == t.name } }
                })
            }
        }
    }
}

@Composable
private fun ThemeSwatch(t: TermTheme, modifier: Modifier = Modifier) = Column(
    modifier.clip(RoundedCornerShape(9.dp)).background(Color(t.background)).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 7.dp),
) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = Color(t.ansi[2]))) { append("~/code ") }
            withStyle(SpanStyle(color = Color(t.accent))) { append("❯ ") }
            withStyle(SpanStyle(color = Color(t.foreground))) { append("ls") }
            withStyle(SpanStyle(background = Color(t.cursor))) { append(" ") }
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
            source.ansi.forEachIndexed { i, v -> put(names[i], hex(v)) }
        }
    }
    var picked by remember { mutableStateOf("Background") }
    fun of(k: String) = parseHex(colors[k].orEmpty()) ?: 0xFF888888.toInt()
    val draft = TermTheme(name.trim(), of("Background"), of("Foreground"), of("Cursor"), of("Selection"), names.map(::of), custom = true)
    fun done() {
        val clash = c.graph.themes().any { it.name == draft.name && (at.duplicate || it.name != at.name) }
        if (draft.name.isEmpty() || clash) {
            c.toast(if (clash) "Another theme has that name" else "Give the theme a name")
            return
        }
        c.graph.store.themes.update { l -> if (at.duplicate) l + draft else l.map { if (it.name == at.name) draft else it } }
        c.graph.store.updateSettings { s ->
            val was = if (at.duplicate) null else at.name
            var n = s
            if (n.darkTheme == was) n = n.copy(darkTheme = draft.name)
            if (n.lightTheme == was) n = n.copy(lightTheme = draft.name)
            if (at.duplicate) n = if (draft.isDark) n.copy(darkTheme = draft.name) else n.copy(lightTheme = draft.name)
            n
        }
        c.back()
    }
    Page(if (at.duplicate) "New theme" else "Edit theme", { c.back() }, actions = { Button(::done) { Text("Save") } }) {
        Column(Modifier.imePadding()) {
            ThemeSwatch(draft, Modifier.fillMaxWidth().padding(bottom = 16.dp))
            Field("Name", name, { name = it })
            FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                (listOf("Background", "Foreground", "Cursor", "Selection") + names).forEach { k ->
                    Box(
                        Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color(of(k)))
                            .border(if (picked == k) 3.dp else 0.5.dp, if (picked == k) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)).clickable(onClickLabel = k) { picked = k },
                    )
                }
            }
            Text(picked, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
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
                throw IllegalArgumentException("Android can't read that font.")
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
        ToggleRow("Improve Text Contrast", s.improveContrast, "Adjust text that's hard to read") { v -> set { it.copy(improveContrast = v) } }
        RowDivider()
        ToggleRow("Force Theme Palette for Text", s.forcePalette, "Use the nearest theme color for every text color") { v -> set { it.copy(forcePalette = v) } }
    }
    Group("Bold text uses bright colors") {
        ChoiceRows(listOf(BoldBrightPref.Off to "Never", BoldBrightPref.Always to "Always", BoldBrightPref.LightThemes to "In light themes", BoldBrightPref.DarkThemes to "In dark themes"), s.boldBright) { v -> set { it.copy(boldBright = v) } }
    }
    Group("Cursor") {
        ChoiceRows(CursorPref.entries.map { it to it.name }, s.cursor) { v -> set { it.copy(cursor = v) } }
        RowDivider()
        SliderRow("Thickness", s.cursorThickness, 0.5f..3f, 9, { "%.2g dp".format(it) }) { v -> set { it.copy(cursorThickness = v) } }
        RowDivider()
        ToggleRow("Rounded Corners", s.cursorRounded) { v -> set { it.copy(cursorRounded = v) } }
        RowDivider()
        ToggleRow("Smooth Movement", s.cursorSmooth) { v -> set { it.copy(cursorSmooth = v) } }
        RowDivider()
        ToggleRow("Force Style", s.cursorForce, "Keep this style when programs ask for another") { v -> set { it.copy(cursorForce = v) } }
    }
    Group("Blink speed") { ChoiceRows(BlinkPref.entries.map { it to it.name }, s.cursorBlink) { v -> set { it.copy(cursorBlink = v) } } }
    Group("Cursor trail") { ChoiceRows(CursorTrail.entries.map { it to it.name }, s.cursorTrail) { v -> set { it.copy(cursorTrail = v) } } }
    Group {
        ToggleRow("Smooth Scrolling", s.smoothScroll, "Move by pixels instead of lines") { v -> set { it.copy(smoothScroll = v) } }
        RowDivider()
        ToggleRow("Fit Terminals to This Screen", s.resizeOnOpen, "Off keeps the desktop's size and scales it down") { v -> set { it.copy(resizeOnOpen = v) } }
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
        ToggleRow("Keep Keyboard Open", s.keepKeyboardOpen, "Open it again after the composer") { v -> set { it.copy(keepKeyboardOpen = v) } }
        RowDivider()
        ToggleRow("Open Keyboard Manually", s.manualKeyboard, "Tapping a terminal leaves the keyboard closed") { v -> set { it.copy(manualKeyboard = v) } }
    }
    Group("Key bar") {
        SettingRow("Key Bar Layout", value = "${s.barKeys.size} keys", onClick = { go("keybar") })
        RowDivider()
        SettingRow("Shortcut Groups", value = "${s.shortcutGroups.size}", onClick = { go("groups") })
        RowDivider()
        ToggleRow("Use Symbols", s.useSymbols, "⎋ instead of esc") { v -> set { it.copy(useSymbols = v) } }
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
        ToggleRow("Key Repeat", s.keyRepeat) { v -> set { it.copy(keyRepeat = v) } }
        RowDivider()
        SliderRow("Delay Until Repeat", s.keyRepeatDelay.toFloat(), 150f..1000f, 16, { "${it.toInt()} ms" }) { v -> set { it.copy(keyRepeatDelay = v.toInt()) } }
        RowDivider()
        SliderRow("Key Repeat Interval", s.keyRepeatInterval.toFloat(), 15f..200f, 36, { "${it.toInt()} ms" }) { v -> set { it.copy(keyRepeatInterval = v.toInt()) } }
    }
}

@Composable
private fun KeyBarPage(s: Settings, set: ((Settings) -> Settings) -> Unit) {
    fun move(i: Int, by: Int) = set { o -> o.copy(barKeys = o.barKeys.toMutableList().apply { if (i + by in indices) add(i + by, removeAt(i)) }) }
    Group("On the bar") {
        s.barKeys.forEachIndexed { i, id ->
            val k = BarKey.of(id) ?: return@forEachIndexed
            if (i > 0) RowDivider()
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ set { it.copy(barKeys = it.barKeys - id) } }) { Icon(Icons.Rounded.RemoveCircle, "Remove ${k.title}", tint = MaterialTheme.colorScheme.error) }
                Text(k.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                IconButton({ move(i, -1) }, enabled = i > 0) { Icon(Icons.Rounded.ArrowUpward, "Move ${k.title} earlier", Modifier.size(20.dp)) }
                IconButton({ move(i, 1) }, enabled = i < s.barKeys.lastIndex) { Icon(Icons.Rounded.ArrowDownward, "Move ${k.title} later", Modifier.size(20.dp)) }
            }
        }
    }
    val more = BarKey.entries.filter { it.id !in s.barKeys }
    if (more.isNotEmpty()) Group("More keys") {
        more.forEachIndexed { i, k -> if (i > 0) RowDivider(); SettingRow(k.title, chevron = false, onClick = { set { it.copy(barKeys = it.barKeys + k.id) } }) { Icon(Icons.Rounded.Add, "Add") } }
    }
    Group { SettingRow("Reset to default", chevron = false, onClick = { set { it.copy(barKeys = Settings().barKeys) } }) }
}

@Composable
private fun GroupsPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    var adding by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    fun edit(id: String, f: (ShortcutGroup) -> ShortcutGroup) = set { o -> o.copy(shortcutGroups = o.shortcutGroups.map { if (it.id == id) f(it) else it }) }
    s.shortcutGroups.forEach { g ->
        Group(g.name) {
            g.items.forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                SettingRow(item.label, value = if (item.text) "Types “${item.send}”${if (item.enter) " ⏎" else ""}" else item.send) {
                    IconButton({ edit(g.id) { it.copy(items = it.items - item) } }) { Icon(Icons.Rounded.Close, "Remove ${item.label}", Modifier.size(18.dp)) }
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
        TextDialog("Add a shortcut", "", "ctrl+x, f5, or “/review⏎ for text", "Add", { adding = null }) { v ->
            // A leading quote means text, and a trailing return sign presses Enter after it.
            val quoted = v.startsWith("“") || v.startsWith("\"") || v.startsWith("/")
            val enter = v.endsWith("⏎") || v.startsWith("/")
            val body = v.removePrefix("“").removePrefix("\"").removeSuffix("⏎").removeSuffix("”").removeSuffix("\"")
            if (!quoted && KeyInput.parse(v) == null) c.toast("Rexile doesn't know the key “$v”")
            else edit(id) { it.copy(items = it.items + if (quoted) ShortcutItem(body, body, text = true, enter = enter) else ShortcutItem(v, v)) }
        }
    }
}

// ---- Hosts, SSH and Tailscale ----

@Composable
private fun HostsPage(c: Controller, go: (String) -> Unit) {
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    if (hubs.isNotEmpty()) Group {
        hubs.forEachIndexed { i, h ->
            val st by h.state.collectAsStateWithLifecycle()
            if (i > 0) RowDivider(54.dp)
            SettingRow(
                h.host.name, if (st.link == LinkState.Online) listOfNotNull(st.route, st.serverVersion?.let { "Rex $it" }).joinToString(" · ") else st.error ?: h.host.addresses.firstOrNull(),
                icon = { Icon(h.host.icon.vector(), null, Modifier.size(24.dp)) }, value = if (!h.host.enabled) "Off" else st.link.name.takeIf { st.link != LinkState.Online }, onClick = { c.push(Screen.HostEditor(h.host.id)) },
            )
        }
    }
    Group { SettingRow("Connect to a host…", chevron = false, onClick = { c.pairing = true }) }
    Group { SettingRow("SSH Key", "The key for ssh:// hosts, and the servers you trust", icon = { Icon(Icons.Rounded.Key, null) }, onClick = { go("ssh") }) }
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
    Group("This device's key", "An ECDSA P-256 key that this phone's secure hardware keeps. It can't be copied off the phone.") {
        if (device) {
            val line = remember(version) { DeviceKey.publicLine() }
            Text(line, Modifier.padding(16.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
            RowDivider()
            SettingRow("Copy public key", "Add it to ~/.ssh/authorized_keys on the server", chevron = false, onClick = { c.copy(line) })
            RowDivider()
            SettingRow("Delete key", chevron = false, danger = true, onClick = { DeviceKey.delete(); version++ })
        } else SettingRow("Create a key", chevron = false, onClick = { c.attempt { withContext(Dispatchers.IO) { DeviceKey.create() }; version++ } })
    }
    val imported = remember(version) { store.secret("ssh-key") }
    if (imported != null) Group("Imported key", "Encrypted on this phone.") {
        val line = remember(version) { runCatching { SshLink.inspectKey(imported, store.secret("ssh-passphrase")) }.getOrNull() }
        if (line != null) {
            Text(line, Modifier.padding(16.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
            RowDivider()
        }
        SettingRow("Remove imported key", chevron = false, danger = true, onClick = { store.setSecret("ssh-key", null); store.setSecret("ssh-passphrase", null); version++ })
    } else {
        Text("Import a private key", Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field("Private key", pem, { pem = it; error = null }, "-----BEGIN OPENSSH PRIVATE KEY-----", lines = 4, error = error)
        Field("Passphrase", pass, { pass = it }, "If the key has one", secret = true)
        Button({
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
        }, Modifier.padding(bottom = 22.dp), enabled = pem.isNotBlank()) { Text("Import") }
    }
    if (known.isNotEmpty()) Group("Trusted servers") {
        known.keys.sorted().forEachIndexed { i, h ->
            if (i > 0) RowDivider()
            SettingRow(h) { IconButton({ store.knownHosts.update { it - h } }) { Icon(Icons.Rounded.Delete, "Forget $h") } }
        }
    }
}

@Composable
private fun TailscalePage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    var status by remember { mutableStateOf(TailStatus()) }
    LaunchedEffect(ts.connected) { while (ts.connected) { status = c.graph.tailscale.status(); delay(4_000) } }
    Group(footer = "Rexile joins your tailnet on its own, without the Tailscale app and without a VPN. Only Rexile's connections use it. If the Tailscale app already runs on this phone, you don't need this.") {
        ToggleRow("Use Built-in Tailscale", s.tailscaleEnabled) { v -> set { it.copy(tailscaleEnabled = v) } }
    }
    if (s.tailscaleEnabled) {
        val url = ts.authUrl
        when {
            ts.error != null -> Text(ts.error.orEmpty(), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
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
                Button({ CustomTabsIntent.Builder().build().launchUrl(c.context, Uri.parse(url)) }, Modifier.fillMaxWidth().padding(bottom = 22.dp).heightIn(min = 52.dp)) { Text("Sign in to Tailscale") }
            }
            else -> Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Starting…", Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Text("Advanced", Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Field("Preferred hostname", s.tailscaleHostname, { v -> set { it.copy(tailscaleHostname = v.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }) } }, "rexile-phone")
    Field("Control server", s.tailscaleControlUrl, { v -> set { it.copy(tailscaleControlUrl = v.trim()) } }, "Tailscale's own, or a Headscale URL")
    Group(footer = "These apply the next time the built-in Tailscale starts. Tailscale's log upload is off unless you turn it on.") {
        ToggleRow("Send Logs to Tailscale", s.tailscaleLogs) { v -> set { it.copy(tailscaleLogs = v) } }
    }
}

// ---- Developer and About ----

@Composable
private fun DeveloperPage(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val ts by c.graph.tailscale.state.collectAsStateWithLifecycle()
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    Group { ToggleRow("Developer Mode", s.developerMode) { v -> set { it.copy(developerMode = v) } } }
    if (!s.developerMode) return
    Group("Network diagnostics") {
        ToggleRow("Show Over the Screen", s.networkOverlay) { v -> set { it.copy(networkOverlay = v) } }
        hubs.forEach { h ->
            val st by h.state.collectAsStateWithLifecycle()
            RowDivider()
            SettingRow(h.host.name, listOfNotNull(st.link.name, st.route, st.error, "${st.drops} drops", h.clientId).joinToString("\n"))
        }
    }
    if (ts.log.isNotEmpty()) Group("Tailscale log") {
        Text(ts.log.takeLast(60).joinToString("\n"), Modifier.padding(14.dp), fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp)
        RowDivider()
        SettingRow("Copy log", chevron = false, onClick = { c.copy(ts.log.joinToString("\n")) })
    }
}

@Composable
private fun AboutPage(c: Controller) {
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Mascot(132.dp, lively = true)
        Text("Rexile", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.headlineSmall)
        Text("${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Group(footer = "Rexile is an independent client for Rex servers. Superlogical didn't make it and doesn't endorse it. It has no account, no analytics and no crash reporting, and connects only to the servers you add.") {
        SettingRow("Copy version info", chevron = false, onClick = { c.copy("Rexile ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE}), ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})") })
    }
    Group("Open source") {
        listOf(
            "libghostty-vt" to "MIT · Mitchell Hashimoto, Ghostty contributors", "Tailscale tsnet" to "BSD-3-Clause · Tailscale Inc", "JSch" to "BSD-3-Clause · JCraft, Jeremy Norris, Matthias Wiedemann",
            "OkHttp" to "Apache-2.0 · Square", "ZXing" to "Apache-2.0 · ZXing authors", "Bouncy Castle" to "MIT · Legion of the Bouncy Castle",
            "JetBrains Mono, Geist Mono, Iosevka" to "SIL OFL 1.1", "Nerd Fonts symbols" to "MIT · Ryan L McIntyre",
        ).forEachIndexed { i, (n, l) -> if (i > 0) RowDivider(); SettingRow(n, l) }
    }
}
