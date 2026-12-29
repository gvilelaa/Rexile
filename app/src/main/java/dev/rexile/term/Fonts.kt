package dev.rexile.term

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.util.LruCache
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** The four faces of a terminal font, each falling back to the bundled icon font. */
class TermTypefaces(val regular: Typeface, val bold: Typeface, val italic: Typeface, val boldItalic: Typeface, val fakeBold: Boolean, val fakeItalic: Boolean)

object Fonts {
    val bundled = listOf("JetBrains Mono", "Geist Mono", "Iosevka Term", "System Mono")
    private val cache = LruCache<String, TermTypefaces>(8)
    @Volatile private var symbols: FontFamily? = null

    fun names(dir: File): List<String> = bundled + custom(dir).map { it.nameWithoutExtension }
    fun custom(dir: File): List<File> = dir.listFiles { f -> f.extension.lowercase() in setOf("ttf", "otf") }?.sortedBy { it.name }.orEmpty()

    fun load(context: Context, dir: File, name: String): TermTypefaces {
        cache.get(name)?.let { return it }
        return synchronized(this) {
            cache.get(name) ?: runCatching { build(context, dir, name) }.getOrElse { system() }.also { cache.put(name, it) }
        }
    }

    fun trim() {
        cache.evictAll()
        symbols = null
    }

    @Synchronized
    fun forget(name: String) = cache.remove(name)

    private fun system() = TermTypefaces(Typeface.MONOSPACE, Typeface.create(Typeface.MONOSPACE, Typeface.BOLD), Typeface.MONOSPACE, Typeface.create(Typeface.MONOSPACE, Typeface.BOLD), false, true)

    private fun build(c: Context, dir: File, name: String): TermTypefaces {
        val am = c.assets
        fun face(f: Font): Typeface {
            val fallback = symbols ?: FontFamily.Builder(Font.Builder(am, "fonts/SymbolsNerdFontMono.ttf").build()).build().also { symbols = it }
            return Typeface.CustomFallbackBuilder(FontFamily.Builder(f).build()).addCustomFallback(fallback).setSystemFallback("monospace").build()
        }
        fun asset(p: String) = face(Font.Builder(am, "fonts/$p").build())
        return when (name) {
            "JetBrains Mono" -> TermTypefaces(
                asset("JetBrainsMono-Regular.ttf"), asset("JetBrainsMono-Bold.ttf"), asset("JetBrainsMono-Italic.ttf"), asset("JetBrainsMono-BoldItalic.ttf"), false, false,
            )
            "Geist Mono" -> asset("GeistMono-Regular.otf").let { r -> asset("GeistMono-Bold.otf").let { b -> TermTypefaces(r, b, r, b, false, true) } }
            "Iosevka Term" -> asset("IosevkaTerm-Regular.ttf").let { r -> asset("IosevkaTerm-Bold.ttf").let { b -> TermTypefaces(r, b, r, b, false, true) } }
            else -> {
                val file = custom(dir).firstOrNull { it.nameWithoutExtension == name } ?: return system()
                face(Font.Builder(file).build()).let { TermTypefaces(it, it, it, it, true, true) }
            }
        }
    }
}

/** Measured cell size and ready paints for one font at one size. */
class CellMetrics(val faces: TermTypefaces, val textSize: Float, lineHeightPercent: Int) {
    val cellW: Int
    val cellH: Int
    val baseline: Float
    val stroke: Float
    val underlineY: Float
    val strikeY: Float
    private val paints = Array(4) { style ->
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = when (style) {
                0 -> faces.regular
                1 -> faces.bold
                2 -> faces.italic
                else -> faces.boldItalic
            }
            textSize = this@CellMetrics.textSize
            isFakeBoldText = faces.fakeBold && style and 1 != 0
            textSkewX = if (faces.fakeItalic && style and 2 != 0) -0.2f else 0f
            fontFeatureSettings = "'liga' 0, 'calt' 0, 'dlig' 0"
        }
    }

    init {
        val p = paints[0]
        val advance = p.measureText("M")
        cellW = max(1, advance.roundToInt())
        val fm = p.fontMetrics
        val natural = fm.descent - fm.ascent
        cellH = max(4, ceil(natural * (1 + lineHeightPercent / 100f)).toInt())
        baseline = (cellH - natural) / 2f - fm.ascent
        stroke = max(1f, (textSize / 14f).roundToInt().toFloat())
        underlineY = minOf(baseline + max(2f, textSize * 0.12f), cellH - stroke)
        strikeY = baseline - textSize * 0.28f
        // Runs of text advance by whole pixels, so glyphs stay on the grid.
        for (q in paints) q.letterSpacing = (cellW - q.apply { letterSpacing = 0f }.measureText("M")) / textSize
    }

    /** Bit 0 is bold and bit 1 is italic, as in the cell flags. */
    fun paint(style: Int) = paints[style and 3]
}
