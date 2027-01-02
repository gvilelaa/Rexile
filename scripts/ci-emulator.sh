#!/usr/bin/env bash
# Prepares the emulator of a CI runner. `start` returns once Android downloads and boots in the background, and
# `install` waits for it and for the APKs of the same workflow run. Not for your own computer: it makes an AVD.
set -euo pipefail
image="system-images;android-36;google_apis;x86_64"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
log="$RUNNER_TEMP/emulator.log"
serial=emulator-5554
# avdmanager and the emulator look in different places when XDG_CONFIG_HOME is set.
export ANDROID_AVD_HOME="$RUNNER_TEMP/avd"

boot() {
  mkdir -p "$ANDROID_AVD_HOME"
  # A copy from the cache is complete. sdkmanager would spend a while on finding that out.
  if [[ ! -x "$ANDROID_HOME/emulator/emulator" || ! -f "$ANDROID_HOME/${image//;//}/package.xml" ]]; then
    (yes || true) | sdkmanager --install emulator platform-tools "$image" > /dev/null
  fi
  echo no | avdmanager create avd --force --name ci --package "$image" --device pixel_9 > /dev/null
  # The other software renderer, swiftshader_indirect, goes offline in OnboardingTest.
  # A quarter of the pixels of a Pixel 9, and the same size in dp. The runner draws without a GPU.
  sed -i -E '/^hw\.lcd\.(width|height|density)=/d; /^skin\./d' "$ANDROID_AVD_HOME/ci.avd/config.ini"
  printf '%s\n' hw.lcd.width=540 hw.lcd.height=1212 hw.lcd.density=210 >> "$ANDROID_AVD_HOME/ci.avd/config.ini"
  echo "Booting after ${SECONDS}s"
  exec emulator -avd ci -port 5554 -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu swangle \
    -cores 4 -memory 4096 -partition-size 6144 -camera-back emulated -camera-front none
}

case "${1:-}" in
  start)
    sudo chmod 666 /dev/kvm
    "$ANDROID_HOME/platform-tools/adb" start-server
    echo "$ANDROID_HOME/platform-tools" >> "$GITHUB_PATH"
    nohup "$0" boot > "$log" 2>&1 &
    echo $! > "$RUNNER_TEMP/emulator.pid"
    ;;
  boot) boot ;;
  install)
    # The artifact is there as soon as the app job uploads it. If that job fails, there's nothing to wait for.
    dir="$RUNNER_TEMP/apks"
    until gh run download "$GITHUB_RUN_ID" -R "$GITHUB_REPOSITORY" -n apks -D "$dir" 2> /dev/null; do
      app=$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/jobs?per_page=100" --jq '.jobs[] | select(.name == "Android app") | .conclusion // ""' || true)
      if [[ -n "$app" && "$app" != success ]]; then echo "::error::The app wasn't built"; exit 1; fi
      (( SECONDS < 1200 )) || { echo "::error::No app after 20 minutes"; exit 1; }
      sleep 4
    done
    echo "The app came after ${SECONDS}s"
    booting=$SECONDS
    until [[ "$(adb -s "$serial" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" == 1 ]]; do
      if (( SECONDS > booting + 300 )) || ! kill -0 "$(cat "$RUNNER_TEMP/emulator.pid")" 2> /dev/null; then
        tail -50 "$log"; echo "::error::The emulator didn't boot"; exit 1
      fi
      sleep 1
    done
    echo "The emulator was ready after ${SECONDS}s"
    grep "^Booting" "$log"
    adb -s "$serial" shell "wm size; wm density"
    while IFS= read -r apk; do adb -s "$serial" install -r -t "$apk"; done < <(find "$dir" -name '*.apk')
    ;;
  *) echo "usage: scripts/ci-emulator.sh start|install" >&2; exit 2 ;;
esac
