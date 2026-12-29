package dev.rexile

import dev.rexile.data.Settings
import dev.rexile.term.Themes
import dev.rexile.term.contrast
import dev.rexile.term.parseHex
import dev.rexile.ui.*
import org.junit.Assert.*
import org.junit.Test

class ThemeCatalogTest {
    private val dark = Themes.builtIn[0]
    private val light = Themes.builtIn[1]
    private val own = dark.copy(name = "Night shift", custom = true)
    private val themes = listOf(own) + Themes.builtIn + Themes.library
    private val catalog = ThemeCatalog(themes)

    private fun search(query: String, dark: Boolean = true) = catalog.find(query, dark, ThemeOrder.Recommended, emptyList())

    @Test fun namesTolerateAccentsSpacingAndPunctuation() {
        assertEquals("Rose Pine", search("  Rosé   PINE  ").previews.first().name)
        assertEquals("TokyoNight", search("Tokyo-Night").previews.first().name)
        assertEquals("TokyoNight Storm", search("storm\tTokyo night").previews.single().name)
        assertEquals("Catppuccin Mocha", search("moch catp").previews.single().name)
        assertEquals(own, search("nightshift").previews.single())
    }

    @Test fun countsIncludeMatchesInTheOtherMode() {
        val result = search("Rexile Light")
        assertTrue(result.shelves.isEmpty())
        assertEquals(0, result.dark)
        assertEquals(1, result.light)
        assertEquals(light, search("Rexile Light", dark = false).previews.single())
        assertTrue(search("no matching theme anywhere").previews.isEmpty())
    }

    @Test fun recentThemesDoNotDuplicatePagesOrInflateCounts() {
        val recent = listOf("Missing", own.name, own.name, light.name, dark.name)
        val result = catalog.find("", true, ThemeOrder.Recommended, recent)
        assertEquals(listOf(own, dark), result.shelves.first().themes)
        assertEquals(themes.size, result.dark + result.light)
        assertEquals(result.dark, result.previews.size)
        assertEquals(themes.filter { it.isDark }.toSet(), result.previews.toSet())
        assertEquals(2 + result.shelves.sumOf { 1 + it.themes.size }, result.labels.size)
    }

    @Test fun comparisonOpensOnTheTappedThemeAndSkipsTheReference() {
        val results = search("catppuccin")
        val reference = results.previews.first()
        val tapped = results.previews.last()
        val preview = results.compare(tapped.name, reference)!!
        assertEquals(reference, preview.reference)
        assertEquals(tapped, preview.pages[preview.start])
        assertEquals(results.previews.drop(1), preview.pages)
    }

    @Test fun pinnedReferenceSurvivesFilteringToOneOtherTheme() {
        val results = search("night shift")
        val preview = results.compare(own.name, dark)!!
        assertEquals(dark, preview.reference)
        assertEquals(listOf(own), preview.pages)
        assertEquals(0, preview.start)
        assertNull(results.compare("Missing", dark))
    }

    @Test fun tappingThePinnedThemeDoesNotShowItTwice() {
        val preview = search("night shift").compare(own.name, own)!!
        assertNull(preview.reference)
        assertEquals(listOf(own), preview.pages)
        assertEquals(0, preview.start)
    }

    @Test fun sortingKeepsTheSameFilteredResults() {
        for (mode in listOf(false, true)) {
            val expected = search("a", mode).previews.toSet()
            val byName = catalog.find("a", mode, ThemeOrder.Name, emptyList()).previews
            val byContrast = catalog.find("a", mode, ThemeOrder.Contrast, emptyList()).previews
            assertEquals(expected, byName.toSet())
            assertEquals(expected, byContrast.toSet())
            assertEquals(byName.sortedBy { it.name.lowercase() }, byName)
            assertEquals(byContrast.sortedByDescending { contrast(it.foreground, it.background) }, byContrast)
        }
    }

    @Test fun removingAThemeClearsOnlyItsOwnReferences() {
        val s = Settings(darkTheme = own.name, lightTheme = "Fern Light", recentThemes = listOf(own.name, "Fern Light"), followRex = true)
        assertEquals(s.copy(darkTheme = dark.name, recentThemes = listOf("Fern Light")), s.withoutTheme(own.name))
    }

    @Test fun renamingOrChangingModesKeepsTheRightSelection() {
        val renamed = own.copy(name = "Day shift", background = light.background)
        val s = Settings(recentThemes = listOf(own.name, dark.name), followRex = true)
        val inactive = s.editedTheme(own.name, renamed)
        assertEquals(s.copy(recentThemes = listOf(renamed.name, dark.name)), inactive)
        val active = s.withTheme(own).editedTheme(own.name, renamed)
        assertEquals(dark.name, active.darkTheme)
        assertEquals(renamed.name, active.lightTheme)
        assertEquals(listOf(renamed.name, dark.name), active.recentThemes)
    }

    @Test fun draftPreservesInheritedColorsAndExtendedPalette() {
        val source = own.copy(extended = mapOf(42 to dark.cursor), fromRex = true)
        val draft = ThemeDraft(source, mapOf("Background" to "#123", "Foreground" to "0xfedcba", "Bright Red" to "ccdd11"))
        assertTrue(draft.invalid.isEmpty())
        assertNull(draft.theme.cursorText)
        assertNull(draft.theme.selectionText)
        assertEquals(parseHex("112233"), draft.color("Cursor text"))
        assertEquals(parseHex("fedcba"), draft.color("Selected text"))
        assertEquals(parseHex("ccdd11"), draft.theme.ansi[9])
        assertEquals(source.extended, draft.theme.extended)
        assertFalse(draft.theme.fromRex)
    }

    @Test fun badHexRemainsVisibleAndInvalidWhenAnotherColorIsEdited() {
        val draft = ThemeDraft(own, mapOf("Red" to "#00", "Blue" to "+12345", "Green" to "fff"))
        assertEquals(setOf("Red", "Blue"), draft.invalid)
        assertEquals("#00", draft.written("Red"))
        assertEquals(own.ansi[1], draft.color("Red"))
        assertEquals(parseHex("fff"), draft.color("Green"))
    }
}
