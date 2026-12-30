package dev.rexile.ui

import dev.rexile.core.str
import dev.rexile.data.*
import kotlinx.serialization.json.*

/** One argument of an action, as key bindings, scripts and rex do pass it. */
data class Arg(val name: String, val type: Type, val required: Boolean = false, val choices: List<String> = emptyList(), val about: String = "") {
    enum class Type(val word: String) { Text("string"), Whole("integer"), Number("number"), Flag("boolean") }

    /** Null when [v] fits, or what's wrong with it. */
    fun problem(v: JsonPrimitive): String? = when {
        type == Type.Text && !v.isString -> "$name has to be text."
        type == Type.Whole && (v.isString || v.intOrNull == null) -> "$name has to be a whole number."
        type == Type.Number && (v.isString || v.doubleOrNull?.isFinite() != true) -> "$name has to be a number."
        type == Type.Flag && (v.isString || v.booleanOrNull == null) -> "$name has to be true or false."
        choices.isNotEmpty() && v.content !in choices -> "$name has to be one of ${choices.joinToString(", ")}."
        else -> null
    }
}

class Action(
    val name: String, val title: String, val category: String, val keywords: String = "",
    val enabled: () -> Boolean = { true },
    /** Hidden from the palette, because it needs arguments or repeats another action. */
    val hidden: Boolean = false,
    val args: List<Arg> = emptyList(),
    /** Whether holding its key runs it again. */
    val repeats: Boolean = false,
    /** What a setting is now, for the palette. */
    val now: (() -> String)? = null,
    val run: (JsonObject?) -> Unit,
) {
    /** The arguments as JSON Schema, which is how the server lists and checks them. */
    fun schema(): JsonObject? = if (args.isEmpty()) null else buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            args.forEach { a ->
                putJsonObject(a.name) {
                    put("type", a.type.word)
                    if (a.about.isNotEmpty()) put("description", a.about)
                    if (a.choices.isNotEmpty()) putJsonArray("enum") { a.choices.forEach { add(it) } }
                }
            }
        }
        val needed = args.filter { it.required }
        if (needed.isNotEmpty()) putJsonArray("required") { needed.forEach { add(it.name) } }
        put("additionalProperties", false)
    }

    /** What's wrong with the arguments of a request, in words for the person who made it. */
    fun problem(o: JsonObject?): String? {
        val given = o.orEmpty()
        given.keys.firstOrNull { k -> args.none { it.name == k } }?.let { k ->
            return if (args.isEmpty()) "$name takes no arguments." else "$name has no argument named $k. It takes ${args.joinToString(", ") { it.name }}."
        }
        for (a in args) {
            val v = given[a.name]
            if (v == null || v is kotlinx.serialization.json.JsonNull) {
                if (a.required) return "$name needs ${a.name}."
                continue
            }
            (v as? JsonPrimitive ?: return "${a.name} has to be a single value.").let(a::problem)?.let { return it }
        }
        return null
    }
}

/** Why an action that was asked for didn't happen, in words for whoever asked. */
class Refusal(message: String) : Exception(message)

/** Every setting that Rex's own apps offer as an action, under the same names. */
internal class SettingActions(private val get: () -> Settings, private val set: ((Settings) -> Settings) -> Unit, private val themes: (dark: Boolean) -> List<String>, private val fonts: () -> List<String>) {
    private val list = ArrayList<Action>()

    private fun toggle(name: String, title: String, words: String, read: (Settings) -> Boolean, write: (Settings, Boolean) -> Settings) {
        list += Action(
            "client.setting.$name", title, "Settings", words, args = listOf(Arg("value", Arg.Type.Flag, about = "true turns the setting on and false turns it off. Omit to toggle.")),
            now = { if (read(get())) "On" else "Off" },
        ) { a -> set { s -> write(s, (a?.get("value") as? JsonPrimitive)?.booleanOrNull ?: !read(s)) } }
    }

    private fun <T> choice(name: String, title: String, words: String, values: List<Pair<String, T>>, read: (Settings) -> T, write: (Settings, T) -> Settings) {
        fun label(s: String) = s.split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        list += Action(
            "client.setting.$name", title, "Settings", words, args = listOf(Arg("value", Arg.Type.Text, choices = values.map { it.first }, about = "The choice to select. Omit to move to the next choice.")),
            now = { values.firstOrNull { it.second == read(get()) }?.let { label(it.first) }.orEmpty() },
        ) { a ->
            val asked = a?.str("value")
            set { s ->
                val next = if (asked != null) values.first { it.first == asked } else values[(values.indexOfFirst { it.second == read(s) } + 1) % values.size]
                write(s, next.second)
            }
        }
    }

    private fun number(name: String, title: String, words: String, range: ClosedFloatingPointRange<Float>, step: Float, read: (Settings) -> Float, write: (Settings, Float) -> Settings) {
        list += Action(
            "client.setting.$name", title, "Settings", words, hidden = true,
            args = listOf(
                Arg("decrease", Arg.Type.Whole, about = "How many steps to lower the number by."), Arg("increase", Arg.Type.Whole, about = "How many steps to raise the number by."),
                Arg("reset", Arg.Type.Flag, about = "true restores the setting’s default."), Arg("value", Arg.Type.Number, about = "The number to set. One outside the range moves to the nearest end of it."),
            ),
        ) { a ->
            fun of(k: String) = (a?.get(k) as? JsonPrimitive)?.doubleOrNull?.toFloat()
            val reset = (a?.get("reset") as? JsonPrimitive)?.booleanOrNull == true
            if (!reset && of("value") == null && of("increase") == null && of("decrease") == null) throw Refusal("Give at least one of value, increase, decrease and reset.")
            set { s ->
                val base = if (reset) read(Settings()) else of("value") ?: read(s)
                write(s, (base + step * ((of("increase") ?: 0f) - (of("decrease") ?: 0f))).coerceIn(range))
            }
        }
    }

    private fun text(name: String, title: String, words: String, options: () -> List<String>, write: (Settings, String) -> Settings) {
        list += Action("client.setting.$name", title, "Settings", words, hidden = true, args = listOf(Arg("value", Arg.Type.Text, required = true, about = "The name to select."))) { a ->
            val asked = a?.str("value").orEmpty()
            val hit = options().let { all -> all.firstOrNull { it.equals(asked, ignoreCase = true) } ?: all.map { it to fuzzy(asked, it) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first }
                ?: throw Refusal("There’s nothing named $asked here.")
            set { write(it, hit) }
        }
    }

    private inline fun <reified T : Enum<T>> named() = enumValues<T>().map { v -> v.name.replace(Regex("(?<=[a-z])(?=[A-Z])"), "_").lowercase() to v }

    val all: List<Action> by lazy {
        choice("interface.appearance.scheme", "Color Scheme", "appearance light dark auto", named<ColorSchemePref>(), { it.colorScheme }) { s, v -> s.copy(colorScheme = v) }
        toggle("interface.appearance.tint", "Tint with Theme", "colors neutral", { it.tintWithTheme }) { s, v -> s.copy(tintWithTheme = v) }
        choice("interface.tab_closing.last_tab", "Closing Last Tab", "session keep empty", named<CloseLastTab>(), { it.closeLastTab }) { s, v -> s.copy(closeLastTab = v) }
        toggle("interface.active_panes.active_border", "Highlight Active Pane Edges", "border focus", { it.activeEdge }) { s, v -> s.copy(activeEdge = v) }
        choice("interface.active_panes.active_border_color", "Active Pane Highlight Color", "border edges", named<EdgeColor>(), { it.activeEdgeColor }) { s, v -> s.copy(activeEdgeColor = v) }
        number("interface.active_panes.active_border_opacity", "Active Pane Highlight Opacity", "border edges", 0.1f..1f, 0.1f, { it.activeEdgeOpacity }) { s, v -> s.copy(activeEdgeOpacity = v) }
        choice("interface.active_panes.active_border_animation", "Animate Active Pane Highlight", "border edges fade move", named<EdgeMotion>(), { it.activeEdgeMotion }) { s, v -> s.copy(activeEdgeMotion = v) }
        toggle("interface.splits_focus.autobalance", "Autobalance Splits", "even panes resize", { it.autobalance }) { s, v -> s.copy(autobalance = v) }
        choice("interface.animation.style", "Animation Style", "motion panes snappy natural", named<PaneMotion>(), { it.paneMotion }) { s, v -> s.copy(paneMotion = v) }
        text("themes.light.palette", "Light Theme", "colors", { themes(false) }) { s, v -> s.copy(lightTheme = v, followRex = false) }
        text("themes.dark.palette", "Dark Theme", "colors", { themes(true) }) { s, v -> s.copy(darkTheme = v, followRex = false) }
        text("terminal.typography.font", "Terminal Font", "typeface", fonts) { s, v -> s.copy(font = v) }
        number("terminal.typography.size", "Terminal Font Size", "text", 6f..28f, 0.5f, { it.fontSize }) { s, v -> s.copy(fontSize = v) }
        number("terminal.typography.line_height", "Line Height", "spacing", -15f..50f, 5f, { it.lineHeight.toFloat() }) { s, v -> s.copy(lineHeight = v.toInt()) }
        toggle("terminal.colors.contrast", "Improve Text Contrast", "legibility", { it.improveContrast }) { s, v -> s.copy(improveContrast = v) }
        toggle("terminal.colors.palette", "Force Theme Palette for Text", "rgb ansi colors", { it.forcePalette }) { s, v -> s.copy(forcePalette = v) }
        choice("terminal.colors.bold_bright", "Bold Text Uses Bright Colors", "ansi", named<BoldBrightPref>(), { it.boldBright }) { s, v -> s.copy(boldBright = v) }
        choice("terminal.cursor.blink", "Cursor Blink Speed", "steady", named<BlinkPref>(), { it.cursorBlink }) { s, v -> s.copy(cursorBlink = v) }
        choice("terminal.cursor.style", "Cursor Style", "block bar underline", named<CursorPref>(), { it.cursor }) { s, v -> s.copy(cursor = v) }
        toggle("terminal.cursor.force", "Force Cursor Style", "shape override", { it.cursorForce }) { s, v -> s.copy(cursorForce = v) }
        toggle("terminal.cursor.shaders", "Cursor Shaders", "trail effect", { it.cursorTrail != CursorTrail.Off }) { s, v -> s.withTrail(if (v) s.lastTrail else CursorTrail.Off) }
        choice("terminal.cursor.shader", "Cursor Shader", "trail warp comet blaze rainbow", named<CursorTrail>().filter { it.second != CursorTrail.Off }, { if (it.cursorTrail == CursorTrail.Off) it.lastTrail else it.cursorTrail }) { s, v -> s.withTrail(v) }
        toggle("terminal.resizing.smooth", "Smooth Terminal Resizing", "resize reflow preview", { it.smoothResize }) { s, v -> s.copy(smoothResize = v) }
        toggle("terminal.scrolling.smooth", "Smooth Scrolling", "pixel history", { it.smoothScroll }) { s, v -> s.copy(smoothScroll = v) }
        toggle("terminal.following.focus", "Follow the Computer’s Focus", "watch mirror pane viewer", { it.followFocus }) { s, v -> s.copy(followFocus = v) }
        toggle("terminal.following.tabs", "Follow Tabs and Sessions Too", "watch mirror computer focus", { it.followTabs }) { s, v -> s.copy(followTabs = v) }
        toggle("terminal.titles.prefer_generated", "Prefer Generated Titles", "tab names program", { it.generatedTitles }) { s, v -> s.copy(generatedTitles = v) }
        toggle("terminal.accessibility.speak_output", "Read New Output", "talkback screen reader accessibility speak announce", { it.speakOutput }) { s, v -> s.copy(speakOutput = v) }
        toggle("developer.mode.enabled", "Developer Mode", "debug", { it.developerMode }) { s, v -> s.copy(developerMode = v) }
        toggle("keyboard.on_screen.autocorrect", "Autocorrect", "keyboard predict", { it.autocorrect }) { s, v -> if (v == s.autocorrect) s else s.withTextInput(if (v) TextInput.Autocorrect else TextInput.NoSuggestions) }
        choice("keyboard.on_screen.text_input", "Keyboard Text Input", "autocorrect literal raw suggestions predict", named<TextInput>(), { it.textInput }) { s, v -> s.withTextInput(v) }
        toggle("keyboard.on_screen.keep_open", "Keep Keyboard Open", "reopen", { it.keepKeyboardOpen }) { s, v -> s.copy(keepKeyboardOpen = v) }
        toggle("keyboard.on_screen.open_manually", "Open Keyboard Manually", "tap", { it.manualKeyboard }) { s, v -> s.copy(manualKeyboard = v) }
        toggle("keyboard.on_screen.hide_after_send", "Hide Keyboard After Sending", "close enter return", { it.hideKeyboardAfterSend }) { s, v -> s.copy(hideKeyboardAfterSend = v) }
        toggle("keyboard.on_screen.return_starts_line", "Return Starts a New Line", "enter send message newline agent", { it.returnStartsLine }) { s, v -> s.copy(returnStartsLine = v) }
        toggle("keyboard.hardware.hide_key_bar", "Hide Key Bar with Hardware Keyboard", "bluetooth external room", { it.hideKeyBar }) { s, v -> s.copy(hideKeyBar = v) }
        toggle("keyboard.hardware.key_repeat", "Hardware Key Repeat", "hold bluetooth", { it.keyRepeat }) { s, v -> s.copy(keyRepeat = v) }
        number("keyboard.hardware.repeat_delay", "Hardware Key Repeat Delay", "hold milliseconds", 150f..1000f, 50f, { it.keyRepeatDelay.toFloat() }) { s, v -> s.copy(keyRepeatDelay = v.toInt()) }
        number("keyboard.hardware.repeat_interval", "Hardware Key Repeat Interval", "hold milliseconds", 15f..200f, 5f, { it.keyRepeatInterval.toFloat() }) { s, v -> s.copy(keyRepeatInterval = v.toInt()) }
        toggle("keyboard.hardware.repeat_letters", "Repeat Held Letters", "hold hardware", { it.repeatLetters }) { s, v -> s.copy(repeatLetters = v) }
        toggle("keyboard.key_bar.symbols", "Use Symbols in Key Bar", "icons names", { it.keySymbols }) { s, v -> s.copy(keySymbols = v) }
        toggle("keyboard.key_bar.haptics", "Key Bar Haptic Feedback", "vibration", { it.haptics }) { s, v -> s.copy(haptics = v) }
        toggle("keyboard.key_bar.hold_to_interrupt", "Hold to Send Ctrl+C", "interrupt long press prompt accidental", { it.holdToInterrupt }) { s, v -> s.copy(holdToInterrupt = v) }
        list
    }
}
