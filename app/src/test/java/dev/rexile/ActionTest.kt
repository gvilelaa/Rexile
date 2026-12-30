package dev.rexile

import dev.rexile.core.RexJson
import dev.rexile.core.arr
import dev.rexile.core.obj
import dev.rexile.core.str
import dev.rexile.data.BoldBrightPref
import dev.rexile.data.CloseLastTab
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.CursorTrail
import dev.rexile.data.Settings
import dev.rexile.data.TextInput
import dev.rexile.ui.Action
import dev.rexile.ui.Arg
import dev.rexile.ui.LinkPolicy
import dev.rexile.ui.Refusal
import dev.rexile.ui.SettingActions
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionTest {
    private fun json(s: String) = RexJson.parseToJsonElement(s) as JsonObject

    private var settings = Settings()
    private val actions = SettingActions({ settings }, { settings = it(settings) }, { dark -> if (dark) listOf("Rexile Dark", "Night Owl") else listOf("Rexile Light") }, { listOf("JetBrains Mono", "Iosevka Term") }).all.associateBy { it.name }
    private fun run(name: String, args: String? = null) {
        val a = actions.getValue("client.setting.$name")
        val o = args?.let(::json)
        assertNull(a.problem(o))
        a.run(o)
    }

    @Test fun settingsToggleAndSet() {
        run("terminal.resizing.smooth")
        assertTrue(settings.smoothResize)
        run("interface.appearance.tint")
        assertEquals(false, settings.tintWithTheme)
        run("interface.appearance.tint", """{"value":false}""")
        assertEquals(false, settings.tintWithTheme)
        run("interface.appearance.scheme", """{"value":"dark"}""")
        assertEquals(ColorSchemePref.Dark, settings.colorScheme)
        // The choice after the last is the first.
        run("interface.appearance.scheme")
        assertEquals(ColorSchemePref.Auto, settings.colorScheme)
        run("interface.tab_closing.last_tab", """{"value":"keep_session"}""")
        assertEquals(CloseLastTab.KeepSession, settings.closeLastTab)
        run("terminal.colors.bold_bright", """{"value":"light_themes"}""")
        assertEquals(BoldBrightPref.LightThemes, settings.boldBright)
    }

    @Test fun numbersStepClampAndReset() {
        run("terminal.typography.size", """{"value":100}""")
        assertEquals(28f, settings.fontSize)
        run("terminal.typography.size", """{"decrease":2}""")
        assertEquals(27f, settings.fontSize)
        run("terminal.typography.size", """{"reset":true}""")
        assertEquals(Settings().fontSize, settings.fontSize)
        assertThrows(Refusal::class.java) { actions.getValue("client.setting.terminal.typography.size").run(null) }
    }

    @Test fun shadersRememberTheLastOne() {
        run("terminal.cursor.shader", """{"value":"blaze_no_trail"}""")
        assertEquals(CursorTrail.BlazeNoTrail, settings.cursorTrail)
        run("terminal.cursor.shaders")
        assertEquals(CursorTrail.Off, settings.cursorTrail)
        run("terminal.cursor.shaders", """{"value":true}""")
        assertEquals(CursorTrail.BlazeNoTrail, settings.cursorTrail)
    }

    @Test fun autocorrectKeepsItsOldMeaningNextToLiteralInput() {
        run("keyboard.on_screen.autocorrect")
        assertEquals(TextInput.NoSuggestions, settings.textInput)
        run("keyboard.on_screen.autocorrect")
        assertEquals(TextInput.Autocorrect, settings.textInput)
        run("keyboard.on_screen.text_input", """{"value":"literal"}""")
        assertEquals(TextInput.Literal, settings.textInput)
        // It's off already, so a script that makes sure of that changes nothing.
        run("keyboard.on_screen.autocorrect", """{"value":false}""")
        assertEquals(TextInput.Literal, settings.textInput)
        run("keyboard.on_screen.autocorrect", """{"value":true}""")
        run("keyboard.on_screen.autocorrect", """{"value":false}""")
        assertEquals(TextInput.NoSuggestions, settings.textInput)
        run("keyboard.on_screen.text_input")
        assertEquals(TextInput.Literal, settings.textInput)
        assertEquals(listOf("autocorrect", "no_suggestions", "literal"), actions.getValue("client.setting.keyboard.on_screen.text_input").args.single().choices)
    }

    @Test fun savedAutocorrectReadsTheSameInOldAndNewVersions() {
        fun read(json: String) = RexJson.decodeFromString(Settings.serializer(), json)
        assertEquals(TextInput.Autocorrect, read("""{"defaults":3,"autocorrect":true}""").textInput)
        assertEquals(TextInput.NoSuggestions, read("""{"defaults":3,"autocorrect":false}""").textInput)
        // An older version only knows the switch it has always had, and takes literal input for off.
        for (t in TextInput.entries) {
            val saved = RexJson.encodeToString(Settings.serializer(), Settings().withTextInput(t))
            assertEquals(t, read(saved).textInput)
            assertEquals(t == TextInput.Autocorrect, RexJson.parseToJsonElement(saved).jsonObject.getValue("autocorrect").jsonPrimitive.boolean)
        }
    }

    @Test fun namesMatchLoosely() {
        run("themes.dark.palette", """{"value":"night"}""")
        assertEquals("Night Owl", settings.darkTheme)
        assertThrows(Refusal::class.java) { run("terminal.typography.font", """{"value":"Comic Sans"}""") }
    }

    @Test fun registersAllSettingActions() {
        val expectedActions = """
            interface.appearance.scheme interface.appearance.tint interface.tab_closing.last_tab interface.active_panes.active_border interface.active_panes.active_border_color
            interface.active_panes.active_border_opacity interface.active_panes.active_border_animation interface.splits_focus.autobalance interface.animation.style themes.light.palette
            themes.dark.palette terminal.typography.font terminal.typography.size terminal.typography.line_height terminal.colors.contrast terminal.colors.palette terminal.colors.bold_bright
            terminal.cursor.blink terminal.cursor.style terminal.cursor.force terminal.cursor.shaders terminal.cursor.shader terminal.scrolling.smooth terminal.resizing.smooth terminal.titles.prefer_generated terminal.following.focus terminal.following.tabs terminal.accessibility.speak_output
            developer.mode.enabled keyboard.on_screen.autocorrect keyboard.on_screen.text_input keyboard.on_screen.keep_open keyboard.on_screen.open_manually keyboard.on_screen.hide_after_send keyboard.on_screen.return_starts_line keyboard.hardware.key_repeat keyboard.hardware.repeat_delay
            keyboard.hardware.repeat_interval keyboard.hardware.repeat_letters keyboard.hardware.hide_key_bar keyboard.key_bar.symbols keyboard.key_bar.haptics keyboard.key_bar.hold_to_interrupt
        """.trim().split(Regex("\\s+")).map { "client.setting.$it" }
        assertEquals(expectedActions.toSet(), actions.keys)
        val shaders = actions.getValue("client.setting.terminal.cursor.shader").args.single().choices
        assertEquals(setOf("warp", "sweep", "comet", "blaze", "blaze_tapered", "blaze_no_trail", "rainbow", "gradient", "frozen"), shaders.toSet())
        assertEquals(listOf("accent", "red", "blue", "green", "yellow", "cyan", "magenta", "text"), actions.getValue("client.setting.interface.active_panes.active_border_color").args.single().choices)
    }

    @Test fun argumentsAreCheckedAndDescribed() {
        val a = Action("pane.resize", "Resize Pane", "Pane", args = listOf(Arg("direction", Arg.Type.Text, required = true, choices = listOf("left", "right")), Arg("amount", Arg.Type.Number))) {}
        assertNull(a.problem(json("""{"direction":"left","amount":2.5}""")))
        assertNotNull(a.problem(null))
        assertNotNull(a.problem(json("""{"direction":"in"}""")))
        assertNotNull(a.problem(json("""{"direction":"left","amount":"2"}""")))
        assertNotNull(a.problem(json("""{"direction":"left","bogus":1}""")))
        assertNotNull(a.problem(json("""{"direction":["left"]}""")))
        val s = a.schema()!!
        assertEquals("[\"direction\"]", s.arr("required").toString())
        assertEquals("number", s.obj("properties")!!.obj("amount")!!.str("type"))
        val none = Action("pane.zoom", "Zoom Pane", "Pane") {}
        assertNull(none.schema())
        assertNull(none.problem(json("{}")))
        assertNotNull(none.problem(json("""{"x":1}""")))
    }

    @Test fun linksOnlyDoWhatTheyMay() {
        assertEquals(LinkPolicy.Kind.Web, LinkPolicy.sort("https://example.com/a"))
        assertEquals(LinkPolicy.Kind.Web, LinkPolicy.sort("https://www.example.com/a?x=1", "https://example.com/a"))
        assertEquals(LinkPolicy.Kind.Disguised, LinkPolicy.sort("https://evil.example/login", "https://bank.example/login"))
        assertEquals(LinkPolicy.Kind.File("/home/me/a b+c.txt"), LinkPolicy.sort("file://studio/home/me/a%20b+c.txt"))
        assertEquals(LinkPolicy.Kind.File("/etc/hosts"), LinkPolicy.sort("file:///etc/hosts#L3"))
        assertEquals(LinkPolicy.Kind.Blocked, LinkPolicy.sort("file://studio"))
        assertEquals(LinkPolicy.Kind.App, LinkPolicy.sort("vscode://file/a"))
        assertEquals(LinkPolicy.Kind.Mail, LinkPolicy.sort("mailto:a@example.com"))
        for (bad in listOf("intent://x#Intent;end", "content://dev.rexile/x", "javascript:alert(1)", "JavaScript:alert(1)", "data:text/html,x", "nonsense", "rex://pair?a=1")) assertEquals(bad, LinkPolicy.Kind.Blocked, LinkPolicy.sort(bad))
        assertTrue(LinkPolicy.sort("rex://session?session=1&block=2") is LinkPolicy.Kind.Rex)
    }
}
