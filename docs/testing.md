# Testing

| Kind | Where | Needs |
| --- | --- | --- |
| Unit | `app/src/test` | Nothing |
| Go | `tsbridge` | Go |
| Connected | `app/src/androidTest` | A device or emulator, and a Rex server |

CI runs the first two, with Android lint and `shellcheck`. It also builds the instrumentation APK.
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
| `LiveServerTest` | Streams, input order, layouts, files, forwards, undo, alerts and actions |
| `AlertActionsTest` | An alert answers only its own question. Its timeout leaves the next question available, including on Android 10. |
| `NativeTerminalTest` | The terminal engine and its JNI bridge |
| `TerminalInputTest` | Keyboards, corrections and drops |
| `OnboardingTest` | The setup, and windows |
| `ProgramIconTest` | That every program icon loads |
| `SshTest` | Keys, jump hosts and host key refusal |
| `BridgeTest` | Start and stop the built-in bridge twice using a local test endpoint |
| `StorageTest` | Migrations, interrupted writes, retry, insufficient space and cleanup of failed downloads |
| `NetworkCostTest` | Traffic, large hosts, delayed readers, split-pane retention, concurrent histories, saved layouts and recovery from partial and full network loss |
| `RenderCostTest`, `ResourceCostTest`, `SessionCostTest` | Terminal frames, images, allocations, streamed bytes and large session lists |
| `RenderedRowsTest` | Compare the hardware-rendered pixels of a reused terminal view with a fresh drawing after edits and scrolling |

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
