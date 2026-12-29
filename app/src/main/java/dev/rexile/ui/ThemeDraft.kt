package dev.rexile.ui

import dev.rexile.data.Settings
import dev.rexile.term.TermTheme
import dev.rexile.term.hex
import dev.rexile.term.parseHex

internal val baseNames = listOf("Background", "Foreground", "Cursor", "Cursor text", "Selection", "Selected text")

/** The colors of a theme by the names that the editor has for them. */
internal val colorNames = listOf("Black", "Red", "Green", "Yellow", "Blue", "Magenta", "Cyan", "White").let { l -> l + l.map { "Bright $it" } }

internal fun TermTheme.named(k: String): Int = when (k) {
    "Background" -> background
    "Foreground" -> foreground
    "Cursor" -> cursor
    "Cursor text" -> cursorText ?: background
    "Selection" -> selectionFill
    "Selected text" -> selectionText ?: foreground
    else -> ansi[colorNames.indexOf(k)]
}

/** Only store overrides. An unset cursor or selection foreground keeps following the underlying color. */
internal class ThemeDraft(source: TermTheme, private val edits: Map<String, String>) {
    private val values = edits.mapValues { (_, text) ->
        if ('+' in text || '-' in text) null else parseHex(text)
    }
    val invalid = values.filterValues { it == null }.keys
    val theme = source.copy(
        background = values["Background"] ?: source.background,
        foreground = values["Foreground"] ?: source.foreground,
        cursor = values["Cursor"] ?: source.cursor,
        cursorText = values["Cursor text"] ?: source.cursorText,
        selection = values["Selection"] ?: source.selection,
        selectionText = values["Selected text"] ?: source.selectionText,
        ansi = colorNames.mapIndexed { index, name -> values[name] ?: source.ansi[index] },
        custom = true,
        fromRex = false,
    )

    // The palette edits the actual selection color. The terminal can adjust it for visibility.
    fun color(name: String) = if (name == "Selection") theme.selection else theme.named(name)
    fun written(name: String) = edits[name] ?: hex(color(name))
}

/** Preserve the history when renaming an inactive theme. An active one can move between light and dark. */
internal fun Settings.editedTheme(old: String, theme: TermTheme): Settings = when (old) {
    lightTheme, darkTheme -> withoutTheme(old).withTheme(theme)
    else -> if (old == theme.name) this else copy(recentThemes = recentThemes.map { if (it == old) theme.name else it }.distinct())
}
