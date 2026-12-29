# Privacy

Rexile has no account, no analytics, no ads and no crash reporting. Its developer receives nothing from the app.

## Where it connects

| To | When |
| --- | --- |
| The servers you add | While Rexile is open, in the background with Keep Connected on, and for a moment when you answer an alert |
| Tailscale's servers, or your own control server | Only with the built-in Tailscale on. Its log upload is off unless you turn it on. |
| A web page | When you open a link |

[Tailscale's privacy policy](https://tailscale.com/privacy-policy) covers its service.

## What's stored on the phone

- Hosts, settings, pinned tab identifiers, themes and imported fonts in the app’s private storage
- Trusted SSH host keys
- Passwords, passphrases and imported private keys, encrypted with a key in Android Keystore
- The state of the built-in Tailscale node, if you use it

Rexile can recognize activity in an agent’s title and recent terminal output. This happens on the device. The app
uses the connection to that computer to recheck a question before answering.

Composer drafts and the last 20 messages sent from each pane stay in memory until the window closes. Messages
aren’t remembered at a prompt that hides what’s typed, or with Incognito Keyboard on. Android's backups and device transfers leave the app's data
out. Uninstalling deletes it. Files you save to Downloads stay there.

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

Notifications can show the last reply of an agent, and what a program asks, such as the command it wants to run. To keep
that off the lock screen, use Android's notification settings. What you answer or write in a notification goes to the
server that the program runs on, and nowhere else. A question travels inside its notification, so that the answer can be
checked against it, and goes with it.
