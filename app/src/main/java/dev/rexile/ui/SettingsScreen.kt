package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.data.Settings

/** Not a page of its own, but the setup without the connection. */
internal const val GUIDE = "guide"

/** The settings beside the list of their pages, from this width on. That's a phone on its side too. */
internal val SETTINGS_WIDE = 700.dp

/** Whether [s] belongs in the settings' frame. In the setup these screens lie over it by themselves. */
internal fun Controller.inSettings(s: Screen) = setup == null && (s is Screen.Settings || s is Screen.HostEditor || s is Screen.ThemeEditor)

/** Where the settings on top begin in the stack. */
private fun Controller.firstInSettings(): Int {
    var i = stack.lastIndex
    while (i > 0 && inSettings(stack[i - 1])) i--
    return i
}

/** Goes to another page beside the list, which leaves no trail behind it. */
internal fun Controller.turnTo(s: Screen) {
    val i = firstInSettings()
    direction = 1
    while (stack.lastIndex > i) stack.removeAt(stack.lastIndex)
    if (inSettings(stack[i])) stack[i] = s else stack.add(s)
}

/** Keeps the way back right when a phone turns or a tablet's window changes: side by side, the list isn't a page. */
internal fun Controller.settingsTurned(wide: Boolean) {
    if (!inSettings(current)) return
    val i = firstInSettings()
    if (wide) { if (stack[i] == Screen.Settings() && i < stack.lastIndex) stack.removeAt(i) }
    else if ((stack[i] as? Screen.Settings)?.page != "root") stack.add(i, Screen.Settings())
}

/** Asks before something that isn't saved is lost. The editor on screen sets it. */
internal class Guard { var ask: ((leave: () -> Unit) -> Unit)? = null }

internal val LocalGuard = staticCompositionLocalOf { Guard() }

/** Whether the page is beside the list of pages, which is its way back. */
internal val LocalBeside = compositionLocalOf { false }

/** The name, the page and other words of everything in the settings, for the palette. */
internal fun settingsFound(): List<Triple<String, String, String>> = index.map { Triple(it.title, it.page, it.words) }

@Composable
fun SettingsScreen(c: Controller, page: String, find: String? = null) {
    val s by c.graph.settings.collectAsStateWithLifecycle()
    val fresh = LocalCascade.current != null
    fun set(f: (Settings) -> Settings) = c.graph.store.updateSettings(f)
    fun go(p: String) { if (p == GUIDE) c.openSetup(SetupStep.Welcome, tour = true) else c.push(Screen.Settings(p)) }
    // On the way back it has been found already.
    val spot = remember { if (fresh && find != null) Spot(find) else null }
    CompositionLocalProvider(LocalSpot provides spot) {
        when (page) {
            "general" -> Leaf(c, page, "General") { GeneralPage(c, s, ::set) }
            "notifications" -> Leaf(c, page, "Notifications") { NotificationsPage(c, s, ::set) }
            "interface" -> Leaf(c, page, "Interface") { InterfacePage(c, s, ::set) }
            "themes" -> ThemesPage(c, s, ::set)
            "terminal" -> TerminalPage(c, s, ::set)
            "keyboard" -> Leaf(c, page, "Keyboard") { KeyboardPage(s, ::set, ::go) }
            "shortcuts" -> ShortcutsPage(c)
            "keybar" -> KeyBarPage(c, s, ::set)
            "groups" -> Leaf(c, page, "Shortcut Groups", "The keys behind ${BarKey.Shortcuts.labelOn(LocalServerOs.current)} on the key bar.") { GroupsPage(c, s, ::set) }
            "hosts" -> Leaf(c, page, "Remote Hosts") { HostsPage(c, ::go) }
            "ssh" -> Leaf(c, page, "SSH Key") { SshPage(c) }
            "tailscale" -> Leaf(c, page, "Tailscale") { TailscalePage(c, s, ::set) }
            "developer" -> Leaf(c, page, "Developer") { DeveloperPage(c, s, ::set) }
            "diagnostics" -> Leaf(c, page, "Diagnostics") { DiagnosticsPage(c) }
            "about" -> Leaf(c, page, "About") { AboutPage(c) }
            else -> Leaf(c, "root", "Settings") { SettingsHome(c, s, null) { p, name -> if (p == GUIDE) go(p) else c.push(Screen.Settings(p, name)) } }
        }
    }
}

/** A page of the settings, which knows whether it needs a way back and where it was scrolled to. */
@Composable
internal fun Leaf(c: Controller, page: String, title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}, scroll: Boolean = true, folded: (() -> Boolean)? = null, width: Dp = 720.dp, onBack: () -> Unit = { c.back() }, content: @Composable ColumnScope.() -> Unit) {
    val fresh = LocalCascade.current != null
    val at = remember(page) { c.desk.scroll(page, fresh) }
    Page(title, onBack, actions, scroll, subtitle, back = !LocalBeside.current || hasUnder(c), folded, at, width, content)
}

/** Whether there's another page of the settings under this one. The list isn't one where it's beside the page. */
@Composable
private fun hasUnder(c: Controller) = remember { c.stack.getOrNull(c.stack.lastIndex - 1)?.let { c.inSettings(it) && it != Screen.Settings() } == true }

@Composable
private fun Shown(c: Controller, s: Screen) = when (s) {
    is Screen.HostEditor -> HostEditorScreen(c, s)
    is Screen.ThemeEditor -> ThemeEditorScreen(c, s)
    is Screen.Settings -> SettingsScreen(c, if (LocalBeside.current && s.page == "root") "general" else s.page, s.find)
    else -> {}
}

/** The pages in a list, and next to it the one that's chosen. */
@Composable
internal fun SettingsBeside(c: Controller, now: Screen) {
    // What's on screen while all of this leaves is the last of it.
    var at by remember { mutableStateOf(now) }
    if (c.inSettings(now)) at = now
    val s by c.graph.settings.collectAsStateWithLifecycle()
    val guard = remember { Guard() }
    val moving = animated()
    fun leave(go: () -> Unit) { guard.ask?.invoke(go) ?: go() }
    val sides = WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal)
    CompositionLocalProvider(LocalBeside provides true, LocalGuard provides guard) {
        BoxWithConstraints(Modifier.fillMaxSize().background(rx.page).windowInsetsPadding(sides)) {
            val list = if (maxWidth < 900.dp) 300.dp else 372.dp
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(list).fillMaxHeight()) {
                    val scroll = remember { c.desk.scroll("list", fresh = true) }
                    Page("Settings", { leave { while (c.inSettings(c.current) && c.back()) Unit } }, at = scroll) {
                        SettingsHome(c, s, pageOf(at)) { p, name -> leave { if (p == GUIDE) c.openSetup(SetupStep.Welcome, tour = true) else c.turnTo(Screen.Settings(p, name)) } }
                    }
                }
                VerticalDivider(color = rx.strokeSubtle, thickness = 0.75.dp)
                AnimatedContent(
                    at, Modifier.weight(1f).fillMaxHeight().clipToBounds(), label = "page",
                    transitionSpec = {
                        val deeper = targetState !is Screen.Settings || initialState !is Screen.Settings || pageOf(targetState) == pageOf(initialState)
                        val d = if (c.direction > 0) 1 else -1
                        when {
                            !moving -> EnterTransition.None togetherWith ExitTransition.None
                            deeper -> (slideInHorizontally(tween(260, easing = swift)) { it / 9 * d } + fadeIn(tween(160, 40))) togetherWith (slideOutHorizontally(tween(240, easing = swift)) { -it / 14 * d } + fadeOut(tween(90)))
                            // Another page of the list, which isn't further in, so it only comes up a little.
                            else -> (fadeIn(tween(170, 50)) + slideInVertically(spring(0.9f, 480f)) { it / 40 }) togetherWith fadeOut(tween(70))
                        } using SizeTransform(clip = false) { _, _ -> snap() }
                    },
                ) { page ->
                    val cascade = remember { if (c.direction > 0) Cascade() else null }
                    CompositionLocalProvider(LocalCascade provides cascade) { Shown(c, page) }
                }
            }
        }
    }
}

/** Any of the settings' screens by itself, as on a phone. */
@Composable
internal fun SettingsAlone(c: Controller, s: Screen) = Shown(c, s)

/** The page in the list that [s] belongs to. */
private fun pageOf(s: Screen): String = when (s) {
    is Screen.HostEditor -> "hosts"
    is Screen.ThemeEditor -> "themes"
    is Screen.Settings -> if (s.page == "root") "general" else under[s.page] ?: s.page
    else -> ""
}
