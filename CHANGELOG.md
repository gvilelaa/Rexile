# Changelog

What each release of Rexile changes for the person using it. The numbers follow the table in the [README](README.md#versions). APKs and checksums are on each release’s page. [Releasing](docs/releasing.md) has the alpha, beta and release candidate channels.

All releases were cut again from the history on 2026-12-29, pre-releases included. Until then, what is now 0.6.1, 0.7.0 and 0.8.0 had been published as a single 0.6.1.

## [Unreleased]

## [0.8.0] - 2026-12-29

**Motion on every screen.** Screens, lists and controls move together.

### ✨ What’s new

- **Motion.** A program’s tile flies between its row and the header of its terminal, a new theme opens from under your finger, and the back gesture shows the screen below. Switches, keys and other controls respond to touch. Animations stop with **Remove animations** and in Battery Saver.
- **Sessions list.** A tab slides from its session to the group it belongs in when the view, a filter or its status changes.
- **Your phone’s name on the tailnet.** The built-in Tailscale now names the phone after its name in Android’s settings instead of its model code.

### ⚡ Faster and steadier

- Coming back to the sessions list is quicker, and screen changes are shorter.

### 🔧 Fixes

- Terminals of a session that was closed and restored show up again.
- The **Opening…** notice no longer flashes each time a terminal opens.
- Tailscale settings show the real default hostname.

### 📲 Installing

Updates earlier versions in place. If you left **Preferred hostname** empty, the phone’s name on your tailnet changes the next time Tailscale starts.

### 🧪 Pre-releases

- [0.8.0-rc.1]: Tailscale settings show the real default hostname.
- [0.8.0-beta.1]: Tabs slide to their group in the sessions list, which stays ready under other screens. Restored sessions show their terminals again. The phone is named on the tailnet after its device name.
- [0.8.0-alpha.1]: One motion system for every screen.

## [0.7.0] - 2026-12-28

**Keys that fit what’s running.** The suggested row now follows the program on screen and the computer it runs on.

### ✨ What’s new

- **Every coding agent has its own row**, which changes while it works or waits for an answer. Shells, git tools, editors, multiplexers, monitors, databases, REPLs and dev servers get rows too.
- **Model and effort keys** are suggested for each agent. Agents with no key for a picker get the command typed, with Return left to you.
- **The most used keys come first**, and dangerous toggles go last.
- **Your own keys.** Tap **+** at the end of the row to add a key, keys in a row such as `ctrl+x m`, or quoted text, for the program on screen or for all.
- **Shortcut keys follow each server:** PC keys for Windows, including PowerShell’s, and Mac keys for macOS.

### 🔧 Fixes

- Kiro, Vibe, Mastra Code and Poolside are recognized.
- lazygit, zellij and screen no longer get the keys of git and tmux.

### 📲 Installing

Updates earlier versions in place.

### 🧪 Pre-releases

- [0.7.0-beta.1]: Your own keys in the suggested row. The app is the same as in 0.7.0.
- [0.7.0-alpha.2]: A row of suggested keys for each agent and command-line program, the most used first. Model and effort keys for each agent.
- [0.7.0-alpha.1]: Shortcut keys that follow each server, including PowerShell’s on Windows.

## [0.6.1] - 2026-12-28

**Alerts and tab names.** Fixes for alerts, tab names and the app’s wording.

### 🔧 Fixes

- Alerts arrive for panes that are off screen while the app is open.
- Agent titles show even with generated titles preferred, the terminal header shows the tab’s name, and an idle shell is named after its folder.
- Plurals, setting names and error messages are corrected.

### 📲 Installing

Updates earlier versions in place.

## [0.6.0] - 2026-12-28

**Windows, files, themes and setup.** Open a second window to keep a shell in sight while you browse files. When you switch to another app, Rexile pauses terminal output and can still let you know when an agent needs you.

### ✨ What’s new

- **Windows and panes.** Pick **New Window** in the command palette or **Move tab to new window** in a tab menu. Each window remembers its own drafts, and closing it leaves your shells running. The activity view gives each agent its own row, and **Pane details** shows the working directory, terminal size, child programs and available resume records.
- **Files.** Choose **Browse files** in the terminal menu to search a directory, reveal hidden files, insert a path at the prompt or save a whole folder to Downloads as a tar archive. You can also drag a file from another Android app onto a shell. With Rex 1.1.0-preview.4, open local files and folders in a split and use **Block shortcuts** for the current view. Browsing and downloading from a shell also work with Rex 1.0.1.
- **Notifications.** Alerts show the program’s icon and follow the main agent. When Claude Code or Codex finishes, the alert can include its last reply. Settings has a switch for each kind, and a test alert.
- **Setup guide.** It walks you through connecting, choosing alerts and styling the terminal. Scan a Rex pairing code to connect directly, or type an SSH login like `you@host`. Replay it from Settings.
- **Themes.** Match Rex on your computer or pick from 824 bundled themes.
- **Smooth Terminal Resizing** previews how shell text will wrap as the keyboard opens.
- **SSH keys** in Android Keystore can be P-384 as well as P-256.
- The mascot blinks and looks at things, and the app opens with a shorter wave of color.

### ⚡ Faster and steadier

- In a five-run emulator benchmark with 21,120 matches, the median time to find and scroll 40 lines fell from 4.38 seconds to 23 milliseconds. This measures the terminal engine on a dense search.
- Off screen, terminal streams and previews pause immediately. Return shortly afterward and Rexile usually fetches just the missing output. Connection checks pause when Android reports no network.

### 🔧 Fixes

- Subagents no longer withdraw their agent’s alert or send one for it.
- An agent’s alert stays when it also sends a message.
- Terminal contrast, app colors, Android’s bars and large labels adapt better to every theme.

### 📲 Installing

Updates earlier versions in place.

### 🧪 Pre-releases

- [0.6.0-rc.1]: The performance work joins in: faster Find, batched host updates and less work while hidden.
- [0.6.0-beta.1]: The setup guide, a livelier mascot and a shorter opening. Alerts with the program’s own icon, sorted settings and a test alert. Android windows, file browsing, preview blocks and pane details.
- [0.6.0-alpha.1]: Notifications like those of Rex on the Mac, with the last reply when an agent finishes. Themes that follow Rex on your computer, and 824 bundled themes.

## [0.5.3] - 2026-12-28

**Clearer Tailscale errors.** Rexile now says why the built-in Tailscale couldn’t reach a server.

### 🔧 Fixes

- **Access rules.** The built-in Tailscale joins your tailnet as a device of its own, apart from the Tailscale app. If your tailnet’s access rules don’t let it in, the error now says so, with the device’s name, its address and the port to allow. **Access rules** opens the page to change them. Tailnets with Tailscale’s default rules don’t need this.
- A server that blocks incoming connections in its own Tailscale settings and one that doesn’t answer now have messages of their own.

### 📲 Installing

Updates earlier versions in place.

## [0.5.2] - 2026-12-28

**Faster and steadier.** The same Rexile, faster and steadier, above all on bad networks and in the background.

### ⚡ Faster and steadier

- **Connection.** Opening a terminal and coming back from a drop take fewer trips to the server. On a test network with 300 ms of delay, a terminal opened in 2.0 s instead of 5.1 s, and a dropped connection was back in 1.7 s instead of 4.9 s.
- Rexile follows changes of network, notices a connection that went silent within about half a minute, and picks a terminal up where it was if you return within about a minute. What you type during an outage of a few seconds is sent afterwards.
- An unreachable host still shows as offline, but Rexile keeps trying, further and further apart, instead of waiting for you.
- Terminal output over SSH is compressed.
- **Background.** With **Keep Connected** on, only what needs you does any work. While the phone sleeps, Rexile checks the connection about every 15 minutes.
- **Screen.** Heavy output no longer holds up drawing. High frame rates are saved for motion, and a terminal left alone draws nothing. The cursor stops blinking 20 seconds after the last key.

### 📲 Installing

Updates earlier versions in place.

## [0.5.1] - 2026-12-28

**A release key of its own.** The app is the same as 0.5.0, now signed with its own release key.

### 📲 Installing

It updates earlier versions in place and keeps their data. After that, Android refuses APKs from 0.5.0 and before.

## [0.5.0] - 2026-12-28

**Actions and settings.** Configure keyboard shortcuts and run actions from the command palette.

### ✨ What’s new

- **Remote Control.** With it on, `rex actions` lists every action with its arguments.
- **In the terminal:** inline images and animations, selection with a mouse or trackpad, pasted pictures that upload themselves, progress reports and Rex’s nine cursor shaders.
- **Scripts and logins.** Lua functions in `init.lua` work from the phone’s keys, and `rex.ui` prompts show their icons. SSH hosts can ask for a code or send a link to approve the login.
- **Careful links.** Rexile asks before it opens a link whose text names another site.
- **Undo** brings back closes one after another, sessions included.
- **Sessions.** Mark tabs unread, confirm before closing a session, and add hosts that a server suggests. The app returns to the last terminal after a restart.
- An alert goes away once it’s answered on another device.
- Program icons follow the Superlogical catalog, and terminal colors come from the first enabled Rex host.

### 🔧 Fixes

- Panes no longer freeze or shrink after a split on tablets.
- No more crash when a tab closes under the pane map.
- History under the composer can be reached.
- Highlights no longer spread while scrolling.
- Keyboard corrections apply, and lowercase commands stay lowercase.
- The phone takes its terminal size back after another client opens it.
- Closing a tab opens the one next to it.
- Offline hosts are retried twice, then wait for you.

### 📲 Installing

Signed with a debug key, like every release up to 0.5.0. 0.5.1 and later update it in place and keep its data.

### 🧪 Pre-releases

- [0.5.0-rc.1]: The documentation catches up with the new features. The app is the same as in beta.1.
- [0.5.0-beta.1]: Configurable actions and key bindings, Lua functions and `rex.ui` prompts. Undo, progress reports, careful links and SSH logins that ask for a code or an approval. Inline images, mouse and trackpad selection, pasted pictures and cursor shaders. Fixes for panes after a split, the pane map and history under the composer.
- [0.5.0-alpha.1]: Program icons that follow the Superlogical catalog. Terminal colors from the first enabled Rex host. Fixes for scrolling highlights, automatic retries, the phone’s terminal size and keyboard corrections.

## [0.4.0] - 2026-12-28

**Agent alerts from the start.** Set up agent alerts while you’re getting started, with less work in the background.

### ✨ What’s new

- **Setup.** Set up agent alerts and background connectivity during onboarding, or revisit them in General settings. You can skip it, and go on if Android refuses the permission.

### ⚡ Faster and steadier

- Terminal streams pause off screen while **Keep Connected** listens for agent events. Rexile checks for missed status changes when reconnecting.
- Queued terminal data is limited, rendering repeats less and idle screens aren’t polled.
- Connection failures that repeat are retried further apart.

### 📲 Installing

Signed with a debug key, like every release up to 0.5.0. 0.5.1 and later update it in place and keep its data.

### 🧪 Pre-releases

- [0.4.0-rc.1]: Setup for agent alerts and background connectivity. Hidden terminals pause while agent alerts stay live, and queued data is limited.

## [0.3.0] - 2026-12-28

**Touch controls and navigation.** A floating composer, new gestures for tabs and agents, and a dinosaur.

### ✨ What’s new

- **Composer.** It floats over the terminal, stays open after sending and folds to one line, without resizing the program.
- **Add to message** with recent photos, the camera, the photo library and files.
- **Agents at a glance.** The eye groups them into waiting, working and done.
- **New tabs by dragging.** The **+** opens a menu, and can be dragged onto a session for a new tab there.
- **Keys and panes.** The key bar has three groups with symbols, the tab overview is black, and a map of the split shows while you swipe.
- **Find, key bindings and pane layout.** Search the terminal’s history, use your `rex.bind` keys, and arrange a tab’s panes.
- **Mascot.** The Rexile dinosaur is in the app and on its icons.

### 🔧 Fixes

- Autocorrect works on Gboard again, and no row of numbers is pinned over the letters.
- Password prompts, as the server reports them, turn suggestions and learning off.
- Large attachments no longer run the app out of memory.
- Rows above a shortened terminal no longer go blank.

### 📲 Installing

Signed with a debug key, like every release up to 0.5.0. 0.5.1 and later update it in place and keep its data.

### 🧪 Pre-releases

- [0.3.0-alpha.1]: The Rexile dinosaur, in the app and on its icons.

## [0.1.0] - 2026-12-28

**First release.** A native Android client for Rex servers. Your sessions run on your Mac, PC or server, and Rexile shows them on your phone.

### ✨ What’s new

- **Real terminal.** The engine is `libghostty-vt`, the core of Ghostty: true color, reflow, graphemes, hyperlinks, selection, scrollback and pixel-smooth scrolling.
- **Sessions from every host** in one list, with search, filters and an activity view: working, waiting on you, done.
- **Notifications** when an agent needs approval or finishes. A tap opens that pane.
- **Connections that survive.** After a drop, streams resume where they stopped or reload from the server’s snapshot.
- **Input for phones.** A key bar you can rearrange, an arrow joystick, shortcut groups, sticky modifiers, a composer for long prompts with photo and file uploads, and hardware keyboard support.
- **Tabs, splits and floating panes.** Phones show one pane at a time and swipe between them. Tablets show the desktop’s layout.
- **Ways in:** HTTPS or HTTP, built-in Tailscale, or SSH with jump hosts, SOCKS5 and HTTP proxies, imported keys and a key held in the phone’s secure hardware.
- **Port forwarding**, including links to `localhost` in a terminal, which open on the phone.
- **Command palette and remote control**, Ghostty and iTerm theme import, a theme editor, custom fonts, home screen shortcuts and alternate icons.

### 📲 Installing

Signed with a debug key, like every release up to 0.5.0. 0.5.1 and later update it in place and keep its data.

### 🧪 Pre-releases

- [0.1.0-rc.1]: A new connection is kept when an old one finishes closing. Links open only when tapped on the phone or sent by `rex open`. Menus follow the host’s state as it changes. Two hosts that lead to the same server work.
- [0.1.0-beta.1]: Tests for the protocol, addresses, themes, SSH routes and streams that resume after a drop. The README and protocol notes.
- [0.1.0-alpha.1]: The terminal engine on `libghostty-vt`, with touch, keyboard and hardware keyboard input. The Rex protocol over direct, Tailscale and SSH routes. Sessions, terminal, overview, palette, composer and settings screens.

[Unreleased]: https://github.com/gvilelaa/Rexile/compare/v0.8.0...HEAD
[0.8.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.8.0
[0.8.0-rc.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.8.0-rc.1
[0.8.0-beta.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.8.0-beta.1
[0.8.0-alpha.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.8.0-alpha.1
[0.7.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.7.0
[0.7.0-beta.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.7.0-beta.1
[0.7.0-alpha.2]: https://github.com/gvilelaa/Rexile/releases/tag/v0.7.0-alpha.2
[0.7.0-alpha.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.7.0-alpha.1
[0.6.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.6.1
[0.6.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.6.0
[0.6.0-rc.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.6.0-rc.1
[0.6.0-beta.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.6.0-beta.1
[0.6.0-alpha.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.6.0-alpha.1
[0.5.3]: https://github.com/gvilelaa/Rexile/releases/tag/v0.5.3
[0.5.2]: https://github.com/gvilelaa/Rexile/releases/tag/v0.5.2
[0.5.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.5.1
[0.5.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.5.0
[0.5.0-rc.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.5.0-rc.1
[0.5.0-beta.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.5.0-beta.1
[0.5.0-alpha.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.5.0-alpha.1
[0.4.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.4.0
[0.4.0-rc.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.4.0-rc.1
[0.3.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.3.0
[0.3.0-alpha.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.3.0-alpha.1
[0.1.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.1.0
[0.1.0-rc.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.1.0-rc.1
[0.1.0-beta.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.1.0-beta.1
[0.1.0-alpha.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.1.0-alpha.1
