# Troubleshooting

[Connections](#connecting) · [Alerts](#alerts) · [Terminal](#the-terminal) · [Installation](#installing)

Open **Settings > Developer > Diagnostics**. Find the affected host and check the route and last error.
After changing the connection settings, tap **Reconnect** to retry immediately.

## Connecting

### The tailnet blocks this phone

The built-in Tailscale is a device of its own, apart from the Tailscale app. If your tailnet has custom access rules, let
that device reach the server. The error names the device, its address and the port, and **Access rules** opens the page to
change them.

### The phone signed in to Tailscale but can't join

If your tailnet requires device approval, approve Rexile’s node in the
[admin console](https://login.tailscale.com/admin/machines).

### "This address answered with HTTP …, so it isn't a Rex server"

Something else is listening at that address. Check the port. Rex's own is 7297.

### SSH says the host key isn't trusted

Compare the fingerprint with the server administrator over a trusted channel. If a reinstall or key
rotation explains the change, remove the old entry in **Settings > Remote Hosts > SSH Key** and
reconnect. Stop if you cannot verify the new fingerprint.

### The pairing code isn't supported

Codes that start with `rex://pair?a=` use Rex's relay, which has no public device handshake. Pair with
`rex server tailscale pair`, or use SSH.

### A server shows as offline

Rexile goes on trying, further and further apart. A change of network makes it try at once, and so does **Reconnect** in
Diagnostics.

## Alerts

### No alerts when Rexile is closed

Check, in this order:

1. **Settings > Notifications**: **Activity Notifications**, the kind of alert and **Keep Connected** are on.
2. Android's settings allow Rexile's notifications. The test alert shows whether they arrive.
3. Android isn't restricting the app's battery use. Some manufacturers stop background apps early.

### A question has no answer buttons

Open the pane and read the current prompt. Authentication requests and questions detected from
terminal text require review. A command too long to show in full cannot be approved from the alert.
See [how Rexile checks answers](user-guide.md#alerts).

### Alerts arrive but don't pop up

Android decides that for each kind. **Sounds and pop-ups** in **Settings > Notifications** opens its settings.

### An alert came late

While the phone sleeps, Android can hold back the network. Rexile checks about every 15 minutes.

## The terminal

### The terminal has the wrong size

Another client is showing it. Open it again on the device where you want it to fit. See
[Sharing a terminal](user-guide.md#sharing-a-terminal-with-your-computer).

### The theme doesn't follow the computer

Rex needs a terminal open on the computer, because Rexile reads its colors from there. Choosing a theme by hand turns
**Match Rex on Your Computer** off.

### I only wanted to preview a theme

Tapping a theme applies it and disables automatic matching. Re-enable **Match Rex on Your Computer**
to follow the host again. To preview, hold a theme in **Settings > Themes** or choose **Compare themes**.

### The keyboard changes what I type

Turn off **Autocorrect** in **Settings > Keyboard**. **Incognito Keyboard** there asks the keyboard not to learn from
what you type.

## Installing

### "App not installed"

1. Check for **Android 10 or later** and a **64-bit ARM** processor.
2. Compare the installed version with the download. After a pre-release, you may need to wait for
   a newer stable build.
3. [Check the signing certificate](../SECURITY.md#check-that-an-apk-is-genuine). Android rejects an
   update signed with an unrelated key, including a locally signed build.

Uninstalling removes saved hosts, credentials and settings. Make sure you can reconnect before doing so.

## Still stuck?

[Open an issue](https://github.com/gvilelaa/Rexile/issues/new/choose) with the version from **Settings > About > Copy
version info**. **Copy debug info** in Diagnostics helps too. It has server addresses, so remove those first. It has no
passwords, keys or terminal text.
