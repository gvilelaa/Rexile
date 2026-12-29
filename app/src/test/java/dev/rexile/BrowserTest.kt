package dev.rexile

import dev.rexile.core.canArchive
import dev.rexile.core.RexJson
import dev.rexile.ui.shortcutMethod
import kotlinx.serialization.json.jsonObject
import dev.rexile.ui.browserPath
import dev.rexile.ui.insertable
import dev.rexile.ui.parentPath
import dev.rexile.ui.quote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTest {
    @Test fun shortcutsCannotCrossBlocksOrRunUnrelatedCommands() {
        fun parse(json: String) = shortcutMethod("com.superlogical.fs", RexJson.parseToJsonElement(json).jsonObject)
        assertEquals("go_parent", parse("""{"method":"com.superlogical.fs.go_parent"}"""))
        assertEquals("filter", parse("""{"method":"filter"}"""))
        assertNull(parse("""{"method":"com.superlogical.viewer.go_parent"}"""))
        assertNull(parse("""{"method":"go_parent","disabled_reason":"Root"}"""))
        assertNull(parse("""{"method":"block.close"}"""))
        assertNull(parse("""{"method":"rename"}"""))
        assertNull(parse("""{"method":"show_view"}"""))
    }

    @Test fun singleFolderSelectionCannotExpandWildcards() {
        assertTrue(canArchive("/home/me/my files"))
        assertTrue(canArchive("C:/my files"))
        for (path in listOf("/", "C:/", "../photos", "/srv/*", "/srv/img?", "/srv/202[45]", "/tmp/..")) {
            assertFalse(path, canArchive(path))
        }
    }

    @Test fun rootsAndSeparators() {
        assertNull(parentPath("/"))
        assertEquals("/", parentPath("/usr/"))
        assertEquals("/usr/", parentPath("/usr/bin"))
        assertEquals("C:/dev/", browserPath("C:\\dev\\"))
        assertEquals("C:/", parentPath("C:/dev/"))
        assertNull(parentPath("C:/"))
        assertEquals("//nas/share/", parentPath(browserPath("\\\\nas\\share\\work")))
        assertNull(parentPath("//nas/share"))
        assertEquals("/tmp/a\\b", browserPath("/tmp/a\\b"))
    }

    @Test fun namesCannotSendControlKeys() {
        assertTrue(insertable("/srv/Café d'été"))
        assertEquals("'/srv/Café d'\\''été'", quote("/srv/Café d'été"))
        assertFalse(insertable("/tmp/a\ncommand"))
        assertFalse(insertable("/tmp/\u001b[201~"))
        assertFalse(insertable("/tmp/\u202eexe"))
    }
}
