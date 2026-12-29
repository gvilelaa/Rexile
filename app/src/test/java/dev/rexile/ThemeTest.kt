package dev.rexile

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.rexile.data.Settings
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import dev.rexile.term.contrast
import dev.rexile.term.legible
import dev.rexile.ui.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private val all = Themes.builtIn + Themes.library

    @Test fun collectionIsWhole() {
        assertTrue(Themes.library.size > 800)
        assertEquals(all.size, all.map { it.name }.toSet().size)
        all.forEach { assertEquals(it.name, 16, it.ansi.size) }
        (Themes.popular + Themes.renamed.values).forEach { assertNotNull(it, Themes.find(it)) }
        Themes.renamed.keys.forEach { assertNull(it, Themes.find(it)) }
        assertEquals(Themes.library.first { it.name == "Nord" }, Themes.find("Nord"))
        assertEquals(Themes.popular.toList(), Themes.library.take(Themes.popular.size).map { it.name })
        assertTrue(Themes.library.all { Themes.find(it.name) === it })
    }

    /** What the app says and shows has to be readable, whichever theme it takes its colors from. */
    @Test fun appIsReadableInEveryTheme() {
        val bad = ArrayList<String>()
        for (t in all) {
            val k = Tokens(t)
            fun check(what: String, a: Color, b: Color, min: Double) {
                val c = contrast(a.toArgb(), b.toArgb())
                if (c < min - 0.1) bad += "${t.name}: $what %.2f".format(c)
            }
            for ((name, under) in listOf("page" to k.page, "card" to k.card, "raised" to k.raised)) {
                // On a pure red, even white falls a little short.
                val most = maxOf(contrast(Color.White.toArgb(), under.toArgb()), contrast(Color.Black.toArgb(), under.toArgb()))
                check("text on $name", k.content, under, minOf(4.5, if (k.isDark) contrast(Color.White.toArgb(), under.toArgb()) else most))
                check("secondary on $name", k.secondary, under, 4.5)
                check("tertiary on $name", k.tertiary, under, 3.3)
                check("accent on $name", k.accent, under, 4.5)
                check("danger on $name", k.danger, under, 4.5)
                check("warning on $name", k.warning, under, 4.5)
                check("success on $name", k.success, under, 4.5)
            }
            check("text on control", k.content, k.control, 4.5)
            check("text on accent", k.onAccent, k.accent, 4.5)
            check("text on danger", k.onDanger, k.danger, 4.5)
            check("text on warning", k.onWarning, k.warning, 4.5)
            check("selection", Color(t.selectionFill), k.surface, 1.12)
        }
        assertTrue("${bad.size}: ${bad.take(40).joinToString("\n")}", bad.isEmpty())
    }

    @Test fun legibleMovesNoFurtherThanItHasTo() {
        val black = 0xFF000000.toInt()
        assertEquals(0xFFFFFFFF.toInt(), legible(0xFFFFFFFF.toInt(), 4.5, black))
        assertEquals(4.5, contrast(legible(0xFF202040.toInt(), 4.5, black), black), 0.2)
        assertEquals(21.0, contrast(black, 0xFFFFFFFF.toInt()), 0.01)
    }

    @Test fun recognizesColorsFromAServer() {
        val claude = Themes.find("Claude Dark")!!
        val reported = TermTheme("Rex", claude.background, claude.foreground, claude.cursor, 0, claude.ansi, custom = true)
        assertEquals(claude, Themes.recognize(reported, all.asSequence()))
        val other = Themes.recognize(reported.copy(cursor = 0xFF00FF00.toInt()), all.asSequence())!!
        assertEquals("Claude Dark · Rex", other.name)
        assertEquals(claude.selection, other.selection)
        assertNull(Themes.recognize(reported.copy(background = 0xFF010203.toInt()), all.asSequence()))
    }

    @Test fun ghosttyFilesKeepEveryColor() {
        val text = "background = #112233\nforeground = ffeedd\ncursor-color = 445566\ncursor-text = 010101\nselection-background = 333333\nselection-foreground = fefefe\npalette = 3=#abcdef\npalette = 200=#123456"
        val t = Themes.fromGhostty("x", text)!!
        assertEquals(0xFF123456.toInt(), t.extended[200])
        assertEquals(0xFF123456.toInt(), t.palette()[200])
        assertEquals(0, t.palette()[17])
        assertEquals(0xFF010101.toInt(), t.cursorText)
        assertEquals(0xFFFEFEFE.toInt(), t.selectionText)
        assertEquals(t, Themes.fromGhostty("x", Themes.toGhostty(t)))
    }

    @Test fun choosingAThemeRemembersIt() {
        val (dark, light) = Themes.builtIn
        val s = Settings(followRex = true).withTheme(dark).withTheme(light).withTheme(dark)
        assertEquals(listOf(dark.name, light.name), s.recentThemes)
        assertEquals(false, s.followRex)
        assertEquals(dark.name to light.name, s.darkTheme to s.lightTheme)
        val many = Themes.library.take(30).fold(Settings()) { o, t -> o.withTheme(t) }
        assertEquals(12, many.recentThemes.size)
    }
}
