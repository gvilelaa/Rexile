# Performance and resilience

Rexile should keep up with typing, selection and scrolling while other panes receive output. The
[architecture](architecture.md#keeping-work-bounded) describes the limits on queued work, history
decoders and caches. This comparison uses the original `4bed49a` (0.9.0) and the changes in this tree.
Earlier measurements at the end of this page have **different baselines**.

## What changed on the device

The main fixture was an x86_64 Android 16 (API 36) emulator with two virtual CPUs, host graphics,
1080 × 2424 pixels and about 2.4 GiB of guest RAM. Release tests used R8 builds signed with the same
development key. Both builds used the same SDK, Ghostty revision and dependencies. Each used its own
Tailscale bridge build flags. Debug tests ran against one instrumentation APK. Each pair used the same
emulator and alternated which app went first. Values below are medians.

| Release measurement | 0.9.0 | Changed |
| --- | ---: | ---: |
| arm64-v8a APK | 34,191,150 B | 32,978,734 B |
| x86_64 APK | 36,222,767 B | 34,879,279 B |
| x86_64 installed `base.apk` disk blocks | 35,356 KiB | 34,048 KiB |
| Installed app including compiled code | 44,949,504 B | 43,581,440 B |
| Cold first screen, `am start -W` | 324 ms | 328 ms |
| Process PSS two seconds later | 39,164.5 KiB | 34,750.5 KiB |
| Java heap PSS | 8,746 KiB | 4,938 KiB |
| First two seconds, frame p95 | 30 ms | 32 ms |
| First two seconds, janky frames | 2 | 2 |

One warm-up pair preceded ten measured pairs. Each launch used `adb install -r`, cleared app data,
and launched MAIN with the LAUNCHER category. All were COLD. Time to the first Android frame ranged
from 265–384 ms before and 268–379 ms after. Three earlier ten-pair batches during development
gave 272 vs 274.5 ms, 282.5 vs 252.5 ms and 260.5 vs 239.5 ms.
**Launch-time gains were inconsistent**. Each batch saved over 4 MiB
of median PSS. The first-run path defers the HTTP client, font loading, serialization and
shortcut schema work until needed. Saved hosts still need these services. PSS is proportional set size
from `dumpsys meminfo`. Installed APK blocks come from `du`.

Sampling a debug cold start at 1 ms intervals showed store initialization on the main thread and
font loading on a worker in the original first-run path. Opening DEX files still dominated main
thread self time in both samples. The release timings above exclude the profiler.

Three additional pairs measured installed size after clearing app data, resetting compilation,
installing each bundled profile and forcing `speed-profile` compilation. A temporary instrumentation
APK signed with the same development key queried [Android's StorageStats.getAppBytes](https://developer.android.com/reference/android/app/usage/StorageStats#getAppBytes())
for the target UID. This includes compiled code and excludes user data and caches. The probe adds
no code or permissions to the shipped app.

Use freshly packaged APKs for size comparisons. Repeated incremental debug builds left 21 MB of
unused space in one archive. Repackaging with Gradle produced byte-identical entries and reduced
the final x86_64 debug APK to 90,230,079 B, compared with 91,540,799 B in the original build.

With a saved pane and 4,000 lines on the local server, 12 cold starts per release build gave the
following medians. Each block of four launches followed installation of the bundled profile and
`cmd package compile -f -m speed-profile`. A separate instrumentation process started the app, then
checked the terminal's accessibility text for a known last line every 25 ms. This includes time in
the shell and accessibility service. It measures when content is available to a reader.

| Saved session | 0.9.0 | Changed |
| --- | ---: | ---: |
| First Android frame | 237 ms | 237.5 ms |
| Marker in terminal text | 893 ms | 837.5 ms |
| Process PSS 1.2 seconds after marker | 57,024 KiB | 56,806 KiB |
| Janky frames by then | 5 | 5 |

Marker times varied from 302–1,352 ms before and 695–1,202 ms after. The local results are noisy.
The delayed-network test below isolates saved-pane restoration more clearly. A separate trial extending
the baseline profile did not improve launch times or memory, so the packaged profile is unchanged.

The largest size change came from leaving out unused Tailscale server roles. The arm64 Go library
went from 19,671,608 to 18,422,776 bytes. APK signature and 16 KiB zip alignment checks passed on
both ABIs. All five native libraries in each release had 16 KiB aligned ELF load segments.
The device test exercised two start/stop cycles of the packaged node and its authenticated
loopback proxy with an unreachable local control URL. Live tailnet sign-in and routing need a separate test.

During a five-second sample after the intro, `dumpsys gfxinfo` counted 100 and 101 frames respectively
on the animated welcome screen. With `cmd thermalservice override-status 3`, the counts were 100 and
zero. Battery Saver produced zero in both builds. Both survived `am memory-factor set CRITICAL` and
`am send-trim-memory dev.rexile RUNNING_CRITICAL` and resumed drawing after reset. These signals
exercise the app's response to pressure. They cannot establish energy consumption or actual throttling.

### Continuous output

A shell on the test server printed 1,600 numbered lines, flushing each then waiting 5 ms. A five-second
window began 1.2 seconds into each stream. The saved terminal was in the foreground with its setup
tip visible. These release tests used the installed speed profile and checked a completion marker through
Android accessibility. CPU time is the difference in the app process's user and system ticks, converted
at 100 ticks per second. The server, emulator host and system compositor are outside this count.

| Five seconds of output | 0.9.0 | Changed |
| --- | ---: | ---: |
| Normal, app CPU time | 1,675 ms | 1,650 ms |
| Normal, UI thread CPU time | 380 ms | 350 ms |
| Normal, RenderThread CPU time | 950 ms | 930 ms |
| Normal, frames rendered | 304 | 305 |
| Severe thermal signal, app CPU time | 1,585 ms | 940 ms |
| Severe thermal signal, frames rendered | 304.5 | 153.5 |

Normal conditions used four pairs. Both continued drawing at about 60 fps. Individual runs varied
more than the change in total CPU. The two severe-signal pairs target a different trade-off.
Reserving the next draw before the decoder can schedule more work
and allowing a short lead before vsync kept output near 30 fps. Gestures still request frames directly.

The counters disagree on jank. In the changed severe runs, `gfxinfo` counted 151 of 154 and 150 of 153
frames past deadline. The deadline in the frame traces fell from 33.33 to 16.67 ms. Median command
submission took less than 3.4 ms from the intended vsync, but GPU completion was roughly 0.23 ms past
that shorter deadline. All 119 intervals between app frames in **each** trace spanned exactly two
display refreshes. SurfaceFlinger reported zero dropped frames and one and zero janky frames in
these two runs. SurfaceFlinger also flagged prediction and buffer queue issues in one 60 fps sample
per build (157 frames before, 307 after).
These results support a CPU saving and a more regular cadence under pressure. Physical display
smoothness, touch-to-photon latency and energy still need measurement on real devices.

### Reading while output continues

Four more paired release runs used the same stream after completing the setup tips and scrolling
up two swipes in the terminal. The entire visible accessibility text had to stay identical from
before to after the stream. The “New output” control had to appear, and tapping it had to reach
both line 1599 and the final marker. All eight runs did so.

| Five seconds in stationary history | 0.9.0 | Changed |
| --- | ---: | ---: |
| Frames rendered | 305 | 27 |
| App CPU time | 1,460 ms | 495 ms |
| RenderThread CPU time | 920 ms | 70 ms |

The decoder keeps the history current. The view checks visible row fingerprints and display
metadata before asking Android for another draw. This saves about 66% of process CPU time here.
The measured interval includes the end of the new-output indicator's animation.

## Drawing and allocations

Ten paired debug runs used `ResourceCostTest` and `RenderCostTest`. Changed-row and new-line drawing
record into an Android RenderNode after 256 warm-up iterations, followed by 1,000 timed updates. The other
native frame times include JNI and exclude display and network latency.
Allocation estimates use the process-wide delta in `art.gc.bytes-allocated` divided by operation count.
They exclude native image pixels, GPU memory and other non-ART allocations. No ART collections
occurred during the timed PNG and row samples in either build on this image.

| Workload | 0.9.0 | Changed |
| --- | ---: | ---: |
| Decode a 1536 × 1024 PNG, mean per run | 17,764.5 µs | 14,878.5 µs |
| Java allocation per PNG | 6,307,840 B | 12,288 B |
| 110 × 60 cell frame buffers | 197,798 B | 138,704 B |
| Record one changed row, mean / p95 | 131.5 / 217.5 µs | 82 / 115.5 µs |
| Java allocation per changed row | 3,702 B | 294 B |
| Add a new line, mean / p95 | 131.5 / 146.5 µs | 103 / 115.5 µs |
| Java allocation per new line | 3,735 B | 294 B |
| Ordinary scroll, median / p95 | 69.5 / 74.5 µs | 67 / 72.5 µs |
| Dense Find, setup and 40 frames | 21,947 µs | 21,171.5 µs |
| Dense Find, warm frame median / p95 | 121.5 / 135.5 µs | 122 / 128 µs |
| Process 68 MB of output | 254 ms | 255 ms |
| Frame wait during output, median / p95 | 114 / 217 µs | 112 / 204 µs |

The image test checks the final translucent pixel. Frame checks cover repeated rows, large height
changes, reflow, selections, scrolling and exact search-highlight checksums. `RenderedRowsTest`
reads back the hardware renderer's pixels. On four screens containing blank lines, duplicate rows,
combining characters and edits, reused nodes matched a fresh drawing byte for byte. All four checksums
also matched the original build. Rows are positioned only when they move and first recorded when
visible. Timing varied more than allocation counts.

Two additional comparisons in `SessionCostTest` run **both algorithms in the new process**, with the
old algorithm first. Each measurement has four warm-up iterations. These are medians of five runs.

| Workload | Old algorithm | New algorithm |
| --- | ---: | ---: |
| Update 512 tabs across 32 sessions, 128 iterations | 9,312 µs, 644,352 B/op | 155 µs, 5,632 B/op |
| Feed a 1 MiB segmented message, 24 iterations | 1,816 µs, 1,079,978 B/op | 1,291 µs, 4,096 B/op |

The first compares rebuilding and then comparing rows against reusing rows with unchanged tab and pane
references. Both must produce the same rows for every input. The second compares flattening a ByteString
against writing its segments to the same native consumer and checks the output crosses segment boundaries.

## Concurrent streams and network faults

Three pairs used a clean local Rex 1.0.1 server, four sessions with three tabs each and the Android
test TCP proxy. Counts are outgoing WebSocket messages and phone-side TCP payload bytes, excluding
IP and TCP headers and traffic from the other client. A new connection, layout edits and reconnect
each used 150 ms of delay in each direction. History restoration used 25 ms each way.

| Workload | 0.9.0 | Changed |
| --- | ---: | ---: |
| 16 overlapping layout changes, `session.view` calls | 16 | 5 |
| Same edits, sent / received | 2,080 / 15,471 B | 650 / 9,362 B |
| Connect and open one pane, messages | 56 | 47 |
| Same open, sent / received | 12,543 / 16,891 B | 10,557 / 15,009 B |
| Control online / stream live | 1,895 / 2,200 ms | 1,898 / 2,206 ms |
| Stream live after TCP reset | 1,713 ms | 1,730 ms |
| Restore a saved pane, time to live | 2,879 ms | 2,521 ms |
| Four histories of 8,000 numbered lines, messages | 92 | 67 |
| Four histories, sent / received | 22,657 / 956,096 B | 17,155 / 952,723 B |
| Four streams ready / live suffix visible | 886 / 964 ms | 880 / 959 ms |
| Control-only loss while output continues | Still waiting at 12 s in all runs | 8,471 ms |
| Lost control uplink while events continue | Still waiting at 12 s in all runs | 8,526 ms |
| Earlier reply arrives after a lost probe | Still waiting at 12 s in all runs | 7,074 ms |

The layout test checks the final revision after edits 70 ms apart. The history test checks every line
in order plus the new live output. All three failure cases request a health check immediately after the
proxy starts discarding traffic. Their times include reconnection and a successful `server.version`
call. An idle connection can take longer. In a separate Android 16 test with 50 ms of delay each
way, a silent loss with no immediate probe took 29,221 ms to detect. The terminal was live again
after 30,054 ms. The normal open and reset times show little difference.

Another Android 16 sample saw two outgoing messages in 30 seconds of foreground idle, a ping and
a check using `client.set_label` (95 bytes combined). When a second client sent a burst while the app
was away, the phone sent no requests during the 2.5-second sample. The default background grace
period lasted 20,026 ms.

In the first case the proxy discards control traffic in both directions while the terminal keeps
receiving output. The changed client also caught up after a second outage that took down both sockets.
In the second case only requests from the phone disappear. Another client changes a label every 200 ms.
The old phone client sent 58 unanswered layout reads in 12 seconds. The new one waits on the first
read, detects the missing replies and reconnects despite the steady stream of incoming events.
In the third case the proxy waited for a specific request to reach the server and delayed its
reply by 500 ms. It arrived after the phone's next probe had gone missing. The phone must still
track the probe.

The saved-pane test mounts the terminal once its pane appears in the host's layout. It checks that a
typed command produces the expected output. Sending a saved session ID with the initial bootstrap
removes the later attach and ticket requests. Five earlier pairs at the same 300 ms round trip gave
2,894 and 2,538 ms. The changed client also passed with a deleted session and a moved pane.

A separate test paused a control reader while another client changed a session label 320 times.
Once the queue filled, the next RPC had to wait. The reader then received all 320 events in
sequence and the RPC completed. The test deliberately uses a second connection to generate edits.

When an upload or forwarded socket has over 2 MiB waiting to be sent, the queue check now backs off
from 10 to 100 ms. A virtual-clock test counts 104 checks in a ten-second stall, down from 1,001 at
the old 10 ms interval. After draining, the next burst starts at 10 ms again. A real forwarded
receiver paused for one second and echoed all 8,388,609 bytes in order after the sender finished.

### Large hosts

The first implementation limited every layout fetch to 16 simultaneous calls. With 36 sessions and
44 panes over a 300 ms round trip, it delayed the first list from 1,916 to 2,561 ms in two trial
pairs. The initial load now reads up to 64 at once. Ordinary updates retain the 16-call limit.

| Three pairs with 36 sessions | 0.9.0 | Changed |
| --- | ---: | ---: |
| Layouts available to the UI | 1,914 ms | 1,913 ms |
| Every pane has process metadata | 3,971 ms | 4,005 ms |
| Outgoing messages | 171 | 171 |

Rex 1.0.1 caps sessions at 64 by default. A separate pair raised that limit on the fixture and used
72 sessions with 80 panes. Originally all 72 layouts arrived together at 1,918 ms. The changed build
published 64 in server order at 1,923 ms and all 72 at 2,236 ms. All process metadata was available
at 5,578 and 5,697 ms respectively. Both sent 315 messages. The extra round trip for the last layouts
on unusually large hosts is the cost of bounding simultaneous reads.

## Repeated use and storage

One test models the way Compose obtains all terminals for a layout before registering their
views. The original cache retained only six of twelve newly mounted sessions on the API 36
emulator. The changed cache retained all twelve. After the views were released, it kept the
oldest session held by a second window and returned to the six-session limit.

On one direct control connection, `repeatedStreamsReleaseDecoders` opened four terminals, appended
1,024 lines per terminal and checked each live suffix before closing them. It alternated normal closure
and cancellation of their parent scope. On the original build the second cycle timed out twice. A separate
`ps -AT` sample confirmed four `term-pump` threads remained until the instrumentation process exited.

The final build completed two 256-cycle runs, each opening 1,024 streams and generating 1,048,576
lines across four growing server histories. Every cycle returned to zero decoder threads. Querying
`dumpsys gfxinfo` on the headless process in the first run coincided with a 4 MiB step in native
memory and two extra file descriptors. The second run omitted that query and took 193 seconds.
Samples taken after closing every fourth cycle showed 97 open file descriptors from round 68
through the end. Median process PSS over the first and last 64 cycles was 99,521 and 100,309 KiB.
Median allocated native heap was 6,015 and 6,092.5 KiB. These are process
samples including instrumentation. The test checks lifecycle cleanup over repeated restores and does
not imply a million lines were simultaneously resident or prove stability over days.

Saving to Downloads now requires one local destination, eliminating a full temporary write and reread
of the payload. The live test verifies every byte of a 4,194,323-byte file, the progress sequence and
the final completion. Separate cases cover nested tar files, cancellation or simulated failures, a size
that cannot fit, interrupted settings writes, immediate edits and a transient storage error. After an
exception during a 128 KiB settings write, the previous file remained readable until the retry. Another
case checks that 28 edits spaced 50 ms apart reach disk during the edit and after the last change
in just two or three writes. Physical flash writes and filesystem amplification were not measured.

## Android 10 under memory pressure

The minimum-SDK test used an x86_64 Android 10 emulator with one CPU, host graphics, 768 × 1280
pixels and 1,010,064 KiB of guest RAM. The emulator's `-lowram` switch alone left Android reporting
normal RAM and a 256 MiB Java heap. After restarting the test runtime with `debug.force_low_ram`
and an 80 MiB heap growth limit, an instrumentation probe confirmed `isLowRamDevice()` and
`Runtime.maxMemory() == 83886080` inside Rexile. The CPU and GPU are still those of a workstation.

Two batches of seven release pairs each followed a warm-up pair. All launches were cold.

| Android 10, first screen | 0.9.0 | Changed |
| --- | ---: | ---: |
| First batch, launch | 206 ms | 182 ms |
| First batch, process PSS | 47,892 KiB | 40,782 KiB |
| Later batch, launch | 216 ms | 175 ms |
| Later batch, process PSS | 68,737 KiB | 60,225 KiB |

The later batch followed the other workloads and the notification timeout fix. Absolute PSS
varied a lot between batches. The frame measurements fell into two groups on **both** builds.
Android counted either 2–3 or 116–124 janky frames out of 126–128. The high counts occurred
nine times before and seven times after, so these samples don't establish a change in smoothness.

Three release pairs repeated the five-second test of reading older lines while output continued.
Median app CPU time fell from **910 to 450 ms** and frame count from 301 to 27. All six runs
preserved the complete visible text, displayed the new-output control and reached line 1,599
and the marker after a tap.

Another three release pairs used the same saved pane after the server appended 131,072 lines
of base64 text and a marker. After checking the marker in Android accessibility, each run went
Home, waited a second, sent `am send-trim-memory dev.rexile RUNNING_CRITICAL`, waited three
seconds and measured again. All six returned hot and showed the marker. This screen still
retains its terminal. **Memory with a large open history was similar**. Median PSS after the
trim signal was about 1.4 MiB higher in this sample.

| Saved history on Android 10 | 0.9.0 | Changed |
| --- | ---: | ---: |
| Foreground process PSS | 110,060 KiB | 109,619 KiB |
| Process high-water RSS by that point | 183,296 KiB | 182,280 KiB |
| Process PSS after the trim signal | 104,964 KiB | 106,427 KiB |
| Native heap allocated after the signal | 46,001 KiB | 45,935 KiB |

Seven paired debug runs used the same rendering workloads as on Android 16.

| Android 10 workload | 0.9.0 | Changed |
| --- | ---: | ---: |
| Decode a 1536 × 1024 PNG, mean | 17,514 µs | 14,083 µs |
| Collections per ten PNGs, range | 2–4 | 0 |
| Record one changed row, mean / p95 | 51 / 68 µs | 42 / 55 µs |
| Add a new line, mean / p95 | 65 / 70 µs | 59 / 68 µs |
| Ordinary scroll, median / p95 | 69 / 73 µs | 67 / 72 µs |
| Dense Find, warm frame median / p95 | 121 / 126 µs | 121 / 126 µs |
| Process 68 MB of output | 270 ms | 261 ms |
| Frame wait during output, median / p95 | 105 / 198 µs | 99 / 196 µs |

On this Android 10 image the ART allocation counter sometimes fell during garbage collection.
In a separate check, allocating 200 arrays of 1 MiB each increased the counter by only 44 MiB
across three collections. On Android 16 it increased by about 201 MiB across one collection.
The benchmark marks affected Android 10 samples unavailable. The original build
collected during three of seven changed-row runs and six of seven new-line runs. The changed
build recorded zero collections in both row tests. These counts cover the entire process.

The four-pane endurance test ran for **512 cycles in 343 seconds**, opening 2,048 streams and
generating 2,097,152 lines. All cycles reached the expected live marker and released the decoder
threads. Every fourth cycle had 46 open file descriptors. These medians include the instrumentation
and growing histories. The highest sampled process PSS was 196,627 KiB.

| After closing four streams | Process PSS | Native heap allocated |
| --- | ---: | ---: |
| Cycles 1–128 | 140,378 KiB | 19,022.5 KiB |
| Cycles 129–256 | 172,101 KiB | 22,038 KiB |
| Cycles 257–384 | 172,680 KiB | 22,400 KiB |
| Cycles 385–512 | 172,939 KiB | 20,117 KiB |

In a separate 30-second foreground idle sample the proxy saw one six-byte ping. When the app went
to the background and a second client appended output, it sent no requests during the measured
2.5 seconds. The screen caught up on return. The default mode disconnected after 20.02 seconds
when left in the background.

One additional pair at 300 ms round trip restored the saved pane in 2,536 and 2,185 ms.
All three control faults again timed out at 12 seconds on the original. The changed app recovered
in 8,387 ms with continuing output, 8,395 ms with one-way loss and 4,925 ms with a delayed reply.

Two release trials used “Only while Rexile is open” and the same saved pane. After going Home,
the emulator went to sleep for 69 seconds. In one trial the device stayed in the active power
state. In the other, `dumpsys deviceidle` confirmed deep idle before and after output. A second
client printed 4,000 lines and a distinct marker 27 seconds into each trial. The app process
survived. After wake and return to the app, the accessibility text included line 4,000 and the
right marker both times. These short forced tests don't cover overnight Doze, a manufacturer
killing a service, or live delivery of alerts during deep sleep.

## Validation coverage

All 128 JVM tests passed. Android lint reported zero errors, 49 warnings and five hints. The Go
bridge passed `go vet`, its normal tests and the tests with the Android build tags. ShellCheck
found no warning-level issues.

On Android 16 all 115 device tests passed at least once across overlapping runs. On Android 10
all 114 applicable tests passed. Refusing the notification permission needs Android 13 or later.
These tests used local Rex 1.0.1 (API 31) and 1.1.0-preview.4 (API 69), separate notification permission states, and a
throwaway SSH server for the key, host trust and jump host tests. Counts use per-test instrumentation
results. The stable server skipped the two preview-only cases, both exercised on the preview server.
On Android 10 a second question disappeared when the previous answer's five-second timer fired.
The system event log showed the timeout, and cancelling before reposting under the same ID
reproduced it in a separate test. Timed confirmations now use a different notification ID. The
second question stayed actionable, and tapping the old button still couldn't answer it.

Accessibility text and actions were exercised through Android automation. A complete TalkBack
walkthrough, a live tailnet and a physical ARM device were outside these runs.

## Repeat the measurements

Use a **disposable emulator** and an isolated, empty test server. Build the original debug APK in a separate
checkout of `4bed49a`. Build native libraries in each checkout and keep the same SDK and toolchains.
The helper replaces the debug app and instrumentation APK and marks each run in the emulator's log. Point
`ANDROID_SERIAL` at that emulator and `BASE_APK` at the original x86_64 debug build.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
scripts/measure.sh "$BASE_APK" render 10
# In a second shell, run scripts/test-server.sh and leave it running for the network tests.
scripts/measure.sh "$BASE_APK" network 3
scripts/measure.sh "$BASE_APK" host 3
adb install -r -t app/build/outputs/apk/debug/app-x86_64-debug.apk
adb logcat -c
adb shell am instrument -r -w -e soakRounds 256 \
  -e class dev.rexile.SessionCostTest,dev.rexile.NetworkCostTest#repeatedStreamsReleaseDecoders \
  dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s COST:I
```

Set `REX_PORT` for the helper if the server uses a different port. The comparison helper passes
`-e baseline true` only to the original build to record its redundant reads and timeout without applying
the new limits. It treats skipped tests as failures. For the separate instrumentation command, pass
`-e rexServer http://10.0.2.2:PORT` for a different port. To exercise a second page, start the
fixture with `scripts/test-server.sh 7399 96` and run `NetworkCostTest#opensLargeHost` with
`-e hostSessions 72`. Stop the throwaway server when done.

For release startup, use the same development signing key for both x86_64 builds and unlock the
emulator. **This mode clears all Rexile data on the selected emulator before each launch.**

```sh
scripts/measure.sh "$OLD_RELEASE_APK" launch 10 "$NEW_RELEASE_APK"
```

Exclude round zero. For each APK take the median of `TotalTime`, `TOTAL PSS` and the graphics
counters separately. Use a fresh, idle emulator for each device configuration.

To sample an active release terminal, print a numbered stream in its shell. Start with enough
history to scroll. Run once at the bottom and again after scrolling up before starting the stream
from another attached client. A simple server-side workload is

```sh
python3 -u -c 'import time
for line in range(1600):
    print("output", line)
    time.sleep(0.005)
print("complete")'
```

Begin sampling on the emulator 1.2 seconds into the stream. Keep it in the foreground. This
reads app process ticks on emulator images where the shell can access `/proc`. Check the visible
text before and after and confirm the last line and marker after jumping back to the end.

```sh
adb shell 'set -e
pid=$(pidof -s dev.rexile)
read_ticks() {
  awk "{print \$14 + \$15}" "/proc/$pid/stat"
}
hz=$(getconf CLK_TCK)
dumpsys gfxinfo dev.rexile reset >/dev/null
start=$(read_ticks)
sleep 5
end=$(read_ticks)
echo "App CPU $(((end - start) * 1000 / hz)) ms"
dumpsys gfxinfo dev.rexile | grep "Total frames rendered"'
```

---

## Earlier measurements at `47f0eeb`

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
