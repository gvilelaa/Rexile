#!/usr/bin/env bash
# Prepares the emulator of a CI runner. Not for your own computer: it makes an AVD and changes /dev/kvm.
#   start      starts it in the background, from the snapshot if the cache had one
#   install    waits for it and for the APKs of the same workflow run
#   test       runs the share of this runner, number $SHARD of $SHARDS
#   snapshot   boots a new one and keeps its state, for the cache
set -euo pipefail
image="system-images;android-36;google_apis;x86_64"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
log="$RUNNER_TEMP/emulator.log"
serial=emulator-5554
# The last runners have a second emulator, and the tests that mostly wait. The others would only slow each other down.
paired=2 second=emulator-5556
pair=$(( ${SHARD:-1} - (${SHARDS:-1} - paired) ))
if (( ${SHARDS:-1} <= paired )); then pair=0; fi
# avdmanager and the emulator look in different places when XDG_CONFIG_HOME is set.
export ANDROID_AVD_HOME="$RUNNER_TEMP/avd"

boot() { # [EMULATOR_OPTION]...
  # A copy from the cache is complete. sdkmanager would spend a while on finding that out.
  if [[ ! -x "$ANDROID_HOME/emulator/emulator" || ! -f "$ANDROID_HOME/${image//;//}/package.xml" ]]; then
    (yes || true) | sdkmanager --install emulator platform-tools "$image" > /dev/null
  fi
  if [[ ! -f "$ANDROID_AVD_HOME/ci.ini" ]]; then
    mkdir -p "$ANDROID_AVD_HOME"
    echo no | avdmanager create avd --force --name ci --package "$image" --device pixel_9 > /dev/null
    # The size of a Pixel 9 in dp, with a quarter of its pixels and half its frames. The runner draws without a GPU, and
    # never got near 60 frames a second.
    sed -i -E '/^hw\.lcd\.(width|height|density|vsync)=/d; /^skin\./d' "$ANDROID_AVD_HOME/ci.avd/config.ini"
    printf '%s\n' hw.lcd.width=540 hw.lcd.height=1212 hw.lcd.density=210 hw.lcd.vsync=30 >> "$ANDROID_AVD_HOME/ci.avd/config.ini"
  fi
  echo "Booting after ${SECONDS}s"
  # The other software renderer, swiftshader_indirect, goes offline in OnboardingTest.
  exec emulator -avd ci -no-window -no-audio -no-boot-anim -no-metrics -gpu swangle \
    -cores "$((pair > 0 ? 2 : 4))" -memory 2048 -partition-size 6144 -camera-back emulated -camera-front none "$@"
}

in_background() {
  nohup "$0" boot -port 5554 "$@" > "$log" 2>&1 &
  echo $! > "$RUNNER_TEMP/emulator.pid"
}

booted() { # [SERIAL PID_FILE]
  local since=$SECONDS serial=${1:-$serial} pid=${2:-$RUNNER_TEMP/emulator.pid}
  until [[ "$(adb -s "$serial" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" == 1 ]]; do
    if (( SECONDS > since + 300 )) || ! kill -0 "$(cat "$pid")" 2> /dev/null; then
      tail -n 50 "$RUNNER_TEMP"/emulator*.log; echo "::error::The emulator didn't boot"; exit 1
    fi
    sleep 1
  done
}

case "${1:-}" in
  start)
    sudo chmod 666 /dev/kvm
    "$ANDROID_HOME/platform-tools/adb" start-server
    echo "$ANDROID_HOME/platform-tools" >> "$GITHUB_PATH"
    # Android starts as usual if the snapshot is missing or comes from another kind of processor.
    if (( pair > 0 )); then
      # Both run from the one AVD, and neither writes to it. Two that start at once often end at once.
      in_background -read-only
      nohup "$0" second > "$RUNNER_TEMP/emulator-second.log" 2>&1 &
      echo $! > "$RUNNER_TEMP/second.pid"
    else
      in_background -no-snapshot-save
    fi
    ;;
  boot) shift; boot "$@" ;;
  second) booted; boot -port 5556 -read-only ;;
  install)
    # The artifact is there as soon as the app job uploads it. If that job fails, there's nothing to wait for.
    dir="$RUNNER_TEMP/apks"
    until gh run download "$GITHUB_RUN_ID" -R "$GITHUB_REPOSITORY" -n apks -D "$dir" 2> /dev/null; do
      app=$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/jobs?per_page=100" --jq '.jobs[] | select(.name == "Android app") | .conclusion // ""' || true)
      if [[ -n "$app" && "$app" != success ]]; then echo "::error::The app wasn't built"; exit 1; fi
      (( SECONDS < 1200 )) || { echo "::error::No app after 20 minutes"; exit 1; }
      sleep 2
    done
    echo "The app came after ${SECONDS}s"
    booted
    echo "The emulator was ready after ${SECONDS}s"
    grep -iE "^Booting|snapshot|Boot completed" "$log" || true
    adb -s "$serial" shell "wm size; wm density"
    devices=("$serial")
    if (( pair > 0 )); then booted "$second" "$RUNNER_TEMP/second.pid"; devices+=("$second"); fi
    installing=()
    for device in "${devices[@]}"; do
      adb -s "$device" install -r -t "$dir"/debug/*.apk & installing+=($!)
      adb -s "$device" install -r -t "$dir"/androidTest/debug/*.apk & installing+=($!)
    done
    for pid in "${installing[@]}"; do wait "$pid"; done
    ;;
  test)
    tests="$(dirname "$0")/connected-tests.py"
    if (( pair <= 0 )); then
      exec "$tests" "$serial" --group drawing --shard "$SHARD/$((SHARDS - paired))" --times times.json
    fi
    "$tests" "$second" --group waiting --shard "$((2 * pair))/$((2 * paired))" --port 7400 --ssh-port 2309 --times times-second.json > second.log 2>&1 & other=$!
    result=0
    "$tests" "$serial" --group waiting --shard "$((2 * pair - 1))/$((2 * paired))" --times times.json || result=1
    wait "$other" || result=1
    cat second.log
    exit "$result"
    ;;
  snapshot)
    adb -s "$serial" emu kill || true
    while kill -0 "$(cat "$RUNNER_TEMP/emulator.pid")" 2> /dev/null; do sleep 1; done
    rm -rf "$RUNNER_TEMP/avd"
    in_background -no-snapshot-load
    booted
    # Android goes on starting things for a while, which every test run would otherwise share the processor with.
    sleep 45
    # Less to compress, keep and download: no cached files in memory, and nothing in the blocks that aren't used.
    adb -s "$serial" root > /dev/null
    adb -s "$serial" wait-for-device
    adb -s "$serial" shell "fstrim /data; sync; echo 3 > /proc/sys/vm/drop_caches"
    adb -s "$serial" unroot > /dev/null
    adb -s "$serial" wait-for-device
    sleep 5
    adb -s "$serial" emu avd snapshot save default_boot
    adb -s "$serial" emu kill
    while kill -0 "$(cat "$RUNNER_TEMP/emulator.pid")" 2> /dev/null; do sleep 1; done
    du -sh "$ANDROID_AVD_HOME"
    ;;
  *) echo "usage: scripts/ci-emulator.sh start|install|test|snapshot" >&2; exit 2 ;;
esac
