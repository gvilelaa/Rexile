package dev.rexile.ui

/** Opens the tour without adding another settings page to the stack. */
internal const val GUIDE = "guide"

/** A null [spot] opens the page itself. Otherwise it names the row to reveal on that page. */
internal class Found(val title: String, val page: String, val words: String = "", val spot: String? = title)

/** Secondary pages share their parent's selection in the two-pane layout. */
internal val under = mapOf(
    "shortcuts" to "keyboard", "keybar" to "keyboard", "groups" to "keyboard",
    "ssh" to "hosts", "diagnostics" to "developer",
)

private fun page(id: String, title: String, words: String = "") = Found(title, id, words, null)

internal val settingsPages = listOf(
    page("general", "General", "device phone"),
    page("hosts", "Remote Hosts", "servers computers connect add pair scan qr address tunnel proxy jump port forward"),
    page("ssh", "SSH Keys", "public private create copy authorized key keystore identity"),
    page("tailscale", "Tailscale", "vpn tailnet headscale sign in devices"),
    page("notifications", "Notifications", "alerts permissions"),
    page("terminal", "Terminal"),
    page("keyboard", "Keyboard", "typing input key bar"),
    page("keybar", "Key Bar Layout", "keybar keys esc ctrl reorder customize remove reset"),
    page("groups", "Shortcut Groups", "function control agents macros commands"),
    page("shortcuts", "Keyboard Shortcuts", "bindings keys hardware init.lua hotkeys rex.bind"),
    page("interface", "Interface", "appearance look layout"),
    page("themes", "Themes", "appearance colors ghostty iterm import palette editor"),
    page("developer", "Developer", "experimental"),
    page("diagnostics", "Diagnostics", "debug logs network connection status latency route reconnect troubleshoot"),
    page(GUIDE, "Setup Guide", "onboarding welcome tour help start tutorial"),
    page("about", "About", "version rexile superlogical"),
).associateBy { it.page }

/** Also used by the command palette for “Show in Settings”. Keep the visible labels as destinations. */
internal val index = listOf(
    Found("Label", "general", "device name client phone rename"),
    Found("Remote Control", "general", "automation cli rex do"),
    Found("App Icon", "general", "launcher home screen"),

    Found("Trusted servers", "ssh", "known hosts fingerprint forget"),
    Found("Import a private key", "ssh", "openssh passphrase pem"),
    Found("Preferred hostname", "tailscale", "device name"),
    Found("Control server", "tailscale", "headscale url"),
    Found("Send Logs to Tailscale", "tailscale", "upload privacy"),

    Found("Activity Notifications", "notifications", "alerts agents"),
    Found("Needs You", "notifications", "blocked question approval alerts waiting"),
    Found("Failed", "notifications", "error alerts"),
    Found("Finished", "notifications", "done alerts complete"),
    Found("Terminal Notifications", "notifications", "osc 9 777 messages"),
    Found("Keep Connected", "notifications", "background service battery disconnect"),
    Found("Hide the connection notice", "notifications", "persistent background service"),
    Found("Test alert", "notifications", "try sample permission allow", "Alerts on this device"),
    Found("Sounds and pop-ups", "notifications", "android channels vibration"),

    Found("Font", "terminal", "iosevka jetbrains geist typeface mono"),
    Found("Import a font", "terminal", "custom ttf otf"),
    Found("Font Size", "terminal", "text zoom larger smaller"),
    Found("Line Height", "terminal", "spacing"),
    Found("Improve Text Contrast", "terminal", "readable legibility"),
    Found("Force Theme Palette for Text", "terminal", "rgb ansi colors"),
    Found("Bold Text Uses Bright Colors", "terminal", "ansi"),
    Found("Cursor Style", "terminal", "block bar underline shape"),
    Found("Cursor Blink Speed", "terminal", "steady", "Blink Speed"),
    Found("Cursor Shader", "terminal", "trail effect warp sweep comet blaze rainbow gradient frozen"),
    Found("Cursor Thickness", "terminal", "width", "Thickness"),
    Found("Rounded Cursor", "terminal", "corners", "Rounded Corners"),
    Found("Smooth Cursor Movement", "terminal", "motion", "Smooth Movement"),
    Found("Force Cursor Style", "terminal", "override", "Force Style"),
    Found("Smooth Scrolling", "terminal", "pixels history"),
    Found("Smooth Terminal Resizing", "terminal", "reflow resize preview wrap"),
    Found("Pinch", "terminal", "zoom gesture two fingers tab overview"),
    Found("Fit Terminals to This Screen", "terminal", "resize size scale desktop"),
    Found("Follow the Computer’s Focus", "terminal", "watch view mirror observe pane active viewer"),
    Found("Follow Tabs and Sessions Too", "terminal", "focus computer watch mirror switch"),
    Found("Prefer Generated Titles", "terminal", "tab names program folder shell"),
    Found("Read New Output", "terminal", "talkback screen reader accessibility speak announce voice blind"),
    Found("Keep Screen On While Working", "terminal", "awake sleep display timeout lock dim battery agent"),
    Found("Screen Time Limit", "terminal", "awake sleep display timeout minutes", "Time Limit"),

    Found("On-screen keyboard", "keyboard", "virtual software typing"),
    Found("Hardware keyboard", "keyboard", "physical external bluetooth"),
    Found("Autocorrect", "keyboard", "spelling predictive typing literal raw suggestions"),
    Found("Incognito Keyboard", "keyboard", "private learning gboard privacy"),
    Found("Keep Keyboard Open", "keyboard", "composer reopen"),
    Found("Open Keyboard Manually", "keyboard", "tap"),
    Found("Hide Keyboard After Sending", "keyboard", "close dismiss enter return message prompt"),
    Found("Return Starts a New Line", "keyboard", "enter send submit message prompt multiline newline agent"),
    Found("Suggested Keys", "keyboard", "context smart program key bar"),
    Found("Use Symbols in Key Bar", "keyboard", "labels icons names", "Use Symbols"),
    Found("Characters", "keyboard", "symbols special"),
    Found("Joystick", "keyboard", "arrows navigation"),
    Found("Joystick Repeat Delay", "keyboard", "arrows", "Repeat Delay"),
    Found("Up and Down Interval", "keyboard", "joystick vertical arrows repeat"),
    Found("Left and Right Interval", "keyboard", "joystick horizontal arrows repeat"),
    Found("Key Bar Haptic Feedback", "keyboard", "vibration vibrate", "Haptic Feedback"),
    Found("Hold to Send Ctrl+C", "keyboard", "interrupt cancel stop long press prompt accidental escape key bar"),
    Found("Hide Key Bar with Hardware Keyboard", "keyboard", "bluetooth external physical room", "Hide Key Bar"),
    Found("Hardware Key Repeat", "keyboard", "bluetooth hold", "Key Repeat"),
    Found("Hardware Key Repeat Delay", "keyboard", "delay until repeat", "Delay Until Repeat"),
    Found("Hardware Key Repeat Interval", "keyboard", "speed", "Key Repeat Interval"),
    Found("Repeat Held Letters", "keyboard", "hardware hold accents"),
    Found("New group", "groups", "create add shortcut"),

    Found("Color Scheme", "interface", "dark light auto system mode appearance"),
    Found("Tint with Theme", "interface", "appearance"),
    Found("Closing Last Tab", "interface", "session keep empty"),
    Found("Panes on wide screens", "interface", "tablet split screen foldable layout side by side"),
    Found("Highlight Active Pane Edges", "interface", "border focus tablet"),
    Found("Active Pane Highlight Color", "interface", "border edge", "Highlight Color"),
    Found("Active Pane Highlight Opacity", "interface", "border edge transparency", "Highlight Opacity"),
    Found("Animate Active Pane Highlight", "interface", "border edge motion", "Animate Highlight"),
    Found("Autobalance Splits", "interface", "panes even equal"),
    Found("Animation Style", "interface", "motion panes snappy natural"),
    Found("Opening Animation", "interface", "splash startup"),
    Found("Match Program Backgrounds", "interface", "full screen"),
    Found("Match Rex on Your Computer", "themes", "sync follow mac theme"),

    Found("Developer Mode", "developer", "debug"),
    Found("Suggest Recent Screenshots", "developer", "composer attach experimental"),
    Found("Show Over the Screen", "developer", "network overlay"),
    Found("Copy debug info", "diagnostics", "report logs connection"),
    Found("Connection History", "diagnostics", "reconnections timeline events outages resume drops network background"),
    Found("Check for updates", "about", "upgrade new version latest release notes download apk github"),
    Found("Include Previews", "about", "update channel stable alpha beta release candidate rc"),
    Found("Copy version info", "about", "build android"),
    Found("Source code", "about", "github repository"),
    Found("Open source", "about", "licenses credits"),
)

internal fun Found.breadcrumb(): String = listOfNotNull(
    under[page]?.let { settingsPages.getValue(it).title },
    settingsPages.getValue(page).title.takeIf { spot != null },
).joinToString(" › ")

private val separators = Regex("[^\\p{L}\\p{N}]+")
private fun wordsOf(s: String) = s.lowercase().split(separators).filter { it.isNotEmpty() }

/** Aliases only match at word boundaries. A page name can qualify a setting in either order. */
private class SearchEntry(val item: Found) {
    val title = wordsOf(item.title)
    val aliases = wordsOf(item.words)
    val path = wordsOf(item.breadcrumb())

    fun score(query: List<String>): Int {
        if (title == query) return 10_000
        // A whole page, such as Themes, is a closer match for “theme” than a toggle mentioning it.
        if (query.size == 1 && title.size == 1 && title.first() == query.first() + "s") return 9_000
        var score = 0
        for (word in query) {
            score += when {
                word in title -> 120
                title.any { it.startsWith(word) } -> 90
                word in aliases -> 65
                aliases.any { it.startsWith(word) } -> 50
                word in path -> 30
                // Keep abbreviations such as "fnt" without matching across unrelated keywords.
                query.size == 1 && word.length >= 3 -> return fuzzy(word, item.title).coerceAtMost(1_450) / 50
                else -> return 0
            }
        }
        return score + (if (title.first() == query.first()) 12 else 0) + (if (item.spot == null) 4 else 0)
    }
}

private val entries by lazy { (settingsPages.values + index).map(::SearchEntry) }

internal fun searchSettings(text: String): List<Found> {
    val words = wordsOf(text).distinct()
    if (words.isEmpty()) return emptyList()
    val ranked = entries.mapNotNull { entry ->
        val score = entry.score(words)
        if (score > 0) entry.item to score else null
    }.sortedByDescending { it.second }
    // Fall back to fuzzy matches for abbreviations, without mixing them into literal results.
    return ranked.filter { it.second >= 30 || ranked.first().second <= 30 }.map { it.first }
}
