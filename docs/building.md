# Building

## Tools

| Tool | Version | For |
| --- | --- | --- |
| JDK | 21 | Gradle |
| Android SDK | Platform 37.1 | The app |
| Android NDK | 29.0.14206865 | C++ and Go |
| CMake | 3.31.6 | The JNI bridge |
| Go | [1.27.4](../tsbridge/go.mod) | The Tailscale node |
| Zig | 0.17 | `libghostty-vt` |

Install SDK Platform 37.1, then run `sdkmanager "ndk;29.0.14206865" "cmake;3.31.6"`. The scripts look for the SDK in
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

## Install a debug build

Pick the APK for the device ABI. For an x86_64 emulator, run the following from the repository root.

```sh
adb devices
adb -s SERIAL install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
```

Replace `SERIAL` with the listed serial. For an ARM64 phone use `app-arm64-v8a-debug.apk`.
The [test guide](testing.md) covers the local server and instrumentation APK.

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
| `ci-changes.sh BASE_COMMIT` | Reports which Android and Go checks apply to the committed diff |
| `bootstrap.sh` | Builds both native libraries |
| `build-ghostty-vt.sh`, `build-tsbridge.sh` | Build one of them |
| `test-server.sh` | Runs a throwaway Rex server for the connected tests |
| `test-ssh.sh` | Runs a throwaway SSH server for `SshTest` |
| `connected-tests.py` | Runs the connected tests, or a share of them, on one emulator. See [Connected tests](testing.md#connected-tests). |
| `ci-emulator.sh` | Prepares the emulator of a CI runner |
| `baseline-profile.sh` | Records which code the app runs, for Android to compile on install. Run it after big changes. |
| `measure.sh` | Compares debug workloads or release cold starts on one disposable emulator. See [Test comparisons](testing.md#compare-builds). |
| `themes.py` | Updates the themes, from a folder of Ghostty themes |
| `render-program-icons.mjs` | Renders the program tiles again |
| `release.sh` | Tests, builds, signs and publishes a release |

## Common problems

- **Missing native library.** Run `scripts/bootstrap.sh` before invoking Gradle.
- **Ghostty revision mismatch.** Set `GHOSTTY_SRC` to a checkout at the commit in
  [ghostty.commit](../scripts/ghostty.commit) or point it at a new directory for the script to create.
- **Wrong NDK.** The scripts default to the newest installed NDK. Set `ANDROID_NDK_HOME` to the pinned
  version’s directory to match Gradle.
