# Privacy

Rexile has no account, analytics, ads or crash reporting. Your Rex server receives the commands,
messages and files you send. Activity detection runs on the phone.

## Where it connects

| To | When |
| --- | --- |
| The servers you add | While Rexile is open, in the background with Keep Connected on, and for a moment when you answer an alert |
| Tailscale's servers, or your own control server | Only with the built-in Tailscale on. Its log upload is off unless you turn it on. |
| A web page | When you open a link |

If you use the Android Tailscale app, it manages the VPN connection, sign-in and device identity.
Rexile uses Android’s network connection. The built-in node has separate state and log settings.

[Tailscale's privacy policy](https://tailscale.com/privacy-policy) covers its service.

## What's stored on the phone

- Hosts, settings, pinned tab identifiers, themes and imported fonts in the app’s private storage
- Trusted SSH host keys, and the names and public halves of the SSH keys you import
- Passwords, passphrases and imported private keys, encrypted with a key in Android Keystore
- The state of the built-in Tailscale node, if you use it

Rexile can recognize activity in an agent’s title and recent terminal output. This happens on the device. The app
uses the connection to that computer to recheck a question before answering.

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
including on failure. On startup it checks for leftover transfer files older than a day. Android can reclaim
cache space earlier. A file saved directly to Downloads stays pending until the transfer checks pass.
If the transfer fails, Rexile asks Android to remove the pending entry.

## Permissions

| Permission | Why | When Android asks |
| --- | --- | --- |
| Network | To reach your servers | Never |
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
