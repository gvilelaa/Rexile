package dev.rexile.term

/** Finds links and paths in the text on screen. */
object Links {
    private val url = Regex("""(?:https?://|ftp://|mailto:|rex://)[^\s<>"'`{}|\\^\u2500-\u257F]+|\b(?:localhost|127\.0\.0\.1|0\.0\.0\.0):\d{2,5}(?:/[^\s<>"'`]*)?""")
    private val path = Regex("""^(?:~|\.{1,2})?/?[\w.@%+=:,\-/ ()\[\]]*(?:/|\.)[\w.@%+=:,\-/ ()\[\]]+$""")

    fun trim(s: String): String {
        var t = s.trimEnd('.', ',', ';', ':', '!', '?', '\'', '"')
        while (t.endsWith(')') && t.count { it == ')' } > t.count { it == '(' }) t = t.dropLast(1)
        while (t.endsWith(']') && t.count { it == ']' } > t.count { it == '[' }) t = t.dropLast(1)
        return t
    }

    fun isUrl(s: String) = url.matchEntire(s) != null
    fun isPath(s: String) = !isUrl(s) && s.length in 2..1024 && '\n' !in s && path.matches(s)

    /** The link under a cell. A line that fills the width is joined to the next, as wrapped URLs are. */
    fun at(f: NativeTerminal.Frame, x: Int, y: Int): String? {
        if (f.cols == 0) return null
        var top = y
        while (top > 0 && filled(f, top - 1)) top--
        var bottom = y
        while (bottom < f.rows - 1 && filled(f, bottom)) bottom++
        val sb = StringBuilder()
        for (r in top..bottom) for (c in 0 until f.cols) sb.append(char(f, c, r))
        return find(sb.toString(), (y - top) * f.cols + x)
    }

    fun find(text: String, at: Int): String? = url.findAll(text).firstNotNullOfOrNull { m ->
        val t = trim(m.value)
        if (at in m.range.first until m.range.first + t.length) (if ("://" in t || t.startsWith("mailto:")) t else "http://$t") else null
    }

    fun screenText(f: NativeTerminal.Frame): String = buildString {
        for (r in 0 until f.rows) {
            val line = StringBuilder()
            for (c in 0 until f.cols) line.append(char(f, c, r))
            appendLine(line.trimEnd())
        }
    }.trimEnd()

    private fun filled(f: NativeTerminal.Frame, y: Int) = f.cells.get(f.index(f.cols - 1, y)) > 0x20

    /** One UTF-16 unit for each cell, so that offsets map back to columns. */
    private fun char(f: NativeTerminal.Frame, x: Int, y: Int): Char {
        val i = f.index(x, y)
        val cp = f.cells.get(i)
        return if (cp in 0x20..0xFFFF && f.cells.get(i + 3) and NativeTerminal.GRAPHEME == 0) cp.toChar() else ' '
    }
}
