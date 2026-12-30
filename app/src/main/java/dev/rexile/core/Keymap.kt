package dev.rexile.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The system a server runs on, or the one whose keys Rexile shows and offers: see [keys]. */
enum class ServerOs {
    Mac, Windows, Linux;

    /** Whether people there type on a PC keyboard, with Ctrl and Alt and no Command. */
    val pc get() = this != Mac

    companion object {
        /**
         * Whose keys to show for [server], given the systems of every saved server. Windows always has PC keys and
         * a Mac has its own. Linux takes the Mac's when there's one, so the keys don't change from one to the other.
         * A null [server] is a screen with no server, or one that never said what it runs on.
         */
        fun keys(server: ServerOs?, saved: Collection<ServerOs>): ServerOs = when {
            server == Windows -> Windows
            server == Mac || Mac in saved -> Mac
            server == Linux || Linux in saved -> Linux
            Windows in saved -> Windows
            else -> Mac
        }

        /** Reads the platform of server.version, such as darwin_arm64. Anything else that isn't Windows is a Unix like Linux. */
        fun of(platform: String?): ServerOs? = when (platform?.substringBefore('_')) {
            null, "" -> null
            "darwin" -> Mac
            "windows" -> Windows
            else -> Linux
        }
    }
}

/** A key with its modifiers, written the way Rex's config file does: ctrl+shift+p, or ctrl+[KeyP] by position. */
object KeySpec {
    private val order = listOf("ctrl", "alt", "shift", "cmd")
    private val modifiers = mapOf(
        "ctrl" to "ctrl", "control" to "ctrl", "alt" to "alt", "opt" to "alt", "option" to "alt", "shift" to "shift",
        "cmd" to "cmd", "command" to "cmd", "super" to "cmd", "meta" to "cmd", "win" to "cmd",
    )
    private val names = mapOf(
        "arrow_left" to "left", "arrow_right" to "right", "arrow_up" to "up", "arrow_down" to "down", "page_up" to "pageup", "page_down" to "pagedown",
        "return" to "enter", "esc" to "escape", "del" to "delete", "pgup" to "pageup", "pgdn" to "pagedown", " " to "space",
    )
    private val codes = mapOf(
        "backquote" to "Backquote", "backslash" to "Backslash", "bracket_left" to "BracketLeft", "bracket_right" to "BracketRight", "comma" to "Comma",
        "equal" to "Equal", "minus" to "Minus", "period" to "Period", "quote" to "Quote", "semicolon" to "Semicolon", "slash" to "Slash", "space" to "Space",
        "arrow_left" to "ArrowLeft", "arrow_right" to "ArrowRight", "arrow_up" to "ArrowUp", "arrow_down" to "ArrowDown", "page_up" to "PageUp",
        "page_down" to "PageDown", "enter" to "Enter", "escape" to "Escape", "tab" to "Tab", "backspace" to "Backspace", "delete" to "Delete", "home" to "Home", "end" to "End",
    )

    /** One spelling for each key, whatever the order and names of its modifiers. Null if it isn't a key. */
    fun normalize(spec: String): String? {
        val t = spec.trim()
        if (t.isEmpty()) return null
        // A plus at the end is the plus key only after another one, as in ctrl++.
        val cut = if (t == "+" || t.endsWith("++")) t.length - 1 else t.lastIndexOf('+') + 1
        val mods = t.substring(0, cut).split('+').filter { it.isNotBlank() }.map { modifiers[it.trim().lowercase()] ?: return null }.toSet()
        val key = t.substring(cut)
        if (key.isEmpty()) return null
        val name = if (key.startsWith("[") && key.endsWith("]") && key.length > 2) key else key.lowercase().let { names[it] ?: it }
        return join(mods, name)
    }

    private fun join(mods: Set<String>, key: String) = (order.filter { it in mods } + key).joinToString("+")

    /** The spellings that match a press: by the character on the key, then by its place. */
    fun of(k: KeyInput): List<String> {
        val mods = setOfNotNull("ctrl".takeIf { k.ctrl }, "alt".takeIf { k.alt }, "shift".takeIf { k.shift }, "cmd".takeIf { k.meta })
        val typed = if (k.codepoint > 0x20) String(Character.toChars(k.codepoint)).lowercase() else null
        val name = typed ?: names[k.key] ?: k.key
        val code = when {
            k.key.startsWith("key_") -> "Key" + k.key.last().uppercase()
            k.key.startsWith("digit_") -> "Digit" + k.key.last()
            else -> codes[k.key]
        }
        return listOfNotNull(join(mods, name), code?.let { join(mods, "[$it]") })
    }

    private val shown = mapOf(
        "ctrl" to "Ctrl", "alt" to "Alt", "shift" to "Shift", "cmd" to "⌘", "left" to "←", "right" to "→", "up" to "↑", "down" to "↓", "enter" to "Enter", "escape" to "Esc",
        "space" to "Space", "tab" to "Tab", "pageup" to "PgUp", "pagedown" to "PgDn", "home" to "Home", "end" to "End", "backspace" to "⌫", "delete" to "Del",
    )

    /** The parts of a key for a person to read, such as Ctrl, Shift, P. */
    fun label(spec: String, os: ServerOs = ServerOs.Mac): List<String> {
        val cut = if (spec.endsWith("+")) spec.length - 1 else spec.lastIndexOf('+') + 1
        val key = spec.substring(cut).let { k -> if (k.startsWith("[")) k.trim('[', ']').removePrefix("Key").removePrefix("Digit") else shown[k] ?: k.uppercase() }
        val meta = when (os) {
            ServerOs.Mac -> "⌘"
            ServerOs.Windows -> "Win"
            ServerOs.Linux -> "Super"
        }
        return spec.substring(0, cut).split('+').filter { it.isNotEmpty() }.map { if (it == "cmd") meta else shown[it] ?: it } + key
    }

    private val said = mapOf("⌘" to "Command", "←" to "Left", "→" to "Right", "↑" to "Up", "↓" to "Down", "⌫" to "Backspace", "Esc" to "Escape", "PgUp" to "Page Up", "PgDn" to "Page Down", "Del" to "Delete")

    /** The same as [label] in words, such as Shift+Tab, because a screen reader skips most symbols. */
    fun spoken(spec: String, os: ServerOs = ServerOs.Mac): String = label(normalize(spec) ?: spec, os).joinToString("+") { said[it] ?: it }
}

data class Binding(val keys: List<String>, val action: String, val args: JsonObject? = null, val mode: String? = null, val source: String? = null)

data class KeyMode(val name: String, val exclusive: Boolean, val blocked: Set<List<String>>)

/** An action that the server offers, from its config file or one of its blocks. */
data class ServerAction(
    val name: String, val title: String?, val category: String?, val keywords: String, val fromConfig: Boolean,
    val description: String? = null,
    /** Whether holding its key runs it again. */
    val repeats: Boolean = false,
    /** The names of the arguments it can't run without. */
    val required: List<String> = emptyList(),
)

data class Keymap(
    /** In the order to try them. */
    val bindings: List<Binding>,
    val modes: Map<String, KeyMode> = emptyMap(),
    val actions: List<ServerAction> = emptyList(),
    val problems: List<String> = emptyList(),
    val hash: String = "",
    /** Where the server keeps the configuration file, whether or not there is one. */
    val path: String? = null,
) {
    /** Most keystrokes go straight to the terminal. Rule out non-shortcuts in constant time. */
    internal val shortcuts by lazy {
        bindings.filter { it.mode == null }.mapTo(HashSet()) { it.keys.first() }
    }

    /**
     * This keymap for a server that isn't a Mac: without this app's Command keys where it has another for the
     * same thing. Keys from the config file stay, and so does a Command key that's the only one.
     */
    private val withoutCommand: Keymap by lazy {
        fun command(b: Binding) = b.keys.any { "cmd+" in it }
        fun what(b: Binding) = Triple(b.mode, b.action, b.args)
        val other = bindings.filter { it.source == "default" && !command(it) }.mapTo(HashSet(), ::what)
        copy(bindings = bindings.filterNot { it.source == "default" && command(it) && what(it) in other })
    }

    /** The same object each time, so that a key sequence isn't cut short. */
    fun on(os: ServerOs): Keymap = if (os.pc) withoutCommand else this

    /**
     * The key to show next to each action's name. One that a person chose comes first, and then one without
     * Command, which few Android keyboards have.
     */
    val keyFor: Map<String, List<String>> by lazy {
        bindings.filter { it.mode == null && it.args.isNullOrEmpty() }.groupBy { it.action }.mapValues { (_, list) ->
            (list.firstOrNull { it.source != null && it.source != "default" } ?: list.firstOrNull { b -> b.keys.none { "cmd+" in it } } ?: list.first()).keys
        }
    }

    companion object {
        /** The action that a key bound to a Lua function has. The server runs the function when it gets the key. */
        const val FORWARD = "client.key.forward"

        fun parse(o: JsonObject): Keymap = Keymap(
            bindings = o.arr("bindings").objects().mapNotNull { b ->
                Binding(keys(b.arr("keys")) ?: return@mapNotNull null, b.str("action") ?: return@mapNotNull null, b.obj("args"), b.str("mode"), b.str("source"))
            },
            modes = o.arr("modes").objects().mapNotNull { m ->
                KeyMode(m.str("name") ?: return@mapNotNull null, m.bool("exclusive"), m.arr("blocked").filterIsInstance<JsonArray>().mapNotNull(::keys).toSet())
            }.associateBy { it.name },
            actions = o.arr("actions").objects().mapNotNull { a ->
                ServerAction(
                    a.str("name") ?: return@mapNotNull null, a.str("title"), a.str("category"), a.str("keywords").orEmpty(), a.str("kind") == "lua",
                    a.str("description"), a.bool("repeats"), a.obj("args")?.arr("required").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                )
            },
            problems = o.arr("diagnostics").objects().map { d -> listOfNotNull(d.str("source"), d.str("message")).joinToString(": ") },
            hash = o.obj("config")?.str("hash").orEmpty(),
            path = o.obj("config")?.str("path"),
        )

        private fun keys(a: JsonArray): List<String>? =
            a.map { KeySpec.normalize((it as? JsonPrimitive)?.contentOrNull.orEmpty()) ?: return null }.takeIf { it.isNotEmpty() }
    }
}

/**
 * Follows key presses through a keymap: single keys, sequences such as ctrl+b then c, and modes, which rebind
 * keys until someone leaves them.
 */
class KeyEngine(private val available: (Binding) -> Boolean, private val onChange: () -> Unit = {}) {
    sealed interface Outcome {
        /** Not a shortcut, so the program gets the key. */
        data object Pass : Outcome

        /** Part of a shortcut, or blocked. Nothing more happens. */
        data object Taken : Outcome
        data class Run(val binding: Binding) : Outcome {
            /** The keys before the last one, which a Lua function bound to a sequence needs to be found by. */
            val prefix: List<String> get() = binding.keys.dropLast(1)
        }
    }

    var map: Keymap = Keymap(emptyList())
        set(m) {
            field = m
            pending = emptyList()
            stack.removeAll { it.first !in m.modes && m.bindings.none { b -> b.mode == it.first } }
            onChange()
        }

    private val stack = ArrayList<Pair<String, Boolean>>()
    private var pending: List<List<String>> = emptyList()

    val mode: String? get() = stack.lastOrNull()?.first

    /** The keys pressed so far in a sequence that isn't over. */
    val waiting: List<String> get() = pending.map { it.first() }
    val idle get() = stack.isEmpty() && pending.isEmpty()

    fun press(k: KeyInput): Outcome {
        val now = KeySpec.of(k)
        if (idle && now.none { it in map.shortcuts }) return Outcome.Pass
        val typed = pending + listOf(now)
        val escape = "escape" in now
        for ((name, once) in stack.asReversed().toList()) {
            val hit = match(typed, name)
            if (hit != null) return settle(hit, typed, once)
            val m = map.modes[name]
            if (escape && pending.isEmpty()) {
                stack.removeAt(stack.indexOfLast { it.first == name })
                onChange()
                return Outcome.Taken
            }
            if (m != null && (m.exclusive || m.blocked.any { b -> fits(b, typed) && b.size == typed.size })) {
                clear()
                return Outcome.Taken
            }
        }
        val hit = match(typed, null)
        if (hit != null) return settle(hit, typed, false)
        // A sequence that leads nowhere ends here. Its keys were already taken, so this one goes too.
        if (pending.isNotEmpty()) {
            clear()
            return Outcome.Taken
        }
        return Outcome.Pass
    }

    private fun settle(b: Binding, typed: List<List<String>>, once: Boolean): Outcome {
        if (b.keys.size > typed.size) {
            pending = typed
            onChange()
            return Outcome.Taken
        }
        clear()
        when (b.action) {
            "client.mode.enter" -> {
                val name = b.args?.str("name") ?: return Outcome.Taken
                stack += name to b.args.bool("once")
            }
            "client.mode.exit" -> stack.removeLastOrNull()
            "client.mode.exit_all" -> stack.clear()
            else -> {
                if (once) stack.removeLastOrNull()
                onChange()
                return Outcome.Run(b)
            }
        }
        onChange()
        return Outcome.Taken
    }

    private fun match(typed: List<List<String>>, mode: String?): Binding? =
        map.bindings.firstOrNull { it.mode == mode && fits(it.keys, typed) && (it.action.startsWith("client.mode.") || it.action == Keymap.FORWARD || available(it)) }

    private fun fits(keys: List<String>, typed: List<List<String>>) = keys.size >= typed.size && typed.indices.all { keys[it] in typed[it] }

    private fun clear() {
        if (pending.isEmpty()) return
        pending = emptyList()
        onChange()
    }

    fun reset() {
        pending = emptyList()
        stack.clear()
        onChange()
    }
}
