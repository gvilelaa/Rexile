#!/usr/bin/env bash
# Cross-compiles libghostty-vt (MIT) into app/src/main/cpp/ghostty.
# Needs Zig 0.17 on PATH or in $ZIG, and the Android NDK.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
commit="$(cat "$root/scripts/ghostty.commit")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)}"
zig="${ZIG:-zig}"
src="${GHOSTTY_SRC:-$root/.cache/ghostty}"
out="$root/app/src/main/cpp/ghostty"

if [ ! -d "$src" ]; then
  git init -q "$src"
  git -C "$src" fetch -q --depth 1 https://github.com/ghostty-org/ghostty.git "$commit"
  git -C "$src" checkout -q FETCH_HEAD
fi
if [ "$(git -C "$src" rev-parse HEAD)" != "$commit" ]; then
  echo "error: $src isn't at $commit" >&2
  exit 1
fi

build() { # zig-arch android-abi
  (cd "$src" && "$zig" build -Demit-lib-vt -Dtarget="$1-linux-android.29" \
    -Doptimize=ReleaseFast -Dstrip=true --prefix "$root/.cache/vt-$2")
}
build aarch64 arm64-v8a & a=$!
build x86_64 x86_64 & b=$!
wait $a
wait $b

rm -rf "$out"
for abi in arm64-v8a x86_64; do
  mkdir -p "$out/lib/$abi"
  cp -L "$root/.cache/vt-$abi/lib/libghostty-vt.a" "$out/lib/$abi/"
done
cp -R "$root/.cache/vt-arm64-v8a/include" "$out/include"
cp "$src/LICENSE" "$out/LICENSE"
ls -lh "$out"/lib/*/
