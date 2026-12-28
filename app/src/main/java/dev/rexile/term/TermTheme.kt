package dev.rexile.term

import kotlinx.serialization.Serializable
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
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
) {
    val isDark: Boolean get() = luminance(background) < 0.5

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

object Themes {
    val builtIn = listOf(
        theme("Rexile Dark", "0d1117", "e6edf3", "3485fa", "1d3f6e", "484f58 ff7b72 3fb950 d29922 58a6ff bc8cff 39c5cf b1bac4 6e7681 ffa198 56d364 e3b341 79c0ff d2a8ff 56d4dd ffffff"),
        theme("Rexile Light", "ffffff", "1f2328", "0667d8", "b9d9ff", "24292f cf222e 116329 9d5c00 0969da 8250df 1b7c83 6e7781 57606a a40e26 1a7f37 c47a00 218bff a475f9 3192aa 8c959f"),
        theme("Fern Dark", "0b1014", "d5dde3", "7ee0a1", "24414a", "1b242b ff7a72 6fd68c e8c269 6cb2ff c79bff 5fd4d6 c3ccd3 55636d ff9d97 93e6aa f5d78e 97c9ff dabaff 8de5e6 f2f6f8"),
        theme("Fern Light", "fafbf9", "26302b", "1f8a56", "cfe8da", "26302b c4372f 1f8a4c 9a6700 1f62c9 8a3fc4 0f7f86 6b7671 7a8781 dc5047 2ea663 b87d12 3c7fe6 a55de0 1f9ba3 c9d0cc"),
        theme("Catppuccin Mocha", "1e1e2e", "cdd6f4", "f5e0dc", "45475a", "45475a f38ba8 a6e3a1 f9e2af 89b4fa f5c2e7 94e2d5 bac2de 585b70 f38ba8 a6e3a1 f9e2af 89b4fa f5c2e7 94e2d5 a6adc8"),
        theme("Catppuccin Latte", "eff1f5", "4c4f69", "dc8a78", "ccd0da", "5c5f77 d20f39 40a02b df8e1d 1e66f5 ea76cb 179299 acb0be 6c6f85 d20f39 40a02b df8e1d 1e66f5 ea76cb 179299 bcc0cc"),
        theme("Tokyo Night", "1a1b26", "c0caf5", "c0caf5", "33467c", "15161e f7768e 9ece6a e0af68 7aa2f7 bb9af7 7dcfff a9b1d6 414868 f7768e 9ece6a e0af68 7aa2f7 bb9af7 7dcfff c0caf5"),
        theme("Gruvbox Dark", "282828", "ebdbb2", "ebdbb2", "504945", "282828 cc241d 98971a d79921 458588 b16286 689d6a a89984 928374 fb4934 b8bb26 fabd2f 83a598 d3869b 8ec07c ebdbb2"),
        theme("Gruvbox Light", "fbf1c7", "3c3836", "3c3836", "d5c4a1", "fbf1c7 cc241d 98971a d79921 458588 b16286 689d6a 7c6f64 928374 9d0006 79740e b57614 076678 8f3f71 427b58 3c3836"),
        theme("Nord", "2e3440", "d8dee9", "d8dee9", "434c5e", "3b4252 bf616a a3be8c ebcb8b 81a1c1 b48ead 88c0d0 e5e9f0 4c566a bf616a a3be8c ebcb8b 81a1c1 b48ead 8fbcbb eceff4"),
        theme("Dracula", "282a36", "f8f8f2", "f8f8f2", "44475a", "21222c ff5555 50fa7b f1fa8c bd93f9 ff79c6 8be9fd f8f8f2 6272a4 ff6e6e 69ff94 ffffa5 d6acff ff92df a4ffff ffffff"),
        theme("Rosé Pine", "191724", "e0def4", "524f67", "403d52", "26233a eb6f92 31748f f6c177 9ccfd8 c4a7e7 ebbcba e0def4 6e6a86 eb6f92 31748f f6c177 9ccfd8 c4a7e7 ebbcba e0def4"),
        theme("Solarized Dark", "002b36", "839496", "93a1a1", "073642", "073642 dc322f 859900 b58900 268bd2 d33682 2aa198 eee8d5 335e69 cb4b16 586e75 657b83 839496 6c71c4 93a1a1 fdf6e3"),
        theme("Solarized Light", "fdf6e3", "657b83", "586e75", "eee8d5", "073642 dc322f 859900 b58900 268bd2 d33682 2aa198 bbb5a2 002b36 cb4b16 586e75 657b83 839496 6c71c4 93a1a1 fdf6e3"),
        theme("Everforest Dark", "2d353b", "d3c6aa", "d3c6aa", "475258", "475258 e67e80 a7c080 dbbc7f 7fbbb3 d699b6 83c092 d3c6aa 5d6a72 e67e80 a7c080 dbbc7f 7fbbb3 d699b6 83c092 fdf6e3"),
        theme("One Light", "fafafa", "383a42", "526fff", "e5e5e6", "383a42 e45649 50a14f c18401 4078f2 a626a4 0184bc a0a1a7 4f525e e06c75 98c379 e5c07b 61afef c678dd 56b6c2 ffffff"),
        theme("Black", "000000", "e6e6e6", "ffffff", "333333", "1a1a1a ff5f56 5af78e f3f99d 57c7ff ff6ac1 9aedfe d0d0d0 686868 ff7b72 7ee787 ffe58f 79c0ff ff9bce b3f0ff ffffff"),
    )

    /** Reads a Ghostty theme or config file. Returns null when it has no colors. */
    fun fromGhostty(name: String, text: String): TermTheme? {
        val ansi = builtIn[0].ansi.toMutableList()
        var bg: Int? = null
        var fg: Int? = null
        var cursor: Int? = null
        var sel: Int? = null
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#") || '=' !in t) continue
            val key = t.substringBefore('=').trim()
            val value = t.substringAfter('=').trim().trim('"')
            when (key) {
                "background" -> bg = parseHex(value)
                "foreground" -> fg = parseHex(value)
                "cursor-color" -> cursor = parseHex(value)
                "selection-background" -> sel = parseHex(value)
                "palette" -> {
                    val i = value.substringBefore('=').trim().toIntOrNull() ?: continue
                    val c = parseHex(value.substringAfter('=')) ?: continue
                    if (i in 0..15) ansi[i] = c
                }
            }
        }
        if (bg == null || fg == null) return null
        return TermTheme(name, bg, fg, cursor ?: fg, sel ?: blend(bg, fg, 0.25), ansi, custom = true)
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
        )
    }.getOrNull()

    fun toGhostty(t: TermTheme): String = buildString {
        t.ansi.forEachIndexed { i, c -> appendLine("palette = $i=${hex(c)}") }
        appendLine("background = ${hex(t.background)}")
        appendLine("foreground = ${hex(t.foreground)}")
        appendLine("cursor-color = ${hex(t.cursor)}")
        appendLine("selection-background = ${hex(t.selection)}")
    }

    private fun Element.children(): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.pairs(): Map<String, Element> =
        children().chunked(2).filter { it.size == 2 && it[0].tagName == "key" }.associate { it[0].textContent.trim() to it[1] }
}

fun blend(a: Int, b: Int, t: Double): Int {
    fun ch(s: Int) = (((a shr s) and 255) + (((b shr s) and 255) - ((a shr s) and 255)) * t).roundToInt()
    return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}
