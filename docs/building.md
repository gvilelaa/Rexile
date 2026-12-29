# Building

## Tools

| Tool | Version | For |
| --- | --- | --- |
| JDK | 21 | Gradle |
| Android SDK | Platform 37.1 | The app |
| Android NDK | 29.0.14206865 | C++ and Go |
| CMake | 3.31.6 | The JNI bridge |
| Go | 1.27 | The Tailscale node |
| Zig | 0.17 | `libghostty-vt` |

Install the SDK parts with `sdkmanager "ndk;29.0.14206865" "cmake;3.31.6"`. The scripts look for the SDK in
`$ANDROID_HOME`, or `~/Android/Sdk`. They're written for Linux and need `git`, `zip` and `unzip`.

## Build

```sh
git clone https://github.com/gvilelaa/Rexile.git
cd Rexile
scripts/bootstrap.sh            # the native libraries, once
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug
```

`bootstrap.sh` builds two things that aren't in the repository:

- `app/src/main/cpp/ghostty`, from the Ghostty commit in `scripts/ghostty.commit`
- `app/libs/tsbridge.aar`, from `tsbridge`

Run it again when either of those changes. For a change to the bridge alone, including
[`tsbridge/build-tags.txt`](../tsbridge/build-tags.txt), run `scripts/build-tsbridge.sh`. Gradle packages the
local AAR as it stands. The build and Go tests share the tag list. Rexile uses Tailscale for outbound
connections, so the bridge leaves out serving websites, Funnel and provisioning certificates for servers.

There are APKs for `arm64-v8a` (devices) and `x86_64` (emulators).

| Build type | App ID | For |
| --- | --- | --- |
| `debug` | `dev.rexile.debug` | Development. Installs next to a release. |
| `release` | `dev.rexile` | Minified, as published |
| `profiling` | `dev.rexile.profiling` | A release with readable names, for `baseline-profile.sh` |

## Signing

Without a `keystore.properties` file, release builds are signed with your debug key. To use your own, create it in the
root of the repository. Git ignores it.

```properties
storeFile=release.jks
storePassword=…
keyAlias=rexile
keyPassword=…
```

Android only installs an update that has the key of the installed app. To change keys, make a lineage with
`apksigner rotate` and add its path as `lineage=…`. Keep the keystore, its password and the lineage backed up away from
this folder, because nobody can update the app without them.

[Releasing](releasing.md) covers the rest.

## Scripts

| Script | What it does |
| --- | --- |
| `bootstrap.sh` | Builds both native libraries |
| `build-ghostty-vt.sh`, `build-tsbridge.sh` | Build one of them |
| `test-server.sh` | Runs a throwaway Rex server for the connected tests |
| `test-ssh.sh` | Runs a throwaway SSH server for `SshTest` |
| `baseline-profile.sh` | Records which code the app runs, for Android to compile on install. Run it after big changes. |
| `measure.sh` | Compares debug workloads or release cold starts on one disposable emulator. See [Performance](performance.md). |
| `themes.py` | Updates the themes, from a folder of Ghostty themes |
| `render-program-icons.mjs` | Renders the program tiles again |
| `release.sh` | Tests, builds, signs and publishes a release |

## Common problems

- **"libghostty-vt is missing"**: run `scripts/bootstrap.sh`.
- **"… isn't at …" from `build-ghostty-vt.sh`**: the pinned Ghostty commit changed. Delete `.cache/ghostty` and run it
  again.
- **The wrong NDK is used**: the scripts take the newest one. Set `ANDROID_NDK_HOME` to choose.
