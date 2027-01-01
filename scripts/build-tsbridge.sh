#!/usr/bin/env bash
# Builds the embedded Tailscale node as app/libs/tsbridge.aar.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)}"
# gomobile records the local module directory even with -trimpath. Build a
# temporary copy so that the APK never contains the checkout path.
work="$(mktemp -d /tmp/rexile.XXXXXXXX)"
trap 'rm -rf "$work"' EXIT

mkdir "$work/tsbridge"
cp -R "$root/tsbridge/." "$work/tsbridge/"
cd "$work/tsbridge"
go build -o "$work/bin/" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
export PATH="$work/bin:$PATH"

# The node dials out through SOCKS. It never hosts Tailscale Serve/Funnel or
# provisions server certificates. Keep TLS verification and trust roots intact.
tags=$(paste -sd, build-tags.txt)
bind() { # abi
  gomobile bind -target="android/$1" -androidapi 29 -javapkg dev.rexile.ts \
    -trimpath -ldflags="-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384" \
    -tags "$tags" \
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
