package dev.rexile.ui

import dev.rexile.core.Binding
import dev.rexile.core.KeySpec
import dev.rexile.core.Keymap
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The keys that do something before anyone changes them. Rex on the Mac uses Command, which Android often
 * keeps for itself, so most have a second key with Ctrl and Shift, as in other terminals.
 */
object Shortcuts {
    private fun args(vararg p: Pair<String, Any>) = buildJsonObject { p.forEach { (k, v) -> if (v is Number) put(k, v) else put(k, v.toString()) } }

    private val defaults: List<Binding> = buildList {
        fun bind(action: String, vararg keys: String, args: JsonObject? = null) =
            keys.forEach { add(Binding(listOf(KeySpec.normalize(it) ?: error("Bad key $it")), action, args, source = "default")) }
        bind("client.palette.toggle", "ctrl+shift+p", "cmd+shift+p")
        bind("pane.go_to", "ctrl+shift+o", "cmd+p")
        bind("session.switch", "ctrl+shift+k", "cmd+k")
        bind("client.activity.next", "ctrl+shift+j", "cmd+j")
        bind("client.sidebar.activity.toggle", "ctrl+shift+.", "cmd+.")
        bind("client.sidebar.toggle", "ctrl+shift+/", "cmd+/")
        bind("client.settings", "ctrl+,", "cmd+,")
        bind("client.window.new", "ctrl+alt+n", "cmd+shift+n")
        bind("client.window.close", "ctrl+alt+shift+w", "cmd+shift+w")
        bind("session.new", "ctrl+shift+n", "cmd+n")
        bind("client.tab.new", "ctrl+shift+t", "cmd+t")
        bind("session.undo_close", "ctrl+alt+t", "cmd+shift+t")
        bind("pane.close", "ctrl+shift+w", "cmd+w")
        bind("client.tab.close", "ctrl+alt+w", "alt+cmd+w")
        bind("client.tab.next", "ctrl+tab", "cmd+shift+]")
        bind("client.tab.previous", "ctrl+shift+tab", "cmd+shift+[")
        for (i in 1..9) bind("client.tab.goto", "alt+$i", "cmd+$i", args = args("index" to if (i == 9) -1 else i))
        bind("client.tab.move.backward", "ctrl+shift+pageup")
        bind("client.tab.move.forward", "ctrl+shift+pagedown")
        bind("client.tab.overview", "ctrl+shift+space")
        bind("pane.split.right", "ctrl+shift+d", "cmd+d")
        bind("pane.split.down", "ctrl+shift+e", "cmd+shift+d")
        bind("pane.split.auto", "cmd+enter")
        bind("pane.zoom", "ctrl+shift+enter", "cmd+shift+enter")
        bind("pane.float", "ctrl+alt+enter", "alt+cmd+enter")
        bind("client.pane.arrange", "ctrl+shift+l")
        bind("pane.focus_next", "ctrl+shift+]", "cmd+]")
        bind("pane.focus_previous", "ctrl+shift+[", "cmd+[")
        for (d in listOf("left", "right", "up", "down")) {
            bind("pane.focus.$d", "ctrl+alt+$d", "alt+cmd+$d")
            bind("pane.move.$d", "alt+shift+cmd+$d")
            bind("pane.resize", "ctrl+alt+shift+$d", args = args("direction" to d))
        }
        bind("client.find.open", "ctrl+shift+f", "cmd+f")
        bind("client.find.next", "ctrl+shift+g", "cmd+g")
        bind("client.find.previous", "cmd+shift+g")
        bind("client.composer.open", "ctrl+shift+i", "cmd+shift+i")
        bind("pane.copy", "ctrl+shift+c", "cmd+c")
        bind("pane.paste", "ctrl+shift+v", "cmd+v")
        bind("pane.select_all", "ctrl+shift+a", "cmd+a")
        bind("client.prompt.previous", "ctrl+shift+up", "cmd+up")
        bind("client.prompt.next", "ctrl+shift+down", "cmd+down")
        bind("client.scroll.page_up", "shift+pageup", "cmd+pageup")
        bind("client.scroll.page_down", "shift+pagedown", "cmd+pagedown")
        bind("client.scroll.top", "shift+home", "cmd+home")
        bind("client.scroll.bottom", "shift+end", "cmd+end")
        bind("client.font.increase", "ctrl+=", "ctrl+shift+=", "cmd+=")
        bind("client.font.decrease", "ctrl+-", "cmd+-")
        bind("client.font.reset", "ctrl+0", "cmd+0")
    }

    /** Until a server has added its config file's bindings, these are all there are. */
    val keymap = Keymap(defaults)

    /** What client.keymap needs to know about this app. */
    fun offer(actions: List<Action>): JsonObject = buildJsonObject {
        putJsonArray("actions") {
            val modes = listOf("client.mode.enter" to "Enter Mode", "client.mode.exit" to "Exit Mode", "client.mode.exit_all" to "Exit All Modes")
            val entering = listOf(Arg("name", Arg.Type.Text, required = true, about = "The mode to enter."), Arg("once", Arg.Type.Flag, about = "true leaves the mode after one shortcut."))
            val all = modes.map { (n, t) -> Action(n, t, "App", args = if (n == "client.mode.enter") entering else emptyList()) {} } + actions
            all.filter { !it.name.startsWith("com.") }.forEach { a ->
                addJsonObject {
                    put("name", a.name)
                    put("kind", "client")
                    put("title", a.title.trimEnd('…'))
                    put("category", a.category)
                    if (a.keywords.isNotEmpty()) put("keywords", a.keywords)
                    a.schema()?.let { put("args", it) }
                    if (a.repeats) put("repeats", true)
                }
            }
        }
        putJsonArray("defaults") {
            addJsonObject {
                put("name", "default")
                putJsonArray("bindings") {
                    defaults.forEach { b ->
                        addJsonObject {
                            putJsonArray("keys") { b.keys.forEach { add(it) } }
                            put("action", b.action)
                            b.args?.let { put("args", it) }
                        }
                    }
                }
            }
        }
    }
}
