package dev.rexile

import dev.rexile.ui.PaletteEntry
import dev.rexile.ui.crumbs
import dev.rexile.ui.fuzzy
import dev.rexile.ui.groups
import dev.rexile.ui.match
import dev.rexile.ui.search
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val commands = listOf(
        "Go to Anything" to "jump switch find tab pane session agent", "Change Session" to "switch jump go", "View Activity" to "active working blocked failed done agents status", "New Tab" to "create window add",
        "Show Next Tab" to "cycle forward", "Rename Tab" to "label title", "Close Tab" to "window", "Close Other Tabs" to "only keep", "Split Pane Right" to "horizontal divide new", "Split Pane Down" to "vertical divide new below",
        "Autobalance Splits" to "even panes resize", "Change Theme" to "color palette appearance", "Tint with Theme" to "colors neutral", "Undo Close" to "reopen restore", "Reconnect" to "reload sync retry", "Increase Font Size" to "bigger zoom",
        "Browse Remote Files" to "download save share path folder symlink hidden", "Close Port Forward" to "tunnel localhost stop",
    ).map { (title, words) -> PaletteEntry(title, title, words = words) {} }

    private fun first(q: String) = commands.search(q).firstOrNull()?.entry?.title

    @Test fun findsWhatWasMeant() {
        assertEquals("Change Theme", first("theme"))
        assertEquals("New Tab", first("new tab"))
        assertEquals("New Tab", first("tab new"))
        assertEquals("Split Pane Right", first("spr"))
        assertEquals("Split Pane Down", first("split down"))
        assertEquals("Close Tab", first("close tab"))
        // By the words that it's also known by, but only from their start.
        assertEquals("Increase Font Size", first("bigger"))
        assertEquals("Close Port Forward", first("tunnel"))
        assertNull(first("igger"))
    }

    @Test fun lettersStrewnOverATextAreNoMatch() {
        assertNull(match("theme", "show the next pane of the terminal session"))
        assertTrue(commands.search("theme").none { it.entry.title == "Browse Remote Files" })
        // A short name can be cut down to its consonants.
        assertNotNull(match("cfg", "config.toml"))
        assertEquals(0, fuzzy("xyz", "Split Right"))
    }

    @Test fun pointsOutWhatItFound() {
        assertArrayEquals(intArrayOf(7, 8, 9, 10, 11), match("theme", "Change Theme")!!.at)
        assertArrayEquals(intArrayOf(0, 1, 6), match("spr", "Split Right")!!.at)
        assertArrayEquals(intArrayOf(0, 1, 2, 4, 5, 6), match("tab new", "New Tab")!!.at)
        // Letters that change their length in lower case keep their places.
        assertArrayEquals(intArrayOf(2, 3), match("ab", "İ ab")!!.at)
        assertEquals(0, match("", "anything")!!.at.size)
    }

    @Test fun aWordFromItsStartIsBest() {
        assertTrue(fuzzy("port", "Port Forward") > fuzzy("port", "Close Port Forward"))
        assertTrue(fuzzy("port", "Close Port Forward") > fuzzy("port", "Import Theme"))
        assertTrue(fuzzy("port", "Import Theme") > fuzzy("port", "Pane Other Tab"))
        assertTrue(fuzzy("night owl", "Night Owl") > fuzzy("night owl", "Night Owlish Light"))
    }

    @Test fun foldersLeadBackUp() {
        assertEquals(listOf("~" to "/home/me/", "shop" to "/home/me/shop/", "src" to "/home/me/shop/src/"), crumbs("/home/me/shop/src", "/home/me"))
        assertEquals(listOf("/" to "/", "etc" to "/etc/"), crumbs("/etc/", "/home/me"))
        assertEquals(listOf("/" to "/"), crumbs("/", "/home/me"))
        assertEquals(listOf("C:" to "C:/", "dev" to "C:/dev/"), crumbs("C:/dev", "C:/Users/me"))
        assertEquals("~", crumbs("/home/me", "/home/me/").single().first)
    }

    @Test fun fingerprintsComeInGroups() {
        val (kind, parts) = groups("SHA256:nThbg6kXUpJWGl7E1IGOCspRomTxdCARLviKw6E5SY8")
        assertEquals("SHA256", kind)
        assertEquals("nThbg6kXUpJWGl7E1IGOCspRomTxdCARLviKw6E5SY8", parts.joinToString(""))
        assertTrue(parts.dropLast(1).all { it.length == 4 })
        assertEquals(listOf("16:27", "ac:a5"), groups("16:27:ac:a5").second)
        assertEquals("MD5" to listOf("16:27", "ac:a5"), groups("MD5:16:27:ac:a5"))
    }
}
