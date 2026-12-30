# Testing

| Kind | Where | Needs |
| --- | --- | --- |
| Unit | `app/src/test` | Nothing |
| Go | `tsbridge` | Go |
| Connected | `app/src/androidTest` | A device or emulator, and a Rex server |

CI runs `shellcheck` and selects the other checks from the changed files. Android changes run unit tests,
lint and both the debug and instrumentation builds. Changes to the Go bridge run those checks plus
`go vet` and both sets of Go tests. Changes confined to Go tests only run the Go checks and `shellcheck`.
Run the CI workflow manually to check everything.

CI caches Ghostty and the Tailscale AAR separately before starting Gradle. With the AAR cached, lint
runs alongside the Android build. Otherwise a single job builds the AAR once and runs all Android checks.
Both jobs restore the last debug compilation so Gradle can recompile only the affected Kotlin files.
Only the assembly job saves the next snapshot, including the DEX files. Changes to the Gradle wrapper
properties, version catalog or `gradle.properties` start a fresh snapshot.

Run the connected tests by hand on a disposable device.

## Unit tests

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
(cd tsbridge && go test ./...)
(cd tsbridge && go test -tags "$(paste -sd, build-tags.txt)" ./...)
```

They cover addresses, the protocol, layouts, key bindings, suggestions, themes and program detection.

## Connected tests

They run against a real Rex server, because that's where the surprises are.

```sh
scripts/test-server.sh &        # a throwaway server on 127.0.0.1:7399, apart from your own
./gradlew :app:connectedDebugAndroidTest
```

> [!IMPORTANT]
> Gradle runs them on every connected device. With your own phone on adb, set `ANDROID_SERIAL` to the emulator's serial.

| Test | What it checks |
| --- | --- |
| `LiveServerTest` | Streams, input order, layouts, files, forwards, undo, reported and inferred agent status, reconnects during submission, alerts and actions |
| `AlertActionsTest` | An alert answers only its own question. Its timeout leaves the next question available, including on Android 10. |
| `NativeTerminalTest` | The terminal engine and its JNI bridge |
| `TerminalInputTest` | Keyboards, corrections and drops |
| `OnboardingTest` | Setup, permission refusal, switching SSH logins, pinned results, keyboard search, file browsing and windows |
| `ProgramIconTest` | That every program icon loads |
| `SshTest` | Keys, jump hosts and host key refusal |
| `BridgeTest` | Start and stop the built-in bridge twice using a local test endpoint |
| `StorageTest` | Migrations, interrupted writes, retry, insufficient space and cleanup of failed downloads |
| `NetworkCostTest` | Traffic, large hosts, delayed readers, split-pane retention, concurrent histories, saved layouts and recovery from partial and full network loss |
| `RenderCostTest`, `ResourceCostTest`, `SessionCostTest` | Terminal frames, images, allocations, streamed bytes and large session lists |
| `RenderedRowsTest` | Compare the hardware-rendered pixels of a reused terminal view with a fresh drawing after edits and scrolling |

### Layout checks

Use the same test host for a compact phone, a phone on its side and a tablet. Include a session with two
tabs and a pending agent question. Check the screen before and after opening the keyboard.

| Window in dp | Text size | What to check |
| --- | --- | --- |
| 320 × 600 | 135% | A two-choice approval fits above the controls. The last search hit can scroll above the keyboard. |
| 760 × 360 | 120% | The command and choices share the width. Both choices are reachable. |
| 412 × 865 | 100% | Pin a search result and reopen it. Switch panes with a draft in progress. |
| 1120 × 730 | 100% | Toggle the sidebar, check the selected pane and resize the window with Settings open. |

Repeat with Android animations disabled. For a right-to-left layout, move the leftmost pane on an asymmetric
three-pane map and verify the server moved the same pane. The server uses physical coordinates.

`OnboardingTest` accepts `captureWelcome=true` and `captureWorkspace=true` as instrumentation arguments.
The screenshots go in the debug app’s cache. Use a test computer with synthetic data.

### SSH

`SshTest` is skipped unless you run `scripts/test-ssh.sh REX_SOCKET` and pass the arguments it prints to the
instrumentation.

### Background alerts

Use an empty debug install with notification permission, and add this to the command:

```
-Pandroid.testInstrumentationRunnerArguments.testAlerts=true
```

The test posts an alert with the app closed, then disconnects and checks that a completion is reported on reconnect.

### Costs

The cost tests log their measurements under `COST`. Compare runs on the same device, build type and
server fixture. [Performance](performance.md) describes how to repeat the comparisons. Check instrumentation
status codes in raw output (`am instrument -r -w`). A missing server, a server without preview features or
missing permission can turn a test into an assumption skip (`-4`) even when the summary says `OK`.

### One emulator, one class

[Reproduce the checks](parity.md#reproduce-the-checks) shows how to use `am instrument` to pick a device, a server and a
class.

## Screenshots

Use an emulator and `scripts/test-server.sh`, never your own sessions. The ones in the README are demo sessions on that
server.
