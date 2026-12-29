package dev.rexile

import dev.rexile.core.Binding
import dev.rexile.core.KeyEngine
import dev.rexile.core.KeyInput
import dev.rexile.core.KeySpec
import dev.rexile.core.Keymap
import dev.rexile.core.RexJson
import dev.rexile.core.ServerOs
import dev.rexile.ui.Shortcuts
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KeymapTest {
    private fun json(s: String) = RexJson.parseToJsonElement(s) as JsonObject
    private fun engine(m: Keymap, off: Set<String> = emptySet()) = KeyEngine({ it.action !in off }).apply { map = m }
    private fun KeyEngine.type(vararg keys: String) = keys.map { k -> press(KeyInput.parse(k)!!).let { if (it is KeyEngine.Outcome.Run) it.binding.action else it.toString().lowercase() } }

    @Test fun spellsKeysOneWay() {
        assertEquals("ctrl+shift+p", KeySpec.normalize("Shift+Control+P"))
        assertEquals("cmd+pageup", KeySpec.normalize("command+pgup"))
        assertEquals("ctrl+[KeyA]", KeySpec.normalize("ctrl+[KeyA]"))
        assertEquals("ctrl++", KeySpec.normalize("ctrl++"))
        assertNull(KeySpec.normalize("hyper+x"))
        assertNull(KeySpec.normalize("ctrl+"))
        assertEquals(listOf("Ctrl", "Shift", "P"), KeySpec.label("ctrl+shift+p"))
    }

    @Test fun matchesByCharacterAndByPlace() {
        assertEquals(listOf("ctrl+shift+p", "ctrl+shift+[KeyP]"), KeySpec.of(KeyInput.parse("ctrl+shift+p")!!))
        // The percent sign is shift and 5, as the config file writes it.
        assertTrue("shift+5" in KeySpec.of(KeyInput.text("%")))
        assertTrue("ctrl+space" in KeySpec.of(KeyInput.parse("ctrl+space")!!))
        assertTrue("alt+left" in KeySpec.of(KeyInput.parse("alt+left")!!))
    }

    @Test fun followsSequences() {
        val m = Keymap(listOf(Binding(listOf("ctrl+b", "c"), "client.tab.new"), Binding(listOf("ctrl+b", "shift+5"), "pane.split.right")))
        val e = engine(m)
        assertEquals(listOf("pass", "taken", "client.tab.new", "pass"), e.type("c", "ctrl+b", "c", "c"))
        assertEquals("taken", e.type("ctrl+b").single())
        assertEquals(listOf("ctrl+b"), e.waiting)
        assertEquals("pane.split.right", (e.press(KeyInput.text("%")) as KeyEngine.Outcome.Run).binding.action)
        // Neither Escape nor a wrong key reaches the program, because the sequence had begun.
        assertEquals(listOf("taken", "taken", "pass"), e.type("ctrl+b", "escape", "escape"))
        assertEquals(listOf("taken", "taken", "pass"), e.type("ctrl+b", "q", "q"))
    }

    @Test fun followsModes() {
        val m = Keymap.parse(
            json(
                """{"bindings":[{"keys":["cmd+r"],"action":"client.mode.enter","args":{"name":"resize"}},{"keys":["cmd+o"],"action":"client.mode.enter","args":{"name":"open","once":true}},
                {"keys":["left"],"action":"pane.resize","args":{"direction":"left"},"mode":"resize"},{"keys":["enter"],"action":"client.mode.exit","mode":"resize"},{"keys":["t"],"action":"client.tab.new","mode":"open"}],
                "diagnostics":[],"modes":[{"name":"resize","exclusive":true},{"name":"open","exclusive":false}],"config":{"path":"","exists":true,"generation":1,"instance_id":"","hash":"abc"}}""",
            ),
        )
        assertEquals("abc", m.hash)
        val e = engine(m)
        assertEquals(listOf("pass", "taken", "pane.resize", "taken", "pane.resize", "taken", "pass"), e.type("left", "cmd+r", "left", "x", "left", "enter", "left"))
        assertEquals(listOf("taken", "taken", "pass"), e.type("cmd+r", "escape", "x"))
        // A mode that isn't exclusive lets other keys through, and one entered once ends with its first action.
        assertEquals(listOf("taken", "pass", "client.tab.new", "pass"), e.type("cmd+o", "x", "t", "t"))
    }

    @Test fun skipsWhatIsNotAvailable() {
        val m = Keymap(listOf(Binding(listOf("ctrl+shift+c"), "pane.copy"), Binding(listOf("ctrl+shift+c"), "other")))
        assertEquals(listOf("other"), engine(m, setOf("pane.copy")).type("ctrl+shift+c"))
        assertEquals(listOf("pass"), engine(m, setOf("pane.copy", "other")).type("ctrl+shift+c"))
    }

    @Test fun defaultsNeverTakePlainTyping() {
        for (b in Shortcuts.keymap.bindings) {
            val mods = b.keys.first().split('+').dropLast(1)
            assertTrue("${b.keys} is too plain", mods.any { it != "shift" } || b.keys.first().substringAfterLast('+').length > 1)
        }
        val e = engine(Shortcuts.keymap)
        // Keys that shells and editors rely on.
        for (k in listOf("ctrl+c", "ctrl+d", "ctrl+z", "ctrl+r", "ctrl+w", "ctrl+b", "ctrl+space", "alt+b", "alt+f", "shift+tab", "ctrl+left", "ctrl+right", "f1", "escape", "a", "ctrl+p", "ctrl+n", "ctrl+k")) {
            assertEquals(k, listOf("pass"), e.type(k))
        }
        val twice = Shortcuts.keymap.bindings.groupBy { it.keys }.filterValues { it.size > 1 }
        assertTrue("Bound twice: ${twice.keys}", twice.isEmpty())
    }

    @Test fun sendsKeysToLuaFunctions() {
        val m = Keymap.parse(
            json(
                """{"bindings":[{"keys":["ctrl+shift+n"],"action":"client.key.forward"},{"keys":["ctrl+shift+n"],"action":"session.new"},{"keys":["ctrl+x","ctrl+s"],"action":"client.key.forward"}],
                "diagnostics":[],"actions":[{"name":"dev","kind":"lua","title":"Dev","description":"Opens it","repeats":true,"args":{"type":"object","required":["file"]}}],"config":{"path":"/home/me/init.lua","hash":""}}""",
            ),
        )
        assertEquals("/home/me/init.lua", m.path)
        assertEquals(listOf("file"), m.actions.single().required)
        assertTrue(m.actions.single().repeats)
        // Nothing here offers the action. The server does what it stands for.
        val e = KeyEngine({ false }).apply { map = m }
        val one = e.press(KeyInput.parse("ctrl+shift+n")!!) as KeyEngine.Outcome.Run
        assertEquals(Keymap.FORWARD, one.binding.action)
        assertEquals(emptyList<String>(), one.prefix)
        assertEquals(KeyEngine.Outcome.Taken, e.press(KeyInput.parse("ctrl+x")!!))
        assertEquals(listOf("ctrl+x"), (e.press(KeyInput.parse("ctrl+s")!!) as KeyEngine.Outcome.Run).prefix)
    }

    @Test fun readsTheServersSystem() {
        assertEquals(ServerOs.Mac, ServerOs.of("darwin_arm64"))
        assertEquals(ServerOs.Windows, ServerOs.of("windows_amd64"))
        assertEquals(ServerOs.Linux, ServerOs.of("linux_arm64"))
        assertEquals(ServerOs.Linux, ServerOs.of("freebsd_amd64"))
        assertNull(ServerOs.of(null))
    }

    @Test fun showsNoCommandKeysForAPc() {
        val pc = Shortcuts.keymap.on(ServerOs.Linux)
        assertSame(Shortcuts.keymap, Shortcuts.keymap.on(ServerOs.Mac))
        assertSame(pc, Shortcuts.keymap.on(ServerOs.Linux))
        assertEquals(listOf("ctrl+shift+t"), pc.bindings.filter { it.action == "client.tab.new" }.flatMap { it.keys })
        // The only key for something stays.
        assertEquals(listOf("cmd+enter"), pc.bindings.filter { it.action == "pane.split.auto" }.flatMap { it.keys })
        // A Command key from the config file is the person's own choice.
        val own = Keymap(listOf(Binding(listOf("cmd+t"), "client.tab.new", source = "init.lua:1"), Binding(listOf("ctrl+shift+t"), "client.tab.new", source = "default")))
        assertEquals(2, own.on(ServerOs.Windows).bindings.size)
        assertEquals(listOf("Win", "Enter"), KeySpec.label("cmd+enter", ServerOs.Windows))
        assertEquals(listOf("Super", "Enter"), KeySpec.label("cmd+enter", ServerOs.Linux))
        assertEquals(listOf("⌘", "Enter"), KeySpec.label("cmd+enter"))
    }

    @Test fun choosesKeysByEverySavedServer() {
        val (mac, win, linux) = Triple(ServerOs.Mac, ServerOs.Windows, ServerOs.Linux)
        // What the screens of a Mac, a Windows and a Linux server show, and then a screen with no server.
        fun check(saved: Set<ServerOs>, elsewhere: ServerOs) {
            for (server in saved) assertEquals("$server with $saved", if (server == linux && mac in saved) mac else server, ServerOs.keys(server, saved))
            assertEquals("no server, $saved", elsewhere, ServerOs.keys(null, saved))
        }
        check(emptySet(), mac)
        check(setOf(mac), mac)
        check(setOf(win), win)
        check(setOf(linux), linux)
        check(setOf(mac, win), mac)
        check(setOf(mac, linux), mac)
        check(setOf(win, linux), linux)
        check(setOf(mac, win, linux), mac)
    }
}
