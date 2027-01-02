#!/usr/bin/env bash
# Records which code the app runs on an emulator, for Android to compile when it installs the app. An APK that doesn't
# come from a store gets no such profile otherwise, and starts out slow. Needs a userdebug emulator and test-server.sh.
# Usage: baseline-profile.sh [EMULATOR_SERIAL]. Use the app when the script asks you to. REX_PORT is the port of
# test-server.sh, 7399 by default. DRIVE can name a program that uses the app instead of you. It gets the serial.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
serial="${1:-emulator-5554}"
app=dev.rexile.profiling
adb="${ADB:-adb} -s $serial"
case "$serial" in emulator-*) ;; *) echo "error: $serial isn't an emulator" >&2; exit 1 ;; esac

"$root/gradlew" -p "$root" -q :app:assembleProfiling
$adb install -r "$root/app/build/outputs/apk/profiling/app-x86_64-profiling.apk" > /dev/null
$adb shell am start -W -a android.intent.action.VIEW -d "'rex://pair?url=http://10.0.2.2:${REX_PORT:-7399}&n=profile'" "$app/dev.rexile.MainActivity" > /dev/null
if [ -n "${DRIVE:-}" ]; then "$DRIVE" "$serial"; else read -rp "Connect to the host and finish the setup, then open, scroll and type in a terminal. Press Enter when done. "; fi

# Asks the running app to write down what it has used so far.
$adb shell am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE "$app/androidx.profileinstaller.ProfileInstallReceiver" > /dev/null
sleep 3
$adb shell cmd package dump-profiles --dump-classes-and-methods "$app" > /dev/null
# Compose and the other AndroidX libraries bring profiles of their own.
$adb shell cat "/data/misc/profman/$app-primary.prof.txt" | tr -d '\r' |
  grep -E "^[HSP]*L(dev/rexile|okhttp3|okio|kotlinx/coroutines|kotlinx/serialization)/" | sed -E "s/\\+.*//" | LC_ALL=C sort -u > "$root/app/src/main/baseline-prof.txt"
$adb uninstall "$app" > /dev/null
wc -l "$root/app/src/main/baseline-prof.txt"
