# Security policy

[Report a vulnerability privately](https://github.com/gvilelaa/Rexile/security/advisories/new) ·
[Check an APK](#check-that-an-apk-is-genuine) · [Data and permissions](docs/privacy.md)

## Supported versions

Only the latest stable release gets fixes. Pre-releases get them in the next pre-release or stable version.

## Report a vulnerability

Please **don't open a public issue**.

Use **[Report a vulnerability](https://github.com/gvilelaa/Rexile/security/advisories/new)** in the repository's Security
tab. If that page isn't available to you, open an issue that says only that you have a security report and asks for a
private channel. Leave out every detail.

A good report has the Rexile version, the Android version, how the phone reaches the server, the steps, and what an
attacker gains. Remove real addresses, keys and terminal output.

Rexile is maintained in spare time, so there's no guaranteed response time and no bounty. You'll be credited in the
release notes unless you'd rather not be.

## What's in scope

- The app, its embedded Tailscale node (`tsbridge`) and its native terminal bridge
- Secrets that leave the phone, or that another app can read
- Output from a server, a program or a link that makes Rexile do something you didn't ask for
- Host key checks, sign-ins and the choice of route
- The published APKs and the scripts that build them

Problems in the Rex server or its own apps go to [Superlogical](https://www.superlogical.com/rex). Problems in Ghostty,
Tailscale, JSch or another library go to that project, but do say so here if Rexile makes them worse.

## How Rexile protects you

| Risk | What Rexile does |
| --- | --- |
| Someone reads the app's files | Secrets are encrypted with AES-256-GCM, with a key that stays in Android Keystore. Backups and device transfers leave the app's data out. |
| A device SSH key gets copied | The P-256 or P-384 key is created in Android Keystore, in secure hardware where the phone has it, and can't be exported. |
| A server learns about your other logins | Each host, with its jump hosts, only gets the SSH keys that you chose for it. |
| A server pretends to be another | SSH host keys are trusted only after you confirm the fingerprint. A key that changes is refused. |
| Another app uses the embedded Tailscale node | Its SOCKS5 proxy listens on loopback only and asks for credentials. |
| A link hides where it goes | Rexile asks first when a link's text names another site or when it opens another app. |
| A false update leads to another app | The update check asks only GitHub’s API over HTTPS and refuses redirects to other servers. Its links are made from the version number and always lead to this repository. You install the APK yourself, and Android refuses one with another signature. |
| A program sets the clipboard | A terminal can write to it only while its pane is on screen and in front. |
| Another device controls the phone's app | Remote Control is off until you turn it on. |

### What it can't protect

- **Tailnet identity.** The Android Tailscale app and Rexile’s built-in node can have different access
  permissions. [Choose the intended route](docs/getting-started.md#with-tailscale) and check which
  device has access to the server.
- **Plain HTTP on an open network.** `http://` is allowed because Rex uses it inside tailnets, which encrypt the traffic
  themselves. Anywhere else, use HTTPS, SSH or Tailscale.
- **A server you don't trust.** Whoever runs the server sees what you type and send there.
- **Other apps on the phone.** Loopback TCP ports are shared. Any app with network access can
  use an open forward. Only forward services you trust local apps to reach. Link forwards expire
  after 30 minutes. Close longer-lived forwards from **Close Port Forward** when you finish.
  Link forwards use a random loopback IP and port to reduce browser origin reuse. These addresses
  are not credentials. Saved forwards still share the localhost hostname, including its cookies.
  Avoid reusing a saved address across sites with different levels of trust.
- **An unlocked phone.** Rexile has no lock of its own.

## Check that an APK is genuine

Download the APK and `SHA256SUMS.txt` from the same [release](https://github.com/gvilelaa/Rexile/releases).
Put both files in an empty directory. The checksum verifies the download. To verify the signer,
compare the certificate SHA-256 digest printed by `apksigner` with the release fingerprint below.

```
SHA-256: 8e15c24ad52480fc44a76d879f66e0646b4ea3d43363ba81a6c79138e93ec080
```

```sh
sha256sum -c SHA256SUMS.txt
apksigner verify --print-certs rexile-*-arm64-v8a.apk
```

If either check fails or the certificate digest differs, stop before installing and [report the discrepancy](#report-a-vulnerability).
