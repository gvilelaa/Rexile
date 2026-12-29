# Releasing

How a version of Rexile is numbered, tried out and published.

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

So each step installs over the one before it. The releases up to 0.8.0, pre-releases included, were cut again from the
history on 2026-12-29, so all of them follow this rule and are signed with the release key.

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

## Cut a release

1. While working, write what changes for the person using the app under `[Unreleased]` in `CHANGELOG.md`, in the same
   pull request or commit series as the change.
2. Set `appVersion`. For a stable release, rename `[Unreleased]` to `[X.Y.Z] - YYYY-MM-DD`, start an empty
   `[Unreleased]` above it and update the links at the bottom. Pre-releases leave the changelog as it is.
   Start each section with a sentence or two on what the release is about, on one line, because GitHub's release page keeps
   every line break. `scripts/release.sh notes` previews the result.
3. Commit as `chore(release): prepare Rexile X.Y.Z`.
4. Run the connected tests (see [Testing](testing.md)).
5. Run `scripts/release.sh`. It runs the unit tests, builds, signs and writes the checksums.
6. Install the APK over the last stable one and check that the hosts and settings are still there.
7. Push, then run `scripts/release.sh publish`. It tags the commit and makes a draft release.
8. Read the draft on GitHub and publish it.

## Rules

- A published version never changes. Don't replace its APKs or move its tag. Publish the next number.
- There's no rollback on Android. To undo a bad release, publish a higher version with the change reverted, and mark
  the bad one in its notes.
- A hotfix starts from the tag it fixes: branch `release/X.Y.Z` there, fix, release the next patch, and bring the fix back to `main`.
- Keep the signing key and lineage backed up away from the repository. Without them nobody can update the app.
