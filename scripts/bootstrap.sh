#!/usr/bin/env bash
# Builds the native pieces that Gradle links against. Run once after cloning.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
"$here/build-ghostty-vt.sh" & a=$!
"$here/build-tsbridge.sh" & b=$!
wait $a
wait $b
