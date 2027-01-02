# Testing

[Build the native dependencies](building.md#build) before running Gradle. The JVM and Go checks run
locally without a device. The [connected suite](#connected-tests) uses an Android device or emulator
and a disposable Rex server.

## Which checks run in CI?

The [workflow](../.github/workflows/ci.yml) runs ShellCheck on every workflow run.
[The selector](../scripts/ci-changes.sh) compares both sides of renames and combines the checks
for all changed paths.

| Changes | Android | Go |
| --- | --- | --- |
| Documentation, artwork or issue templates only | — | — |
| App, Gradle configuration or Ghostty build | Yes | — |
| Only Go tests under `tsbridge/` | — | Yes |
| Bridge implementation, build tags or unrecognized paths | Yes | Yes |
| Manual run or unavailable base commit | Yes | Yes |

Pushes to `main` that touch only Markdown, `docs/` or `art/` skip the workflow. Pull requests still
run ShellCheck. To preview the selection, run `scripts/ci-changes.sh BASE_COMMIT` against a committed change.

Android CI builds the debug and instrumentation APKs and then runs the JVM tests on one runner, and lint on another.
18 more runners share the [connected tests](#connected-tests). Two of them have two emulators, for the
classes that mostly wait, which `connected-tests.py` lists in `WAITING`. Their emulators boot during the build and take the APKs
once they're there. Ghostty and the Tailscale AAR are cached separately, and each is built on a runner of its own when it
isn't in the cache, before the rest. Only assembly saves the incremental Kotlin and DEX outputs. A change under `gradle/` or to `gradle.properties` starts a fresh cache.

## Unit tests and static checks

```sh
shellcheck --severity=warning scripts/*.sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
(cd tsbridge && go vet ./...)
(cd tsbridge && go test ./...)
(cd tsbridge && go test -tags "$(paste -sd, build-tags.txt)" ./...)
```

They cover addresses, the protocol, layouts, key bindings, suggestions, themes, program detection and the update check.

## Connected tests

Use an isolated emulator. Gradle targets all attached devices by default. Set `ANDROID_SERIAL`
to the emulator serial from `adb devices` or [target one class with adb](compatibility.md#reproduce-the-checks).

Start the fixture in a separate terminal. It allows anonymous connections from the local machine,
so use synthetic data and stop the process with Ctrl+C when finished.

```sh
scripts/test-server.sh
```

Once the server is listening on `127.0.0.1:7399`, run the suite from the project root.

```sh
./gradlew :app:connectedDebugAndroidTest
```

To run them as CI does, install both APKs and use [`scripts/connected-tests.py`](../scripts/connected-tests.py). It starts its own
Rex and SSH servers, clears the debug app before each class, and fails if a test gives no result or can't find a server.
A test that fails gets one more try, and is named as flaky if that passes.

```sh
scripts/connected-tests.py emulator-5554                    # All of them, in about 40 minutes
scripts/connected-tests.py emulator-5554 --only SshTest     # One class
scripts/connected-tests.py emulator-5554 --shard 1/3        # A third. Give each emulator its own --port and --ssh-port
```

`scripts/connected-times.json` has the seconds each test took in CI, to give every runner the same amount of work. A test
that isn't in it counts as 8 seconds. Every shard uploads its times as `connected-N`. Merge them into the file when
the shards drift apart.

`TestApp.kt` has what the tests share. Each one sets up and cleans up by itself.

| Test | What it checks |
| --- | --- |
| `LiveServerTest` | Streams, input order, layouts, undo, reconnects and actions |
| `LiveFilesTest` | Folders, uploads, downloads, port forwards and a connection that's lost during a submission |
| `LiveAgentTest` | Reported and inferred agent status, and alerts |
| `LiveStreamTest` | Terminal states while a stream drops and resumes |
| `AlertActionsTest` | An alert answers only its own question. Its timeout leaves the next question available, including on Android 10. |
| `AccessibilityTest` | What a screen reader gets: the lines of a terminal, their actions, new output, secrets, the names and sizes of keys, and other ways than gestures. It runs with TalkBack on or off. What's read out by itself is skipped without TalkBack, unless you pass `explore=true` on an emulator. |
| `TypeAheadTest` | What was typed during an outage arrives once and in order, or not at all when the prompt, the program or the pane has changed |
| `HideKeyboardTest` | Which keys from the bar and the keyboard count as sending, that each arrives once, and that the keyboard folds only then. The device's keyboard has to open. |
| `ReconnectionHistoryTest` | The history of two hosts through resumes, refusals, drops and trips to the background, and what Diagnostics shows, copies and clears. `captureHistory=true` takes screenshots. |
| `ReturnKeyTest` | With **Return Starts a New Line** on, that two lines reach an agent as one message, and which keys still send. It uses stand-ins. `-e agents COMMAND` runs `COMMAND codex`, and so on, in the terminal instead. Give the agents an empty home and a local model that answers `REPLIED`. |
| `AgentMenuSheetTest` | **Model and Effort** against stand-ins that draw the menus and show every key they got: choosing, closing, a draft, long lists, another client's keys, a question on top, another pane and a lost connection. `captureMenus=true` takes screenshots. `realMenus` needs `-e agents COMMAND`, as in `ReturnKeyTest`. |
| `KeepScreenOnTest` | When a window asks Android to keep the screen on: what counts as work, other tabs, sessions and windows, the limit, a lost connection, Battery Saver and a sleeping screen. `sleepScreen=true` also waits for the screen to turn off, on an emulator only. |
| `HiddenKeyBarTest` | With **Hide Key Bar** on, that the bar follows a keyboard that connects, folds, flickers or shares the screen with Android's, with one resize each time and nothing typed lost. The keyboard is a configuration handed to the window, or a device made by `uinput` with `realKeyboard=true`, which needs an emulator whose own keyboard is unbound. Restart Gboard afterwards, or it stays closed for the next tests. The split needs a window at least 600 dp wide. `captureKeys=true` takes screenshots. |
| `FollowFocusTest` | Following another client’s focus: when it goes, waits and pauses, and that owners, sizes and the focus stay as they were. Pass a second server as `otherServer` for the test with two hosts. |
| `HoldToInterruptTest` | With **Hold to Send Ctrl+C** on, how many interrupts reach a prompt, a script and an agent from whole, short and stray presses, through pane switches, lost connections and accessibility actions. The device's keyboard has to open. `captureHold=true` takes screenshots. |
| `TypingDelayTest` | That an echo doesn't wait behind other output, and that a key is sent before the phone vibrates |
| `NativeTerminalTest` | The terminal engine and its JNI bridge |
| `TerminalInputTest` | Keyboards, corrections, composed scripts, deleting emoji and drops, by recorded or made-up calls |
| `LiteralInputTest` | What each choice of **Autocorrect** asks of the keyboard, that a word survives a change between them, another pane and a lost connection, and password prompts in all three. The device's keyboard has to open. `captureLiteral=true` takes screenshots. |
| `PhotoCopyTest` | JPEG copies of large and HEIC photos: orientation, metadata, broken files, cancelling, what the server receives and the choice itself. `capturePhotos=true` takes screenshots. `measurePhotos=true` logs size, time and memory for `measure-*` in the app's cache. |
| `OnboardingTest` | Setup, permission refusal, switching SSH logins, choosing and removing SSH keys, pinned results, keyboard search, rapid arrow and Enter input, theme selection and comparison, file browsing and windows |
| `PaneKeyboardTest` | The resizes that opening the keyboard sends, and the rows left in view, for panes that shrink and panes that keep their size. The split needs a window at least 600 dp wide. |
| `ProgramIconTest` | That every program icon loads |
| `SshTest` | Keys, which of them each host gets, jump hosts, host key refusal, a stream that nobody reads, a server that stops answering, finding the Rex socket and starting a server that is stopped, slow, broken or out of bounds |
| `WindowChangeTest` | What survives a window that turns, folds or splits, and an activity that Android makes again: the pane, words being composed, drafts with files, uploads, answers, searches and dialogs. Also the resizes that each change sends, and that a floating pane keeps its size when it’s dragged. `foldDisplay=true` takes [the sizes of a foldable](#folding-screens). `captureWindows=true` takes screenshots. |
| `LocalNetworkTest` | That a connection which Android blocks isn't blamed on the server or the sign-in. Most of it needs [the restriction](#local-network-restriction). |
| `BridgeTest` | Start and stop the built-in bridge twice using a local test endpoint |
| `UpdateCheckTest` | The states of the update check in About, its links and its request, against a stand-in for GitHub on the device. `captureUpdates=true` takes screenshots. |
| `StorageTest` | Migrations, interrupted writes, retry, SSH keys that outlive a failed write, a lost list or a broken Keystore, insufficient space and cleanup of failed downloads |
| `NetworkCostTest` | Traffic, large hosts, delayed readers, split-pane retention, concurrent histories, saved layouts and recovery from partial and full network loss |
| `AppCostTest` | What the app costs around a terminal: reading the computer’s theme, how soon a terminal opens where there is none, and the main thread’s CPU time while agents work in other sessions. Needs an app without hosts, and a server without other sessions. |
| `HistoryCostTest` | Slow, interrupted and [large](#large-histories) histories |
| `BackgroundTrafficTest` | What each host costs in bytes off screen, on opening, after drops and on coming back. [Skipped](#background-traffic) without `traffic`. |
| `TerminalMemoryTest` | That terminals, decoders, buffers and images all go when panes close, during a restore, a turn or with a second window too. See [memory after closing](#memory-after-closing). Needs a debug build. |
| `DeadConnectionTest` | Typing into a connection that died or paused: when the loss shows, and which keys arrive. [Comparing policies](#unanswered-keys) is optional. |
| `RenderCostTest`, `ResourceCostTest`, `SessionCostTest` | Terminal frames, images, allocations, streamed bytes and large session lists |
| `JourneyCostTest` | Frames, waits and memory of [everyday use](#everyday-use-on-a-device) on a real screen, and the way [from a key to its echo](#from-a-key-to-its-echo). Skipped without `journeys` or `typing`. |
| `LargeTextTest` | That an agent's question can be answered by touch with large text and on 320 dp, upright and on its side, with and without the keyboard |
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

### Folding screens

`WindowChangeTest` turns the window by itself. On an emulator, `foldDisplay=true` gives the display the sizes of a phone's
cover (1080 × 2424), of its inner screen (2208 × 1840) and of that one upright, all at 420 dpi. They're 411, 841 and
700 dp wide, on both sides of the widths where splits (600) and the sessions list (840) appear.

```sh
trap 'adb shell wm size reset; adb shell wm density reset' EXIT   # Also if the test is stopped halfway
adb shell am instrument -r -w -e rexServer http://10.0.2.2:7399 -e foldDisplay true \
  -e class dev.rexile.WindowChangeTest dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s FOLD:I
```

The argument does nothing on a physical device, whose display settings the test never touches. The `FOLD` lines have each
change with the resizes that reached the server. This isn't folding hardware: there's no hinge, no half-open posture, no
second panel with its own density or colors, and the real animation and its timing are missing.

### SSH

`SshTest` is skipped unless you run `scripts/test-ssh.sh REX_SOCKET [PORT]` and pass the arguments it prints to the
instrumentation. It also listens on the next port, as a second server with a key of its own.

Its `rex` is made up. The file `mode` in its home says how it behaves, which the tests change over SSH, and `starts` counts
the times it was told to start. The login sees no other `rex`, so a test can't reach or start your own server. Those
tests are skipped if there's a `rex` in `/opt/homebrew/bin` or `/usr/local/bin`, where Rexile looks too.
`OnboardingTest#asksBeforeStartingAStoppedServer` needs the same arguments.

On a physical device, forward both ports with `adb reverse` and put `127.0.0.1` in the addresses. Both hops of
`passesThroughAJumpHost` then have the same name, so that one fails there.

### Local network restriction

Android 16 can apply an early version of Android 17's rules to one app, which is enough to see what a blocked connection
looks like. Use an emulator. Android reads the flag when an app is installed, so install again after each change.

```sh
adb shell am compat enable RESTRICT_LOCAL_NETWORK dev.rexile.debug
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
adb shell am instrument -r -w -e rexServer http://10.0.2.2:7399 -e restricted true \
  -e class dev.rexile.LocalNetworkTest dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell am compat reset RESTRICT_LOCAL_NETWORK dev.rexile.debug
adb uninstall dev.rexile.debug
```

Android 16 counts wider ranges, also inside a VPN. The new permission itself, its question and its settings need a device
with Android 17, where none of this has been tried yet.

### Tailscale routes

Use a physical phone and a test tailnet for these manual checks. The local `BridgeTest` fixture
only exercises the embedded bridge lifecycle.

1. Connect the Android Tailscale app and leave **Use Built-in Tailscale** off. Pair with the
   test server and open a shell. For a web address, check that Diagnostics shows **Direct**.
2. Disconnect the Android VPN. Enable the built-in node and sign in. Give that device access
   to the same server, reconnect to its full `.ts.net` address and check for **Built-in Tailscale**.
3. Repeat with an SSH login on each route. Diagnostics shows **SSH** for both.
   Confirm the source device on the tailnet when testing access rules.

See [setup instructions](getting-started.md#with-tailscale) for the two sign-in paths.

### Background alerts

Use an empty debug install with notification permission, and add this to the command:

```
-Pandroid.testInstrumentationRunnerArguments.testAlerts=true
```

The test posts an alert with the app closed, then disconnects and checks that a completion is reported on reconnect.

### Unanswered keys

`DeadConnectionTest` can compare how the app waits for the reply to a key with asking again after two seconds. It
repeats one typing script over dead, paused, slow and busy connections. All cases take about ten minutes.

```sh
adb shell am instrument -r -w -e rexServer http://10.0.2.2:7399 -e typingPolicies true \
  -e class dev.rexile.DeadConnectionTest#comparesPoliciesForAnUnansweredKey \
  dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s COST:I
```

Pass `-e typingCase dead,pause-5000` to choose cases by name and `-e typingRounds 3` to change the five repetitions.
Read both sides: how soon a dead connection shows, and how many healthy ones are dropped (`drops`) with what was typed
into them (`lost`). A connection that the app gives up on takes its unanswered keys with it.

### Slow networks

`HistoryCostTest` always restores a history that takes over a minute at 10 KiB/s. Add this to send 3 MiB, with and
without a cut, and to check that a stream that dies alone is noticed. The two tests take about 15 minutes.

```
-Pandroid.testInstrumentationRunnerArguments.slowNetwork=true
```

The `COST` lines in the log have the time to the first screen and to the last line, resumes and full restarts.

### Large histories

`HistoryCostTest#largeHistoriesStayWithinTheirLimits` restores 96 MiB of images by default, twice what the app keeps. It
checks that the screen comes before the end, that memory follows what the app keeps, that every line and pixel is right
and that closing gives it all back. Name other histories to reach what the server's limits allow:

```sh
adb shell am instrument -r -w -e rexServer http://10.0.2.2:7399 -e largeHistory all -e largeRounds 3 \
  -e class dev.rexile.HistoryCostTest#largeHistoriesStayWithinTheirLimits \
  dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s COST:I
```

| `largeHistory` | What the server sends (Rex 1.0.1) |
| --- | --- |
| `small`, `medium` | 0.2 and 3.1 MiB of text |
| `text`, `wide` | All the text that a terminal retains: 7.4 MiB of ASCII, or 29 MiB of four-byte characters |
| `images`, `both` | All the images that it retains, 126 MiB, alone or with 27 MiB of text |
| `single` | One image of 108 MiB, more than the app keeps |
| `unfinished` | The same image without its end, which all comes before the first screen |
| `unfinished-max` | The same with 263 MiB, which takes twice that in the app for a moment. Not part of `all`, because Android may stop it. |

The `COST` lines have the bytes that the server really sent, the time to the first screen and to the end, and the growth
of the Java heap, `malloc`, anonymous memory (Java, `malloc` and Ghostty's own pages) and PSS: at the peak, after the
restore (`kept`), after scrolling through all of it (`read`) and once closed. The server needs up to 700 MB of memory of
its own for `images` and `both`, so stop it afterwards.

`largeRounds` also repeats `cancelsAndReconnectsWhileAHistoryLoads`, which closes the pane or cuts the connection on
either side of the first screen.

### Background traffic

`BackgroundTrafficTest` opens the real app, leaves it with the Home button and counts what each host transfers. It needs
an app without hosts, a server for each kind of work, because every client of a server hears about all its sessions, and
notification permission, or no alert reads its text.

```sh
for port in 7401 7402 7403; do scripts/test-server.sh $port & done
adb shell pm grant dev.rexile.debug android.permission.POST_NOTIFICATIONS
adb shell am instrument -r -w -e rexServer http://10.0.2.2:7401 -e traffic rest@7401,titles@7402,agent@7403 \
  -e class dev.rexile.BackgroundTrafficTest dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s COST:I
```

| Argument | What it changes |
| --- | --- |
| `traffic` | One host for each `LOAD@PORT`. The same one twice is two hosts on one server. `+ssh` at the end goes through `sshAddress` with `sshKey`, as [`scripts/test-ssh.sh`](../scripts/test-ssh.sh) prints them. |
| `trafficMinutes` | How long it stays away, 8 by default |
| `trafficKeep=false` | Without **Keep Connected** |
| `trafficFollowRex=false` | Without the theme from the computer, whose colors come at the end of a whole terminal stream |
| `trafficCuts` | How many times the network drops off screen, for a moment each |
| `trafficDoze=true` | Forces Android's deep Doze while away. The screen, the charger and the processor stay as they are, so this shows what Android's rules for the network do and not what a sleeping phone does. |
| `trafficDirect=true` | No relay, so only Android's own counters are left |

| `LOAD` | What runs on the server |
| --- | --- |
| `rest` | Four sessions with two idle shells each, which the others have too |
| `titles`, `progress` | One new title or percentage each second |
| `output` | 10 KB of text each second |
| `agent` | A turn each minute, with a title that moves, a question and a reply, after a long history |
| `silent` | Two turns each minute of a Codex that only shows them in its title |

Each phase (`open`, `leave`, `away`, `cuts`, `check`, `return`) has a line per host with the bytes and the kinds of message,
`>` from the app and `<` to it. They hold names and sizes, never what a message says. `minute` lines have the running totals,
to compare a short window with a long one. Off screen, the app asks for a sign of life after four minutes without
a message and the server pings every two, so **stay away for a multiple of four minutes**. The alarm every 15 minutes
adds at most one more question, which `check` measures.

The `android` lines are from `TrafficStats`, for the whole app. They count IP and TCP headers too, and everything
that goes through the relay twice, because Android includes loopback. Compare them only with `trafficDirect=true`. Neither
sees the TCP keep-alives that a Rex server sends every 15 seconds, since the emulator and `adb reverse` end TCP on the
computer. `ss -tino 'sport = :7401'` there shows them.
### Memory after closing

Three things keep memory in use after a pane closes, and only one of them is a leak. `TerminalMemoryTest` tells them apart.
It opens and closes batches of small and large panes, with and without images, some before their history is there, and
then the windows of the app itself with turns, resizes and a second window. The windows need an app without hosts.

```sh
adb shell am instrument -r -w -e rexServer http://10.0.2.2:7399 -e memoryRounds 5 \
  -e class dev.rexile.TerminalMemoryTest dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s COST:I
```

| What the `COST` lines show | What it is |
| `owners` up to six (two on low-RAM devices) in `kept`, and the same after any number of panes | The terminals that the app keeps ready. They have no time limit. Their decoder threads (`pumps`) stop a minute after the pane is left, when the server would no longer resume. |
| `owners`, `terminals`, `decoders`, `blocks` or `mapped` above zero in `closed` | A leak. If it grows with each round, that's how much each one costs. The test fails. |
| All of those at zero, and `free` and `[malloc=…]` high | Memory that malloc holds although nobody uses it. A purge gives it back. |
| `allocated` grows while the library’s own numbers stay at zero | Not a terminal’s. Android’s runtime fills caches for the first few hundred panes, so look for a plateau before looking for a leak. |

The counts are exact. In debug builds the linker sends the library’s calls to malloc, `mmap` and Ghostty through
[`counts.cpp`](../app/src/main/cpp/counts.cpp), so a release has none of it. `large` counts blocks of 1 MiB and more:
images, and a buffer or two of each stream until it stops. PSS alone proves nothing: compare it only when the counts are back at zero.

`-e memoryMalloc true` also runs `whatMallocKeeps`, which compares closing with and without a purge and with malloc’s two decay
times. It asserts nothing, because the answer depends on the phone: Android 11 and later come with Scudo (`scudo=true`), but some
phones, such as the Galaxy S20 FE on Android 13, still have jemalloc like Android 10.

To see who holds memory that isn’t the library’s, record a heap profile while the batches run. This works with a debug build on a
retail phone, from Android 11 on. Open the file in [Perfetto](https://ui.perfetto.dev).

```sh
adb shell perfetto --txt -c - -o /data/misc/perfetto-traces/heap <<'END'
buffers { size_kb: 65536 }
data_sources { config { name: "android.heapprofd" heapprofd_config {
  sampling_interval_bytes: 1024 process_cmdline: "dev.rexile.debug" shmem_size_bytes: 16777216 block_client: true } } }
duration_ms: 150000
END
adb exec-out cat /data/misc/perfetto-traces/heap > heap.pftrace
```

### Compare builds

Use a disposable x86_64 emulator. Set `ANDROID_SERIAL` to its serial and `BASE_APK` to the previous
x86_64 debug APK. Start `scripts/test-server.sh` in a separate terminal for network and host tests.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
scripts/measure.sh "$BASE_APK" render 5
scripts/measure.sh "$BASE_APK" network 3
scripts/measure.sh "$BASE_APK" host 3
```

The [comparison script](../scripts/measure.sh) alternates build order and reads the `COST` logs.
Its separate `launch` mode **clears release app data** before each cold start.

When running tests manually, check instrumentation
status codes in raw output (`am instrument -r -w`). A missing server, a server without preview features or
missing permission can turn a test into an assumption skip (`-4`) even when the summary says `OK`.

### Everyday use on a device

`JourneyCostTest` runs fixed journeys with real touches and logs a `COST` line for each round: the frames, how long the
first text or an echo took, the memory, the battery and the temperature. It needs a phone that's awake and unlocked, and
an app without hosts. An emulator draws in software, so its frame times say nothing about a phone.

```sh
./gradlew -I scripts/near-release.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
scripts/test-server.sh 7399 200 &
adb reverse tcp:7399 tcp:7399
# Install both APKs, then:
adb logcat -s COST:I > journeys.log &   # Read along. A phone's log can drop the first lines before the end.
adb shell am instrument -r -w --no-hidden-api-checks -e rexServer http://127.0.0.1:7399 -e journeys all \
  -e class dev.rexile.JourneyCostTest#journeys dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
```

| Argument | What it changes |
| --- | --- |
| `journeys` | `all`, or some of `list,open,sessions,overview,history,busy,flood,keyboard,typing,images` |
| `rounds` | How often each one is measured, 3 by default. Round 0 is the warm-up. |
| `sessions` | How many sessions the list has, 24 by default |
| `still=true` | Animations off for this process only. It doesn't touch the device's setting. |

Compare medians of the same journey, device, build and `dexopt` state, never a debug build with another. `late` counts
frames that took longer than the screen's own period, and `over17` those over 16.7 ms on any screen. A median
that jumps between two values with the same `fps` only means that Android queued one more frame. Output redraws a terminal
less often the more a frame costs, and the frames between are the cursor's, so take the rate of output from a run with
`still=true`. Battery saver (`saver=true`) turns the app's motion off and can slow the processor.

`adb shell dumpsys package dexopt` shows whether the app is compiled. A new install often isn't until the phone has been
idle on a charger, and starts and frames are slower until then. To measure the later state, start the app, wait 15
seconds, stop it and run `adb shell cmd package compile -m speed-profile -f dev.rexile.debug`.

For cold starts, leave a host with sessions behind and start the app from the shell. This never clears any data.

```sh
# The same command as above with -e starts terminal, or list, and:  -e class dev.rexile.JourneyCostTest#preparesForStarts
adb shell am start -S -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n dev.rexile.debug/dev.rexile.IconFern
# Then again with -e starts clear
```

### From a key to its echo

`JourneyCostTest#typing` splits the time between a key and the first frame with its echo. A program on the server answers
each key with how many bytes it has read and their checksum, so every line also says whether the keys arrived once and in
order. It needs `python3` on the computer. The build, the server and the log are those of the journeys above.

```sh
adb shell am instrument -r -w --no-hidden-api-checks -e rexServer http://127.0.0.1:7399 -e typing all -e keys 60 \
  -e class dev.rexile.JourneyCostTest#typing dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
```

| Argument | What it changes |
| --- | --- |
| `typing` | `all`, or some of the ways in: `keyboard,composed,hardware,bar,held-bar,held-key,ime,ime-word` |
| `trips` | Round trips in ms that a relay on the device adds, `0,80,250,80~60` by default. `80~60` adds up to 60 more each way, unevenly. |
| `output` | `rest,busy` by default: nothing else, or a screen of colors 30 times a second. `flood` prints up to 10,000 lines a second. |
| `keys` | How many keys each line has, 100 by default. All of it takes about 20 minutes with 60. |

`keyboard` commits letters as Android's keyboard does, and `composed` goes through a syllable first. `ime` and `ime-word`
touch the real keyboard, with corrections off and on. `hardware` sends key events through the system, and `bar` touches the
key bar. The `held-` ones repeat an arrow. The keyboard stays open for all of them, so the terminal has one size.

Each part is `median/95th percentile` in ms:

| Part | From | To |
| --- | --- | --- |
| `arrive` | The touch or key is handed to Android | The app's window gets it. For a key that includes a visit to the keyboard app. Part of `accept` when it's missing. |
| `accept` | The window, the keyboard's call, or for `ime` the finger | The terminal takes the key |
| `send` | | It has left the app's socket |
| `network` | | The echo is in the app's socket: the round trip, the server and the program |
| `apply` | | The terminal's state has it |
| `wait` | | The frame that shows it begins |
| `frame` | | That frame is done. The screen shows it one or two refreshes later, which nothing here can see. |
| `local` | All of it without `network` | |
| `total` | All of it. For a held key it starts at the socket, because the app makes the repeats itself. | |
| `composing` | The finger or the call | The letter shows in the word that's still on the phone. It never adds to the others. |

Compare `local` for the same device, build, way, `output` and `still`, and look at the part that moved. `network` belongs to
the machine and the Wi-Fi. A regression is a median of `local` that grows by more than 10 ms (one refresh is 16.7) or a 95th
percentile that grows by more than 20 in two runs, or any line without `all once in order`.

These are from 2026-12-30 with 60 keys a line, not compiled by Android yet: the range of the medians of `local` over the
four `trips`, and the highest 95th percentile.

| | Moto G7 Plus, `rest` | `busy` | Galaxy S20 FE with Battery Saver, `rest` | `busy` |
| --- | --- | --- | --- | --- |
| `keyboard` | 26–36, 46 | 36–40, 62 | 28–31, 43 | 20–25, 37 |
| `hardware` | 40–45, 59 | 45–48, 65 | 39–44, 55 | 36–45, 60 |
| `bar` | 24–38, 56 | 26–43, 62 | 22–29, 41 | 24–29, 41 |
| `held-key` | 17–21, 30 | 28–36, 50 | 16–20, 30 | 17–21, 45 |

`ime` gives one key for a whole word where the keyboard holds words back even without corrections, as the Moto's does. Read
`composing` there.

A relay on the device acknowledges everything at once, so it can't show a key that TCP holds back until the one before it
is acknowledged. `LiveServerTest#aKeyDoesNotWaitForTheOneBefore` checks the socket's setting instead. To see the effect on
Linux, run a server and an OkHttp client in `unshare -Urn` after `ip link set lo up` and `tc qdisc add dev lo root netem delay 125ms`.

### One emulator, one class

[Reproduce the checks](compatibility.md#reproduce-the-checks) shows how to use `am instrument` to pick a device, a server and a
class.

## Screenshots

Use an emulator and `scripts/test-server.sh`, never your own sessions. The ones in the README are demo sessions on that
server.
