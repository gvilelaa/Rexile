# Privacy

Rexile has no account, no analytics, no ads and no crash reporting. Its developer receives nothing from the app.

## Where it connects

| To | When |
| --- | --- |
| The servers you add | While Rexile is open, and in the background with Keep Connected on |
| Tailscale's servers, or your own control server | Only with the built-in Tailscale on. Its log upload is off unless you turn it on. |
| A web page | When you open a link |

[Tailscale's privacy policy](https://tailscale.com/privacy-policy) covers its service.

## What's stored on the phone

- Hosts, settings, themes and imported fonts, in the app's private storage
- Trusted SSH host keys
- Passwords, passphrases and imported private keys, encrypted with a key in Android Keystore
- The state of the built-in Tailscale node, if you use it

Composer drafts stay in memory and go when the window closes. Android's backups and device transfers leave the app's data
out. Uninstalling deletes it. Files you save to Downloads stay there.

## Permissions

| Permission | Why | When Android asks |
| --- | --- | --- |
| Network | To reach your servers | Never |
| Notifications | Alerts, and the notice that Android requires while staying connected | When you turn alerts on |
| Foreground service | Keep Connected | Never |
| Camera | Scanning pairing codes and taking photos for the composer | When you use it |
| Photos and videos | The row of recent photos in **Add to message** | When you open it |
| Vibration | Haptic feedback | Never |

Notifications can show the last reply of an agent. To keep it off the lock screen, use Android's notification settings.
