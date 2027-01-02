package dev.rexile.ui

import androidx.compose.runtime.*
import dev.rexile.core.*
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import kotlinx.serialization.json.JsonObject

/** Every action by name, with the words it is found by and when it applies. */
internal fun Controller.catalog(): List<Action> {
    val inTerminal = { current is Screen.Terminal && place() != null }
    val shell = { inTerminal() && place()?.pane?.creator == TERMINAL }
    val inSplit = { (place()?.tab?.panes?.size ?: 1) > 1 }
    val manyTabs = { (place()?.session?.tabs?.size ?: 1) > 1 }
    fun set(f: (Settings) -> Settings) = graph.store.updateSettings(f)
    fun fontBy(d: Float) = set { it.copy(fontSize = (it.fontSize + d).coerceIn(6f, 28f)) }
    fun at(f: (Controller.Place) -> Unit): (JsonObject?) -> Unit = { place()?.let(f) }
    val words = Arg.Type.Text
    val sides = Side.entries.map { it.name.lowercase() }
    return buildList {
        fun add(name: String, title: String, category: String, keywords: String = "", enabled: () -> Boolean = { true }, hidden: Boolean = false, args: List<Arg> = emptyList(), repeats: Boolean = false, run: (JsonObject?) -> Unit) =
            add(Action(name, title, category, keywords, enabled, hidden, args, repeats, run = run))

        add("client.palette.toggle", "Command Palette…", "App", "search commands", hidden = true) { palette = if (palette == null) PalettePage.Commands else null }
        add("pane.go_to", "Go to Anything…", "Go to", "jump switch find tab pane session agent") { palette = PalettePage.Anywhere }
        add("session.switch", "Change Session…", "Go to", "switch jump go") { palette = PalettePage.Sessions }
        add("pane.view_activity", "View Activity…", "Go to", "active working blocked failed done agents status") { palette = PalettePage.Activity }
        add("client.tab.pin", "Pin or Unpin Tab", "Tab", "bookmark favorite sessions", { place() != null }) {
            place()?.let { p -> pinTab(p.hub, p.tab, !graph.settings.value.isPinned(p.hub.host.id, p.tab.id)) }
        }
        add("client.activity.next", "Next Waiting Agent", "Go to", "blocked approve claude codex") { nextWaiting() }
        add("client.navigate.back", "Back to Last Pane", "Go to", "history previous", { canGoBack }) { travel(-1) }
        add("client.navigate.forward", "Forward to Next Pane", "Go to", "history", { canGoForward }) { travel(1) }
        add("client.home", "Show All Sessions", "Go to", "home list") { home() }

        add("client.window.new", "New Window", "App", "workspace split screen") {
            dev.rexile.WorkspaceActivity.launch(context as android.app.Activity, null)
        }
        add("client.window.close", "Close Window", "App", "workspace leave sessions running") {
            (context as android.app.Activity).finishAndRemoveTask()
        }
        add("client.tab.move_to_new_window", "Move Tab to New Window", "Tab", "workspace split screen detach", inTerminal, run = at { p ->
            dev.rexile.WorkspaceActivity.launch(context as android.app.Activity, current as Screen.Terminal)
            // Tabs belong to the server and stay accessible from both windows.
            if (p.session.tabs.size > 1) stepTab(1) else home()
        })
        add("client.tab.new", "New Tab", "Tab", "create window add", inTerminal, run = at { newTab(it.hub, it.session.id, it.hub.state.value.blocks[it.pane.blockId]?.process?.cwd) })
        add("client.tab.overview", "Tab Overview", "Tab", "grid thumbnails", inTerminal, run = at { push(Screen.Overview(it.hub.host.id, it.session.id)) })
        add("client.tab.next", "Show Next Tab", "Tab", "cycle forward", { inTerminal() && manyTabs() }) { stepTab(1) }
        add("client.tab.previous", "Show Previous Tab", "Tab", "cycle back", { inTerminal() && manyTabs() }) { stepTab(-1) }
        add("client.tab.goto", "Go to Tab", "Tab", "number index", inTerminal, hidden = true, args = listOf(Arg("index", Arg.Type.Whole, required = true, about = "The tab to show. Tabs count from 1, and -1 means the last tab."))) { a ->
            val p = place() ?: return@add
            val i = a?.int("index") ?: return@add
            showTab(p, p.session.tabs.getOrNull(if (i < 0) p.session.tabs.size + i else i - 1), if (i > p.session.tabs.indexOfFirst { it.id == p.tab.id }) 1 else -1)
        }
        add("client.tab.rename", "Rename Tab…", "Tab", "label title", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Tab, it.session.id, it.tab.id, it.tab.label) })
        add("client.tab.move.backward", "Move Tab Backward", "Tab", "reorder left earlier", { inTerminal() && manyTabs() }) { moveTab(-1) }
        add("client.tab.move.forward", "Move Tab Forward", "Tab", "reorder right later", { inTerminal() && manyTabs() }) { moveTab(1) }
        add("client.tab.move", "Move Tab", "Tab", enabled = inTerminal, hidden = true, args = listOf(Arg("direction", words, required = true, choices = listOf("backward", "forward")))) { moveTab(if (it?.str("direction") == "backward") -1 else 1) }
        add("client.tab.close", "Close Tab", "Tab", "window", inTerminal, run = at { closeTab(it.hub, it.session, it.tab) })
        add("client.tab.close_others", "Close Other Tabs", "Tab", "only keep", { inTerminal() && manyTabs() }, run = at { p ->
            attempt {
                val others = p.session.tabs.filter { it.id != p.tab.id }
                others.forEach { t -> p.hub.closeTab(p.session.id, t.id); t.panes.forEach { graph.closeTerminal(p.hub.host.id, it.blockId) } }
                if (others.isNotEmpty()) offerUndo(p.hub, "Other tabs", others.size)
            }
        })

        add("client.pane.arrange", "Arrange Panes…", "Pane", "layout map move resize drag split window", inTerminal) { arranging = true }
        add("pane.split.right", "Split Pane Right", "Pane", "horizontal divide new", inTerminal) { split(Side.Right) }
        add("pane.split.down", "Split Pane Down", "Pane", "vertical divide new below", inTerminal) { split(Side.Down) }
        add("pane.split.left", "Split Pane Left", "Pane", "divide new", inTerminal) { split(Side.Left) }
        add("pane.split.up", "Split Pane Up", "Pane", "divide new above", inTerminal) { split(Side.Up) }
        add("pane.split.auto", "Split Pane Best Fit", "Pane", "automatic divide new", inTerminal) { splitBestFit() }
        add("pane.split", "Split Pane", "Pane", enabled = inTerminal, hidden = true, args = listOf(Arg("direction", words, required = true, choices = sides + "auto"))) { a -> Side.of(a?.str("direction"))?.let(::split) ?: splitBestFit() }
        add("pane.new_floating", "New Floating Pane", "Pane", "overlay popup scratchpad window", inTerminal) { floating() }
        add("pane.float", "Float or Dock Pane", "Pane", "layer detach tile", { inTerminal() && inSplit() }, run = at(::float))
        add("pane.minimize_floating", "Minimize Floating Window", "Pane", "hide stash", { place()?.pane?.floating == true }, run = at { p -> attempt { p.hub.minimize(p.session.id, p.pane.layerId, !p.pane.minimized) } })
        add("pane.minimize_all_floating", "Minimize All Floating Windows", "Pane", "hide stash", { place()?.tab?.panes?.any { it.floating && !it.minimized } == true }, run = at { p ->
            attempt { p.tab.panes.filter { it.floating && !it.minimized }.map { it.layerId }.distinct().forEach { p.hub.minimize(p.session.id, it, true) } }
        })
        add("pane.zoom", "Zoom Pane", "Pane", "maximize fill restore", { inTerminal() && inSplit() }, run = at(::toggleZoom))
        add("pane.balance", "Balance Splits", "Pane", "equalize evenly", { inTerminal() && inSplit() }, run = at(::balance))
        add("pane.focus_next", "Focus Next Pane", "Pane", "forward", inTerminal) { step(1) }
        add("pane.focus_previous", "Focus Previous Pane", "Pane", "back", inTerminal) { step(-1) }
        for (d in Side.entries) {
            val id = d.name.lowercase()
            add("pane.focus.$id", "Focus Pane ${d.name}", "Pane", "navigate", { inTerminal() && inSplit() }) { focusSide(d) }
            add("pane.move.$id", "Move Pane ${d.name}", "Pane", "swap rearrange", { inTerminal() && inSplit() }) { swapSide(d) }
        }
        add("pane.resize", "Resize Pane", "Pane", enabled = { inTerminal() && inSplit() }, hidden = true, repeats = true, args = listOf(Arg("direction", words, required = true, choices = sides), Arg("amount", Arg.Type.Number, about = "How far to move the divider, as a percentage of the split it divides. The default is 5."))) { a ->
            val amount = a?.get("amount")?.double()?.toFloat() ?: 5f
            if (!amount.isFinite() || amount <= 0) throw Refusal("The resize amount must be greater than zero.")
            Side.of(a?.str("direction"))?.let { resizeSide(it, amount) }
        }
        add("pane.move_to_new_tab", "Move Pane to New Tab", "Pane", "detach break out", { inTerminal() && inSplit() }, run = at(::breakOut))
        add("pane.move_to_tab", "Move Pane to Tab…", "Pane", "send join", { inTerminal() && manyTabs() }) { palette = PalettePage.MoveToTab }
        add("pane.rename", "Rename Pane…", "Pane", "label title", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Pane, it.session.id, it.pane.blockId, it.pane.label) })
        add("client.pane.details", "Pane Details…", "Pane", "program resume records activity subagents status size process directory", inTerminal) {
            details = current as? Screen.Terminal
        }
        add("client.agent.model", "Model and Effort…", "Pane", "agent codex claude reasoning thinking switch opus sonnet gpt", {
            inTerminal() && place()?.let { AgentMenus.offered(it.hub.state.value.blocks[it.pane.blockId]) } == true
        }) { agentMenu = current as? Screen.Terminal }
        add("client.pane.keep_size", "Keep Pane Size with Keyboard", "Pane", "resize shrink grid rows stable shift soft", inTerminal, run = at { p ->
            val on = !graph.settings.value.isSteady(p.hub.host.id, p.pane.blockId)
            keepSize(p.hub, p.pane.blockId, on)
            toast(if (on) "This pane keeps its size" else "This pane shrinks for the keyboard")
        })
        add("client.following.resume", "Resume Following", "Go to", "computer focus watch", { following.paused && current is Screen.Terminal }) { resumeFollowing() }
        add("pane.handoff", "Hand Off to Another Device…", "Pane", "mac move send", inTerminal) { handoff = current as? Screen.Terminal }
        add("pane.copy_id", "Copy Block ID", "Pane", "identifier target agent", inTerminal, run = at { copy(it.pane.blockId) })
        add("pane.close", "Close Pane", "Pane", "kill", inTerminal, run = at { closePane(it.hub, it.session.id, it.pane.blockId) })
        add("client.close", "Close", "Pane", enabled = inTerminal, hidden = true, run = at { closePane(it.hub, it.session.id, it.pane.blockId) })
        add("pane.close_others", "Close Other Panes", "Pane", "only keep", { inTerminal() && inSplit() }, run = at { p ->
            attempt {
                val others = p.tab.panes.filter { it.blockId != p.pane.blockId }
                others.forEach { p.hub.closePane(p.session.id, it.blockId); graph.closeTerminal(p.hub.host.id, it.blockId) }
                if (others.isNotEmpty()) offerUndo(p.hub, "Other panes", others.size)
            }
        })

        add("client.find.open", "Find…", "Terminal", "search text scrollback history", inTerminal) { terminal?.find() }
        add("client.find.next", "Find Next", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.findStep(true) }
        add("client.find.previous", "Find Previous", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.findStep(false) }
        add("client.composer.open", "Compose Input…", "Terminal", "prompt write attach photo image file upload", shell, args = listOf(Arg("text", words, about = "What to start the message with."))) { a -> terminal?.openComposer(a?.str("text").orEmpty()) }
        add("pane.insert_photo", "Insert Photo…", "Terminal", "image picture upload send library", shell) { picking = Pick.Photos }
        add("pane.insert_file", "Insert File…", "Terminal", "upload send document", shell) { picking = Pick.Files }
        add("pane.go_to_directory", "Go to Directory…", "Terminal", "folder path cd new tab", shell) { palette = PalettePage.Folder(insert = false) }
        add("client.block.shortcuts", "Block Shortcuts…", "Terminal", "viewer browser files wrap hidden filter", {
            place()?.pane?.flavor in setOf(BROWSER_FLAVOR, VIEWER_FLAVOR)
        }) { palette = PalettePage.BlockActions }
        add("client.files.browse", "Browse Remote Files…", "Terminal", "download save share path folder symlink hidden", shell) {
            palette = PalettePage.Folder(insert = true, browse = true)
        }
        add("pane.insert_path", "Insert Path…", "Terminal", "file folder type browse", shell) { palette = PalettePage.Folder(insert = true) }
        add("pane.paste", "Paste", "Terminal", "clipboard insert", inTerminal) { terminal?.paste() }
        add("pane.copy", "Copy", "Terminal", "selection clipboard", { inTerminal() && terminal?.hasSelection == true }) { terminal?.copy() }
        add("pane.select_all", "Select All", "Terminal", "copy scrollback", inTerminal) { terminal?.selectAll() }
        add("client.prompt.previous", "Jump to Previous Prompt", "Terminal", "scroll command history up", inTerminal, repeats = true) { terminal?.scroll(ScrollTo.Prompts(-1)) }
        add("client.prompt.next", "Jump to Next Prompt", "Terminal", "scroll command history down", inTerminal, repeats = true) { terminal?.scroll(ScrollTo.Prompts(1)) }
        add("client.scroll.top", "Scroll to Top", "Terminal", "start oldest", inTerminal) { terminal?.scroll(ScrollTo.Start) }
        add("client.scroll.bottom", "Scroll to Bottom", "Terminal", "end latest newest", inTerminal) { terminal?.scroll(ScrollTo.End) }
        add("client.scroll.page_up", "Scroll Page Up", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.scroll(ScrollTo.Pages(-1f)) }
        add("client.scroll.page_down", "Scroll Page Down", "Terminal", enabled = inTerminal, hidden = true, repeats = true) { terminal?.scroll(ScrollTo.Pages(1f)) }
        add("client.scroll.lines", "Scroll by Lines", "Terminal", enabled = inTerminal, hidden = true, repeats = true, args = listOf(Arg("count", Arg.Type.Whole, required = true, about = "How many rows to scroll. Negative scrolls back through the scrollback."))) { a -> terminal?.scroll(ScrollTo.Lines(a?.int("count") ?: 0)) }
        add("client.scroll.pages", "Scroll by Pages", "Terminal", enabled = inTerminal, hidden = true, repeats = true, args = listOf(Arg("count", Arg.Type.Number, required = true, about = "How many pages to scroll, where 0.5 is half a page. Negative scrolls back through the scrollback."))) { a -> terminal?.scroll(ScrollTo.Pages(a?.get("count")?.double()?.toFloat() ?: 0f)) }
        add("pane.send_key", "Send Key", "Terminal", enabled = inTerminal, hidden = true, repeats = true, args = listOf(Arg("key", words, required = true, about = "The key to send, written the way a key binding is, such as ctrl+u."))) { a ->
            val key = a?.str("key").orEmpty()
            terminal?.key(KeyInput.parse(key) ?: throw Refusal("“$key” isn’t a key Rexile knows."))
        }
        add("terminal.send", "Send Text", "Terminal", enabled = inTerminal, hidden = true, args = listOf(Arg("text", words, required = true))) { a -> terminal?.send(a?.str("text").orEmpty()) }
        add("$TERMINAL.clear", "Clear Terminal", "Terminal", "scrollback erase", shell, run = at { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "clear") } })
        add("$TERMINAL.reset", "Reset Terminal", "Terminal", "", shell, run = at { p -> attempt { p.hub.terminal(p.session.id, p.pane.blockId, "reset") } })
        add("client.keyboard.show", "Show Keyboard", "Terminal", "type input", inTerminal) { terminal?.showKeyboard() }
        add("client.keyboard.hide", "Hide Keyboard", "Terminal", "dismiss", inTerminal) { terminal?.hideKeyboard() }
        add("client.key_bar.show", "Show Key Bar", "Terminal", "hardware keyboard touch keys", { inTerminal() && keyBarSpare && !keyBarAsked }) { keyBarAsked = true }
        add("client.key_bar.hide", "Hide Key Bar", "Terminal", "hardware keyboard touch keys", { inTerminal() && keyBarSpare && keyBarAsked }) { keyBarAsked = false }

        add("session.new", "New Session…", "Session", "create start", args = listOf(Arg("label", words), Arg("command", words, about = "What to run in it."))) { a -> anyHub()?.let { h -> if (a != null) createSession(h, a.str("label").orEmpty(), a.str("command")) else newSessionOn = h } }
        add("session.next", "Next Session", "Session", "cycle", inTerminal) { stepSession(1) }
        add("session.previous", "Previous Session", "Session", "cycle", inTerminal) { stepSession(-1) }
        add(
            "session.select", "Go to Session", "Session", hidden = true,
            args = listOf(Arg("session_id", words, required = true), Arg("window_id", words, about = "A window in the session to show."), Arg("block_id", words, about = "A block in the session to show.")),
        ) { a ->
            val session = a?.str("session_id") ?: return@add
            val window = a.str("window_id")
            val block = a.str("block_id")
            val hubs = acting?.first?.let { listOf(it) } ?: graph.hubs.value
            for (hub in hubs) {
                val view = hub.state.value.views[session] ?: continue
                val tab = when {
                    window != null -> view.tabs.firstOrNull { it.id == window }
                    block != null -> view.tabs.firstOrNull { t -> t.panes.any { it.blockId == block } }
                    else -> view.tabs.firstOrNull { it.id == view.activeTab } ?: view.tabs.firstOrNull()
                } ?: continue
                val pane = if (block != null) tab.panes.firstOrNull { it.blockId == block } else tab.primary
                if (pane != null) {
                    open(hub, session, pane.blockId)
                    return@add
                }
            }
            throw Refusal("That session or pane is no longer available.")
        }
        add("session.rename", "Rename Session…", "Session", "label", inTerminal, run = at { rename = RenameRequest(it.hub, LabelKind.Session, it.session.id, it.session.id, it.session.label) })
        add("session.copy_link", "Copy Tab Link", "Session", "url share session", inTerminal, run = at { copy(sessionLink(it)) })
        add("session.close", "Close Session", "Session", "kill destroy", inTerminal, run = at { if (acting != null) closeSession(it.hub, it.session) else confirmClose(it.hub, it.session) })
        add("session.undo_close", "Undo Close", "Session", "reopen restore", { undoable != null }) { undo() }
        add("session.refresh", "Reconnect", "Session", "reload sync retry") { graph.hubs.value.filter { it.host.enabled }.forEach { it.restart() } }

        add("client.sidebar.toggle", "Toggle Sidebar", "View", "hide show sessions list") { set { it.copy(sidebar = !it.sidebar) } }
        add("client.sidebar.activity.toggle", "Toggle Activity", "View", "status working done") { set { it.copy(activityView = !it.activityView) } }
        add("client.sidebar.filter.focus", "Filter Tabs", "View", "search sessions") { home(); filterAsked++ }
        add("client.font.increase", "Increase Font Size", "View", "bigger zoom", repeats = true) { fontBy(1f) }
        add("client.font.decrease", "Decrease Font Size", "View", "smaller zoom", repeats = true) { fontBy(-1f) }
        add("client.font.reset", "Reset Font Size", "View", "default") { set { it.copy(fontSize = Settings().fontSize) } }
        add("client.theme.change", "Change Theme…", "View", "color palette appearance", args = listOf(Arg("name", words, about = "Theme name to fuzzy-match. Omit to open the theme picker."))) { a ->
            val t = a?.str("name")?.let { q -> graph.themes().map { it to fuzzy(q, it.name) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first }
            if (t != null) set { it.withTheme(t).copy(colorScheme = if (t.isDark == graph.isDark(it)) it.colorScheme else if (t.isDark) ColorSchemePref.Dark else ColorSchemePref.Light) } else palette = PalettePage.Themes
        }
        add("client.appearance.switch_mode", "Switch Light or Dark", "View", "appearance mode", args = listOf(Arg("mode", words, choices = listOf("light", "dark", "toggle")))) { a ->
            val dark = when (a?.str("mode")) { "dark" -> true; "light" -> false; else -> !graph.isDark() }
            set { it.copy(colorScheme = if (dark) ColorSchemePref.Dark else ColorSchemePref.Light) }
        }

        add("client.host.add", "Connect to a Host…", "Host", "pair qr server add remote") { pairing = true }
        add("client.host.remove", "Remove Host…", "Host", "delete forget server", { graph.hubs.value.isNotEmpty() }) { palette = PalettePage.RemoveHost }
        add("client.ports.list", "Listening Ports…", "Terminal", "localhost web open tunnel development server", shell) { palette = PalettePage.Ports }
        add("client.host.forward_port", "Forward Port…", "Host", "tunnel localhost", { anyHub() != null }) {
            val hub = anyHub() ?: return@add
            ask = TextAsk("Forward a port of ${hub.host.name}", "3000", "Forward", number = true) { v ->
                val port = v.toIntOrNull()?.takeIf { it in 1..65535 }
                if (port == null) say("A port is a number from 1 to 65535.") else forward(hub, port)
            }
        }
        add("client.host.close_port_forward", "Close Port Forward…", "Host", "tunnel localhost stop", { graph.ports.list().isNotEmpty() }) { palette = PalettePage.Forwards }
        add("client.settings", "Settings…", "App", "preferences options") { push(Screen.Settings()) }
        add("client.settings.keyboard", "Keyboard Settings…", "App", "key bar") { push(Screen.Settings("keyboard")) }
        add("client.settings.shortcuts", "Keyboard Shortcuts", "App", "keys bindings help cheat sheet") { push(Screen.Settings("shortcuts")) }
        add("client.version.copy", "Copy Version Info", "App", "about build") {
            val servers = graph.hubs.value.mapNotNull { h -> h.state.value.serverVersion?.let { "Rex $it on ${h.host.name}" } }
            copy((listOf("Rexile ${dev.rexile.BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}") + servers).joinToString("\n"))
        }
        add("client.debug.copy", "Copy Debug Info", "App", "report diagnostics troubleshoot support bug") { copy(debugInfo()) }
        add("client.diagnostics", "Rex Diagnostics", "App", "logs debug network troubleshoot connection") { push(Screen.Settings("diagnostics")) }
        add("client.agents.setup", "Install Rex for Agents", "App", "skill hooks claude code codex cursor gemini", { anyHub() != null }) { anyHub()?.let { runInTab(it, "rex skill setup") } }
        add("client.config.copy_path", "Copy Config File Path", "App", "init.lua lua settings shortcuts location where", { anyHub()?.keymap?.value?.path != null }) { anyHub()?.keymap?.value?.path?.let { copy(it) } }
        // What "rex open" on the server asks an app to do. The address belongs to the server that asked.
        add("client.url.open", "Open URL", "App", hidden = true, args = listOf(Arg("url", words, required = true, about = "The URL to open, with its scheme, such as https://example.com."))) { a ->
            val hub = anyHub() ?: return@add
            val from = acting?.second
            a?.str("url")?.let { openLink(hub, it, from?.sessionId ?: place()?.session?.id, from?.blockId ?: place()?.pane?.blockId) }
        }
        addAll(SettingActions({ graph.settings.value }, ::set, { dark -> graph.themes().filter { it.isDark == dark }.map { it.name } }, { dev.rexile.term.Fonts.names(graph.store.fontDir) }).all)
    }
}
