package dev.rexile.ui

import dev.rexile.data.Settings
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import dev.rexile.term.contrast
import java.text.Normalizer

internal enum class ThemeOrder(val title: String) {
    Recommended("Recommended"), Name("Name A–Z"), Contrast("Highest contrast"),
}

internal class ThemeShelf(val title: String, val themes: List<TermTheme>, val alphabetic: Boolean = false)

internal class ThemeComparison(val reference: TermTheme?, val pages: List<TermTheme>, val start: Int)

internal class ThemeResults(val shelves: List<ThemeShelf>, val light: Int, val dark: Int) {
    // The same theme may be recent and popular. Show it only once when swiping through previews.
    val previews = shelves.flatMap { it.themes }.distinctBy { it.name }

    /** The pinned theme can be outside these results. A tap on the reference itself opens a single preview. */
    fun compare(name: String, against: TermTheme): ThemeComparison? {
        val reference = against.takeUnless { it.name == name }
        val pages = if (reference == null) previews else previews.filterNot { it.name == reference.name }
        val start = pages.indexOfFirst { it.name == name }
        return if (start < 0) null else ThemeComparison(reference, pages, start)
    }

    /** One entry per grid item, including the introduction and the controls. */
    val labels = buildList {
        add("")
        add("")
        for (shelf in shelves) {
            add(shelf.title)
            for (t in shelf.themes) add(if (shelf.alphabetic) t.name.take(1).uppercase() else shelf.title)
        }
    }
}

/** Index the collection once off the main thread, including the two alternative sort orders. */
internal class ThemeCatalog(themes: List<TermTheme>) {
    val byName = themes.associateBy { it.name }
    private val featured = Themes.popular + Themes.builtIn.map { it.name }
    private val entries = themes.map { Entry(it, searchable(it.name), contrast(it.foreground, it.background)) }
    private val alphabetical = entries.sortedBy { it.sortName }
    private val byContrast = alphabetical.sortedByDescending { it.ratio }

    private class Entry(val theme: TermTheme, val name: String, val ratio: Double) {
        val sortName = theme.name.lowercase()
    }

    fun find(query: String, dark: Boolean, order: ThemeOrder, recent: List<String>): ThemeResults {
        val words = query.split(whitespace).map(::searchable).filter { it.isNotEmpty() }
        val source = when (order) {
            ThemeOrder.Recommended -> entries
            ThemeOrder.Name -> alphabetical
            ThemeOrder.Contrast -> byContrast
        }
        var lights = 0
        var darks = 0
        val matches = source.filter { entry ->
            if (!words.all { it in entry.name }) return@filter false
            if (entry.theme.isDark) darks++ else lights++
            entry.theme.isDark == dark
        }
        val shelves = buildList {
            fun shelf(title: String, items: List<TermTheme>, alphabetic: Boolean = false) {
                if (items.isNotEmpty()) add(ThemeShelf(title, items, alphabetic))
            }
            when {
                order != ThemeOrder.Recommended -> shelf(order.title, matches.map { it.theme }, order == ThemeOrder.Name)
                words.isNotEmpty() -> {
                    val name = words.joinToString("")
                    val ranked = matches.sortedBy { when {
                        it.name == name -> 0
                        it.name.startsWith(name) -> 1
                        else -> 2
                    } }
                    shelf("Search results", ranked.map { it.theme })
                }
                else -> {
                    val (own, bundled) = matches.map { it.theme }.partition { it.custom }
                    val (popular, rest) = bundled.partition { it.name in featured }
                    val used = recent.distinct().mapNotNull(byName::get).filter { it.isDark == dark }.take(8)
                    if (used.size > 1 || used.firstOrNull() in rest) shelf("Recently used", used)
                    shelf("Your themes", own)
                    shelf("Popular", popular)
                    shelf("All themes", rest, alphabetic = true)
                }
            }
        }
        return ThemeResults(shelves, lights, darks)
    }

    private companion object {
        val whitespace = Regex("\\s+")

        // “Tokyo Night”, “tokyonight” and “Tokyo-Night” should all find TokyoNight.
        fun searchable(name: String): String {
            val decomposed = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD)
            return decomposed.filter(Char::isLetterOrDigit).ifEmpty { name.trim().lowercase() }
        }
    }
}

/** A removed theme must not come back selected if a later import reuses its name. */
internal fun Settings.withoutTheme(name: String): Settings = copy(
    darkTheme = if (darkTheme == name) Settings().darkTheme else darkTheme,
    lightTheme = if (lightTheme == name) Settings().lightTheme else lightTheme,
    recentThemes = recentThemes - name,
)
