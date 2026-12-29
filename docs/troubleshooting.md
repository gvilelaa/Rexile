# Troubleshooting

**Settings > Developer > Diagnostics** shows each connection, its route and its last error, and has a button to reconnect.

## Connecting

### The tailnet blocks this phone

The built-in Tailscale is a device of its own, apart from the Tailscale app. If your tailnet has custom access rules, let
that device reach the server. The error names the device, its address and the port, and **Access rules** opens the page to
change them.

### The phone signed in to Tailscale but can't join

Your tailnet approves new devices by hand. Approve the phone in the
[admin console](https://login.tailscale.com/admin/machines).

### "This address answered with HTTP …, so it isn't a Rex server"

Something else is listening at that address. Check the port. Rex's own is 7297.

### SSH says the host key isn't trusted

You turned the key down, or it's no longer the one you confirmed. If the server was reinstalled, that's expected: remove
its trusted key in **Settings > Remote Hosts > SSH Key** and connect again. If it wasn't, find out why before you accept a new one.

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

### The keyboard changes what I type

Turn off **Autocorrect** in **Settings > Keyboard**. **Incognito Keyboard** there asks the keyboard not to learn from
what you type.

## Installing

### "App not installed"

- The APK is older than the installed version. Android doesn't go back. Uninstalling first works, but deletes your hosts
  and settings.
- The installed app has another signature, such as one you built yourself. Uninstall it first.
- The device isn't 64-bit ARM, or has Android 9 or earlier.

## Still stuck?

[Open an issue](https://github.com/gvilelaa/Rexile/issues/new/choose) with the version from **Settings > About > Copy
version info**. **Copy debug info** in Diagnostics helps too. It has server addresses, so remove those first. It has no
passwords, keys or terminal text.
