# Privacy

Rexile has no account, analytics, ads or crash reporting. Your Rex server receives the commands,
messages and files you send. Activity detection runs on the phone.

## Where it connects

| To | When |
| --- | --- |
| The servers you add | While Rexile is open, in the background with Keep Connected on, and for a moment when you answer an alert |
| Tailscale's servers, or your own control server | Only with the built-in Tailscale on. Its log upload is off unless you turn it on. |
| `api.github.com` | Only when you tap **Check for updates**. See [below](#checking-for-updates). |
| A web page | When you open a link |

If you use the Android Tailscale app, it manages the VPN connection, sign-in and device identity.
Rexile uses Android’s network connection. The built-in node has separate state and log settings.

[Tailscale's privacy policy](https://tailscale.com/privacy-policy) covers its service.

### Checking for updates

**Settings > About > Check for updates** asks GitHub for the public list of Rexile releases. Rexile never checks by itself
and has no setting for that. It doesn't download or install anything either: the links open in your browser.

The request is the same from every phone. It names the app (`User-Agent: Rexile`) and asks for the last 30 releases.
It has no installed version, channel, phone model, account, cookie or identifier, and nothing about your hosts or settings.
Rexile compares the versions on the phone.

GitHub still sees your IP address, the time and technical details of the encrypted connection, as with any website. Its
[privacy statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement) covers that.
The request uses the phone's own network, with any VPN that's on, and never a host or the built-in Tailscale.

The answer stays in memory until Rexile closes. Only the choice to **Include Previews** is saved.

## What's stored on the phone

- Hosts, settings, pinned tab identifiers, themes and imported fonts in the app’s private storage
- Trusted SSH host keys, and the names and public halves of the SSH keys you import
- Passwords, passphrases and imported private keys, encrypted with a key in Android Keystore
- The state of the built-in Tailscale node, if you use it

Rexile can recognize activity in an agent’s title and recent terminal output. This happens on the device. The app
uses the connection to that computer to recheck a question before answering.

### Typing

With **Autocorrect** on, the terminal keeps up to 512 UTF-16 units of the line you're typing in memory, so that the keyboard
can correct them. **Off** and **Literal** keep none of it, and neither does a password prompt that Rexile detects. They only
count how many code units each of the last 512 characters had, so that an emoji can be deleted whole. In every mode, such
a prompt asks the keyboard not to learn. Whether it complies is up to the keyboard.

### Drafts and history

The composer keeps drafts and the last 20 sent messages per pane in memory until the window closes.
It skips message history at hidden-input prompts and when **Incognito Keyboard** is on.

Android backups and device transfers exclude app data. Uninstalling removes that data.
Files already saved to Downloads remain on the device.

### Connection history

For each host, Diagnostics lists the last 100 changes of its connection since Rexile started: the kind of network, trips
to the background and how each terminal came back. The list stays in memory and only leaves the phone if you copy it.
The copy numbers hosts and terminals. It has no names, addresses, server messages or terminal text.

### Attachments and downloads

Rexile keeps temporary copies in its private cache for the camera, pasted pictures, uploads from document
providers and files opened or shared with other apps. It removes temporary upload copies after a transfer,
including on failure. A JPEG copy of a photo has no location, camera details or embedded preview. An original goes
with whatever Android hands over, which can include the location. On startup it checks for leftover transfer
files older than a day. Android can reclaim cache space earlier. A file saved directly to Downloads stays pending until the transfer checks pass.
If the transfer fails, Rexile asks Android to remove the pending entry.

## Permissions

| Permission | Why | When Android asks |
| --- | --- | --- |
| Network | To reach your servers | Never |
| Nearby devices | To reach servers on your own Wi-Fi or Ethernet network, from Android 17 on | Never. Android allows it by itself, and you can turn it off in its settings. |
| Notifications | Alerts, and the notice that Android requires while staying connected | When you turn alerts on |
| Live notifications | The progress of an agent in the status bar, from Android 16 on | Never |
| Foreground service | Keep Connected | Never |
| Camera | Scanning pairing codes and taking photos for the composer | When you use it |
| Photos and videos | The row of recent photos in **Add to message** | When you open it |
| Vibration | Haptic feedback | Never |

## Notification privacy

Alerts can contain an agent’s last reply, a question or a command awaiting approval. Use Android’s
lock screen settings to hide sensitive content. Rexile keeps the question with the notification to
[check that it still matches](user-guide.md#alerts) before sending an answer to the host.
