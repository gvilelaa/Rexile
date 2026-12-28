package dev.rexile.data

import dev.rexile.core.RexJson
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
    val useKey: Boolean = true,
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
enum class CursorTrail { Off, Warp, Comet, Blaze }

@Serializable
enum class CloseLastTab { CloseSession, KeepSession }

/** One key bar button, by [BarKeys] id. */
@Serializable
data class ShortcutGroup(val id: String = UUID.randomUUID().toString(), val name: String, val items: List<ShortcutItem>)

/** [send] is a key such as "ctrl+c" or "f5". With [text] true it's typed as it is. */
@Serializable
data class ShortcutItem(val label: String, val send: String, val text: Boolean = false, val enter: Boolean = false)

@Serializable
data class Settings(
    // General
    val deviceLabel: String = "",
    val remoteControl: Boolean = false,
    val appIcon: String = "Fern",
    val keepConnected: Boolean = false,
    val notifyActivity: Boolean = true,
    // Interface
    val colorScheme: ColorSchemePref = ColorSchemePref.Auto,
    val tintWithTheme: Boolean = true,
    val closeLastTab: CloseLastTab = CloseLastTab.CloseSession,
    val matchProgramBackground: Boolean = true,
    // Themes
    val lightTheme: String = "Rexile Light",
    val darkTheme: String = "Rexile Dark",
    // Terminal
    val font: String = "JetBrains Mono",
    val fontSize: Float = 12f,
    val lineHeight: Int = 0,
    val improveContrast: Boolean = false,
    val forcePalette: Boolean = false,
    val boldBright: BoldBrightPref = BoldBrightPref.Off,
    val cursor: CursorPref = CursorPref.Block,
    val cursorBlink: BlinkPref = BlinkPref.Normal,
    val cursorThickness: Float = 1.5f,
    val cursorRounded: Boolean = false,
    val cursorSmooth: Boolean = true,
    val cursorForce: Boolean = false,
    val cursorTrail: CursorTrail = CursorTrail.Off,
    val smoothScroll: Boolean = true,
    val resizeOnOpen: Boolean = true,
    val generatedTitles: Boolean = true,
    // Keyboard
    val autocorrect: Boolean = false,
    val keepKeyboardOpen: Boolean = true,
    val manualKeyboard: Boolean = false,
    val keyRepeat: Boolean = true,
    val keyRepeatDelay: Int = 400,
    val keyRepeatInterval: Int = 40,
    val barKeys: List<String> = listOf("esc", "tab", "ctrl", "alt", "joystick", "paste", "shortcuts", "characters", "home", "end", "pgup", "pgdn"),
    val shortcutGroups: List<ShortcutGroup> = defaultGroups,
    val characters: String = "~`|/\\-_=+*&^%$#@!?:;'\"<>()[]{}",
    val useSymbols: Boolean = false,
    val joystickDelay: Int = 300,
    val joystickVertical: Int = 90,
    val joystickHorizontal: Int = 50,
    val haptics: Boolean = true,
    // Tailscale
    val tailscaleEnabled: Boolean = false,
    val tailscaleHostname: String = "",
    val tailscaleControlUrl: String = "",
    val tailscaleLogs: Boolean = false,
    // Developer
    val developerMode: Boolean = false,
    val networkOverlay: Boolean = false,
    // Sessions list
    val activityMode: Boolean = true,
    val collapsed: Set<String> = emptySet(),
) {
    companion object {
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
