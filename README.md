<div align="center">

<img src="art/mascot-small.png" width="112" alt="">

# Rexile — Remote terminal for Android

**Connect to [Rex](https://www.superlogical.com/rex) sessions, review coding agent requests and work from your phone or tablet.**

[![Stable release](https://img.shields.io/github/v/release/gvilelaa/Rexile?label=stable&color=3551f3)](https://github.com/gvilelaa/Rexile/releases/latest)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-187653?style=flat&logo=android&logoColor=white)](docs/getting-started.md)
[![Powered by Ghostty](https://img.shields.io/badge/Powered%20by-Ghostty-3551f3?style=flat&logo=ghostty&logoColor=white)](docs/architecture.md#from-bytes-to-pixels)
[![Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-475569?style=flat&logo=apache&logoColor=white)](LICENSE)

[**Download APK**](https://github.com/gvilelaa/Rexile/releases/latest) ·
[Get started](docs/getting-started.md) ·
[User guide](docs/user-guide.md) ·
[All docs](docs/README.md) ·
[Changelog](CHANGELOG.md)

<img src="docs/images/tablet.webp" width="900" alt="A tablet showing an agent's approval request alongside three terminal panes">

</div>

Rexile is an open-source Android client for **Rex**, the terminal workspace by Superlogical.
Connect over SSH, HTTPS or Tailscale to use the shells, editors and coding agents already running
on your computer. Use the Tailscale app for Android or sign in directly inside Rexile.
Ghostty’s `libghostty-vt` powers the terminal on your device.

Start a refactor with **Claude Code** or **OpenAI Codex** at your desk. When the agent asks to run
a command, review it on your phone. Open the same pane to inspect the diff, send a follow-up
with a screenshot, then tap the development server’s `localhost` link to try the change.

[Installation](#installation) · [Quick start](#quick-start) · [Features](#features) ·
[Shortcuts](#command-palette-and-keyboard-shortcuts) · [Compatibility](#compatibility) ·
[Security](#privacy-and-security) · [Development](#development) · [FAQ](#faq)

## Installation

The release APK runs on **Android 10 or later** (API 29) on **64-bit ARM** phones and tablets.
For live sessions, [install Rex](https://www.superlogical.com/rex/docs/installation) on the computer
that runs your programs.

| Download | What to expect |
| --- | --- |
| [Latest stable APK](https://github.com/gvilelaa/Rexile/releases/latest) | Recommended for daily use. The [0.9.1 guides](https://github.com/gvilelaa/Rexile/tree/v0.9.1/docs) cover the current stable release. |
| [0.10.0-rc.3](https://github.com/gvilelaa/Rexile/releases/tag/v0.10.0-rc.3) | Try the interactive demo, pinned tabs, agent activity detection, model and effort choices, several SSH keys and the other changes [not in a stable version yet](CHANGELOG.md#unreleased). |

Download the file ending in `-arm64-v8a.apk` and open it on Android. You may need to allow your browser
or file manager to install apps. You can [verify the APK and signing certificate](SECURITY.md#check-that-an-apk-is-genuine)
before installing.

Both channels use the same app ID. Installing a newer release keeps your hosts and settings.
To look for one, tap **Check for updates** in **Settings > About**. Rexile never checks by itself.
After installing a release candidate, wait for a newer build to return to stable without losing app data.

## Quick start

On the release candidate, tap **Get started** to answer a sample agent request locally, or
**Skip the tour** to connect right away. Choose the route that fits your computer.

### Pair with Tailscale

On the computer running Rex, enable Tailscale and display a pairing code.

```sh
rex server tailscale on
rex server tailscale pair
```

The same code works with either connection. Tap **Scan the code** in Rexile.

| How you reach the tailnet | What to do on Android |
| --- | --- |
| **Tailscale app** | Connect the phone to your tailnet in Tailscale first. Leave **Use Built-in Tailscale** off in Rexile. If prompted, tap **I use the Tailscale app**. |
| **Built-in Tailscale** | Sign in from Rexile. It joins as a separate device and leaves Android’s VPN slot free. Allow this device to reach the server if your tailnet restricts access. |

Already have the server’s tailnet URL? Enter it under **Address**. Both routes also support
[SSH over Tailscale](docs/getting-started.md#with-tailscale).

### Connect over SSH

Choose **SSH** and enter a login such as `you@workstation` or `you@workstation:2222`.
Use a password, import a private key or generate a device key and add its public half to
`authorized_keys` on the computer. Verify the host fingerprint before accepting it.

Rexile locates the Rex socket over SSH. Host settings also support jump hosts, SOCKS5 and HTTP
proxies, and interactive sign-in challenges.

### Connect by address

Choose **Address** if you already have a Rex URL, a reverse proxy or a VPN. Enter the full HTTPS URL
or the computer name. Rexile tries HTTPS first for a bare hostname, then Rex’s default port, `7297`.

Once connected, open a tab you recognize from your computer. If the host stays offline, check
**Settings → Developer → Diagnostics** for the route and last error.

[Complete setup guide](docs/getting-started.md) · [Connection troubleshooting](docs/troubleshooting.md#connecting)

## Features

<table>
  <tr>
    <td width="25%"><img src="docs/images/agent.webp" alt="An agent's command and answer buttons above the terminal"></td>
    <td width="25%"><img src="docs/images/activity.webp" alt="A pending question above the session list"></td>
    <td width="25%"><img src="docs/images/shell.webp" alt="A color Git log in a remote shell"></td>
    <td width="25%"><img src="docs/images/light.webp" alt="The session list in light mode"></td>
  </tr>
  <tr>
    <td align="center"><b>Review a command</b></td>
    <td align="center"><b>Find waiting agents</b></td>
    <td align="center"><b>Inspect output</b></td>
    <td align="center"><b>Switch sessions</b></td>
  </tr>
</table>

### Coding agent notifications and approvals

The **Agents** view groups activity across computers. Jump to the oldest pending question with
**Next Waiting Agent**, inspect a failed turn or return to a completed task. **Pane details** shows
the working directory, running programs and how Rexile determined their status.

Rexile prefers the status a program sends to Rex. Codex and Pi can report when a turn finishes.
OpenCode can return to idle after either a reply or an interruption, so Rexile checks the end of
the turn before marking it complete.

- **Review a request.** For a reported question with a numbered menu, Rexile can show choices
  in the session list, terminal and Android notification. Unlock the phone to answer. Rexile reads the
  question again before sending a key. If the prompt has changed or the notification cannot show
  the full command, open the pane to review it.
- **Check an inferred prompt.** When a recognized agent provides no status, Rexile can use its title
  and recent terminal output as hints. Open the terminal to review these requests. Authentication
  prompts also require opening the pane.
- **Continue a conversation.** When Claude Code or Codex reports completion, a notification can
  include the last reply. Use **Reply** to send a follow-up if the agent is still at its prompt.

For background alerts, allow notifications in Android and enable **Activity Notifications** and
**Keep Connected** in **Settings → Notifications**. Send a test alert there to check delivery.

[How activity detection works](docs/user-guide.md#how-rexile-reads-activity) · [Notification controls](docs/user-guide.md#alerts)

### Terminal sessions, tabs and split panes

Search across hosts by project folder, session or program. A match inside a split opens the matching
pane. Hold a tab to pin it on this device without changing the tab order on your computer.

On a phone, swipe between panes. On a tablet, keep the desktop layout visible and use **Arrange panes**
to resize, float or zoom a shell. **New Window** opens another Android task, useful for keeping a build
log beside an editor. Undo restores recently closed panes, tabs and sessions for up to a minute.

The terminal supports true color, Unicode graphemes, reflow, hyperlinks and inline images through
the Kitty graphics protocol. Search scrollback with **Find**, move between marked shell prompts
or use a mouse and trackpad for text selection and terminal applications.

### Mobile keyboard, prompts and file transfers

- **Key bar** — Drag the arrow joystick to navigate, double-tap a modifier to lock it or slide up
  for a key’s secondary action. Add your own key sequences alongside program-specific suggestions.
- **Composer** — Draft a longer prompt, switch panes and come back to it in the same window.
  Attach a photo, paste an image or hold Send to insert the message without pressing Return.
- **File browser** — Select files across directories, review the list and insert shell-quoted paths
  in selection order. Download individual files or save a server folder as a tar archive.

[Typing on a phone](docs/user-guide.md#typing-on-a-phone) · [Remote files](docs/user-guide.md#files)

### Localhost port forwarding

If a development server prints `http://localhost:3000`, tap the link in the terminal to open it
in your phone’s browser. Rexile asks before forwarding the port for 30 minutes. Any app on the
phone can use that port while it is open.
Use **Listening Ports** to find a server that didn’t print a link. The local end of a TCP forward
binds to the phone’s loopback interface.

### Terminal themes and fonts

Match the colors of an open Rex terminal on your computer, browse more than 800 bundled themes
or import a Ghostty or iTerm theme. In **Settings → Themes**, hold a theme to compare it against a
pinned reference. Tap to apply it and turn off automatic matching. You can also import fonts,
adjust line spacing and customize the cursor.

[Theme gallery and settings](docs/user-guide.md#themes-and-looks)

## Command palette and keyboard shortcuts

Open the command palette with **Ctrl+Shift+P**. The initial view shows a pending request when
available, suggested tabs and recent actions. Type to search the full catalog, or start with a prefix.

| Try in the palette | What it does |
| --- | --- |
| `@api` | Find a tab matching the project or program name. |
| `>Next Waiting Agent` | Jump to the next request across hosts. |
| `/` | Browse the current shell’s working directory. Paste an absolute path to go there directly. |
| `#Catppuccin` | Find a theme. Tap or press Enter to apply it. |
| `:terminal font size` | Reveal the matching control in Settings. |

Use the arrow keys to move through results and Enter to open the selection. **Ctrl+Tab** switches
filters inside the palette. File paths have a separate search field.

<details>
<summary><strong>Default hardware keyboard shortcuts</strong></summary>

| Action | Shortcut |
| --- | --- |
| Go to Anything | Ctrl+Shift+O |
| Next Waiting Agent | Ctrl+Shift+J |
| Open the composer | Ctrl+Shift+I |
| Search terminal history | Ctrl+Shift+F |
| Split right / down | Ctrl+Shift+D / Ctrl+Shift+E |
| Zoom the current pane | Ctrl+Shift+Enter |
| Undo close | Ctrl+Alt+T |
| Open another Android window | Ctrl+Alt+N |

See the [default key bindings](app/src/main/java/dev/rexile/ui/Shortcuts.kt) for Command-key alternatives.

</details>

<details>
<summary><strong>Lua key bindings and remote control from the Rex CLI</strong></summary>

Rexile reads `rex.bind` shortcuts from the server’s `init.lua`. Custom `rex.action` entries appear
in the palette, and `rex.ui` prompts open on the phone.

Enable **Remote Control** to list available actions or change a setting from the computer.
Replace `PHONE` with the Android client label or ID.

```sh
rex -C PHONE actions
rex -C PHONE do client.setting.terminal.cursor.shader value=comet
```

Remote Control is off by default. See [bindings and remote control](docs/user-guide.md#bindings-and-remote-control).

</details>

## Compatibility

Rexile negotiates the API revision each time it connects. These are the two Rex server versions
covered by the [compatibility tests](docs/compatibility.md#verification-record).

| Capability | Rex 1.0.1 · API 31 | Rex 1.1.0-preview.4 · API 69 |
| --- | --- | --- |
| Shells, layouts, SSH and port forwarding | Supported | Supported |
| Browse and download files from a shell | Supported | Supported |
| Open a directory or file in a dedicated split | Use the file menu instead | Supported for server-local items |
| Send a prompt with Return | Separate paste and submit | One ordered operation |

Relay pairing codes, audio passthrough, custom cursor shader files and graphical blocks without
a terminal interface are still unsupported. See the [full compatibility matrix](docs/compatibility.md)
for platform differences and test limitations.

## Privacy and security

Rexile is an independent project unaffiliated with Superlogical. It requires no Rexile account
and includes no analytics, ads or crash reporting. Agent activity detection runs on the device.

- Passwords, passphrases and imported keys are encrypted with a key held in Android Keystore.
  Android backups and device transfers exclude app data.
- SSH connections require fingerprint confirmation. Rexile refuses a changed host key.
- Use HTTPS, SSH or Tailscale on untrusted networks. Plain HTTP provides no transport encryption.
- Notifications can include commands and agent replies. Hide sensitive lock screen content in Android settings.

[Privacy and permissions](docs/privacy.md) · [Security policy](SECURITY.md) · [Report a vulnerability privately](https://github.com/gvilelaa/Rexile/security/advisories/new)

## Development

### Build from source

The Linux build uses JDK 21, Android SDK 37.1, NDK 29, CMake 3.31.6, Go 1.27.4 and Zig 0.17.
Check the [toolchain and environment variables](docs/building.md#tools) before building.

```sh
git clone https://github.com/gvilelaa/Rexile.git
cd Rexile
scripts/bootstrap.sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The bootstrap script builds the pinned Ghostty library and Tailscale bridge. Gradle writes ARM64
and x86_64 APKs to `app/build/outputs/apk/debug/`. The debug app installs alongside the release
with separate hosts and settings.

### Architecture

```mermaid
flowchart LR
    UI["Kotlin · Jetpack Compose"] --> Core["Sessions and Rex protocol"]
    UI --> View["Android terminal view"]
    View --> VT["libghostty-vt via JNI"]
    Core --> Route{"Connection"}
    Route -->|"Android network or Tailscale app"| Server["Rex server"]
    Route -->|SSH| Server
    Route -->|"Built-in Tailscale"| Bridge["Go · tsnet"]
    Bridge --> Server
```

Each host has a control connection for session state and agent events. Separate data streams carry
terminal output, transfers and forwarded traffic. This lets the app pause terminal rendering in the
background while continuing to receive agent events when **Keep Connected** is enabled.

[Architecture](docs/architecture.md) · [Protocol notes](docs/protocol.md)

### Testing and contributing

CI selects checks based on the changed files and reuses native libraries and incremental Android
build outputs. For a UI or protocol change, run the [connected tests](docs/testing.md#connected-tests)
against a disposable Rex server. The [testing guide](docs/testing.md) also covers SSH fixtures,
notification permissions and network failure scenarios.

Small fixes can go straight to a pull request. For a new feature, [open an issue](https://github.com/gvilelaa/Rexile/issues/new/choose)
to discuss the behavior. Include the Android and Rex versions you tested and use synthetic data in screenshots.

[Contributing](CONTRIBUTING.md) · [Design guide](docs/design.md) · [Code of conduct](CODE_OF_CONDUCT.md) · [Release process](docs/releasing.md)

## FAQ

### Can I use Rexile as a standalone SSH terminal?

Live sessions require a Rex server. SSH provides a route to its socket. To try the interface before
setting up a server, use the release candidate’s local demo.

### What happens if I lose Wi-Fi or close the app?

Your programs keep running on the server. Rexile resumes the stream where it left off when possible
or requests a fresh snapshot. If you lost the connection while sending a message, check the pane
before retrying. The message may have arrived before the connection dropped.

### Why did my desktop terminal resize?

A shared terminal has one grid size. While the pane is visible, Rexile requests a size that fits the
Android window. Leave the terminal or put Rexile in the background to return control to the computer.

### Why am I missing background notifications?

**Keep Connected** is off by default. Without it, Rexile disconnects about 20 seconds after leaving
the app. If it’s already enabled, check Android’s notification permissions and battery restrictions.
A request that appeared and disappeared while offline can be missed.

[Troubleshooting](docs/troubleshooting.md) · [Get help](SUPPORT.md) · [Documentation index](docs/README.md)

## License

Rexile’s code and documentation are licensed under [Apache 2.0](LICENSE). Program tiles come from
Superlogical. Logos, fonts, themes and libraries retain their
[respective terms](docs/third-party.md). See [NOTICE](NOTICE) for details.
