#!/usr/bin/env bash
# Builds the embedded Tailscale node as app/libs/tsbridge.aar.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

cd "$root/tsbridge"
go build -o "$work/bin/" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
export PATH="$work/bin:$PATH"

bind() { # abi
  gomobile bind -target="android/$1" -androidapi 29 -javapkg dev.rexile.ts \
    -trimpath -ldflags="-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384" \
    -tags "ts_omit_aws,ts_omit_kube,ts_omit_tap,ts_omit_ssh,ts_omit_taildrop,ts_omit_webclient,ts_omit_completion,ts_omit_systray" \
    -o "$work/$1.aar" .
}
# Each ABI is independent, so build them side by side and merge the results.
bind arm64 & a=$!
bind amd64 & b=$!
wait $a
wait $b

mkdir -p "$work/merge" "$root/app/libs"
unzip -q "$work/arm64.aar" -d "$work/merge"
unzip -qo "$work/amd64.aar" 'jni/*' -d "$work/merge"
rm -f "$root/app/libs/tsbridge.aar"
(cd "$work/merge" && zip -qr "$root/app/libs/tsbridge.aar" .)
ls -lh "$root/app/libs/tsbridge.aar"
