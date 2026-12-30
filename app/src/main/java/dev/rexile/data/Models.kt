package dev.rexile.data

import dev.rexile.core.ServerOs
import dev.rexile.core.ActivityState
import dev.rexile.core.RexJson
import dev.rexile.term.TermTheme
import dev.rexile.core.KeyInput
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class PortForward(val id: String = UUID.randomUUID().toString(), val localPort: Int, val remoteHost: String = "127.0.0.1", val remotePort: Int, val enabled: Boolean = true)

@Serializable
enum class ProxyKind { None, Socks5, Http }

@Serializable
data class SshOptions(
    /** Jump hosts in the order to pass through, each [user@]host[:port]. */
    val jumps: List<String> = emptyList(),
    val proxy: ProxyKind = ProxyKind.None,
    val proxyAddress: String = "",
    val proxyUser: String = "",
    /** Whether any key is offered. Versions that don't know [keys] go by this alone, and offer every key they have. */
    val useKey: Boolean = true,
    /** What to sign in with: [DEVICE_KEY] and the ids of [SshKey]s. Null in a host from before there was a choice. */
    val keys: List<String>? = null,
) {
    /** A host that never chose goes on with the two keys that every host used to offer. */
    val identities: List<String> get() = keys ?: if (useKey) listOf(DEVICE_KEY, FIRST_KEY) else emptyList()

    fun signingWith(ids: List<String>) = copy(keys = ids, useKey = ids.isNotEmpty())
    fun withKey(id: String, on: Boolean) = signingWith(if (on) (identities + id).distinct() else identities - id)
}

/** The key in Android Keystore, which no list has because it can't leave there. */
const val DEVICE_KEY = "device"

/** The imported key from when there was room for only one. It stays where it always was, so nothing has to be moved. */
const val FIRST_KEY = "imported"

/** What can be shown about an imported SSH key without opening it. The private half is with the other secrets. */
@Serializable
data class SshKey(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    /** The line for authorized_keys. Empty if this device has never been able to open the key. */
    val publicKey: String = "",
)

@Serializable
enum class HostIcon { Desktop, Laptop, Server, Cloud, Terminal }

@Serializable
data class Host(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** Tried in order. Each is a URL, an ssh:// address, or a bare host name. */
    val addresses: List<String>,
    val icon: HostIcon = HostIcon.Desktop,
    val enabled: Boolean = true,
    val ssh: SshOptions = SshOptions(),
    val startupCommand: String = "",
    val shell: String = "",
    val forwards: List<PortForward> = emptyList(),
    /** What the server said it runs on the last time, which counts while it's away. */
    val os: ServerOs? = null,
    /** Whether to start its Rex server without asking when an SSH login finds it stopped. Only while the app is open. */
    val startServer: Boolean = false,
)

@Serializable
enum class ColorSchemePref { Auto, Light, Dark }

@Serializable
enum class CursorPref { Block, Bar, Underline }

@Serializable
enum class BlinkPref(val periodMs: Long) { Off(0), Slow(900), Normal(600), Fast(350) }

@Serializable
enum class BoldBrightPref { Off, Always, LightThemes, DarkThemes }

@Serializable
enum class CursorTrail(val title: String) {
    Off("Off"), Warp("Warp"), Sweep("Sweep"), Comet("Comet"), Blaze("Blaze"), BlazeTapered("Blaze Tapered"), BlazeNoTrail("Blaze No Trail"),
    Rainbow("Rainbow"), Gradient("Gradient"), Frozen("Frozen"),
}

/** What marks the pane that has the keyboard, where several are on screen. */
@Serializable
enum class EdgeColor { Accent, Red, Blue, Green, Yellow, Cyan, Magenta, Text }

/** How that mark goes from one pane to the next. */
@Serializable
enum class EdgeMotion { Fade, Move, Off }

/** How panes move, open and close. */
@Serializable
enum class PaneMotion { Snappy, Natural, Off }

/** What two fingers do on a terminal. */
@Serializable
enum class PinchPref { TextSize, Overview }

/** What a terminal asks of Android's keyboard. Saved as two switches, which older versions can read. */
enum class TextInput(val title: String) { Autocorrect("On"), NoSuggestions("Off"), Literal("Literal") }

@Serializable
enum class CloseLastTab { CloseSession, KeepSession }

/** One key bar button, by [BarKeys] id. */
@Serializable
data class ShortcutGroup(val id: String = UUID.randomUUID().toString(), val name: String, val items: List<ShortcutItem>)

/** [send] is a key such as "ctrl+c" or "f5". With [text] true it's typed as it is. */
@Serializable
data class ShortcutItem(val label: String, val send: String, val text: Boolean = false, val enter: Boolean = false) {
    companion object {
        /**
         * Reads what someone wrote: a key, or several in a row such as "ctrl+x m". Text goes in quotes or starts with
         * a slash, and a return sign at its end presses Enter. A slash command always does. Null if it's neither.
         */
        fun parse(written: String, name: String = ""): ShortcutItem? {
            val v = written.trim()
            if (v.isEmpty()) return null
            val command = v.startsWith("/") && v.length > 1
            if (command || v.startsWith("\"") || v.startsWith("“")) {
                val body = v.removePrefix("“").removePrefix("\"").removeSuffix("⏎").removeSuffix("”").removeSuffix("\"")
                if (body.isEmpty()) return null
                return ShortcutItem(name.ifBlank { body }, body, text = true, enter = command || v.endsWith("⏎"))
            }
            val keys = v.split(Regex("\\s+"))
            if (keys.any { KeyInput.parse(it) == null }) return null
            return ShortcutItem(name.ifBlank { keys.joinToString(" ") }, keys.joinToString(" "))
        }
    }
}

const val EVERY_PROGRAM = "*"

@Serializable
data class Settings(
    // General
    val deviceLabel: String = "",
    val remoteControl: Boolean = false,
    val appIcon: String = "Fern",
    /** Whether the setup no longer opens by itself, because someone finished or skipped it. */
    val onboardingComplete: Boolean = false,
    /** Where the setup goes on after Android ended the app halfway. A name from SetupStep. */
    val setupStep: String = "",
    /** Whether someone has been through the whole setup, and not only connected. */
    val setupFinished: Boolean = false,
    /** How many of the tips for a first terminal have been read. */
    val tipsRead: Int = 0,
    val keepConnected: Boolean = false,
    // Notifications
    val notifyActivity: Boolean = true,
    val notifyBlocked: Boolean = true,
    val notifyError: Boolean = true,
    val notifyDone: Boolean = true,
    /** What programs send with OSC 9 or OSC 777. */
    val notifyTerminal: Boolean = true,
    // Interface
    val colorScheme: ColorSchemePref = ColorSchemePref.Auto,
    val tintWithTheme: Boolean = true,
    val closeLastTab: CloseLastTab = CloseLastTab.CloseSession,
    val matchProgramBackground: Boolean = true,
    val opening: Boolean = true,
    val activeEdge: Boolean = true,
    val activeEdgeColor: EdgeColor = EdgeColor.Accent,
    val activeEdgeOpacity: Float = 0.8f,
    val activeEdgeMotion: EdgeMotion = EdgeMotion.Fade,
    val autobalance: Boolean = false,
    val paneMotion: PaneMotion = PaneMotion.Natural,
    // Themes
    /** Use the colors that Rex has on a computer. */
    val followRex: Boolean = true,
    /** Whether Rex was last seen "light" or "dark", and on which computer. Empty until then. */
    val rexScheme: String = "",
    val rexFrom: String = "",
    val lightTheme: String = "Rexile Light",
    val darkTheme: String = "Rexile Dark",
    /** Themes that someone chose, newest first. */
    val recentThemes: List<String> = emptyList(),
    // Terminal
    val font: String = "JetBrains Mono",
    val fontSize: Float = 12f,
    val lineHeight: Int = 0,
    val improveContrast: Boolean = true,
    val forcePalette: Boolean = false,
    val boldBright: BoldBrightPref = BoldBrightPref.Off,
    val cursor: CursorPref = CursorPref.Block,
    val cursorBlink: BlinkPref = BlinkPref.Normal,
    val cursorThickness: Float = 1.5f,
    val cursorRounded: Boolean = false,
    val cursorSmooth: Boolean = true,
    val cursorForce: Boolean = false,
    val cursorTrail: CursorTrail = CursorTrail.Off,
    /** The trail to go back to when trails are turned on again. */
    val lastTrail: CursorTrail = CursorTrail.Warp,
    val smoothResize: Boolean = false,
    val smoothScroll: Boolean = true,
    val pinch: PinchPref = PinchPref.TextSize,
    val resizeOnOpen: Boolean = true,
    /** Go to the pane in focus on the computer, within the tab on screen. Terminals then keep the computer's size. */
    val followFocus: Boolean = false,
    /** Whether following may also change the tab and the session. */
    val followTabs: Boolean = false,
    val generatedTitles: Boolean = true,
    /** Keep the screen on while a program in view works, for at most [screenOnMinutes] since the last touch. */
    val keepScreenOn: Boolean = false,
    val screenOnMinutes: Int = 15,
    /** With a screen reader on, short output is read out once it pauses. */
    val speakOutput: Boolean = false,
    // Keyboard
    val autocorrect: Boolean = true,
    /** Counts while [autocorrect] is off. [textInput] reads both. */
    val literalInput: Boolean = false,
    val incognito: Boolean = false,
    val keepKeyboardOpen: Boolean = true,
    val manualKeyboard: Boolean = false,
    val hideKeyboardAfterSend: Boolean = false,
    /** Return on the screen starts a line in the agents that [dev.rexile.core.EnterRole.lineKey] knows. */
    val returnStartsLine: Boolean = false,
    /** Leaves the key bar out while a hardware keyboard is there and the one on the screen isn't. */
    val hideKeyBar: Boolean = false,
    val keyRepeat: Boolean = true,
    val keyRepeatDelay: Int = 400,
    val keyRepeatInterval: Int = 40,
    val repeatLetters: Boolean = true,
    val barKeys: List<String> = defaultBarKeys,
    /** Which round of new defaults someone's saved settings have been through. */
    val defaults: Int = 0,
    val shortcutGroups: List<ShortcutGroup> = defaultGroups,
    /** Keys that someone added to the suggested row, by program. [EVERY_PROGRAM] holds those that show in all. */
    val ownKeys: Map<String, List<ShortcutItem>> = emptyMap(),
    val characters: String = "~`|/\\-_=+*&^%$#@!?:;'\"<>()[]{}",
    val keySymbols: Boolean = true,
    val suggestedKeys: Boolean = true,
    val joystickDelay: Int = 300,
    val joystickVertical: Int = 90,
    val joystickHorizontal: Int = 50,
    val haptics: Boolean = true,
    /** Keys on the screen that send Ctrl+C have to be held where [dev.rexile.core.Interrupt.mayClear] says so. */
    val holdToInterrupt: Boolean = false,
    // Tailscale
    val tailscaleEnabled: Boolean = false,
    val tailscaleHostname: String = "",
    val tailscaleControlUrl: String = "",
    val tailscaleLogs: Boolean = false,
    // Developer
    val developerMode: Boolean = false,
    val networkOverlay: Boolean = false,
    val suggestScreenshots: Boolean = false,
    // About
    /** Whether the check for updates counts alphas, betas and release candidates. */
    val updatePreviews: Boolean = false,
    // Sessions list
    /** The list grouped by what agents are doing, instead of by session. */
    val activityView: Boolean = false,
    val collapsed: Set<String> = emptySet(),
    /** Newest first, scoped to the host. No terminal titles, paths or output are persisted. */
    val pinnedTabs: List<String> = emptyList(),
    /** Panes that keep their size while the keyboard is open, newest first, scoped to the host. */
    val steadyPanes: List<String> = emptyList(),
    val sidebar: Boolean = true,
    /** Actions run from the palette, newest first. */
    val recentActions: List<String> = emptyList(),
) {
    val textInput get() = if (autocorrect) TextInput.Autocorrect else if (literalInput) TextInput.Literal else TextInput.NoSuggestions

    fun withTextInput(t: TextInput) = copy(autocorrect = t == TextInput.Autocorrect, literalInput = t == TextInput.Literal)

    fun isPinned(hostId: String, tabId: String) = pinnedTabs.isNotEmpty() && "$hostId/$tabId" in pinnedTabs

    /** Keep pins through reconnects and undo. Bound old IDs left behind by tabs closed on other clients. */
    fun pin(hostId: String, tabId: String, on: Boolean): Settings {
        val id = "$hostId/$tabId"
        val rest = pinnedTabs.filterNot { it == id }
        return copy(pinnedTabs = if (on) (listOf(id) + rest).take(100) else rest)
    }

    fun isSteady(hostId: String, blockId: String) = steadyPanes.isNotEmpty() && "$hostId/$blockId" in steadyPanes

    /** Panes also close elsewhere, and undo brings them back, so old IDs only leave when there are too many. */
    fun steady(hostId: String, blockId: String, on: Boolean): Settings {
        val id = "$hostId/$blockId"
        val rest = steadyPanes.filterNot { it == id }
        return copy(steadyPanes = if (on) (listOf(id) + rest).take(200) else rest)
    }

    fun notifies(state: ActivityState) = notifyActivity && when (state) {
        ActivityState.Blocked -> notifyBlocked
        ActivityState.Error -> notifyError
        ActivityState.Done -> notifyDone
        else -> false
    }

    /** Chooses a theme for the light or the dark mode, whichever it's for, and stops following Rex. */
    fun withTheme(t: TermTheme) = (if (t.isDark) copy(darkTheme = t.name) else copy(lightTheme = t.name)).copy(followRex = false, recentThemes = (listOf(t.name) + (recentThemes - t.name)).take(12))

    fun withTrail(t: CursorTrail) = copy(cursorTrail = t, lastTrail = if (t == CursorTrail.Off) lastTrail else t)

    companion object {
        val defaultBarKeys = listOf("esc", "ctrl", "alt", "shift", "tab", "joystick", "paste", "shortcuts", "characters", "home", "end", "pgup", "pgdn")

        /** The key row before it followed Rex's. Someone who never changed it moves to the new one. */
        val firstBarKeys = listOf("esc", "tab", "ctrl", "alt", "joystick", "paste", "shortcuts", "characters", "home", "end", "pgup", "pgdn")

        val defaultGroups = listOf(
            ShortcutGroup(
                "control", "Control",
                listOf("ctrl+c", "ctrl+d", "ctrl+z", "ctrl+r", "ctrl+l", "ctrl+a", "ctrl+e", "ctrl+w", "ctrl+u", "ctrl+k", "ctrl+o", "ctrl+b")
                    .map { ShortcutItem("^" + it.last().uppercase(), it) },
            ),
            ShortcutGroup(
                "agents", "Agents",
                listOf(
                    ShortcutItem("Yes", "1", text = true),
                    ShortcutItem("Always", "2", text = true),
                    ShortcutItem("No", "escape"),
                    ShortcutItem("Mode", "shift+tab"),
                    ShortcutItem("New line", "alt+enter"),
                    ShortcutItem("/clear", "/clear", text = true, enter = true),
                    ShortcutItem("/compact", "/compact", text = true, enter = true),
                    ShortcutItem("continue", "continue", text = true, enter = true),
                ),
            ),
            ShortcutGroup("function", "Function", (1..12).map { ShortcutItem("F$it", "f$it") }),
        )
    }
}

fun encodeSettings(s: Settings): String = RexJson.encodeToString(Settings.serializer(), s)
fun decodeSettings(s: String): Settings = RexJson.decodeFromString(Settings.serializer(), s)
