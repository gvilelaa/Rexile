<div align="center">

<img src="art/mascot-small.png" width="160" alt="The Rexile dinosaur, with Android antennae">

# Rexile

**Your terminals and coding agents, on your Android phone.**

A native Android client for [Rex](https://www.superlogical.com/rex) servers. Sessions run on your Mac, PC or server.<br>
Rexile shows them on your phone, tells you when an agent needs an answer,<br>
and picks up where you left off when the network drops.

[![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84?logo=android&logoColor=white)](docs/getting-started.md)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7f52ff?logo=kotlin&logoColor=white)](docs/architecture.md)
[![Engine: libghostty-vt](https://img.shields.io/badge/Engine-libghostty--vt-3551f3)](docs/architecture.md#from-bytes-to-pixels)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue)](LICENSE)

[**Download**](https://github.com/gvilelaa/Rexile/releases/latest) ·
[Getting started](docs/getting-started.md) ·
[User guide](docs/user-guide.md) ·
[Documentation](docs/README.md) ·
[Changelog](CHANGELOG.md)

<img src="docs/images/tablet.webp" width="900" alt="Rexile on a tablet: a coding agent’s question with its answers, beside a tab split into three panes">

</div>

<br>

<table>
  <tr>
    <td width="25%"><img src="docs/images/agent.webp" alt="An agent asks to run a command, with its answers as buttons over the terminal"></td>
    <td width="25%"><img src="docs/images/activity.webp" alt="The home screen, with an agent’s question and its answers above the sessions"></td>
    <td width="25%"><img src="docs/images/shell.webp" alt="A shell with a colored Git log, in the Catppuccin Mocha theme"></td>
    <td width="25%"><img src="docs/images/light.webp" alt="The home screen in light mode"></td>
  </tr>
  <tr>
    <td align="center"><b>Answer an agent</b><br>in its own words</td>
    <td align="center"><b>See who needs you</b><br>across every session</td>
    <td align="center"><b>Use a real terminal</b><br>built on Ghostty's core</td>
    <td align="center"><b>Make it yours</b><br>with 824 themes, light and dark</td>
  </tr>
</table>

<p align="center"><sub>Demo sessions on a throwaway server.</sub></p>

## Contents

[Why Rexile](#why-rexile) · [Features](#features) · [Quick start](#quick-start) · [Compatibility](#compatibility) ·
[Privacy and security](#privacy-and-security) · [Build from source](#build-from-source) · [Documentation](#documentation) ·
[FAQ](#faq) · [Contributing](#contributing) · [License](#license)

## Why Rexile

Agents work for minutes and then stop to ask one question. If you're away from the desk, that question waits for you.
Rexile brings it to your phone, with the keys to answer it.

- **Nothing moves to the phone.** Programs keep running on your computer. Close the app, lose the network or drop the
  phone, and they go on.
- **It's a terminal first.** Full-screen programs, images, mouse support and the whole history work, because the engine is
  the one inside Ghostty.
- **It's yours.** No account, no analytics, no crash reporting. Rexile connects only to the servers you add.

## Features

### Agents

- **Answers as buttons**, in the agent’s own words: on the home screen, over the terminal and in the notification.
- **Alerts** when a program needs you, fails or finishes, with its own icon. For Claude Code and Codex, a finished alert
  has the last reply.
- **Activity across computers**, grouped by requests, errors, work in progress, completed turns and idle agents.
  [Screen detection](docs/user-guide.md#how-rexile-reads-activity) helps when a program sends no status.
- **Suggested keys** for each agent, which change while it works or waits for an answer. Add your own to the row.

### Terminal

- **`libghostty-vt`**, the core of Ghostty: true color, reflow, graphemes, hyperlinks, inline images and animations.
- **Find** in the whole history, jumps between shell prompts and pixel-smooth scrolling.
- **Pinned tabs** and search across computers, sessions, programs and folders, down to the matching split.
- **Tabs, splits and floating panes.** Phones swipe between panes. Tablets show the desktop's layout.
- **Careful links** that ask before they open a disguised address or another app.

### Input

- **A key bar** you can rearrange, with an arrow joystick, modifiers that lock and second keys on a slide up.
- **A composer** with a draft for each pane, undo, redo, recent photos, the camera and files.
- **Pasted pictures** upload themselves and type their path.
- **Hardware keyboards, mice and trackpads**, with your own `rex.bind` keys from `init.lua`.

### Connections

- **Built-in Tailscale**, with no VPN and no Tailscale app.
- **SSH** with jump hosts, proxies, imported keys, keys in Android Keystore and servers that ask for a code.
- **Recovery by itself.** Streams go on where they stopped, and what you type during a short outage is sent afterwards.
- **Port forwarding.** Links to `localhost` in a terminal open on the phone.

### And also

- **Files** with multi-selection across folders, quoted paths and downloads for individual files or whole folders.
- **Android windows**: keep a shell in sight while you work in another.
- **Themes** that follow Rex on your computer, comparison previews, editing and imports from Ghostty and iTerm.
- **Command palette and remote control**: run any action from your computer with `rex -C PHONE do …`.
- **Undo** for the last minute of closed panes, tabs and sessions.

The [user guide](docs/user-guide.md) explains each one.

## Quick start

You need a phone or tablet with Android 10 or later, and a computer that runs a
[Rex server](https://www.superlogical.com/rex/docs/installation).

1. **Install** the APK from the [latest release](https://github.com/gvilelaa/Rexile/releases/latest).
2. **On the server**, show a pairing code:

   ```sh
   rex server tailscale on
   rex server tailscale pair
   ```

3. **In Rexile**, tap **Scan the code**. If the phone isn't on your tailnet yet, Rexile offers to sign in to its built-in
   Tailscale.

No Tailscale? Choose **SSH** and type a login, such as `you@host`. Rexile finds the Rex socket on its own.
[Getting started](docs/getting-started.md) has every way in, and [Troubleshooting](docs/troubleshooting.md) helps when one
doesn't work.

## Compatibility

| | Supported |
| --- | --- |
| Android | 10 (API 29) or later, 64-bit ARM. Phones, tablets and hardware keyboards. |
| Rex server | Tested with 1.0.1 and 1.1.0-preview.4 |
| Server systems | macOS, Linux and Windows, with the shortcut keys of each |

**Not supported yet:**

- **Relay pairing codes** (`rex://pair?a=…`). How a device proves itself inside the relay's tunnel isn't documented.
  Rexile recognizes these codes and explains the alternatives.
- **Microphone and speaker** passthrough.
- **Custom cursor shader files.** There are nine built-in cursor trails.
- **Blocks with a graphical interface of their own.** Those that offer a terminal interface work.

[Rex compatibility](docs/parity.md) lists supported server versions and features.

## Privacy and security

- Passwords and imported keys are encrypted with a key in **Android Keystore**, and Android's backups leave them out.
- **SSH host keys** are trusted only after you confirm the fingerprint, and a changed key is refused.
- **Every APK is signed** with the same key and comes with a SHA-256 checksum.
- Plain `http://` is allowed because Rex uses it inside tailnets, which encrypt the traffic themselves. Don't use it over
  an open network.

Read more in [Privacy](docs/privacy.md) and the [security policy](SECURITY.md), which also says how to report a
vulnerability.

## Build from source

You need JDK 21, the Android SDK with NDK 29 and CMake 3.31.6, Go 1.27 and Zig 0.17.

```sh
git clone https://github.com/gvilelaa/Rexile.git
cd Rexile
scripts/bootstrap.sh                 # libghostty-vt and the Tailscale library, once
./gradlew :app:assembleDebug         # app/build/outputs/apk/debug
./gradlew :app:testDebugUnitTest
```

[Building](docs/building.md) covers the exact versions and signing, and [Testing](docs/testing.md) the tests that run
against a real Rex server.

### How it fits together

```mermaid
flowchart LR
    ui["Compose UI"] --> core["Rex protocol<br>and session state"]
    ui --> term["Terminal view"]
    term --> vt["libghostty-vt<br>(C++ / JNI)"]
    core --> net{"Route"}
    net -->|direct| server[("Rex server")]
    net -->|SSH| server
    net -->|"embedded Tailscale (Go)"| server
```

[Architecture](docs/architecture.md) goes through each part.

## Documentation

| Use it | Work on it |
| --- | --- |
| [Getting started](docs/getting-started.md) | [Contributing](CONTRIBUTING.md) |
| [User guide](docs/user-guide.md) | [Building](docs/building.md) |
| [Troubleshooting](docs/troubleshooting.md) | [Architecture](docs/architecture.md) |
| [Rex compatibility](docs/parity.md) | [Testing](docs/testing.md) |
| [Privacy](docs/privacy.md) | [Protocol notes](docs/protocol.md) |
| [Getting help](SUPPORT.md) | [Performance](docs/performance.md) |
| [Changelog](CHANGELOG.md) | [Releasing](docs/releasing.md) |

## FAQ

<details>
<summary><b>Is this an official Rex app?</b></summary>

No. Rexile is an independent project. Superlogical didn't make it and doesn't endorse it.
</details>

<details>
<summary><b>Can I use it without a Rex server?</b></summary>

No. Rexile is only a client, so sessions need a Rex server on another machine. It isn't a general SSH client either: it
uses SSH to reach Rex.
</details>

<details>
<summary><b>Do I need Tailscale?</b></summary>

No. SSH and HTTPS work too. With Tailscale you don't need its app, because Rexile has its own node.
</details>

<details>
<summary><b>Will alerts arrive with the app closed?</b></summary>

Yes, with <b>Keep Connected</b> on. It's off by default because it uses more battery. See
<a href="docs/user-guide.md#alerts">Alerts</a>.
</details>

<details>
<summary><b>Is it on Google Play?</b></summary>

No. Install the APK from the <a href="https://github.com/gvilelaa/Rexile/releases/latest">releases page</a>. Newer ones
install over it and keep your settings.
</details>

## Contributing

Bug reports, fixes and tests on devices the maintainer doesn't have are welcome. Start with
[Contributing](CONTRIBUTING.md). For questions, see [Getting help](SUPPORT.md).

## License

Rexile's code is under the [Apache License 2.0](LICENSE).

Libraries, fonts, themes and icons keep their own licenses. The program tiles and logos belong to their owners, and
Apache-2.0 doesn't cover them. Read [Third-party software](docs/third-party.md) before you redistribute a build. Rex's
own [license](https://superlogical.com/terms) restricts using Rex to develop competing products (section 2.2), so read
that too.

## Acknowledgments

Rexile stands on [Ghostty](https://ghostty.org), [Tailscale](https://tailscale.com),
[JSch](https://github.com/mwiede/jsch), [OkHttp](https://github.com/square/okhttp),
[iTerm2-Color-Schemes](https://github.com/mbadolato/iTerm2-Color-Schemes). Program icons come from the
Superlogical catalog.
