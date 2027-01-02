#!/usr/bin/env bash
# Runs the connected tests on the emulators of a CI runner. Not for your own computer: it makes an AVD and changes /dev/kvm.
#   start               starts two in the background, from the snapshot if the cache had one
#   install             waits for them and for the APKs of the same workflow run
#   test SHARD SHARDS   shares a shard between the two
#   logs                keeps what both devices logged
#   snapshot            boots a new one and keeps its state, for the cache
set -euo pipefail
image="system-images;android-36;google_apis;x86_64"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
ports=(5554 5556)
# avdmanager and the emulator look in different places when XDG_CONFIG_HOME is set.
export ANDROID_AVD_HOME="$RUNNER_TEMP/avd"

prepare() {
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
}

boot() { # PORT [EMULATOR_OPTION]...
  # The other software renderer, swiftshader_indirect, goes offline in OnboardingTest.
  nohup emulator -avd ci -port "$1" -no-window -no-audio -no-boot-anim -no-metrics -gpu swangle \
    -cores 4 -memory 3072 -partition-size 6144 -camera-back emulated -camera-front none "${@:2}" > "$RUNNER_TEMP/emulator-$1.log" 2>&1 &
  echo $! > "$RUNNER_TEMP/emulator-$1.pid"
}

running() { [[ -f "$RUNNER_TEMP/emulator-$1.pid" ]] && kill -0 "$(cat "$RUNNER_TEMP/emulator-$1.pid")" 2> /dev/null; }

quit() { # PORT
  adb -s "emulator-$1" emu kill || true
  while running "$1"; do sleep 1; done
}

booted() { # PORT
  local since=$SECONDS
  until [[ "$(adb -s "emulator-$1" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" == 1 ]]; do
    if (( SECONDS > since + 300 )) || { [[ -f "$RUNNER_TEMP/prepared" ]] && ! running "$1"; }; then
      tail -n 50 "$RUNNER_TEMP"/*.log; echo "::error::The emulator didn't boot"; exit 1
    fi
    sleep 1
  done
}

case "${1:-}" in
  start)
    sudo chmod 666 /dev/kvm
    "$ANDROID_HOME/platform-tools/adb" start-server
    echo "$ANDROID_HOME/platform-tools" >> "$GITHUB_PATH"
    nohup "$0" both > "$RUNNER_TEMP/prepare.log" 2>&1 &
    ;;
  both)
    prepare
    # Both run from the one AVD, and neither writes to it. Android starts as usual if the snapshot is missing or comes
    # from another kind of processor.
    for port in "${ports[@]}"; do boot "$port" -read-only; done
    touch "$RUNNER_TEMP/prepared"
    ;;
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
    for port in "${ports[@]}"; do booted "$port"; done
    echo "The emulators were ready after ${SECONDS}s"
    grep -hiE "snapshot|Boot completed" "$RUNNER_TEMP"/emulator-*.log || true
    installing=()
    for port in "${ports[@]}"; do
      (while IFS= read -r apk; do adb -s "emulator-$port" install -r -t "$apk" < /dev/null; done < <(find "$dir" -name '*.apk')) &
      installing+=($!)
    done
    for pid in "${installing[@]}"; do wait "$pid"; done
    ;;
  test)
    testing=()
    for i in 0 1; do
      "$(dirname "$0")/connected-tests.py" "emulator-${ports[i]}" --shard "$((2 * $2 - 1 + i))/$((2 * $3))" \
        --port $((7399 + i)) --ssh-port $((2299 + 10 * i)) --times "times-$i.json" > "tests-$i.log" 2>&1 &
      testing+=($!)
    done
    result=0
    for i in 0 1; do wait "${testing[i]}" || result=1; cat "tests-$i.log"; done
    exit "$result"
    ;;
  logs) for port in "${ports[@]}"; do timeout 30 adb -s "emulator-$port" logcat -d > "logcat-$port.txt" || true; done ;;
  snapshot)
    for port in "${ports[@]}"; do quit "$port"; done
    rm -rf "$RUNNER_TEMP/avd"
    prepare
    port=${ports[0]} serial="emulator-${ports[0]}"
    boot "$port" -no-snapshot-load
    booted "$port"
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
    quit "$port"
    du -sh "$ANDROID_AVD_HOME"
    ;;
  *) echo "usage: scripts/ci-emulator.sh start|install|test SHARD SHARDS|logs|snapshot" >&2; exit 2 ;;
esac
