# Changelog

[Download APKs and checksums](https://github.com/gvilelaa/Rexile/releases) ·
[Release channels](docs/releasing.md#channels) · [Upgrade instructions](docs/getting-started.md#1-install-rexile)

Release candidates use the **Unreleased** notes until the stable version ships.

## [Unreleased]

## [0.10.1] - 2027-01-01

Terminals load faster over SSH, and one that stalls no longer takes the others down with it. Rexile also uses less data and CPU while your agents work.

### Performance

- Over SSH, terminals with a long history and file downloads load several times faster on a quick connection to a computer that’s far away.
- Terminals open sooner on hosts where **Match Rex** has no theme to find. Only the first connection looks before opening them.
- Coming back to the app uses far less data with **Match Rex** on. It reads the colors from the computer’s smallest terminal instead of the first one, which could have megabytes of history.
- A terminal on screen uses less CPU while agents work in your other sessions.

### Fixes

- Over SSH, a terminal, download or forwarded port that stops reading no longer freezes the other terminals of that computer or drops its connection.

### Other changes

- Read the Ghostty, Tailscale and JSch licenses offline in **Settings → About**.

## [0.10.0] - 2027-01-01

Pin tabs you return to often, jump to the next agent waiting for input and try the terminal before connecting a computer.

### Sessions and agents

- Search across panes by host, folder and session. Pinned tabs stay with their host across reconnects.
- Rexile can infer activity for Codex, Pi, OpenCode and other supported tools when explicit status signals are missing. Check the terminal before acting on an inferred prompt.
- **Model and Effort** in the terminal menu and the palette changes the model and effort of Claude Code and Codex for the session, from a sheet that works the agent’s own menu.

### Navigation and themes

- The command palette shows fewer suggestions and puts the best match first. Pressing an arrow and Enter in quick succession opens the intended result.
- The search field in Settings stays clear of the scroll fade.
- Tap a theme to apply it. In Settings, hold a theme or choose **Compare themes** from its menu to compare without applying.

### Terminal and setup

- Scrolling past highlighted messages in Codex and Claude Code keeps the terminal margins and app bars in the current theme.
- Explore an interactive demo, then connect over SSH with clearer setup guidance.
- Recover drafts, navigate terminal matches and use touch controls on small screens. Wider screens get an adaptive sidebar.
- Select files across folders and review the quoted paths before inserting them. Transitions respect reduced motion.
- Turn on **Hide Keyboard After Sending** in **Settings > Keyboard** to make room for the reply when you send a message or run a command. Shift on the key bar now also works with the keyboard’s own Enter.
- Turn on **Return Starts a New Line** in **Settings > Keyboard** to write several lines to Codex, Claude Code, OpenCode and Pi. The key bar gets a key that sends.
- **Autocorrect** has a third choice, **Literal**, which types exactly the keys you press. It’s for keyboards that turn two spaces into a full stop or change paths even with Autocorrect off.
- **Hold to Send Ctrl+C** in **Settings > Keyboard** asks for a long press where Ctrl+C could clear what you’re writing. Running programs still stop at once.
- **Hide Key Bar** in **Settings > Keyboard** gives the key bar’s row to the terminal while a hardware keyboard is connected. A button brings it back.
- Choose in **Pane details** whether a pane keeps its size when the keyboard opens. The view then moves to the prompt, and the program isn’t resized.
- Follow the pane in focus on your computer, without taking over its size. Turn it on in **Settings > Terminal**, and choose there whether it may also change tabs and sessions.
- **Keep Screen On While Working** in **Settings > Terminal** keeps the screen on while an agent or program in view is busy, for up to 5, 15 or 30 minutes after your last touch. Off by default.
- TalkBack can read a terminal line by line, copy a line or the screen, and use every key by name. **Read New Output** in **Settings > Terminal** also reads short output aloud.
- Import several SSH keys and choose which ones each host gets. Removing a key says which hosts sign in with it. Existing logins keep working.
- When an SSH login works but Rex isn’t running, Rexile offers to start it, once or always for that host. It no longer starts a temporary server without asking, and it says when Rex is missing, out of bounds or not at the path in the address.
- **Connection History** in Diagnostics lists each host’s network changes, time in the background, drops and how each terminal came back. You can copy it without names or addresses, or clear it.
- Check for updates in **Settings > About**, with previews if you want them. Rexile asks GitHub only when you tap, and you download and install the update yourself.
- Send large photos as smaller copies, without their location. The original is still the default, and pasting or dropping a large photo into a terminal now asks which one to send.
- Send HEIC photos as JPEG, which more programs open, without their location. The original is still the default.

### Fixes

- Connecting through a jump host no longer opens a local port that other apps on the phone could use to reach the next host.
- The password saved for an SSH host is no longer offered to its jump hosts. A jump host that wants a password asks for it.
- Rexile asks before forwarding a port from a localhost link and closes it after 30 minutes. Choose **Keep it forwarded** for longer sessions. Each new link forward gets a fresh loopback address and port.
- Rexile checks the destination again before sending a delayed answer or attachment after a connection change.
- Closing an SSH connection while it is still opening no longer leaves a channel open on the server.
- An SSH address whose socket path has quotes, backslashes, spaces or other shell characters is refused, so a crafted link can’t run commands on a server whose login shell is fish.
- A terminal that reconnects while it is still loading no longer shows its old screen as live, and one whose program has ended no longer looks active.
- What you type while the connection is away is sent only if the terminal is still as you left it. Otherwise nothing is sent, and your text waits in the composer. Answers to questions no longer wait for the connection.
- A terminal with a long history no longer starts over again and again on a slow connection.
- Terminals with many images no longer freeze for a minute or more while their history loads, and closing one gives its memory back on Android 10.
- Closing several terminals at once gives their memory back on Android 10 and on some newer phones.
- Finding the Rex socket over SSH no longer crashes or hangs the app when the server refuses the command, prints without end or never answers. The error says what to do.
- Progress bars stay for as long as the program reports them, instead of vanishing when it starts another program or while the app is still connecting.
- A server that stops answering during an SSH sign-in is no longer reported as a refusal, and Rexile tries again.
- Samsung Keyboard no longer repeats a word when you type a letter after a full stop, as in `a.b`. Deleting an emoji no longer takes the letters before it, and a word you’re still composing isn’t lost when you change panes.
- Changing a keyboard setting in the middle of a word no longer loses the word on Samsung Keyboard.
- Fast typing and held keys no longer lag behind on slow direct connections. Keys on the key bar are sent before the phone vibrates, and echoes no longer wait behind other output.
- Alerts and previews of terminals with a long history use less data.
- On Android 17, Rexile says when Android is keeping it off your local network, instead of saying that the server took too long to answer.
- In the session search, pressing an arrow or Enter right after typing opens the intended tab.
- The terminal no longer disappears at times after you turn an older phone with the keyboard open, and three-button navigation no longer covers buttons or the session list on a phone on its side.
- Folding, unfolding or turning a device no longer closes the composer, a search or the keyboard, so your next letters stay in the message. Drafts, files and messages on their way also survive when Android restarts the screen.
- A terminal gets the right size after you turn or fold the device without a connection.
- A floating pane keeps its size when you drag it, also with splits inside.

## [0.9.1] - 2026-12-29

Rexile uses less CPU while you read earlier lines in a busy terminal. It also gets back to your saved pane sooner on slow connections and recovers when only part of the connection drops.

### ⚡ Performance

- **Busy terminals.** While you read earlier lines, new output can arrive without redrawing an unchanged screen. Large session lists and terminal images also need less temporary memory.
- **Slow connections.** Reopening a saved pane takes fewer network round trips. Several quick changes to a layout can share one request.
- **Battery Saver and heat.** Rexile pauses decorative motion, refreshes previews less often and aims for 30 frames per second during continuous output. Touch and keyboard input still request an immediate redraw.
- **Storage.** Files and folders stream straight to Downloads and appear once the transfer checks pass. Photos taken in the composer no longer need a second temporary copy.
- **Smaller download.** The APK is about 1.2 MB smaller with the same built-in Tailscale connection options.

### 🔧 Fixes

- Rexile detects a lost control connection even while terminal output or updates from other clients keep arriving.
- Forwarded connections can finish sending a reply after the remote end stops writing.
- Closing a window while its terminal is loading releases the background work that was waiting for output.
- On Android 10, the next question from an agent stays available when the previous answer’s confirmation expires.
- Opening a large split layout keeps every visible pane open, including on low-memory devices.
- Rexile saves changes to hosts and settings made immediately after startup and retries failed writes when storage is temporarily unavailable.

## [0.9.0] - 2026-12-29

Answer your agents from anywhere. When one has a question, its own answers are buttons: on the home screen, over the terminal, in the palette and in the notification. Every other screen is new around that.

### ✨ What’s new

- **Answers in the agent’s own words.** Rexile reads the question from the agent’s screen and shows the command it’s about and the real answers, such as “Yes, and don’t ask again”. It reads the screen again right before it answers, and sends nothing if the question changed.
- **Notifications you can answer.** Up to three answers as buttons, and a reply for an agent that’s done. The phone has to be unlocked. A long command that doesn’t fit only gets **No** and **Open**, so nobody approves what they can’t read.
- **A home screen that starts with who needs you**, with a summary line, one bar within the thumb’s reach, and gestures: swipe right to mark as read, pull down to check the connection.
- **A new terminal screen.** A question card, keys that say what they are, a menu at the foot of the screen, find near the thumb, and a dock that names the pane you’re in.
- **A command palette that stands on the keyboard**, with the best match next to your thumb. It suggests tabs and actions, tries themes on live, and browses files.
- **A better composer:** thumbnails, progress on the send button, messages you sent before, and a taller mode for long prompts.
- **Settings you can see:** a live terminal over the terminal settings, a gallery of themes, a color picker in the theme editor, the key bar as you arrange it, and a test for a host’s address.
- **Tablets:** a dashboard where there was an empty pane, and settings with two panes.
- **A connection notice worth having:** who needs you and who works on what, with progress.
- **A livelier start:** a dinosaur with springs for antennae, a setup that shows each stage of the connection, and a scanner that takes hold of the code.

### 🔧 Fixes

- The message on a tablet with no tab open sat at the top edge, cut off.
- On a small phone with large text, the address step of the setup lost its focus when the keyboard opened.
- An agent that has finished, or that you stopped, no longer shows as working while a shell it started runs on in the background.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

## [0.8.0] - 2026-12-29

Every screen now moves as one. Things travel from where they were to where they’re going, so you can follow a tab, a theme or a terminal with your eyes.

### ✨ What’s new

- **One motion system.** A program’s tile flies between its row and the header of its terminal, a new theme opens from under your finger, and the back gesture shows the screen below before you commit to it. Switches, keys and other controls respond to touch.
- **Motion that knows when to stop.** Animations turn off with Android’s **Remove animations** and in Battery Saver.
- **A sessions list you can follow.** When the view, a filter or a tab’s status changes, the tab slides from its session to the group it belongs in.
- **A readable name on your tailnet.** The built-in Tailscale names the phone after its name in Android’s settings, instead of a model code such as `sm-s938b`.

### ⚡ Faster and steadier

- Going back to the sessions list is quicker, because the list stays ready under other screens.
- Screen changes are shorter.

### 🔧 Fixes

- Terminals of a session that was closed and brought back with Undo open again, without waiting for a reconnect.
- The **Opening…** notice no longer flashes each time a terminal opens.
- Tailscale settings show the hostname that the phone really gets by default.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay. If you left **Preferred hostname** empty, the phone’s name on your tailnet changes the next time Tailscale starts, so update any access rule or bookmark that uses the old one.

### 🧪 Pre-releases

- [0.8.0-rc.1]: The real default hostname in Tailscale settings.
- [0.8.0-beta.1]: Tabs that slide between groups, restored sessions that open again, and the phone’s own name on the tailnet.
- [0.8.0-alpha.1]: One motion system for every screen.

## [0.7.0] - 2026-12-28

The right keys are already there. The suggested row now follows the program on screen, what it’s doing and the computer it runs on.

### ✨ What’s new

- **A row for each coding agent**, which changes while it works or waits for an answer.
- **Rows for your other tools:** shells, git tools, editors, multiplexers, monitors, databases, REPLs and dev servers.
- **Model and effort keys** for each agent. Where an agent has no key for its picker, Rexile types the command and leaves Return to you.
- **The most used keys first.** New line, mode and prefixes lead the row, and dangerous toggles go last.
- **Your own keys.** Tap **+** at the end of the row to add a key, several in a row such as `ctrl+x m`, or text in quotes. Keep it for the program on screen or show it for all.
- **Keys that match the server.** Windows servers get PC keys, with the ones that PowerShell binds, and Macs keep theirs. Rexile remembers each server’s system while it’s away.

### 🔧 Fixes

- Kiro, Vibe, Mastra Code and Poolside are recognized.
- lazygit, zellij and screen have rows of their own, instead of the keys of git and tmux.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

### 🧪 Pre-releases

- [0.7.0-beta.1]: Your own keys in the suggested row. The app is the same as in 0.7.0.
- [0.7.0-alpha.2]: A row for each agent and command-line program, with model and effort keys.
- [0.7.0-alpha.1]: Shortcut keys that follow each server, PowerShell’s included.

## [0.6.1] - 2026-12-28

Alerts you were missing, and tab names that say what’s going on.

### 🔧 Fixes

- **Alerts while the app is open.** Only a pane that’s on screen counts as seen, so the others alert you even when you’re in Rexile.
- **Tab names.** An agent’s own title shows even with **Prefer Generated Titles** on, the terminal’s header shows the tab’s name, and an idle shell is named after its folder.
- **Wording.** Plurals are right, each setting has the same name in search and on screen, and error messages say what to do next.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

## [0.6.0] - 2026-12-28

A bigger workspace. Open Rexile in more than one window, browse the server’s files, dress it like your computer, and get alerts that say who’s calling.

### ✨ What’s new

- **Windows.** **New Window** in the command palette and **Move tab to new window** in a tab’s menu open another Android window. Each keeps its own drafts, and closing one leaves your shells running.
- **Files.** **Browse files** in the terminal’s menu searches a directory, shows hidden files, inserts a path at the prompt and saves a file or a whole folder to Downloads. You can also drag a file from another app onto a shell.
- **Files in a split.** On Rex 1.1.0-preview.4, open a folder or a file beside your shell and use **Block shortcuts** for its controls. Browsing and downloading from a shell also work with Rex 1.0.1.
- **Alerts with a face.** They pop up with the program’s icon, and a finished Claude Code or Codex can show its last reply. Settings has a switch for each kind and a test alert.
- **Setup guide.** A short demo, then the connection, alerts and the look of the terminal. A pairing code from Rex connects right away, and SSH takes a login the way you’d type it, such as `you@host`. Replay it from Settings.
- **Themes.** Rexile can wear the theme of Rex on your computer, light or dark mode included, or one of 824 bundled themes.
- **Pane details** show the working directory, the terminal’s size, child programs and any resume records. The activity view gives each agent its own row.
- **Smooth Terminal Resizing**, which is optional, previews how a shell’s text will wrap as the keyboard opens.
- **P-384 SSH keys** in Android Keystore, next to P-256.
- **A livelier dinosaur.** It blinks and looks at things, and the opening is shorter.

### ⚡ Faster and steadier

- **Find** stays smooth with thousands of matches. In a five-run emulator benchmark with 21,120 of them, the median time to search and scroll 40 lines fell from 4.38 seconds to 23 milliseconds. That measures the terminal engine alone.
- Off screen, terminal output and previews pause at once. If you come back soon, Rexile usually fetches only what’s missing.
- Connection checks pause while Android reports no network.

### 🔧 Fixes

- Subagents no longer withdraw their agent’s alert or send one in its name.
- An agent’s alert stays when it also sends a message.
- Text, app colors, Android’s bars and large labels stay readable in every theme.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

### 🧪 Pre-releases

- [0.6.0-rc.1]: Faster Find, batched host updates and less work while hidden.
- [0.6.0-beta.1]: The setup guide, windows, files, pane details and alerts with the program’s icon.
- [0.6.0-alpha.1]: Alerts like those of Rex on the Mac, themes that follow your computer, and 824 bundled themes.

## [0.5.3] - 2026-12-28

When the built-in Tailscale can’t reach a server, Rexile now says why.

### 🔧 Fixes

- **Access rules.** If your tailnet’s rules keep the phone out, the error names the device, its address and the port to allow, and **Access rules** opens the page to change them. The built-in Tailscale is a device of its own, apart from the Tailscale app. Tailnets with the default rules don’t need any change.
- **Servers that don’t take connections.** One that blocks them in its own Tailscale settings and one that doesn’t answer now have messages of their own.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

## [0.5.2] - 2026-12-28

The same Rexile, faster and steadier, above all on bad networks and in the background.

### ⚡ Faster and steadier

- **Quicker connections.** Opening a terminal and coming back from a drop take fewer trips to the server. On a test network with 300 ms of delay, a terminal opened in 2.0 s instead of 5.1 s, and a dropped connection was back in 1.7 s instead of 4.9 s.
- **Better recovery.** Rexile follows changes of network and notices a silent connection within about half a minute. If you return within about a minute, a terminal goes on where it was.
- **Typing through a drop.** What you type during an outage of a few seconds is sent afterwards.
- **No giving up.** An unreachable host still shows as offline, but Rexile keeps trying, further and further apart.
- **Less data over SSH.** Terminal output is compressed.
- **Lighter in the background.** With **Keep Connected** on, only what needs you does any work. While the phone sleeps, Rexile checks the connection about every 15 minutes.
- **Lighter on screen.** Heavy output no longer holds up drawing, a terminal left alone draws nothing, and the cursor stops blinking 20 seconds after the last key.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

## [0.5.1] - 2026-12-28

A release about releases. The app is the same as 0.5.0.

### 🏗️ Under the hood

- A script now tests, builds, signs and checksums each release.

### 📲 Updating

Install it over any earlier version. If you have 0.5.0, there’s nothing new to use.

## [0.5.0] - 2026-12-28

Use custom keyboard shortcuts, display inline images and select text with a mouse or trackpad.

### ✨ What’s new

- **Pictures in the terminal.** Inline images and animations are drawn in place. Paste a picture and it’s uploaded, with its path typed for you.
- **Mouse and trackpad.** Drag to select, by word, line or rectangle, and right-click for a menu. Programs that use the mouse get it.
- **Remote Control.** With it on, `rex actions` lists everything the app can do, with its arguments, and your computer can run it.
- **Your scripts.** Lua functions in `init.lua` work from the phone’s keys, and `rex.ui` prompts show their icons.
- **More SSH logins.** Servers can ask for a code or send a link to approve the login.
- **Careful links.** Rexile asks before it opens a link whose text names another site.
- **Undo** brings back closes one after another, whole sessions included.
- **Progress and cursors.** Progress reports show up in the app, and Rex’s nine cursor shaders are here.
- **Sessions.** Mark tabs unread, confirm before closing a session, and add hosts that a server suggests. After a restart, the app returns to the last terminal.
- **Familiar looks.** Program icons follow the Superlogical catalog, and terminal colors come from the first enabled Rex host.

### 🔧 Fixes

- An alert goes away once it’s answered on another device.
- Panes no longer freeze or shrink after a split on tablets.
- Closing a tab under the pane map no longer crashes the app, and opens the tab next to it.
- The oldest rows can be reached under the composer.
- Highlights no longer spread while scrolling.
- Keyboard corrections apply, and lowercase commands stay lowercase.
- The phone takes its terminal size back after another client opens it.
- Offline hosts are retried twice, then wait for you.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

### 🧪 Pre-releases

- [0.5.0-rc.1]: Documentation for the new features. The app is the same as in beta.1.
- [0.5.0-beta.1]: Configurable actions and key bindings, images, mouse support, Undo, careful links and more SSH logins.
- [0.5.0-alpha.1]: Icons from the Superlogical catalog, colors from your Rex host, and fixes for scrolling, sizes and corrections.

## [0.4.0] - 2026-12-28

Agent alerts from the first minute, with less work in the background.

### ✨ What’s new

- **Alerts in the setup.** Turn on agent alerts and the background connection while you get started, or later in General settings. You can skip them, and go on if Android refuses the permission.

### ⚡ Faster and steadier

- **Quiet when hidden.** Terminals pause off screen, while **Keep Connected** goes on listening for agents. After reconnecting, Rexile checks for changes it missed.
- **Limited queues.** A flood of output no longer piles up in memory.
- **Less drawing.** Rendering repeats less, and idle screens aren’t polled.
- Failed connections are retried further and further apart.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

### 🧪 Pre-releases

- [0.4.0-rc.1]: The app as in 0.4.0, before its version number was set.

## [0.3.0] - 2026-12-28

Compose messages over the terminal, swipe between panes and drag to create tabs.

### ✨ What’s new

- **A floating composer.** It stays open after sending and folds to one line, without resizing the program below.
- **Add to message** with recent photos, the camera, the photo library and files.
- **Agents at a glance.** The eye groups them into waiting, working and done.
- **New tabs by dragging.** The **+** opens a menu, and can be dragged onto a session for a new tab there.
- **A clearer key bar**, in three groups with symbols.
- **Panes.** A map of the split shows while you swipe, and you can arrange a tab’s panes.
- **Find** in the terminal’s history.
- **Your key bindings.** `rex.bind` keys work on the phone.
- **The Rexile dinosaur**, in the app and on its icons.

### 🔧 Fixes

- Autocorrect works on Gboard again, and no row of numbers is pinned over the letters.
- Suggestions and learning turn off at the password prompts that the server reports.
- Large attachments no longer run the app out of memory.
- Rows above a shortened terminal no longer go blank.

### 📲 Updating

Install it over any earlier version. Hosts and settings stay.

### 🧪 Pre-releases

- [0.3.0-alpha.1]: The Rexile dinosaur, in the app and on its icons.

## [0.1.0] - 2026-12-28

The first Rexile. Your sessions run on your Mac, PC or server, and now they’re on your Android phone too.

### ✨ What’s new

- **A real terminal**, on `libghostty-vt`, the core of Ghostty: true color, reflow, graphemes, hyperlinks, selection, scrollback and pixel-smooth scrolling.
- **Sessions from every host** in one list, with search, filters and a view of what agents are doing.
- **Alerts** when an agent needs approval or finishes. A tap opens that pane.
- **Connections that survive.** After a drop, streams go on where they stopped or reload from the server’s snapshot.
- **Input made for phones:** a key bar you can rearrange, an arrow joystick, shortcut groups, sticky modifiers, and a composer for long prompts with photos and files. Hardware keyboards work too.
- **Tabs, splits and floating panes.** Phones show one pane at a time and swipe between them. Tablets show the desktop’s layout.
- **Three ways in:** HTTPS or HTTP, built-in Tailscale, or SSH with jump hosts, SOCKS5 and HTTP proxies, imported keys and a key held in the phone’s secure hardware.
- **Port forwarding.** Links to `localhost` in a terminal open on the phone.
- **Command palette and remote control**, Ghostty and iTerm theme import, a theme editor, custom fonts, home screen shortcuts and alternate icons.

### 📲 Installing

Needs Android 10 or later and a Rex server on another machine.

### 🧪 Pre-releases

- [0.1.0-rc.1]: Fixes for reconnecting, links, menus and two hosts that lead to the same server.
- [0.1.0-beta.1]: Tests for the protocol, addresses, themes, SSH and recovery after a drop.
- [0.1.0-alpha.1]: The terminal, the Rex protocol, three routes and the main screens.

[Unreleased]: https://github.com/gvilelaa/Rexile/compare/v0.10.1...HEAD
[0.10.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.10.1
[0.10.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.10.0
[0.9.1]: https://github.com/gvilelaa/Rexile/releases/tag/v0.9.1
[0.9.0]: https://github.com/gvilelaa/Rexile/releases/tag/v0.9.0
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
