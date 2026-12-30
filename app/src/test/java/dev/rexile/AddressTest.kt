package dev.rexile

import dev.rexile.data.Settings
import dev.rexile.data.decodeSettings
import dev.rexile.data.encodeSettings
import dev.rexile.net.Address
import dev.rexile.net.DeviceKey
import dev.rexile.net.RexLink
import dev.rexile.term.BoxDrawing
import dev.rexile.term.Links
import dev.rexile.term.Themes
import dev.rexile.term.parseHex
import dev.rexile.ui.fuzzy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressTest {
    private fun of(s: String) = Address.candidates(s).map { it.toString() }

    @Test fun triesTheSamePortsAsTheCli() {
        assertEquals(listOf("https://build:443", "https://build:7297", "http://build:7297"), of("build"))
        assertEquals(listOf("https://studio.tail1.ts.net:443"), of("https://studio.tail1.ts.net/"))
        assertEquals(listOf("http://10.0.0.5:7297"), of("http://10.0.0.5:7297"))
        assertEquals("http://10.0.0.5:7000", of("10.0.0.5:7000").first())
        assertEquals("http://[fd7a:115c:a1e0::1]:7297", of("http://[fd7a:115c:a1e0::1]:7297").single())
    }

    @Test fun readsSshAddresses() {
        assertEquals(Address.Ssh("ana", "box.local", 2222, "/run/rex/server.sock"), Address.candidates("ssh://ana@box.local:2222/run/rex/server.sock").single())
        assertEquals(Address.Ssh(null, "box", 22, null), Address.candidates("ssh://box").single())
        assertEquals("/home/ana/.rex/server-2.sock", Address.parseSsh("ssh://ana@box/home/ana/.rex/server-2.sock").socket)
    }

    @Test fun refusesSocketPathsThatAShellCouldReadAsCode() {
        for (path in listOf("/';id;'", "/%27;id;%27", "/a%5Cb", "/a;id", "/a%24(id)", "/%60id%60", "/a%20b", "/a%0Ab", "/a!b")) {
            assertThrows(path, IllegalArgumentException::class.java) { Address.parseSsh("ssh://ana@box$path") }
            // A host saved before still connects by its other addresses, and its server keys can still be forgotten.
            assertEquals("box", Address.parseSsh("ssh://ana@box$path", anySocket = true).host)
            assertEquals(1, Address.candidates("ssh://ana@box$path", anySocket = true).size)
        }
        assertNull(RexLink.parse("rex://pair?url=ssh%3A%2F%2Falice%40studio%2F%27%3Bid%3B%27"))
        assertNull(RexLink.parse("ssh://alice@studio/';id;'"))
    }

    @Test fun refusesNonsense() {
        listOf("", "   ", "ftp://x", "https://").forEach { s -> assertThrows(s, Exception::class.java) { Address.candidates(s) } }
    }

    @Test fun refusesPastedPasswordsAndInvalidPortsWithoutShowingSecrets() {
        for (value in listOf("https://jane:secret@box", "ssh://jane:secret@box", "ssh://jane%3Asecret@box",
            "https://jane:secret@bad address", "box:0", "http://box:65536", "ssh://jane@box:65536", "ssh://jane@box:/run/rex")) {
            val error = assertThrows(IllegalArgumentException::class.java) { Address.candidates(value) }
            assertFalse(error.message.orEmpty().contains("secret"))
        }
        assertNull(RexLink.parse("rex://pair?url=ssh%3A%2F%2Fjane%3Asecret%40box"))
        assertEquals("ssh://ana@studio:2222", Address.fromLogin("ssh -p 2222 ana@studio"))
        assertThrows(IllegalArgumentException::class.java) { Address.fromLogin("ssh -p 0 ana@studio") }
    }

    @Test fun knowsTailnets() {
        assertTrue(Address.isTailnet("a.tail1.ts.net"))
        assertTrue(Address.isTailnet("100.101.1.2"))
        assertFalse(Address.isTailnet("100.1.1.2"))
        assertFalse(Address.isTailnet("evil-ts.net.example.com"))
        assertTrue(Address.isTailnet("fd7a:115c:a1e0::5"))
    }

    @Test fun readsLinks() {
        assertEquals(RexLink.Server("https://studio-rex.tail1.ts.net", "studio"), RexLink.parse("https://studio-rex.tail1.ts.net"))
        assertEquals(RexLink.RelayPairing("studio"), RexLink.parse("rex://pair?a=rxAQEg&n=studio&t=Xq3v"))
        assertEquals(RexLink.Session("session:1", "block:2", null), RexLink.parse("rex://session?session=session:1&block=2"))
        assertNull(RexLink.parse("WIFI:S:home;;"))
        assertNull(RexLink.parse("javascript:alert(1)"))
        assertNull(RexLink.parse("rex://other"))
    }

    @Test fun findsLinksInText() {
        val t = "see (https://a.example/x_(y)), or localhost:3000/z."
        assertEquals("https://a.example/x_(y)", Links.find(t, 10))
        assertEquals("http://localhost:3000/z", Links.find(t, t.indexOf("3000")))
        assertNull(Links.find(t, 1))
        assertTrue(Links.isPath("~/notes/today.md"))
        assertTrue(Links.isPath("src/main.rs"))
        assertFalse(Links.isPath("https://a.example"))
        assertFalse(Links.isPath("hello"))
    }

    @Test fun importsThemes() {
        val g = Themes.fromGhostty("x", "# note\npalette = 1=#ff0000\nbackground = 101010\nforeground=#eee\npalette = 200=#123456")!!
        assertEquals(0xFFFF0000.toInt(), g.ansi[1])
        assertEquals(0xFFEEEEEE.toInt(), g.foreground)
        assertTrue(g.isDark)
        assertNull(Themes.fromGhostty("x", "font-size = 12"))
        assertEquals(g.ansi, Themes.fromGhostty("x", Themes.toGhostty(g))!!.ansi)
        fun color(r: String) = "<dict><key>Red Component</key><real>$r</real><key>Green Component</key><real>0</real><key>Blue Component</key><real>0</real></dict>"
        val i = Themes.fromIterm("i", "<?xml version=\"1.0\"?><plist version=\"1.0\"><dict><key>Background Color</key>${color("0")}<key>Foreground Color</key>${color("1")}</dict></plist>".encodeToByteArray())!!
        assertEquals(0xFFFF0000.toInt(), i.foreground)
        assertNull(Themes.fromIterm("i", "not xml".encodeToByteArray()))
        assertNull(parseHex("12345"))
    }

    @Test fun coversTheBoxDrawingBlock() {
        assertTrue(BoxDrawing.handles(0x2500))
        assertFalse("double lines come from the font", BoxDrawing.handles(0x2554))
        assertTrue(BoxDrawing.handles(0x256D))
        assertTrue(BoxDrawing.handles(0x257F))
        assertTrue(BoxDrawing.handles(0x259F))
        assertFalse(BoxDrawing.handles(0x25A0))
    }

    @Test fun splitsDerSignatures() {
        val r = ByteArray(33) { if (it == 0) 0 else 0x81.toByte() }
        val s = ByteArray(32) { 0x11 }
        val (a, b) = DeviceKey.derInts(byteArrayOf(0x30, (r.size + s.size + 4).toByte(), 2, r.size.toByte()) + r + byteArrayOf(2, s.size.toByte()) + s)
        assertArrayEquals(r, a)
        assertArrayEquals(s, b)
    }

    @Test fun settingsSurviveOldAndNewVersions() {
        val s = Settings(fontSize = 14f, deviceLabel = "phone")
        assertEquals(s, decodeSettings(encodeSettings(s)))
        assertEquals(Settings(fontSize = 9f), decodeSettings("""{"fontSize":9,"fromTheFuture":[1]}"""))
    }

    @Test fun ranksMatches() {
        assertTrue(fuzzy("split", "Split Right") > fuzzy("split", "Unsplit"))
        assertTrue(fuzzy("spr", "Split Right") > 0)
        assertEquals(0, fuzzy("xyz", "Split Right"))
    }

    @Test fun loginsBecomeSshAddresses() {
        for (t in listOf("you@studio", " ssh you@studio ", "ssh://you@studio", "ssh://you@studio/")) assertEquals("ssh://you@studio", Address.fromLogin(t))
        assertEquals("ssh://you@studio:2222", Address.fromLogin("ssh -p 2222 you@studio"))
        assertEquals("ssh://you@studio:2222", Address.fromLogin("ssh you@studio -p 2222"))
        assertEquals("ssh://you@studio:2222", Address.fromLogin("you@studio:2222"))
        for (t in listOf("", "studio", "@studio", "you@", "you@studio -p", "you@studio -p x", "you@studio uptime")) {
            val e = runCatching { Address.fromLogin(t) }.exceptionOrNull()
            org.junit.Assert.assertTrue("$t gave $e", e is IllegalArgumentException && !e.message.isNullOrBlank())
        }
    }
}
