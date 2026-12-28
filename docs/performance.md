# Terminal performance

I compared the debug APK from `7394a8c` with this branch on the same x86_64 Android emulator. Each of five rounds ran the original build followed by the optimized one with the same instrumentation APK. The table reports the median of the five results for each metric. Times include native rendering and the JNI boundary. They exclude Android drawing the view, network latency and the display refresh interval.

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

The count went from 19,508 to 18,668 lines (−4.31%). Grouping Kotlin imports accounts for most of this change. Excluding import statements, production sources grew by 36 lines. No features or tests were intentionally removed. The 50% reduction target remains unmet.
