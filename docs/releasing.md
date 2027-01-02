# Releasing

[Version numbers](#version-numbers) · [Channels](#channels) · [Release checklist](#cut-a-release) · [Hotfixes](#rules)

The [release script](../scripts/release.sh) reads `appVersion` from
[app/build.gradle.kts](../app/build.gradle.kts). It creates a signed ARM64 APK and checksum in
`dist/`. The publish step creates a GitHub draft for manual review.

## Version numbers

Rexile follows [Semantic Versioning](https://semver.org). What a release changes for the person
using it decides which part goes up:

| Number | When | Commits since the last release |
| --- | --- | --- |
| Patch, 0.5.1 to **0.5.2** | The same app, but faster, steadier or fixed | No `feat` |
| Minor, 0.5.2 to **0.6.0** | Something new to use | At least one `feat` |
| Major, to **1.0.0** | A deliberate step, such as the first stable version or a change that loses settings | A `!` after the type |

If in doubt, choose the smaller one. While the first number is 0, anything may still change between releases.

The version is written once, as `appVersion` in `app/build.gradle.kts`. Android's `versionCode` comes from it:
`MAJOR × 1000000 + MINOR × 10000 + PATCH × 100 + stage`.

| Channel | Version | Stage | `versionCode` for 0.9.0 |
| --- | --- | --- | --- |
| Alpha | `0.9.0-alpha.1` | 1 to 29 | 90001 |
| Beta | `0.9.0-beta.1` | 31 to 59 | 90031 |
| Release candidate | `0.9.0-rc.1` | 61 to 89 | 90061 |
| Stable | `0.9.0` | 99 | 90099 |

Minor and patch numbers range from 0 to 99. Each pre-release channel accepts numbers 1 through 29.
For example, `0.10.0-rc.2` has version code `100062` and `0.10.0` has `100099`.

## Channels

| Channel | What it's for | Who installs it | Move on when |
| --- | --- | --- | --- |
| Alpha | New work that may be unfinished or broken | You, on an emulator or a spare device | Everything planned for the version is in |
| Beta | Finished features that need real use | People who accept bugs | A few days of daily use turn up no crash, lost input or lost data |
| Release candidate | What you expect to ship | The same people | Nothing has to change. Any change makes a new candidate |
| Stable | Everyone's version | Everyone | |

Channels are optional. A patch with a small fix can go straight to stable. Use at least a release candidate for changes
to signing, stored settings and secrets, or how connections are made, because those are hard to take back.

Alpha, beta and candidates are marked **Pre-release** on GitHub, so **Latest** always points at a stable version. All
channels share one app ID. Android refuses to go from a newer version to an older one, so whoever installs a
pre-release stays on it until something newer comes out. Uninstalling to go back loses the app's data.

## Names

| What | Name |
| --- | --- |
| Tag | `v0.9.0-beta.1` |
| Release title | `Rexile v0.9.0-beta.1` |
| APK | `rexile-0.9.0-beta.1-arm64-v8a.apk` |
| Checksum | `SHA256SUMS.txt` |
| Release branch, when one is needed | `release/0.9.0` |

Only the arm64 APK is published.

**Settings > About > Check for updates** depends on these names. It reads the version from the tag, skips tags in any
other form, counts a release as stable only if it isn't marked **Pre-release**, and links to the APK if one has exactly
this name. It reads the 30 newest releases, without signing in, so it works only while the repository is public.

## Cut a release

Before starting, check that the [native libraries](building.md#build) are current, the
[signing configuration](building.md#signing) is available and GitHub CLI is authenticated.
The script refuses an existing remote tag.

1. While working, write what changes for the person using the app under `[Unreleased]` in `CHANGELOG.md`, in the same
   pull request or commit series as the change.
2. Set `appVersion`. For a stable release, rename `[Unreleased]` to `[X.Y.Z] - YYYY-MM-DD`, start an empty
   `[Unreleased]` above it and update the links at the bottom. Pre-releases leave the changelog as it is.
   Start each section with a sentence or two on what the release is about, on one line, because GitHub's release page keeps
   every line break. `scripts/release.sh notes` previews the result.
3. Commit as `chore(release): prepare Rexile X.Y.Z`.
4. Push the release commit. CI runs the [connected tests](testing.md#connected-tests) with everything else.
5. Meanwhile, run `scripts/release.sh`. It runs the unit tests, builds, signs and writes the checksums.
6. Install the APK over the last stable one and check that the hosts and settings are still there.
7. With a clean working tree at the upstream tip, run `scripts/release.sh publish`. It verifies the checksum, waits for CI to pass on that commit, pushes the annotated tag and uploads the draft.
8. Read the draft on GitHub and publish it.

## Moving to API 37

Raising `targetSdk` to 37 turns off the local network until the person allows it, so hosts on a home network stop
connecting after the update. Read Android's [guide](https://developer.android.com/privacy-and-security/local-network-permission)
and its [definition of a local network](https://developer.android.com/privacy-and-security/local-network-definition) again
first. Do all of this in the same release, and try it on a device with Android 17 or later:

1. Declare `ACCESS_LOCAL_NETWORK` in the manifest. Android's guide says not to while the target is 36 or lower.
2. Ask for it when someone connects to, tests or adds a host whose first hop is on the local network. `LocalNetwork` and
   `Router.firstHop` know which ones are. Don't ask for tailnet, VPN, internet or loopback addresses.
3. Ask only from a tap in a visible window. Alerts, `ConnectionService`, automatic reconnects and the start of the app may
   only show the error.
4. After the update, existing hosts have no permission and nobody tapped anything. Show the error on the host with a
   button that asks.
5. After a refusal, the button opens Android's settings for Rexile once Android no longer asks, as `NotificationAccess`
   does. Rexile already tries again when it's back on screen.
6. The built-in Tailscale node needs the permission only for a control server on the local network and for direct paths to
   devices there. Without it, check that peers still connect through a relay.
7. Check what happens to a `.local` name, a name from the router's DNS, a VPN with a subnet of its own and an address
   behind a second router. Android's documentation and its source don't agree on the last two.
8. Update the permission table in [Privacy](privacy.md#permissions) and [Troubleshooting](troubleshooting.md#connecting).

`android_getnetworkblockedreason` in the NDK, new in API 37, names the reason for a blocked socket. It could replace the
guess in `LocalNetwork`, but needs the file descriptor before the socket closes.

## Rules

- A published version never changes. Don't replace its APKs or move its tag. Publish the next number.
- There's no rollback on Android. To undo a bad release, publish a higher version with the change reverted, and mark
  the bad one in its notes.
- A hotfix starts from the tag it fixes: branch `release/X.Y.Z` there, fix, release the next patch, and bring the fix back to `main`.
- Keep the signing key and lineage backed up away from the repository. Without them nobody can update the app.
