package dev.rexile

import dev.rexile.core.HostHub.DirEntry
import dev.rexile.core.RexJson
import dev.rexile.core.canArchive
import dev.rexile.ui.BrowserQuery
import dev.rexile.ui.browserAutoSelect
import dev.rexile.ui.browserFolder
import dev.rexile.ui.browserHits
import dev.rexile.ui.browserPath
import dev.rexile.ui.browserQuery
import dev.rexile.ui.copyCancellable
import dev.rexile.ui.crumbs
import dev.rexile.ui.downloadName
import dev.rexile.ui.insertable
import dev.rexile.ui.parentPath
import dev.rexile.ui.quote
import dev.rexile.ui.shellPaths
import dev.rexile.ui.shortcutMethod
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BrowserTest {
    @Test fun enterCannotOpenAnUnrequestedFileWhileTheFolderIsStillLoading() {
        assertFalse(browserAutoSelect("", "readme", false))
        assertFalse(browserAutoSelect("foo.txt", "foo.txt.bak", true))
        assertFalse(browserAutoSelect("foo.txt", "FOO.txt", true))
        assertFalse(browserAutoSelect("foo.txt", null, false))
        assertTrue(browserAutoSelect("foo.txt", "foo.txt", true))
        assertTrue(browserAutoSelect("foo", "foo.txt", false))
    }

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
        assertEquals("a:b\\c", browserPath("a:b\\c"))
        assertEquals("/", parentPath("/:"))
        assertEquals("", parentPath("src/"))
        assertEquals("src/", parentPath("src/main/"))
        assertEquals(listOf("//nas/share" to "//nas/share/", "a" to "//nas/share/a/"), crumbs("//nas/share/a", ""))
        assertEquals("/", crumbs("/home/me-too", "/home/me").first().first)
    }

    @Test fun onlyTheLastComponentFiltersAndParentsResolveOnTheHost() {
        assertEquals(BrowserQuery("", "build"), browserQuery("build"))
        assertEquals(BrowserQuery("", "."), browserQuery("."))
        assertEquals(BrowserQuery("~/", ""), browserQuery("~"))
        assertEquals(BrowserQuery("../", ""), browserQuery(".."))
        assertEquals(BrowserQuery("symlink/../", ""), browserQuery("symlink/.."))
        assertEquals(BrowserQuery("/my work/", "two words"), browserQuery("/my work/two words"))
        assertEquals(BrowserQuery("C:/Users/", "Jo"), browserQuery("C:\\Users\\Jo"))
        assertEquals(BrowserQuery("//nas/share/", "a"), browserQuery("\\\\nas\\share\\a"))
    }

    @Test fun foldersHaveOneSelectionKeyOnBothSidesOfNavigation() {
        assertEquals("/", browserFolder("/"))
        assertEquals("C:/", browserFolder("C:\\"))
        assertEquals("/folder", browserFolder("/folder///"))
        assertEquals("//store/share", browserFolder("\\\\store\\share\\"))
        assertEquals(browserFolder("/tmp/a\\b"), browserFolder("/tmp/a\\b/"))
        assertEquals("C:/work", browserFolder("C:\\work\\"))
    }

    @Test fun exactFileWinsOverFolderAndCaseVariants() {
        val entries = listOf(DirEntry("Readme", false), DirEntry("README.md", false), DirEntry("README", true))
        assertEquals("README", browserHits(entries, emptyList(), "README", false).first().first.name)
        assertEquals("Readme", browserHits(entries, emptyList(), "Readme", false).first().first.name)
        assertTrue(browserHits(entries, emptyList(), "", false).last().first.file)
    }

    @Test fun prefixResultsExtendTheLocalSearchAndKeepHiddenFilesOptIn() {
        val local = listOf(DirEntry("config", true), DirEntry("cfg", false), DirEntry(".cfg", true))
        val remote = listOf(DirEntry("cfg", true), DirEntry("cfg.yaml", true))
        fun results(filter: String, hidden: Boolean = false) = browserHits(local, remote, filter, hidden).map { it.first }
        assertEquals(listOf("cfg", "cfg.yaml", "config"), results("cfg").map { it.name })
        assertTrue(results("cfg").first().file)
        assertEquals(listOf(".cfg"), results(".cf").map { it.name })
        assertEquals(4, results("cfg", hidden = true).size)
    }

    @Test fun namesCannotSendControlKeys() {
        assertTrue(insertable("/srv/Café d'été"))
        assertEquals("'/srv/Café d'\\''été'", quote("/srv/Café d'été"))
        assertFalse(insertable("/tmp/a\ncommand"))
        assertFalse(insertable("/tmp/\u001b[201~"))
        assertFalse(insertable("/tmp/\u202eexe"))
    }

    @Test fun aBatchIsOneLineInSelectionOrderOrNothing() {
        assertEquals("'/tmp/b c' /tmp/a '/tmp/d'\\''e'", shellPaths(listOf("/tmp/b c", "/tmp/a", "/tmp/d'e")))
        assertNull(shellPaths(emptyList()))
        for (unsafe in listOf("\n", "\r", "\u001b", "\u2028", "\u2029", "\u202e")) {
            assertNull(shellPaths(listOf("/tmp/a", "/tmp/$unsafe.txt", "/tmp/b")))
        }
    }

    @Test fun downloadsKeepAVisibleNameAndExtensionWithoutSplittingUnicode() {
        assertEquals("notes.txt", downloadName("notes.txt"))
        assertEquals("env", downloadName(".env"))
        assertEquals("download", downloadName("...\u202e"))
        assertEquals("a_b_c.txt", downloadName("a/b\\c.txt"))
        val long = downloadName("🛰".repeat(100) + ".png")
        assertTrue(long.endsWith(".png"))
        assertFalse('\uFFFD' in long)
        assertTrue(long.encodeToByteArray().size <= 240)
    }

    @Test fun providerCopyChecksCancellationAfterABlockingRead() = runBlocking {
        val out = ByteArrayOutputStream()
        val bytes = ByteArray(130_001) { it.toByte() }
        val copy = launch {
            val input = object : ByteArrayInputStream(bytes) {
                override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                    cancel()
                    return super.read(buffer, off, len)
                }
            }
            input.copyCancellable(out)
        }
        copy.join()
        assertTrue(copy.isCancelled)
        assertEquals(0, out.size())
        bytes.inputStream().copyCancellable(out)
        assertArrayEquals(bytes, out.toByteArray())
    }
}
