<img src="art/mascot-small.png" width="150" alt="The Rexile dinosaur, with Android antennae">

# Rexile

A native Android client for [Rex](https://www.superlogical.com/rex) servers. Your sessions run on your Mac, PC or
server. Rexile shows them on your phone, tells you when an agent needs an answer, and picks up where you left off
after the app closes or the network drops.

Rexile is only a client, so you need a Rex server on another machine. It has no account, no analytics and no crash
reporting, and it connects only to the servers you add.

> Rexile is an independent project. Superlogical didn't make it and doesn't endorse it. It's written against the
> API guide that every Rex server publishes at `/llms.txt`. Its interface follows Rex's conventions and uses
> third-party program artwork (see [Program icons](#program-icons)). Rex's
> [license](https://superlogical.com/terms) restricts using Rex to develop competing products (section 2.2), so read it
> before you share builds of this app.

## What it does

- **Real terminal.** The engine is `libghostty-vt`, the core of Ghostty: true color, reflow, graphemes, hyperlinks,
  selection, scrollback, inline images and animations (Kitty graphics), and pixel-smooth scrolling. Text rides on the
  keyboard as it opens. Enable **Smooth Terminal Resizing** in Terminal settings to preview wrapping while the
  server resizes an ordinary shell.
- **Find** in the whole history, jumps between shell prompts, and a scroll bar you can drag.
- **Sessions from every host** in one list, with search and filters. The eye groups agents by what they're doing:
  waiting on you, working, done. Drag the **+** onto a session to open a tab there.
- **Notifications** when a program is blocked, fails or finishes, as Rex sends them on the Mac, with a switch for each.
  They pop up with the program's own icon.
  A tap opens that pane. An alert goes away once you look at the pane or the program moves on, and subagents don't send any.
  When Claude Code or Codex finishes, the alert has its last reply.
- **Reconnection.** After a drop, streams resume where they stopped or reload from the server's snapshot. Rexile
  notices a change of network at once and a silent connection within half a minute. It says when a server is out of
  reach, and goes on trying further and further apart, so it comes back by itself. What you type during an outage of a
  few seconds is sent once the connection is back.
- **Input for phones.** A key bar you can rearrange, with an arrow joystick, modifiers that lock on a double tap, second
  keys on a slide up, and a row of keys that suits the program on screen. A composer floats over the terminal for long
  prompts, stays open after sending, and takes recent photos, the camera or files. Paste a picture and it's uploaded, with
  its path typed for you. On a split screen, drag a file from another Android app onto the destination shell.
  Pinch to change the text size.
- **Mouse and trackpad:** drag to select, double-click a word, triple-click a line, hold Alt for a rectangle and Shift to
  extend, and right-click for a menu. Programs that use the mouse get it.
- **Your key bindings.** Rexile's actions have the names Rex uses, so `rex.bind` in the server's `init.lua` works here
  too, with sequences such as `ctrl+b>c`, key modes and Lua functions, on hardware keyboards and on the screen's. Your
  `rex.action`s are in the palette, and `rex.ui` prompts open on the phone.
- **Tabs, splits and floating panes.** Phones show one pane at a time and swipe between them. **Arrange panes** maps the
  tab, to move, resize, float and zoom its panes with a thumb. Tablets show the desktop's layout.
- **Android windows.** Use **New Window** in the command palette or **Move tab to new window** in the tab menu.
  Android decides whether to open it alongside the current task. Closing a window leaves the server sessions running.
- **Browse files** from the terminal menu. Search a directory, show hidden entries, copy or insert a path, start a
  tab in a folder, or save a file or a folder archive to Android Downloads. On Rex 1.1 preview 4, open a browser or viewer in a split
  and use **Block shortcuts** for the controls offered by that view.
- **Pane details** shows the working directory, grid size, program activity and available resume records.
  Tap the directory or block ID to copy it.
- **Ways in:** HTTPS or HTTP, built-in Tailscale (no VPN and no Tailscale app), or SSH with jump hosts, SOCKS5 and
  HTTP proxies, imported keys, a P-256 or P-384 key in Android Keystore, and servers that ask for a code or send a link
  to approve the login. Settings suggests the hosts that a connected server's list has and this phone doesn't.
- **Port forwarding**, including links to `localhost` in a terminal, which open on the phone.
- **Careful links.** Rexile asks before it opens a link whose text names another site, or one that opens another app. It
  downloads `file://` links from the server.
- **Undo** for the last minute of closes, one after another, sessions included.
- **Command palette and remote control.** With Remote Control on, `rex -C PHONE actions` lists every action with its
  arguments, and `rex -C PHONE do client.setting.terminal.cursor.shader value=comet` changes a setting from your computer.
- **Themes.** Rexile wears the theme that Rex has on your computer, or one of 824 that it brings along. It also imports
  Ghostty and iTerm themes and has an editor.
- Custom fonts, home screen shortcuts, and alternate icons.

## Connect

The first time, Rexile takes you through it: a short demo that you can skip, the connection, alerts and the look of the
terminal. **Settings > Setup Guide** shows it again.

1. On the server, run `rex server tailscale on`, then `rex server tailscale pair`.
2. In Rexile, tap **Scan the code**. A code from Rex connects right away. One with any other web address asks first.
3. If the phone isn't on your tailnet yet, Rexile offers to sign in to its built-in Tailscale.

Without Tailscale, choose **SSH** and enter a login, such as `you@host`. Rexile finds the Rex socket on its own.

### Sharing a terminal with your computer

While a fitted terminal is visible on the phone, Rexile takes its size back if another client opens it.
Leave the terminal or put Rexile in the background to give the computer control again.

With **Settings > Themes > Match Rex on Your Computer** on, Rexile takes the theme of Rex on your computer each time it
connects or comes back to the front, light or dark mode included. It reads the colors of a terminal that the computer
shows, so Rex has to have one open. A theme from the collection gets its name back, and any other becomes a custom theme
named after the computer. The theme for the other mode arrives once the computer switches to it. With several hosts, the
first in the list where a computer has a terminal decides. Choosing a theme yourself turns this off.

With **Autocorrect** enabled, the keyboard can correct recently typed text on the same line. Rexile keeps
up to 512 UTF-16 units of committed text in memory for this. It clears the context when you send a separate
terminal key and disables suggestions at detected password prompts.

### Background alerts

Once you're connected, the setup asks when Rexile should alert you. **Wherever I am** turns on Activity Notifications and
Keep Connected, and Android asks for permission. If you refuse, Keep Connected stays off.

For alerts when a task finishes, allow Android notifications and turn on **Activity Notifications**, **Finished** and
**Keep Connected** in **Settings > Notifications**. Keep Connected is off by default. With it off, Rexile disconnects
20 seconds after you leave.

When Rexile goes off screen, terminal output and live previews pause immediately. Programs keep running on the server.
If you return within about a minute, Rexile usually downloads the missing output. After that, or if a lot was printed,
it loads a fresh snapshot.

With Keep Connected on, the control connection still receives agent events. If an agent finishes without a message,
Rexile can fetch the end of its output for the notification. Android requires an ongoing notification with a Disconnect
action. You can hide it in the same settings.

While the phone sleeps, Rexile checks the connection about every 15 minutes. When Android reports no network, it
pauses these checks until a network returns. On reconnect, Rexile checks the latest agent state for known panes.
It can miss a brief status that changed again while offline. Alerts depend on connectivity and Android keeping
the service alive.

### Not supported yet

- **Relay pairing codes** (`rex://pair?a=…`), the kind that work without Tailscale or SSH. The link is documented, but
  how a device proves itself inside the tunnel isn't. Rexile recognizes these codes and explains the alternatives.
- **Microphone and speaker** passthrough, and custom cursor shader files. There are nine built-in cursor trails.
- **Other block interfaces.** Rexile can display a block that advertises a terminal interface. A custom graphical
  surface needs its own renderer. File and photo uploads currently target shells.

See [Rex compatibility](docs/parity.md) for tested server versions and remaining gaps.

## Build

You need JDK 21, the Android SDK with NDK 29 and CMake 3.31.6, Go 1.27, and Zig 0.17.

```sh
scripts/bootstrap.sh            # builds libghostty-vt and the Tailscale library, once
./gradlew :app:assembleRelease  # app/build/outputs/apk/release
```

Without a `keystore.properties` file, release builds are signed with your debug key. To use your own:

```properties
storeFile=release.jks
storePassword=…
keyAlias=rexile
keyPassword=…
```

Then `scripts/release.sh` tests, builds and signs the APKs, and puts the arm64 APK in `dist/` with its checksum.
[Releasing](docs/releasing.md) has the alpha, beta and release candidate channels and the steps to publish.

Android only installs an update that has the key of the installed app. To change keys, make a lineage with
`apksigner rotate` and add its path as `lineage=…`. Keep the keystore, its password and the lineage backed up away from
this folder, because nobody can update the app without them.

### Versions

What a release changes for the person using it decides its number:

| Number | When | Commits since the last release |
| --- | --- | --- |
| Patch, 0.5.1 to **0.5.2** | The same app, but faster, steadier or fixed | Only `fix`, `perf`, `refactor`, `docs`, `test`, `build`, `chore` |
| Minor, 0.5.2 to **0.6.0** | Something new to use | At least one `feat` |
| Major, to **1.0.0** | A deliberate step, such as the first stable version or a change that loses settings | A `!` after the type |

If in doubt, choose the smaller one. `versionCode` is worked out from the number. [CHANGELOG.md](CHANGELOG.md) lists what
each release changed.

### Program icons

Rexile matches process and agent metadata to bundled icons, including program icons from Superlogical.
No icon downloads are needed at runtime. See the [artwork credits](app/src/main/assets/licenses/program-icons.txt)
and check the terms for these assets before redistributing builds.

To regenerate the WebP tiles, run `node scripts/render-program-icons.mjs /path/to/superlogical` with
`rsvg-convert` and ImageMagick installed.

### Themes

The collection is [iTerm2-Color-Schemes](https://github.com/mbadolato/iTerm2-Color-Schemes), in the form that Ghostty
ships it, under the [MIT license](app/src/main/assets/licenses/iterm2-color-schemes-MIT.txt). To update it, run
`scripts/themes.py /usr/share/ghostty/themes`.

## Test

```sh
./gradlew :app:testDebugUnitTest

scripts/test-server.sh &        # a throwaway Rex server on 127.0.0.1:7399, apart from your own
./gradlew :app:connectedDebugAndroidTest
```

The connected tests run against that real server. `SshTest` is skipped unless you also run `scripts/test-ssh.sh` and
pass the arguments it prints.

For the notification test, use an empty debug install with notification permission and pass
`-Pandroid.testInstrumentationRunnerArguments.testAlerts=true` to the connected test command. It opens and closes
the debug activity, checks a waiting alert, then disconnects the observer and checks that a completion is reported
on reconnect.

`NetworkCostTest` and `RenderCostTest` measure what connecting over a bad network and drawing a frame cost. They write
the numbers to the log: `adb logcat -s COST`.

`scripts/baseline-profile.sh` records which code the app runs, for Android to compile when it installs the app. Run it
again after big changes.

## Layout

| Path | What's there |
| --- | --- |
| `app/src/main/cpp` | JNI bridge to `libghostty-vt`: snapshot decoding, stream filtering, cell export |
| `app/.../term` | Terminal view, painter, box drawing, fonts, themes |
| `app/.../core` | Rex protocol: control connection, data streams, transfers, tunnels, session state, layouts, keymap |
| `app/.../net` | Routes: direct, Tailscale, SSH |
| `app/.../ui` | Compose screens. `Theme.kt` has the design tokens, and `Controller.kt` every action |
| `tsbridge` | Go library that embeds a userspace Tailscale node |

[docs/protocol.md](docs/protocol.md) has the parts of the protocol that the server's guide leaves out.

## Privacy

Secrets are encrypted with a key in the Android Keystore, and backups are off. Host keys are trusted on first use,
after you confirm the fingerprint. The built-in Tailscale talks to Tailscale's servers when you turn it on, with its
log upload off. Plain HTTP is allowed because Rex uses it inside tailnets, which encrypt the traffic themselves. Don't
use an `http://` address over an open network.
