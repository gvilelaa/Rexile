package dev.rexile.term

import kotlinx.serialization.Serializable
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

@Serializable
data class TermTheme(
    val name: String,
    val background: Int,
    val foreground: Int,
    val cursor: Int,
    val selection: Int,
    val ansi: List<Int>,
    val custom: Boolean = false,
    /** The letter under a block cursor. */
    val cursorText: Int? = null,
    /** Text inside a selection. Without it, text keeps its color. */
    val selectionText: Int? = null,
    /** Colors 16 to 255 that differ from xterm's. */
    val extended: Map<Int, Int> = emptyMap(),
    /** Whether this follows Rex on a computer, which may replace it at any time. */
    val fromRex: Boolean = false,
) {
    val isDark: Boolean get() = luminance(background) < 0.5

    /** All 256 colors, with 0 for those that stay as xterm has them. */
    fun palette() = IntArray(256) { ansi.getOrNull(it) ?: extended[it] ?: 0 }

    /** What a selection is filled with. A few themes have one that can't be told from the background. */
    val selectionFill: Int get() = if (contrast(selection, background) < 1.12) blend(background, foreground, 0.25) else selection

    /** Whether programs would see the same colors. Neither the name nor the selection reaches them. */
    fun looksLike(o: TermTheme) = background == o.background && foreground == o.foreground && ansi == o.ansi && extended == o.extended

    companion object {
        fun luminance(c: Int): Double =
            (0.2126 * ((c shr 16) and 255) + 0.7152 * ((c shr 8) and 255) + 0.0722 * (c and 255)) / 255.0
    }
}

fun hex(c: Int): String = "#%06x".format(c and 0xFFFFFF)

fun parseHex(s: String): Int? {
    val t = s.trim().removePrefix("#").removePrefix("0x")
    val full = if (t.length == 3) t.map { "$it$it" }.joinToString("") else t
    return if (full.length == 6) full.toIntOrNull(16)?.or(0xFF000000.toInt()) else null
}

private fun theme(name: String, bg: String, fg: String, cursor: String, sel: String, ansi: String) = TermTheme(
    name, parseHex(bg)!!, parseHex(fg)!!, parseHex(cursor)!!, parseHex(sel)!!, ansi.split(' ').map { parseHex(it)!! },
)

/** Rexile's own themes, and those of the iTerm2-Color-Schemes collection that Ghostty ships too. */
object Themes {
    val builtIn = listOf(
        theme("Rexile Dark", "0d1117", "e6edf3", "3485fa", "1d3f6e", "484f58 ff7b72 3fb950 d29922 58a6ff bc8cff 39c5cf b1bac4 6e7681 ffa198 56d364 e3b341 79c0ff d2a8ff 56d4dd ffffff"),
        theme("Rexile Light", "ffffff", "1f2328", "0667d8", "b9d9ff", "24292f cf222e 116329 9d5c00 0969da 8250df 1b7c83 6e7781 57606a a40e26 1a7f37 c47a00 218bff a475f9 3192aa 8c959f"),
        theme("Fern Dark", "0b1014", "d5dde3", "7ee0a1", "24414a", "1b242b ff7a72 6fd68c e8c269 6cb2ff c79bff 5fd4d6 c3ccd3 55636d ff9d97 93e6aa f5d78e 97c9ff dabaff 8de5e6 f2f6f8"),
        theme("Fern Light", "fafbf9", "26302b", "1f8a56", "cfe8da", "26302b c4372f 1f8a4c 9a6700 1f62c9 8a3fc4 0f7f86 6b7671 7a8781 dc5047 2ea663 b87d12 3c7fe6 a55de0 1f9ba3 c9d0cc"),
        theme("Black", "000000", "e6e6e6", "ffffff", "333333", "1a1a1a ff5f56 5af78e f3f99d 57c7ff ff6ac1 9aedfe d0d0d0 686868 ff7b72 7ee787 ffe58f 79c0ff ff9bce b3f0ff ffffff"),
    )

    /** The best known ones, which lists show first. */
    val popular = setOf(
        "Claude Dark", "Claude Light", "Catppuccin Mocha", "Catppuccin Macchiato", "Catppuccin Frappe", "Catppuccin Latte", "TokyoNight", "TokyoNight Storm", "TokyoNight Moon", "TokyoNight Day",
        "Gruvbox Dark", "Gruvbox Light", "Gruvbox Material Dark", "Gruvbox Material Light", "Nord", "Nord Light", "Dracula", "Rose Pine", "Rose Pine Moon", "Rose Pine Dawn",
        "iTerm2 Solarized Dark", "iTerm2 Solarized Light", "Everforest Dark Med", "Everforest Light Med", "Atom One Dark", "Atom One Light", "GitHub Dark Default", "GitHub Light Default",
        "Kanagawa Wave", "Kanagawa Dragon", "Kanagawa Lotus", "Ayu", "Ayu Mirage", "Ayu Light", "Flexoki Dark", "Flexoki Light", "Monokai Pro", "Monokai Pro Light", "Night Owl", "Night Owlish Light", "Vesper", "Snazzy",
    )

    /** Names from before the collection came along. */
    val renamed = mapOf(
        "Tokyo Night" to "TokyoNight", "Rosé Pine" to "Rose Pine", "Solarized Dark" to "iTerm2 Solarized Dark", "Solarized Light" to "iTerm2 Solarized Light",
        "Everforest Dark" to "Everforest Dark Med", "One Light" to "Atom One Light",
    )

    private val collection by lazy {
        val file = Themes::class.java.getResourceAsStream("/dev/rexile/term/themes.tsv") ?: return@lazy emptyMap()
        file.bufferedReader().useLines { lines ->
            lines.filter { '\t' in it }.associate { line ->
                val name = line.substringBefore('\t')
                name to lazy {
                    val c = line.substringAfter('\t').split(' ').map { it.toInt(16) or (0xFF shl 24) }
                    TermTheme(name, c[0], c[1], c[2], c[4], c.subList(6, 22), cursorText = c[3], selectionText = c[5])
                }
            }
        }
    }

    /** The whole collection, the popular ones first. It takes a moment to read. */
    val library by lazy { (popular + collection.keys).mapNotNull { collection[it]?.value } }

    /** Finds a theme that comes with Rexile, and reads no more than that one. */
    fun find(name: String): TermTheme? = builtIn.firstOrNull { it.name == name } ?: collection[name]?.value

    /**
     * Gives colors that a server reported their name and what a server doesn't tell, which is the selection and the
     * text under the cursor. Null when they aren't one of [known].
     */
    fun recognize(t: TermTheme, known: Sequence<TermTheme>): TermTheme? {
        var first: TermTheme? = null
        for (theme in known) if (theme.looksLike(t)) {
            if (theme.cursor == t.cursor) return theme
            if (first == null) first = theme
        }
        return first?.let {
            t.copy(name = "${it.name} · Rex", selection = it.selection, selectionText = it.selectionText, custom = true)
        }
    }

    /** Reads a Ghostty theme or config file. Returns null when it has no colors. */
    fun fromGhostty(name: String, text: String): TermTheme? {
        val ansi = builtIn[0].ansi.toMutableList()
        var bg: Int? = null
        var fg: Int? = null
        var cursor: Int? = null
        var sel: Int? = null
        var cursorText: Int? = null
        var selText: Int? = null
        val extended = HashMap<Int, Int>()
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#") || '=' !in t) continue
            val key = t.substringBefore('=').trim()
            val value = t.substringAfter('=').trim().trim('"')
            when (key) {
                "background" -> bg = parseHex(value)
                "foreground" -> fg = parseHex(value)
                "cursor-color" -> cursor = parseHex(value)
                "cursor-text" -> cursorText = parseHex(value)
                "selection-background" -> sel = parseHex(value)
                "selection-foreground" -> selText = parseHex(value)
                "palette" -> {
                    val i = value.substringBefore('=').trim().toIntOrNull() ?: continue
                    val c = parseHex(value.substringAfter('=')) ?: continue
                    if (i in 0..15) ansi[i] = c else if (i in 16..255) extended[i] = c
                }
            }
        }
        if (bg == null || fg == null) return null
        return TermTheme(name, bg, fg, cursor ?: fg, sel ?: blend(bg, fg, 0.25), ansi, custom = true, cursorText = cursorText, selectionText = selText, extended = extended)
    }

    /** Reads an .itermcolors property list. */
    fun fromIterm(name: String, xml: ByteArray): TermTheme? = runCatching {
        val factory = DocumentBuilderFactory.newInstance()
        // Android's parser never fetches external entities, but ask anyway where it's supported.
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> org.xml.sax.InputSource(java.io.StringReader("")) }
        }
        val dict = builder.parse(ByteArrayInputStream(xml)).documentElement.children().first { it.tagName == "dict" }
        val colors = dict.pairs().mapValues { (_, v) ->
            val c = v.pairs()
            fun f(k: String) = ((c["$k Component"]?.textContent?.trim()?.toDoubleOrNull() ?: 0.0).coerceIn(0.0, 1.0) * 255).roundToInt()
            (0xFF shl 24) or (f("Red") shl 16) or (f("Green") shl 8) or f("Blue")
        }
        val bg = colors["Background Color"] ?: return null
        val fg = colors["Foreground Color"] ?: return null
        TermTheme(
            name, bg, fg, colors["Cursor Color"] ?: fg, colors["Selection Color"] ?: blend(bg, fg, 0.25),
            (0..15).map { colors["Ansi $it Color"] ?: builtIn[0].ansi[it] }, custom = true,
            cursorText = colors["Cursor Text Color"], selectionText = colors["Selected Text Color"],
        )
    }.getOrNull()

    fun toGhostty(t: TermTheme): String = buildString {
        t.ansi.forEachIndexed { i, c -> appendLine("palette = $i=${hex(c)}") }
        t.extended.toSortedMap().forEach { (i, c) -> appendLine("palette = $i=${hex(c)}") }
        appendLine("background = ${hex(t.background)}")
        appendLine("foreground = ${hex(t.foreground)}")
        appendLine("cursor-color = ${hex(t.cursor)}")
        t.cursorText?.let { appendLine("cursor-text = ${hex(it)}") }
        appendLine("selection-background = ${hex(t.selection)}")
        t.selectionText?.let { appendLine("selection-foreground = ${hex(it)}") }
    }

    private fun Element.children(): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.pairs(): Map<String, Element> =
        children().chunked(2).filter { it.size == 2 && it[0].tagName == "key" }.associate { it[0].textContent.trim() to it[1] }
}

fun blend(a: Int, b: Int, t: Double): Int {
    fun ch(s: Int) = (((a shr s) and 255) + (((b shr s) and 255) - ((a shr s) and 255)) * t).roundToInt()
    return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

private val linear = DoubleArray(256) { channel ->
    val x = channel / 255.0
    if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
}

/** How well two colors can be told apart, from 1 to 21, as WCAG measures it. */
fun contrast(a: Int, b: Int): Double {
    fun light(c: Int) = 0.2126 * linear[(c shr 16) and 255] + 0.7152 * linear[(c shr 8) and 255] + 0.0722 * linear[c and 255]
    val x = light(a)
    val y = light(b)
    return (max(x, y) + 0.05) / (min(x, y) + 0.05)
}

/** Moves [c] toward black or white, no further than it takes to read against all of [on]. */
fun legible(c: Int, min: Double, vararg on: Int): Int {
    fun worst(x: Int) = on.minOf { contrast(x, it) }
    if (worst(c) >= min) return c
    val white = 0xFFFFFFFF.toInt()
    val black = 0xFF000000.toInt()
    val end = if (worst(white) >= worst(black)) white else black
    if (worst(end) <= min) return end
    var lo = 0.0
    var hi = 1.0
    repeat(8) { ((lo + hi) / 2).let { t -> if (worst(blend(c, end, t)) >= min) hi = t else lo = t } }
    return blend(c, end, hi)
}
