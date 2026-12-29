#!/usr/bin/env bash
# Compare two x86_64 builds on a disposable emulator.
# Usage: ANDROID_SERIAL=emulator-5554 scripts/measure.sh BEFORE.apk [render|network|host] [ROUNDS]
# Cold starts: scripts/measure.sh BEFORE-release.apk launch ROUNDS AFTER-release.apk
# The launch mode clears dev.rexile data on that emulator before each run.
# For network and host, run scripts/test-server.sh in another shell first (or set REX_PORT).
set -euo pipefail
[[ ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]] || { echo "Set ANDROID_SERIAL to a disposable emulator." >&2; exit 1; }
before=${1:?Pass the original x86_64 APK}
root="$(cd "$(dirname "$0")/.." && pwd)"
after="$root/app/build/outputs/apk/debug/app-x86_64-debug.apk"
tests="$root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
rounds=${3:-5}
first=1
port=${REX_PORT:-7399}
[[ $rounds =~ ^[1-9][0-9]*$ && $port =~ ^[0-9]+$ ]] || exit 1
case "${2:-render}" in
  launch)
    after=${4:?Pass the changed release APK as the fourth argument}
    first=0 # Warm-up pair
    tests=
    ;;
  render) classes=dev.rexile.ResourceCostTest,dev.rexile.RenderCostTest ;;
  host) classes=dev.rexile.NetworkCostTest#opensLargeHost ;;
  network)
    test=dev.rexile.NetworkCostTest
    classes="$test#overlappingLayoutChanges,$test#restoresConcurrentHistoriesAndLiveSuffix"
    classes+=",$test#connectsAndRecovers,$test#restoreFromSavedPane"
    classes+=",$test#outputDoesNotMaskASilentControlSocket,$test#incomingEventsCannotHideALostUplink"
    classes+=",$test#delayedReplyCannotAnswerANewerProbe"
    ;;
  *) echo "Choose render, network, host or launch." >&2; exit 1 ;;
esac
for file in "$before" "$after" ${tests:+"$tests"}; do
  [[ -f $file ]] || { echo "Missing $file" >&2; exit 1; }
done

result=$(mktemp)
trap 'rm -f "$result"' EXIT
if [[ -n $tests ]]; then adb install -r -t "$tests"; fi
for ((i=first; i<=rounds; i++)); do
  order=(before after)
  if (( i % 2 == 0 )); then order=(after before); fi
  for build in "${order[@]}"; do
    echo "round $i $build"
    adb install -r -t "${!build}"
    if [[ -z $tests ]]; then
      adb shell pm clear dev.rexile | grep '^Success'
      adb shell am start -S -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
        -n dev.rexile/dev.rexile.MainActivity > "$result"
      cat "$result"
      grep -q '^TotalTime:' "$result"
      sleep 2
      adb shell dumpsys meminfo dev.rexile | awk '
        /TOTAL PSS|Native Heap:|Java Heap:/ {print}
        /^ *TOTAL +[0-9]/ {print "TOTAL PSS: " $2}'
      adb shell dumpsys gfxinfo dev.rexile | grep -E 'Total frames rendered:|Janky frames:|percentile:|Missed Vsync'
      adb shell am force-stop dev.rexile
      continue
    fi
    # Clearing logcat can leave another UID's records on Android 10. Delimit this
    # run without clearing unrelated logs, and fail if the marker rotated out.
    marker="rexile-$$-$i-$build-start"
    adb shell log -p i -t COST "$marker"
    baseline=false
    if [[ $build == before ]]; then baseline=true; fi
    adb shell am instrument -r -w -e baseline "$baseline" -e rexServer "http://10.0.2.2:$port" \
      -e class "$classes" dev.rexile.debug.test/androidx.test.runner.AndroidJUnitRunner > "$result"
    if ! grep -q '^OK ([1-9]' "$result" || ! grep -q '^INSTRUMENTATION_STATUS_CODE: 0' "$result" ||
       grep -q '^INSTRUMENTATION_STATUS_CODE: -' "$result"; then
      cat "$result" >&2
      exit 1
    fi
    grep '^OK (' "$result"
    adb logcat -d -s COST:I | awk -v marker="$marker" '
      index($0, marker) { current=1; next }
      current && /COST/ { print; count++ }
      END { if (!count) exit 1 }'
  done
done
