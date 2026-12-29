# Testing

| Kind | Where | Needs |
| --- | --- | --- |
| Unit | `app/src/test` | Nothing |
| Go | `tsbridge` | Go |
| Connected | `app/src/androidTest` | A device or emulator, and a Rex server |

CI runs the first two, with Android lint and `shellcheck`. The connected tests run by hand.

## Unit tests

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
(cd tsbridge && go test ./...)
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
| `AlertActionsTest` | That an alert answers its own question and no other |
| `NativeTerminalTest` | The terminal engine and its JNI bridge |
| `TerminalInputTest` | Keyboards, corrections and drops |
| `OnboardingTest` | The setup, and windows |
| `ProgramIconTest` | That every program icon loads |
| `SshTest` | Keys, jump hosts and host key refusal |
| `NetworkCostTest`, `RenderCostTest` | What connecting and drawing cost |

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

`NetworkCostTest` and `RenderCostTest` write their numbers to the log: `adb logcat -s COST`. Compare runs on the same
device only. [Performance](performance.md) has earlier results.

### One emulator, one class

[Reproduce the checks](parity.md#reproduce-the-checks) shows how to use `am instrument` to pick a device, a server and a
class.

## Screenshots

Use an emulator and `scripts/test-server.sh`, never your own sessions. The ones in the README are demo sessions on that
server.
