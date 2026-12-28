# Terminal performance

I compared the debug APK from `7394a8c` with the terminal optimizations at `47f0eeb` on the same x86_64 Android emulator. Each of five rounds ran the original build followed by the optimized one with the same instrumentation APK. The table reports the median of the five results for each metric. Times include native rendering and the JNI boundary. They exclude Android drawing the view, network latency and the display refresh interval.

| Workload | Original | Optimized |
| --- | ---: | ---: |
| Find and scroll 40 lines, including setup | 4,376.291 ms | 23.424 ms |
| Find open, warm frame median | 104,909 µs | 123 µs |
| Find open, warm frame p95 | 116,980 µs | 132 µs |
| Ordinary scroll median | 82 µs | 68 µs |
| Ordinary scroll p95 | 87 µs | 74 µs |
| Process a 68 MB burst | 264 ms | 257 ms |
| Frame wait during burst, median | 148 µs | 137 µs |
| Frame wait during burst, p95 | 312 µs | 272 µs |

The runs below pair the baseline and optimized measurements. The frame columns are medians within each run.

| Round | Find + 40 original (µs) | Find + 40 optimized (µs) | Find frame original (µs) | Find frame optimized (µs) | Scroll original (µs) | Scroll optimized (µs) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 4379620 | 21949 | 104909 | 122 | 82 | 69 |
| 2 | 4320970 | 25198 | 104293 | 124 | 82 | 68 |
| 3 | 4641756 | 24508 | 112302 | 123 | 82 | 68 |
| 4 | 4376291 | 23038 | 105379 | 122 | 81 | 68 |
| 5 | 4199358 | 23424 | 99266 | 123 | 82 | 69 |

The 187× improvement applies to the dense Find workload. The table has 160 rows of 66 zero bytes printed as hex with alternating indentation. Searching for `0` yields 21,120 matches, half visible in a 200 × 80 viewport. The timer starts before setting the query and includes finding and selecting the newest match and scrolling 40 times. Frame statistics exclude the first ten updates. The test checks the final scroll position and every visible highlight. The ordinary scroll test uses 110 × 60 cells of colored text.

The old renderer searched all the nearby matches for every cell. The new one paints a byte per cell and reuses the result while scrolling a completed search. The full index is limited to eight viewport heights, 1,048,576 cells plus two overscan rows and 32,768 matches. Bigger histories and unfinished searches use the viewport pages. Output, resizing, theme changes, a new query or a different selected match invalidate the full index.

## Frame equivalence

`highlightsStayOnTheSameTextWhileScrolling` checks 128 frames with 60 lines of input and another 128 with 4,000 lines. It scrolls both ways, changes the search term and clears it. The test compares the CRC32 of all four fields of each visible cell with the original build (2,311,271,827 and 276,826,309 respectively). It also checks the count of highlighted cells on the first row. A separate case covers a wrapped match, moving the selection and receiving new output.

These measurements cover the native terminal on one emulator. They cannot establish equivalent behavior for every device, workload or server.

## Verification

The original 62 JVM tests and two new ones passed, as did all four Go tests. Debug and release APKs built for x86_64 and arm64-v8a. All 69 distinct Android tests passed on the x86_64 emulator. The main run covered 68, including SSH. The notification test ran separately with permission granted on a clean debug install. Android lint reported five fewer errors for reading StateFlow during composition. Both revisions had 35 warnings and six hints.

## Repeat the comparison

Use a disposable x86_64 emulator. Build the original debug APK in a separate worktree with the same SDK and native dependencies. In this branch run the following commands with `ANDROID_SERIAL` pointing to that emulator and `BASE_APK` pointing to the original x86_64 debug APK.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
for round in 1 2 3 4 5; do
  for apk in "$BASE_APK" app/build/outputs/apk/debug/app-x86_64-debug.apk; do
    echo "$round $apk"
    adb install -r -t "$apk"
    adb shell am instrument -w -e class dev.rexile.RenderCostTest,dev.rexile.NativeTerminalTest \
      dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
    adb logcat -d -s COST:I | tail -3
  done
done
```

## Scope of the line count

Count tracked production Kotlin, native C++ and Go sources, including imports, comments and blank lines. The same selection excludes tests, build scripts, resources and generated dependencies in both revisions.

```sh
git ls-files -z 'app/src/main/*.kt' '*.cpp' 'tsbridge/*.go' ':!*_test.go' | xargs -0 cat | wc -l
```

Through `47f0eeb`, the count went from 19,508 to 18,668 lines (−4.31%). Grouping Kotlin imports accounts for most of this change. Excluding import statements, production sources grew by 36 lines. The background changes below add 81 production lines, bringing the total to 18,749. The 50% reduction target remains unmet.

## Background work and battery

I ran five pairs of debug APKs on the same disposable x86_64 emulator with a dedicated local Rex server. Each pair used `47f0eeb` first and the battery changes second, with a clean app install and the same instrumentation APK. These are medians from `NetworkCostTest.appSwitchDuringOutput`.

| Measurement | Before | After |
| --- | ---: | ---: |
| Received while away | 339,296 B | 2,219 B |
| Process CPU time while away | 73 ms | 43 ms |
| Received on return | 10,826 B | 339,260 B |
| Outgoing WebSocket messages on return | 45 | 7 |
| Sent on return | 9,302 B | 1,263 B |
| Total sent and received across both windows | 359,441 B | 342,746 B |

The test opens one terminal among four sessions with three tabs each. It calls the app's foreground and background hooks with Keep Connected and theme sync off. Half a second after leaving, another client adds a tab to a different session and prints 240 KiB of random input as base64 in the open terminal. The first window covers those operations and a 2.5 second wait. The second starts on return and ends one second after both the new tab and the last line of output appear. The app sends no WebSocket messages in the first window in either build. The new test's off-screen traffic limit fails on the old APK and passes on the new one in every pair.

Pausing immediately avoids processing the burst off screen. Returning quickly opens a data socket and replays the missing output. In this case 99.35% less data arrived while away and total bidirectional traffic across the two windows fell by 4.64%. The phone refreshed two layouts and read the new terminal's metadata once. The previous build fetched four layouts and queried all 13 terminals. The byte counts cover the phone's side of the local TCP proxy, excluding transport headers, the other client and the first half-second of leaving.

Process CPU time includes the instrumentation, proxy and client driving the test. The five off-screen readings were 61, 83, 59, 74 and 73 ms before and 43, 42, 33, 45 and 46 ms after. CPU work on return is outside that interval. Android logged loading `libgojni.so` in every baseline run and none of the optimized runs with built-in Tailscale disabled. Neither CPU time nor traffic measures battery capacity. The emulator cannot establish battery life on a physical device or the cost of a cellular radio.

### Notifications and sleep

With Keep Connected on, the control socket continues to receive status events. A separate run of `LiveServerTest.backgroundServicePostsAgentAlert` turned the emulator screen off and checked the Android notification channel, title and last reply for an agent that finished without a message. It also checked approval, dismissal, errors, suppression of subagent alerts and a completion recovered after a simulated network outage. The test cuts the observer's TCP connection and switches its network signal while a separate client can still reach Rex.

During that run `dumpsys power` reported the emulator asleep and `dumpsys alarm` showed one Rexile wakeup check while online, none during the outage, one when connectivity returned and none after the service stopped. The test passed again with Android Battery Saver enabled. This checks scheduling and delivery with the screen off. Extended Doze and vendor-specific background limits remain untested.

With Keep Connected off, the control connection closed after 20,023 ms and opened again on return. Across the main run and separate notification and disconnect checks, all 72 distinct Android tests passed. The 64 JVM tests and four Go tests passed. Debug and release APKs built for x86_64 and arm64-v8a. Android lint reported zero errors, 35 warnings and six hints.

### Repeat the battery checks

Start `scripts/test-server.sh` on its default port. Build both debug APKs with the same native dependencies and set `BASE_APK` to the APK from `47f0eeb`. Use a disposable emulator with `ANDROID_SERIAL` set to its serial. The commands clear its debug app data, grant notification permission and briefly turn its screen off.

```sh
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 1 ;; esac
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
app=app/build/outputs/apk/debug/app-x86_64-debug.apk
runner=dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb install -r -t "$app"
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
for round in 1 2 3 4 5; do
  for apk in "$BASE_APK" "$app"; do
    adb shell pm clear dev.rexile.debug
    adb install -r -t "$apk"
    adb logcat -c
    adb shell am instrument -w -e class dev.rexile.NetworkCostTest#appSwitchDuringOutput "$runner"
    adb logcat -d | grep -E 'libgojni|COST +: (away|return)'
  done
done
adb shell am instrument -w -e class dev.rexile.NetworkCostTest#backgroundChecksWaitForConnectivityAndReuseRecentReplies "$runner"
adb shell am instrument -w -e class dev.rexile.NetworkCostTest#defaultModeDisconnectsAfterGraceAndCanReopen "$runner"
adb shell pm clear dev.rexile.debug
adb shell pm grant dev.rexile.debug android.permission.POST_NOTIFICATIONS
adb shell am instrument -w -e testAlerts true -e testAlertsScreenOff true \
  -e class dev.rexile.LiveServerTest#backgroundServicePostsAgentAlert "$runner"
```
