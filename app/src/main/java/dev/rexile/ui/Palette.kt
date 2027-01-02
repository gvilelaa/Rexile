package dev.rexile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.rexile.core.*
import dev.rexile.term.Themes

// ---- What a page consists of ----

/** Something in the list of the palette. Those with [entries] can be reached with the arrow keys. */
internal sealed class PaletteLine(val key: String, val entries: List<PaletteEntry>) {
    class One(val entry: PaletteEntry, val hit: PaletteHit? = null) : PaletteLine(entry.key, listOf(entry))

    /** A few entries side by side, as cards that scroll sideways or as a line of a grid. */
    class Several(key: String, val look: Look, entries: List<PaletteEntry>, val hits: List<PaletteHit>? = null, val across: Int = entries.size) : PaletteLine(key, entries)

    /** An entry with more to it than a row. */
    class Ask(val entry: PaletteEntry, val content: @Composable (Boolean) -> Unit) : PaletteLine("ask:${entry.key}", listOf(entry))
    class Free(key: String, val content: @Composable () -> Unit) : PaletteLine(key, emptyList())

    enum class Look { Tabs, Actions, Themes }
}

internal class PaletteSection(val title: String?, val lines: List<PaletteLine>)

/**
 * A page of the palette. Sections are displayed in navigation order. With [own] the page has searched by itself.
 * [strip] lies between the list and the search. [rescue] is what else can be done with words that nothing matches.
 */
internal class PaletteShown(val sections: List<PaletteSection>, val empty: (@Composable () -> Unit)? = null, val own: Boolean = false, val autoSelect: Boolean = true, val strip: (@Composable () -> Unit)? = null, val rescue: (String) -> List<PaletteExtra> = { emptyList() })

@Composable
fun CommandPalette(c: Controller, page: PalettePage) {
    var visit by remember(c.current) { mutableStateOf(PaletteInput(page)) }
    if (visit.page != page) visit = visit.previous?.takeIf { it.page == page } ?: PaletteInput(page, visit)
    val input = visit
    val scope = input.scope
    val spot = remember(c.current) { c.place() }
    val shell = spot?.pane?.creator == TERMINAL
    val scopes = remember(page, shell) {
        if (page == PalettePage.Commands) PaletteScope.entries.filter { it != PaletteScope.Files || shell } else emptyList()
    }
    val at = when {
        page != PalettePage.Commands -> page
        scope == PaletteScope.Files -> remember { PalettePage.Folder(insert = true, browse = true) }
        scope == PaletteScope.Themes -> PalettePage.Themes
        else -> page
    }
    fun close() { c.palette = null }
    val out = remember { PaletteOut() }
    fun dismiss() = out.go(::close)

    Dialog(::dismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) }
        PaletteFrame(
            out, ::close, input, scopes, back = input.previous?.let { to -> { c.palette = to.page } },
            title = title(at.takeIf { page != PalettePage.Commands }, spot), icon = pageSign(at, commandGlyph),
            hint = hint(at, scope),
        ) { width -> pageOf(c, at, scope, spot, width, input.field.text, input::write, ::close) }
    }
}

private fun pageSign(page: PalettePage, command: ImageVector) = when (page) {
    PalettePage.BlockActions -> Glyphs.Keyboard
    PalettePage.Commands -> command
    PalettePage.Themes -> Glyphs.Palette
    PalettePage.Activity -> Glyphs.Activity
    PalettePage.Ports -> Glyphs.Globe
    PalettePage.Forwards -> Glyphs.Unplug
    PalettePage.RemoveHost -> Glyphs.Trash
    PalettePage.Sessions -> Glyphs.Terminal
    PalettePage.MoveToTab -> Glyphs.CornerDownRight
    is PalettePage.Folder -> Glyphs.Folder
    PalettePage.Anywhere -> Glyphs.Search
}

private fun title(page: PalettePage?, p: Controller.Place?): String? = when (page) {
    null -> null
    PalettePage.BlockActions -> "Block shortcuts"
    PalettePage.Commands -> null
    PalettePage.Themes -> "Themes"
    PalettePage.Activity -> "Activity"
    PalettePage.Ports -> p?.let { "Listening on ${it.hub.host.name}" } ?: "Listening ports"
    PalettePage.Forwards -> "Port forwards"
    PalettePage.RemoveHost -> "Remove a host"
    PalettePage.Sessions -> "Sessions"
    PalettePage.MoveToTab -> "Move this pane beside"
    is PalettePage.Folder -> if (page.browse) "Files on ${p?.hub?.host?.name ?: "this host"}" else if (page.insert) "Insert a path" else "Open a folder in a new tab"
    PalettePage.Anywhere -> "Go to"
}

private fun hint(page: PalettePage, scope: PaletteScope) = when (page) {
    PalettePage.BlockActions -> "Find a block shortcut"
    PalettePage.Commands -> when (scope) {
        PaletteScope.Tabs -> "Go to a tab"
        PaletteScope.Actions -> "Find an action or shortcut"
        PaletteScope.Settings -> "Find a setting"
        else -> "Search commands and tabs"
    }
    PalettePage.Anywhere -> "Go to a tab, program or folder"
    PalettePage.Activity -> "Filter activity"
    PalettePage.Sessions -> "Go to a session"
    PalettePage.Themes -> "Try a theme"
    PalettePage.MoveToTab -> "Find a tab"
    PalettePage.RemoveHost -> "Find a host"
    PalettePage.Forwards -> "Find a port"
    PalettePage.Ports -> "Find a port"
    is PalettePage.Folder -> "A name, ~/ or a path"
}
