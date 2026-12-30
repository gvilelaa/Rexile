# Rex compatibility on Android

[Server requirements](#which-server-do-i-need) · [Mobile workflows](#mobile-workflows) ·
[Known gaps](#remaining-gaps-and-verification-limits) · [Test procedure](#reproduce-the-checks)

## Which server do I need?

| Capability | 1.0.1 · API 31 | 1.1.0-preview.4 · API 69 |
| --- | --- | --- |
| Shells, tabs, layouts, terminal streams, SSH, forwards, undo | Supported | Supported |
| Browse, filter, show hidden names, copy or insert paths, download to Android | Supported from a shell | Supported from a shell |
| Save a folder to Downloads as a tar archive | Local server folders | Local server folders |
| Open a folder in its own file browser or a file in a viewer | Use the directory palette or download the file | Supported for items on the server's own machine |
| Touch shortcuts specific to the file or current view | Unavailable | Open **Block shortcuts** in the key bar or terminal menu |
| Send a message with Return | Paste and submit separately | One ordered input operation for the text and Return |
| Windows and resize previews | Android client features | Android client features |

The [server changelog](https://www.superlogical.com/rex/changelog?platform=server) describes the preview series.
The app uses the revision from each control connection. The table names the endpoints tested, without promising
every feature on intermediate builds. A server's policy, plugins and platform can further limit what it offers.

## Mobile workflows

| Area | Where to try it in Rexile | Android behavior |
| --- | --- | --- |
| Session navigation | Drag **+** to a session, swipe between panes and swipe back from the first pane. Pin frequently used tabs or choose **Next Waiting Agent**. | Phone navigation shows one pane at a time. A wide layout can show several. Activity distinguishes panes in the same tab. |
| Windows | Use **New Window** or **Move tab to new window**. Use **Close Window** to leave a task. | Each Android task has its own navigation and draft state. Both access the same server tabs. Android controls side-by-side placement and Recents. Closing a task leaves the shell running. |
| Layout | Use **Arrange panes** to resize, zoom, dock, float or move a pane. | The server owns the layout. A window showing the same shell shares its stream and terminal size. |
| Terminal | Toggle **Smooth Terminal Resizing**, search history, jump between prompts, select text or follow a link. | The optional preview uses a private Ghostty snapshot. Full-screen apps, images, searching, selected text and scrolled history keep the live grid. |
| Input | Use the key bar, hardware key sequences, joystick, composer, camera, system share sheet, file picker and drag from Android apps. | Drafts stay in memory per window, host and pane. Closing the window discards them. Keyboard behavior also depends on the Android IME. |
| Files | Open **Browse files**. Tap a folder to enter it and use the row menu to copy, insert, download or open an item. | The native palette works on both versions. On truncated listings, narrow the search with a prefix. Shell quoting depends on the destination shell. |
| Networking | Add a host over HTTP(S), the Android Tailscale app, built-in Tailscale or SSH. Import keys, choose them for each host or generate a device key. Use **Listening ports** or open a localhost link. | SSH supports P-256 and P-384 device keys. Availability and hardware backing depend on Android Keystore. Port forwarding is TCP and binds to the phone's loopback interface. |
| Automation | Open the command palette, bind actions in the server's init.lua, try a Lua prompt or enable Remote Control. | A single foreground window handles requests. A command that sends input waits for the requested pane's terminal view. The settings and actions have Android implementations. |
| Agent status | Open **Pane details** and expand the activity view. Enable **Keep Connected** and **Activity Notifications** to receive alerts in the background. | The details sheet shows child programs too. Notifications follow changes of the principal program. Android may suspend network access during sleep. |
| Restore | Read the resume information in **Pane details** and reconnect after a server restart. | Rex chooses which record to use. The sheet presents program and trust information and omits commands and environment values. |
| Appearance | Match Rex on the computer, tap a theme to apply it or hold it in Settings to compare. | Android uses its own font metrics, icon picker, app shortcuts and accessibility services. |

### Model and effort menus

**Model and Effort** was tried with the programs themselves, with an empty home, no network and a stand-in for the model.
Another version works if its menu reads the same. If not, Rexile says that it can't read it and sends nothing more.

| Program | Version | Coverage |
| --- | --- | --- |
| Claude Code | 2.1.358 | Model and effort on one page, with a draft in the prompt. Read at 30 to 150 columns. A question about switching in a long conversation wasn't seen. Rexile would stop there. |
| Codex | 0.180.0 | Model, then effort, then **More reasoning**, with an empty prompt. Read at 30 to 150 columns. A question about Plan mode wasn't tried. Rexile would stop there. |
| OpenCode | 2.3.0 | Not offered. Only a color marks the chosen line, and the same list searches as you type. Use the suggested keys. |
| Pi | 1.12.0 | Not offered. Its list searches as you type, and the effort is elsewhere. Use the suggested keys. |
| Gemini CLI | Not checked | Not offered. Its documentation doesn't describe the keys or what a choice changes. |

In a low pane, such as on a phone on its side, Claude Code leaves out the hint of what its keys do. Rexile can't read the
menu then. That happened at 14 rows with 60 columns or fewer. Codex was readable at 14 rows in every width.

### Android settings

- **General and interface.** Remote Control, the client label, icon, color scheme, theme tint, last-tab
  behavior and program backgrounds map to Android settings. Desktop sidebars depend on the available width.
- **Terminal and keyboard.** Font selection, size, line spacing, contrast, bold colors, cursor shape,
  thickness, rounding, blink and movement, scrolling and generated titles are local settings. The key bar
  configures characters, shortcut groups, repeat timing, symbols and haptics. The terminal and the composer
  have different text input requirements, particularly at password prompts.
- **Remote hosts.** The app stores its own SSH identities and host trust decisions. Tailscale settings
  cover built-in networking, the device VPN, the control server, preferred hostname and optional logs.
  An external sign-in flow and the routing decisions of an actual carrier require a physical-device check.
- **Diagnostics.** Developer settings expose live connection status, negotiated revision, session counts,
  reconnects, keymap problems and a copyable report.

### What the action check covers

`LiveServerTest.offersEveryActionWithItsArguments` checks 128 expected identifiers against the app registry,
submits the action schemas to `client.keymap` and checks a returned schema through `client.inspect`.
Individual workflows require separate UI tests.
The [keyboard guide](https://www.superlogical.com/rex/docs/customize/keyboard-shortcuts) and
[custom UI guide](https://www.superlogical.com/rex/docs/customize/custom-ui) cover the server side.

## API and integration boundaries

The [server API](https://www.superlogical.com/rex/docs/automate/server-api) and
[method reference](https://www.superlogical.com/rex/docs/reference/api) describe the interface.
The two test servers also supplied their own `/llms.txt` and `/api/help`. The stable server listed 82 control
methods and 25 creator methods. The preview listed 86 and 84 respectively. These are server inventories.
Many methods concern server administration, discovery or other clients.

| API area | Client behavior |
| --- | --- |
| Control and events | Bootstrap, attach, update session views, handle keymap and host changes, refresh stale state on lost events and reconnect with backoff. See [events](https://www.superlogical.com/rex/docs/reference/events). |
| Data | Use tickets, HELLO, RESUME and snapshots. A refused resume starts a fresh stream. For byte transfers verify close status and any advertised download size. See [protocol notes](protocol.md). |
| Layout and ownership | Create sessions, move and transfer tabs, manage splits and layers, take and release terminal sizes, request focus and undo recent closes. |
| Terminal | Process, title, cwd, size, colors, modes, history, ports, path completion, upload, download and clipboard. Terminal clipboard writes require foreground focus on the originating pane, including after reading chunks. |
| Files and viewer | Select the renderer using the block's advertised interface. The touch palette uses the block's current shortcuts for navigation, filters and presentation. It ignores disabled entries, unrelated methods and arbitrary arguments. |
| Agents | Read [program status](https://www.superlogical.com/rex/docs/build/program-status), progress and [program resume records](https://www.superlogical.com/rex/docs/build/program-resume). Agent hooks and [agent skills](https://www.superlogical.com/rex/docs/automate/agent-skill) run on the server machine. |
| Host management | Read the server's host list to suggest connections. Manage the Android host list and local Tailscale node independently. Server policies, plugin management, remote host records and server shutdown remain administrator tasks. |

### Remaining gaps and verification limits

- Relay pairing links are recognized. Completing relay device enrollment needs a documented, interoperable
  device handshake. Use [SSH or Tailscale](https://www.superlogical.com/rex/docs/linux/remote-access).
- Microphone and speaker passthrough still need a compatible media stream implementation. The preview
  advertises audio status, which by itself is insufficient for sending or playing samples.
- Multi-host sessions use the existing server path. Automatically connecting each block directly to a
  second server, cross-host drag and drop, and uploading directory trees through the filesystem tar interface
  remain open. File uploads use the terminal's batch mechanism.
- Custom cursor shader files and block interfaces without a terminal display need separate rendering work.
  A plugin can also expose actions that the touch palette does not yet understand.
- Android controls window placement, background scheduling, notification channels and keyboard services.
  Physical tablets, foldables, IPv6-only carriers, OEM background restrictions, Tailscale sign-in,
  drag permissions across apps and accessibility with TalkBack still need device checks.

## Verification record

At the time of these runs the Android suite contained 68 JVM tests and 73 device tests. The runs overlap.
They exercise the features on different server revisions and permission states.

| Run | Observed result |
| --- | --- |
| Debug JVM suite | 68 passed |
| Stable server, SSH enabled, notification permission granted | 68 passed out of the 71 device tests present at that point. Two preview-only cases and the permission refusal case skipped by design. |
| Preview live-server suite, notifications enabled | 31 passed including ordered input and the actual browser and viewer streams |
| Notification permission initially absent | The refusal case passed on a separate run. The service stayed off. |
| Focused reruns after adding folder downloads and file drops | 2 passed on the preview and 7 on stable, including the new archive and drop-input tests and the updated window test. |
| Final debug build after the Android Lint fixes | 30 passed, including all onboarding, native terminal and terminal input tests, plus archive export and action discovery on the stable server. |

Both ABI builds passed APK signature verification and the 16 KiB zip alignment check. The local release
variant uses the development signing key. The final debug lint report had zero errors, 35 warnings and six
hints. Warnings include icon resources, API targets, Compose conventions and Android KTX suggestions.

The archive test compares the file in Android Downloads with the downloaded bytes, including a nested dotfile.
The drag test checks accepted URI types and rejects mixed or text payloads. The multi-window UI test opens a real
second task and checks the originating shell is still there after it closes. To capture the test screens on the
isolated emulator, pass `-e captureWorkspace true` to that test. Images stay in the debug app's cache.

## Reproduce the checks

Run the [build and test steps](testing.md) on an isolated emulator. The integration run used Android 16
(API 36, x86_64), separate Linux Rex processes and a throwaway SSH server. To target one emulator when other
devices are attached, install the debug and test APKs with `adb -s SERIAL install -r` and run the following,
replacing SERIAL and PORT with the emulator serial and the local server port.

```sh
adb -s SERIAL shell am instrument -w \
  -e rexServer http://10.0.2.2:PORT \
  -e class dev.rexile.LiveServerTest \
  dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
```

Remove the class filter for the full suite. On an empty debug installation with notification permission,
add `-e testAlerts true` for the background notification check. Provide the parameters from
`scripts/test-ssh.sh` for the SSH checks. The viewer and ordered-input cases require the preview server.
The native tests cover snapshot isolation. The UI test `filesAndWindowFollowTheChosenPane` exercises file
navigation and opening and closing a second Android task.
