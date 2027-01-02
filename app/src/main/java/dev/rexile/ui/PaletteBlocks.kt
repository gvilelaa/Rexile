package dev.rexile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import dev.rexile.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** The active file, view and selection determine which shortcuts the block offers. */
@Composable
internal fun blockShown(c: Controller, p: Controller.Place?): PaletteShown {
    if (p == null) return PaletteShown(emptyList())
    val id = p.pane.blockId
    var actions by remember(p) { mutableStateOf<List<JsonObject>?>(null) }
    var retry by remember(p) { mutableIntStateOf(0) }
    var failure by remember(p) { mutableStateOf<String?>(null) }
    LaunchedEffect(p, retry) {
        failure = null
        try {
            actions = p.hub.terminal(p.session.id, id, "shortcuts").arr("actions").objects()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failure = e.message ?: "The server didn’t answer."
        }
    }
    val why = failure
    val list = actions ?: return PaletteShown(emptyList(), empty = {
        if (why == null) WaitingRows() else EmptyState("Couldn’t read the shortcuts", why, mood = Mood.Asleep, size = 72.dp) { BigButton("Try again", { retry++ }, height = 44.dp, icon = Glyphs.Refresh) }
    })
    return remember(p, list) {
        val entries = list.mapNotNull { a ->
            val name = shortcutMethod(p.pane.creator, a) ?: return@mapNotNull null
            val title = a.str("title")?.let(::plainText) ?: return@mapNotNull null
            val group = plainText(a.str("category") ?: p.pane.displayName.orEmpty())
            val key = (a.arr("keys").firstOrNull() as? JsonPrimitive)?.content?.takeIf { it.length in 1..30 }
            fun invoke(text: String? = null) = c.attempt {
                p.hub.terminal(p.session.id, id, name) {
                    if (text != null) put("text", text)
                    if (name == "show_view") a.obj("args")?.str("view")?.let { put("view", it) }
                }
            }
            PaletteEntry("block:$name:$title", title, section = group, words = "$group $name", chosen = a.bool("checked"), keys = key?.let { listOf(it) }, icon = PaletteSign(blockIcon(name))) {
                if (name == "filter") c.ask = TextAsk("Filter files", "Part of a name", "Filter") { invoke(it) }
                else invoke()
            }
        }.distinctBy { it.key }
        PaletteShown(entries.groupBy { it.section }.map { (g, l) -> PaletteSection(g.ifEmpty { null }, l.map { PaletteLine.One(it) }) })
    }
}

private fun blockIcon(method: String): ImageVector = when (method) {
    "go_parent", "select_previous", "scroll_up", "page_up", "half_page_up" -> Glyphs.ArrowUp
    "go_home" -> Glyphs.FolderOpen
    "open_entry" -> Glyphs.External
    "toggle_hidden" -> Glyphs.Eye
    "copy_path", "copy_folder_path" -> Glyphs.Copy
    "filter" -> Glyphs.Filter
    "clear_filter" -> Glyphs.CircleX
    "select_next", "scroll_down", "page_down", "half_page_down" -> Glyphs.ArrowDown
    "select_first", "scroll_to_top" -> Glyphs.ChevronUp
    "select_last", "scroll_to_bottom" -> Glyphs.ToEnd
    "reload" -> Glyphs.Refresh
    "next_view", "scroll_right" -> Glyphs.ArrowRight
    "previous_view", "scroll_left" -> Glyphs.ArrowLeft
    "show_view" -> Glyphs.Layers
    "toggle_navigator" -> Glyphs.ListTree
    "toggle_inspector" -> Glyphs.Info
    "toggle_hex" -> Glyphs.Code
    "toggle_wrap" -> Glyphs.Return
    else -> Glyphs.SlidersHorizontal
}

/** Only expose navigation and presentation controls, scoped to this block. */
private val shortcutMethods = setOf(
    "go_parent", "go_home", "open_entry", "toggle_hidden", "copy_path", "copy_folder_path", "filter", "clear_filter",
    "select_first", "select_last", "select_next", "select_previous", "reload", "page_down", "page_up", "next_view",
    "previous_view", "show_view", "toggle_header", "toggle_hex", "toggle_inspector", "toggle_line_numbers", "toggle_navigator",
    "toggle_wrap", "half_page_down", "half_page_up", "scroll_down", "scroll_left", "scroll_right", "scroll_up",
    "scroll_to_bottom", "scroll_to_top",
)

internal fun shortcutMethod(creator: String, action: JsonObject): String? {
    if (action.str("disabled_reason") != null) return null
    val name = action.str("method")?.removePrefix("$creator.") ?: return null
    if (name == "show_view" && action.obj("args")?.str("view").isNullOrBlank()) return null
    return name.takeIf { it in shortcutMethods }
}
