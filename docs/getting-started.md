# Getting started

Use a **64-bit ARM phone or tablet running Android 10 or later**.
For live sessions, [install Rex on your computer](https://www.superlogical.com/rex/docs/installation).
See [tested server versions](compatibility.md#which-server-do-i-need) if you need file viewers or block shortcuts.

## 1. Install Rexile

1. On the phone, download the APK ending in `-arm64-v8a.apk` from the
   [latest release](https://github.com/gvilelaa/Rexile/releases/latest).
2. Open it. Android may ask you to allow installations from your browser or file manager.

The [0.10.0 release candidate](https://github.com/gvilelaa/Rexile/releases/tag/v0.10.0-rc.3)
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
| Tailscale already connected on Android | [Use the Tailscale app](#use-the-tailscale-app) |
| A tailnet and no Android VPN slot to spare | [Use built-in Tailscale](#use-built-in-tailscale) |
| An SSH login on the computer running Rex | [SSH](#with-ssh) |
| A Rex URL or a reverse proxy | [Address](#with-an-address) |

### With Tailscale

Both options use the same Rex pairing code. On the computer running Rex, run the following.

```sh
rex server tailscale on
rex server tailscale pair
```

Choose how the phone reaches the tailnet below. For either option, **Scan the code** reads a QR code,
**From a picture** reads a screenshot and **Paste a link instead** accepts the pairing link.
You can also enter the server’s tailnet URL under **Address** or use **SSH** with a tailnet hostname
such as `you@studio.example.ts.net`.

#### Use the Tailscale app

1. Open Tailscale on Android and connect to the tailnet that can reach your computer.
2. In Rexile, leave **Settings > Tailscale > Use Built-in Tailscale** off.
3. Scan the code. If Rexile offers a separate sign-in, tap **I use the Tailscale app**.

The connection uses your phone’s existing Tailscale identity. Keep the Android Tailscale connection
active for as long as you need access, including for [background alerts](user-guide.md#alerts).

#### Use built-in Tailscale

1. Scan the code in Rexile and sign in to Tailscale when prompted. If you already finished setup,
   enable **Settings > Tailscale > Use Built-in Tailscale**.
2. Complete sign-in in your browser and return to Rexile. If your tailnet requires approval,
   ask an administrator to approve the new device.

Only Rexile uses this node. It has its own identity and access rules, even when you use the same account
in the Android Tailscale app. Android’s VPN slot stays available for another VPN.

### With SSH

1. In the setup, choose **SSH** and type a login the way you would in a shell: `you@host`, `you@host:2222`, or a whole
   `ssh` command with `-p`.
2. Enter a password, import a private key or create a key on the phone. For a new key, add its public half to the server’s `authorized_keys`.
3. Compare the fingerprint that Rexile shows with the server's, and confirm it.

Check the user, host and port under the login field. Use the separate field for passwords.
Changing the login clears the password. Rexile finds the Rex socket on its own. Jump hosts and proxies are in
the host's settings. The saved password goes only to the host itself, never to its jump hosts, which sign in with keys
or ask you.

You can import several private keys in **Settings > Remote Hosts > SSH Keys**. Under **Sign in with**, each host's
settings say which ones it gets, and its jump hosts get the same. A new host starts with this device's own key only.
Servers allow a limited number of tries, so turn on just the keys that a host needs. Removing a key first says which
hosts sign in with it.

After an update from a version with a single imported key, your hosts go on using it until you change that.

If the login works but Rex isn't running, Rexile offers to run `rex server start` there. It never does that without
asking, unless you tick **Always start it on this host** or turn on **Start Rex if it's stopped** in the host's settings,
and only while the app is open. It doesn't install Rex.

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
