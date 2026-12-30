# Troubleshooting

[Connections](#connecting) · [Alerts](#alerts) · [Terminal](#the-terminal) · [Installation](#installing)

Open **Settings > Developer > Diagnostics**. Find the affected host and check the route and last error.
After changing the connection settings, tap **Reconnect** to retry immediately.
**Connection History** shows when the connection dropped, why, and how each terminal came back.

## Connecting

### Tailscale works on my phone but Rexile cannot connect

Check **Settings > Tailscale > Use Built-in Tailscale**. The two routes use different devices on
the tailnet, so approving one does not grant the other access.

- **Using the Android Tailscale app** — Leave the switch off. Connect the app to the correct tailnet
  and make sure its VPN includes Rexile. Tap **I use the Tailscale app** if setup offers sign-in.
  Diagnostics can show **Direct** for a web address because Android handles the VPN.
- **Using built-in Tailscale** — Turn the switch on. Check the account, device name and address in
  Rexile’s Tailscale settings. If approval is required, approve that node in the
  [admin console](https://login.tailscale.com/admin/machines).

Check the tailnet rules for the device you chose, the server and the destination port.
Then tap **Reconnect** in Diagnostics. See [both setup paths](getting-started.md#with-tailscale).

### "This address answered with HTTP …, so it isn't a Rex server"

Something else is listening at that address. Check the port. Rex's own is 7297.

### Android isn't letting Rexile use your local network

From Android 17 on, an app needs a permission to reach other devices on your Wi-Fi or Ethernet network. Android gives it
to Rexile by itself, but it can be turned off. Open Android's settings for Rexile and allow **Nearby devices** under
**Permissions**. Rexile tries again when you come back.

Android drops the connection without an error, so it looks the same as a server that's off. Rexile says this when the
permission is missing and nothing answers at a local address, so check that the computer is on too. A server that you
reach through a tailnet, another VPN or the internet doesn't need the permission. If you go through a jump host or a
proxy, what counts is where that one is.

### SSH says the host key isn't trusted

Compare the fingerprint with the server administrator over a trusted channel. If a reinstall or key
rotation explains the change, remove the old entry in **Settings > Remote Hosts > SSH Keys** and
reconnect. Stop if you cannot verify the new fingerprint.

### SSH refuses the sign-in

Open the host's settings and check **Sign in with**. The host only gets the keys that are on there. Their public halves,
which **SSH Keys** can copy, belong in `~/.ssh/authorized_keys` on the server and on each jump host. "Too many tries"
means that the server hung up before it saw the right key, so turn the others off for that host.

If a key says **This device can't open it**, Android no longer has what encrypted it. Import the same key again, and
check **Sign in with** for the hosts that use it.

### SSH signs in but can't find the Rex socket

Rexile asks a login shell on the server, and gives up after 20 seconds or 64 KiB of output. Check what the login shell
runs and prints, or skip the question by adding the socket's path to the address. `rex whoami` on the server shows it
under `endpoint`, as in `ssh://you@host/run/user/1000/rex/server.sock`.

### SSH signs in but Rex isn't running

Rexile looks for `rex` on the login shell's PATH, in `~/.local/bin`, `/opt/homebrew/bin` and `/usr/local/bin`.

| It says | What to do |
| --- | --- |
| Rex isn't running there | Tap **Try again** to be asked about starting it, or run `rex server start` on the computer. After a **Not now**, Rexile keeps looking for the server and doesn't ask again by itself. |
| Rex isn't installed for that user | [Install it](https://www.superlogical.com/rex/docs/installation), or add the socket's path to the address if it's elsewhere. |
| That user isn't allowed to open the socket | Another user runs the server, or its socket belongs to a group that you aren't in. Rexile doesn't start a second one. |
| No socket, or no server, at the path in the address | Correct the path or leave it out. Rexile never uses another one instead. |
| That server is set up to be started by hand | The computer sets `REX_SERVER` or `REX_AUTOSTART=0`. Start the server there the way it's meant to be. |
| Rex was told to start, but doesn't answer yet | Rexile waited 45 seconds and keeps looking. `rex server logs` on the computer has the reason. |

On Linux, a server that you started this way can end once you're signed out everywhere. `loginctl enable-linger` prevents
that. See [Rex's notes on SSH](https://www.superlogical.com/rex/docs/linux/remote-access#ssh).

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

### How much data does Keep Connected use?

Less than 1 MB a day for each server while nothing happens. An agent adds about 2 MB for each hour that it works, mostly
because it keeps changing its title. What programs print isn't downloaded while Rexile is off screen. Tailscale adds
traffic of its own.

With **Keep Connected** off, all of this ends 20 seconds after you leave, and so do the alerts.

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

Set **Autocorrect** to **Off** in **Settings > Keyboard**. If two spaces still become a full stop, or paths come out
wrong, choose **Literal**. It [gives up swiping, dictation and emoji](user-guide.md#typing-on-a-phone) on some
keyboards. **Incognito Keyboard** there asks the keyboard not to learn from
what you type.

## Installing

### "App not installed"

1. Check for **Android 10 or later** and a **64-bit ARM** processor.
2. Compare the installed version with the download. After a pre-release, you may need to wait for
   a newer stable build.
3. [Check the signing certificate](../SECURITY.md#check-that-an-apk-is-genuine). Android rejects an
   update signed with an unrelated key, including a locally signed build.

Uninstalling removes saved hosts, credentials and settings. Make sure you can reconnect before doing so.

### Check for updates finds nothing

- A pre-release is often newer than the latest stable version. Turn on **Include Previews** to look for newer ones too.
- GitHub limits how many checks can come from one network in an hour. Rexile shows when to try again.
- If the check keeps failing, look at the [releases page](https://github.com/gvilelaa/Rexile/releases) in a browser.

## Still stuck?

[Open an issue](https://github.com/gvilelaa/Rexile/issues/new/choose) with the version from **Settings > About > Copy
version info**. **Copy debug info** in Diagnostics helps too. It has server addresses, so remove those first. It has no
passwords, keys or terminal text. For a connection that drops or comes back late, add **Connection History > Copy history**
for that host. That one has no names or addresses.
