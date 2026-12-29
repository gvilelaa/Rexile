package dev.rexile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** Typing the mark at the start of an empty search chooses the same filter as tapping it. */
internal enum class PaletteScope(val label: String, val mark: Char? = null) {
    All("All"), Tabs("Tabs", '@'), Actions("Actions", '>'), Files("Files", '/'), Themes("Themes", '#'), Settings("Settings", ':')
}

/** A folder path belongs to the remote browser. Switching filters must never send a command search to it. */
internal class PaletteInput(val page: PalettePage, val previous: PaletteInput? = null) {
    var scope by mutableStateOf(PaletteScope.All)
        private set
    private var search by mutableStateOf(TextFieldValue())
    private var path by mutableStateOf(TextFieldValue())
    val field get() = if (scope == PaletteScope.Files) path else search

    fun choose(next: PaletteScope) {
        if (scope == next) return
        // The IME's composing range is only valid for the field it came from.
        set(field.copy(composition = null))
        scope = next
    }

    fun write(text: String) = set(TextFieldValue(text, TextRange(text.length)))

    fun edit(value: TextFieldValue, available: List<PaletteScope>) {
        val first = value.text.firstOrNull()
        val next = if (scope == PaletteScope.All && search.text.isEmpty() && first != null)
            available.firstOrNull { it.mark == first } else null
        if (next == null) return set(value)
        choose(next)
        // Keep the root of a pasted absolute path. A single slash opens the working directory.
        write(if (next == PaletteScope.Files && value.text.length > 1) value.text else value.text.drop(1).trimStart())
    }

    private fun set(value: TextFieldValue) {
        if (scope == PaletteScope.Files) path = value else search = value
    }
}

/** The list may change while an agent is working. Keep a keyboard choice by key, never by its old position. */
internal class PaletteNavigation(lines: List<PaletteLine>) {
    class Spot(val line: Int, val column: Int, val entry: PaletteEntry)

    val spots = lines.flatMapIndexed { i, line -> line.entries.mapIndexed { j, entry -> Spot(i, j, entry) } }

    fun selection(picked: String?, searching: Boolean): Spot? = when {
        picked != null -> spots.firstOrNull { it.entry.key == picked }
        searching -> spots.firstOrNull { it.entry.key != "here" }
        else -> null
    }

    /** Tab walks all entries in order, across cards and past headings. It never runs an action. */
    fun next(now: Spot?, backwards: Boolean): Spot? {
        if (spots.isEmpty()) return null
        if (now == null) return if (backwards) spots.last() else spots.first()
        val offset = if (backwards) spots.size - 1 else 1
        return spots[(spots.indexOf(now) + offset) % spots.size]
    }

    fun arrow(now: Spot?, vertical: Int = 0, horizontal: Int = 0): Spot? {
        if (now == null) return spots.firstOrNull()
        if (horizontal != 0) return spots.getOrNull(spots.indexOf(now) + horizontal)?.takeIf { it.line == now.line } ?: now
        val line = if (vertical > 0) spots.firstOrNull { it.line > now.line } else spots.lastOrNull { it.line < now.line }
        return line?.let { row -> spots.last { it.line == row.line && it.column <= now.column } } ?: now
    }
}
