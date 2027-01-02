#!/usr/bin/env bash
# Prepares the emulator of a CI runner. Not for your own computer: it makes an AVD and changes /dev/kvm.
#   start      starts it in the background, from the snapshot if the cache had one
#   install    waits for it and for the APKs of the same workflow run
#   snapshot   boots a new one and keeps its state, for the cache
set -euo pipefail
image="system-images;android-36;google_apis;x86_64"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
log="$RUNNER_TEMP/emulator.log"
serial=emulator-5554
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
  exec emulator -avd ci -port 5554 -no-window -no-audio -no-boot-anim -no-metrics -gpu swangle \
    -cores 4 -memory 2048 -partition-size 6144 -camera-back emulated -camera-front none "$@"
}

in_background() {
  nohup "$0" boot "$@" > "$log" 2>&1 &
  echo $! > "$RUNNER_TEMP/emulator.pid"
}

booted() {
  local since=$SECONDS
  until [[ "$(adb -s "$serial" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" == 1 ]]; do
    if (( SECONDS > since + 300 )) || ! kill -0 "$(cat "$RUNNER_TEMP/emulator.pid")" 2> /dev/null; then
      tail -n 50 "$log"; echo "::error::The emulator didn't boot"; exit 1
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
    in_background -no-snapshot-save
    ;;
  boot) shift; boot "$@" ;;
  install)
    # The artifact is there as soon as the app job uploads it. If that job fails, there's nothing to wait for.
    dir="$RUNNER_TEMP/apks"
    until gh run download "$GITHUB_RUN_ID" -R "$GITHUB_REPOSITORY" -n apks -D "$dir" 2> /dev/null; do
      app=$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/jobs?per_page=100" --jq '.jobs[] | select(.name == "Android app") | .conclusion // ""' || true)
      if [[ "$app" == skipped ]]; then
        echo "::notice::Nothing in this change needs the connected tests"
        echo "skip=true" >> "$GITHUB_OUTPUT"
        exit
      fi
      if [[ -n "$app" && "$app" != success ]]; then echo "::error::The app wasn't built"; exit 1; fi
      (( SECONDS < 1200 )) || { echo "::error::No app after 20 minutes"; exit 1; }
      sleep 2
    done
    echo "The app came after ${SECONDS}s"
    booted
    echo "The emulator was ready after ${SECONDS}s"
    grep -iE "^Booting|snapshot|Boot completed" "$log" || true
    adb -s "$serial" shell "wm size; wm density"
    adb -s "$serial" install -r -t "$dir"/debug/*.apk & app=$!
    adb -s "$serial" install -r -t "$dir"/androidTest/debug/*.apk
    wait "$app"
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
  *) echo "usage: scripts/ci-emulator.sh start|install|snapshot" >&2; exit 2 ;;
esac
