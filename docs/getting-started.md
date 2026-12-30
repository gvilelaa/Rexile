# Getting started

Use a **64-bit ARM phone or tablet running Android 10 or later**.
For live sessions, [install Rex on your computer](https://www.superlogical.com/rex/docs/installation).
See [tested server versions](parity.md#which-server-do-i-need) if you need file viewers or block shortcuts.

## 1. Install Rexile

1. On the phone, download the APK ending in `-arm64-v8a.apk` from the
   [latest release](https://github.com/gvilelaa/Rexile/releases/latest).
2. Open it. Android may ask you to allow installations from your browser or file manager.

The [0.10.0 release candidate](https://github.com/gvilelaa/Rexile/releases/tag/v0.10.0-rc.2)
adds the interactive demo described below. On [0.9.1](https://github.com/gvilelaa/Rexile/blob/v0.9.1/docs/getting-started.md),
go straight to pairing. Android blocks downgrades, so choose the stable APK if you want to stay on that channel.

To update, install the newer APK over the old one. Hosts and settings stay. To check a download first, see
[Check that an APK is genuine](../SECURITY.md#check-that-an-apk-is-genuine).

## 2. Connect

Tap **Get started** to try answering an agent before connecting. The example runs on the phone and sends nothing
to a computer. **Skip the tour** takes you straight to connection options. Use **Not now** to finish later, or
replay the steps from **Settings > Setup Guide**.

| If you have… | Choose |
| --- | --- |
| A tailnet | [Scan the code](#with-tailscale) |
| An SSH login on the computer running Rex | [SSH](#with-ssh) |
| A Rex URL or a reverse proxy | [Address](#with-an-address) |

### With Tailscale

Use this route if the computer is on a tailnet. Rexile can join it as a separate device.

1. On the server:

   ```sh
   rex server tailscale on
   rex server tailscale pair
   ```

2. In Rexile, tap **Scan the code**. A code from Rex connects right away. One with any other web address asks first.
   Without a camera at hand, **From a picture** reads a screenshot of the code, and **Paste a link instead** takes the
   link itself.
3. If the phone isn't on your tailnet yet, Rexile offers to sign in to its built-in Tailscale. It needs neither the
   Tailscale app nor Android's VPN.

The built-in Tailscale joins as a device of its own. If your tailnet has custom access rules, they have to let it reach
the server.

### With SSH

1. In the setup, choose **SSH** and type a login the way you would in a shell: `you@host`, `you@host:2222`, or a whole
   `ssh` command with `-p`.
2. Enter a password, import a private key or create a key on the phone. For a new key, add its public half to the server’s `authorized_keys`.
3. Compare the fingerprint that Rexile shows with the server's, and confirm it.

Check the user, host and port under the login field. Use the separate field for passwords.
Changing the login clears the password. Rexile finds the Rex socket on its own. Jump hosts and proxies are in
the host's settings.

### With an address

Choose **Address** and type a URL or the name of the computer. Rexile tries HTTPS first, then Rex's own port, 7297.

> [!WARNING]
> `http://` isn't encrypted. Use it only inside a tailnet or a network you trust.

## 3. Choose when to be alerted

Once you're connected, the setup asks when Rexile should alert you. **Wherever I am** turns on Activity Notifications and
Keep Connected, and Android asks for permission. [Alerts](user-guide.md#alerts) explains the choices.

## Check the connection

Open a shell on the computer, then find the same tab on the phone. Run `pwd` in a Unix shell or
`Get-Location` in PowerShell to check the working directory. If the host is offline, open
**Settings > Developer > Diagnostics** and [check the route](troubleshooting.md#connecting).

Next, [find an agent](user-guide.md#sessions-and-agents) or [try the command palette](user-guide.md#key-bindings-the-palette-and-remote-control).
