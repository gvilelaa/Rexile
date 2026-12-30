<div align="center">

<img src="art/mascot-small.png" width="112" alt="">

# Rexile

**Your [Rex](https://www.superlogical.com/rex) terminals and coding agents on Android**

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

Start a task at your desk and answer the agent from your phone. Rexile connects to the sessions
running on your computer. If you lose the network, the work continues there. When you reconnect,
Rexile catches up with the output.

## Get connected

Install the [stable APK](https://github.com/gvilelaa/Rexile/releases/latest) on a **64-bit ARM** phone or tablet
running **Android 10 or later**. For live sessions you need a [Rex server](https://www.superlogical.com/rex/docs/installation)
on your computer.

**With Tailscale**, run these commands on the computer, then tap **Scan the code** in Rexile.

```sh
rex server tailscale on
rex server tailscale pair
```

Rexile can join your tailnet directly. **With SSH**, choose **SSH**, enter `you@host` and verify the server
fingerprint. Rexile finds the Rex socket for you. You can also [connect by address](docs/getting-started.md#with-an-address).

**Trying [0.10.0-rc.2](https://github.com/gvilelaa/Rexile/releases/tag/v0.10.0-rc.2)?**
Try the local demo before pairing, pin a tab or jump to **Next Waiting Agent**. The command palette now puts
the best match first. Tap a theme to apply it or hold it in Settings to compare. The guides here follow
`main`. For the stable build, see the [0.9.1 guides](https://github.com/gvilelaa/Rexile/tree/v0.9.1/docs).

## From a notification to a terminal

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

- **[Answer an agent](docs/user-guide.md#alerts)** from a notification when Rexile can verify the question.
  Prompts inferred from terminal output open for review. Turn on **Activity Notifications** and **Keep Connected**
  for background alerts.
- **[Find a pane](docs/user-guide.md#sessions-and-agents)** across computers by project folder, program or host.
  Swipe between panes on a phone or keep the split layout on a tablet.
- **[Inspect the terminal](docs/user-guide.md#the-terminal)** with full-history search, shell prompt navigation,
  inline images and mouse support, powered by Ghostty’s `libghostty-vt`.
- **[Write a prompt](docs/user-guide.md#typing-on-a-phone)** with a draft per pane, attach a photo or
  [insert quoted paths](docs/user-guide.md#files) from several folders.
- **[Open a local service](docs/user-guide.md#connections)** by tapping a `localhost` link in the terminal.
  Rexile forwards the connection to your computer.

## Compatibility and privacy

Rexile is an independent client for Rex by Superlogical. The [compatibility matrix](docs/parity.md)
covers Rex 1.0.1 and 1.1.0-preview.4, including file viewers, block shortcuts and ordered input.
Relay pairing, audio passthrough and graphical blocks without a terminal interface are unsupported.

Rexile has no account, analytics or crash reporting. Passwords and imported keys are encrypted using
Android Keystore. Use HTTPS, SSH or Tailscale on untrusted networks. Review [what stays on the device](docs/privacy.md)
and [how to verify the APK](SECURITY.md#check-that-an-apk-is-genuine).

## Build from source

Install the [build tools](docs/building.md#tools), then run the following on Linux.

```sh
git clone https://github.com/gvilelaa/Rexile.git
cd Rexile
scripts/bootstrap.sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

The debug APKs are in `app/build/outputs/apk/debug/`. See [Architecture](docs/architecture.md),
[Testing and CI](docs/testing.md) and [Contributing](CONTRIBUTING.md) to work on the app.

[Troubleshooting](docs/troubleshooting.md) · [Get help](SUPPORT.md) · [Report a vulnerability](SECURITY.md#report-a-vulnerability)

## License

Rexile’s code and documentation are licensed under [Apache 2.0](LICENSE). Program tiles come from
Superlogical. Logos, fonts, themes and libraries retain their
[respective terms](docs/third-party.md). See [NOTICE](NOTICE) for details.
