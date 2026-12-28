#!/usr/bin/env bash
# Builds the release APKs, signs them with the key in keystore.properties and puts them in dist/ with checksums.
# With a lineage there too, the APKs also update installs that an earlier key signed.
set -euo pipefail
cd "$(dirname "$0")/.."
props=keystore.properties
[ -f "$props" ] || { echo "There's no $props. See Build in the README." >&2; exit 1; }
prop() { sed -n "s/^$1=//p" "$props"; }
store="$(prop storeFile)"
lineage="$(prop lineage)"
alias="$(prop keyAlias)"
STORE_PASS="$(prop storePassword)"
KEY_PASS="$(prop keyPassword)"
export STORE_PASS KEY_PASS

sdk="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties)}"
tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"
version="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)"

./gradlew :app:testDebugUnitTest :app:assembleRelease "$@"

mkdir -p dist
for abi in arm64-v8a:arm64 x86_64:x86_64; do
  out="dist/rexile-$version-${abi#*:}.apk"
  # Older signature schemes would need the old key each time. Every Android that runs Rexile reads v3, which has the lineage.
  "$tools/apksigner" sign --ks "$store" --ks-key-alias "$alias" --ks-pass env:STORE_PASS --key-pass env:KEY_PASS \
    ${lineage:+--lineage "$lineage" --rotation-min-sdk-version 28 --v1-signing-enabled false --v2-signing-enabled false} --v4-signing-enabled false \
    --out "$out" "app/build/outputs/apk/release/app-${abi%:*}-release.apk"
  "$tools/apksigner" verify --min-sdk-version 29 "$out"
done
cd dist
sha256sum "rexile-$version-arm64.apk" "rexile-$version-x86_64.apk" | tee "rexile-$version-SHA256SUMS"
