# Getting started

You need:

- A phone or tablet with **Android 10 or later** and a 64-bit ARM processor
- A computer that runs a [Rex](https://www.superlogical.com/rex/docs/installation) server, 1.0.1 or later

## 1. Install Rexile

1. On the phone, download `rexile-X.Y.Z-arm64-v8a.apk` from the
   [latest release](https://github.com/gvilelaa/Rexile/releases/latest).
2. Open it. Android asks once whether your browser or file manager may install apps.

To update, install the newer APK over the old one. Hosts and settings stay. To check a download first, see
[Check that an APK is genuine](../SECURITY.md#check-that-an-apk-is-genuine).

## 2. Connect

Tap **Get started** to try answering an agent before connecting. The example runs on the phone and sends nothing
to a computer. **Skip the tour** takes you straight to connection options. Use **Not now** to finish later, or
replay the steps from **Settings > Setup Guide**.

### With Tailscale

This is the shortest way, and works from any network.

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
2. Import a private key, or create one on the phone and add its public half to the server's `authorized_keys`.
3. Compare the fingerprint that Rexile shows with the server's, and confirm it.

Check the user, host and port under the login field. Enter a password in the separate password field if needed.
Changing the login clears the password. Rexile finds the Rex socket on its own. Jump hosts and proxies are in
the host's settings.

### With an address

Choose **Address** and type a URL or the name of the computer. Rexile tries HTTPS first, then Rex's own port, 7297.

> [!WARNING]
> `http://` isn't encrypted. Use it only inside a tailnet or a network you trust.

## 3. Choose when to be alerted

Once you're connected, the setup asks when Rexile should alert you. **Wherever I am** turns on Activity Notifications and
Keep Connected, and Android asks for permission. [Alerts](user-guide.md#alerts) explains the choices.

## Next

- [User guide](user-guide.md)
- [Troubleshooting](troubleshooting.md), if something didn't work
