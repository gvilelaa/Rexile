#!/usr/bin/env bash
# Cuts a release of the version in app/build.gradle.kts. See docs/releasing.md.
#
#   scripts/release.sh            tests, builds, signs and fills dist/ with the APK and its checksum
#   scripts/release.sh notes      prints the release notes, from CHANGELOG.md and dist/
#   scripts/release.sh publish    tags the commit and uploads dist/ as a draft release on GitHub
#
# With a lineage in keystore.properties, the APKs also update installs that an earlier key signed.
set -euo pipefail
cd "$(dirname "$0")/.."
die() { echo "$*" >&2; exit 1; }

command="${1:-build}"
[ $# -gt 0 ] && shift
version="$(sed -n 's/^val appVersion = "\(.*\)"$/\1/p' app/build.gradle.kts)"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta|rc)\.[0-9]+)?$ ]] || die "\"$version\" isn't a version. See docs/releasing.md."
tag="v$version"
apk="rexile-$version-arm64-v8a.apk"
sums="dist/SHA256SUMS.txt"
# A pre-release is what's under Unreleased. A stable release has a section of its own.
[[ "$version" == *-* ]] && heading="Unreleased" || heading="$version"

changes() {
  awk -v h="## [$heading]" 'index($0, h) == 1 { on = 1; next } on && (/^## \[/ || /^\[[^]]+\]: /) { exit } on' CHANGELOG.md |
    sed 's/^### /## /' | sed '/./,$!d'
}

# What's published is never built again or replaced.
unpublished() {
  [ -z "$(git ls-remote --tags origin "refs/tags/$tag")" ] || die "$tag is already published. Raise the version first."
}

notes() {
  grep -qs "  $apk\$" "$sums" || die "$sums has no checksum for $apk. Run scripts/release.sh first."
  local body url previous
  body="$(changes)"
  [ -n "$body" ] || die "CHANGELOG.md has nothing under [$heading]."
  url="$(gh repo view --json url --jq .url)"
  # A stable release counts from the last stable one, so its list holds what its pre-releases brought.
  if [ "$heading" = Unreleased ]; then
    previous="$(git describe --tags --abbrev=0 --match 'v*' --exclude "$tag" 2>/dev/null || true)"
  else
    previous="$(git describe --tags --abbrev=0 --match 'v*' --exclude '*-*' --exclude "$tag" 2>/dev/null || true)"
  fi
  local dl="$url/releases/download/$tag"
  printf '%s\n\n## 📦 Download\n\n' "$body"
  printf '| File | For |\n| --- | --- |\n'
  printf '| **[%s](%s/%s)** | Phones and tablets with Android 10 or later, 64-bit ARM |\n' "$apk" "$dl" "$apk"
  printf '| [SHA256SUMS.txt](%s/SHA256SUMS.txt) | Checking the download |\n\n' "$dl"
  printf 'New to Rexile? Start with [Getting started](%s/blob/main/docs/getting-started.md).\n\n' "$url"
  printf '## 🔒 SHA-256 checksum\n\n```\n%s\n```\n\n' "$(cat "$sums")"
  printf '[Check that an APK is genuine](%s/blob/main/SECURITY.md#check-that-an-apk-is-genuine) also has the fingerprint of the signing certificate.\n' "$url"
  # The changelog defines its links to the pre-releases at the end, which the release page doesn't have.
  [ "$heading" = Unreleased ] || printf '\n%s\n' "$(grep -F "[$version-" CHANGELOG.md | grep '^\[[^]]*\]: ' || true)"
  [ -n "$previous" ] || return 0
  printf '\n## 📜 Changes since %s\n\nDated %s. [Compare on GitHub](%s/compare/%s...%s) · [Changelog](%s/blob/main/CHANGELOG.md)\n\n' \
    "${previous#v}" "$(git log -1 --format=%cs)" "$url" "$previous" "$tag" "$url"
  printf '<details>\n<summary>Commits</summary>\n\n%s\n\n</details>\n' "$(git log --no-merges --reverse --format='- %h %s' "$previous..HEAD")"
}

# The tag only goes on a commit whose own CI run passed the unit tests, lint and every connected test. Waits if it's running.
ci_passed() {
  local sha run jobs
  sha="$(git rev-parse HEAD)"
  run="$(gh run list --workflow ci.yml --commit "$sha" --limit 1 --json databaseId --jq '.[0].databaseId // empty')"
  [ -n "$run" ] || die "CI hasn't run for this commit. Start it with: gh workflow run ci.yml --ref $(git branch --show-current)"
  gh run watch "$run" --exit-status --interval 5 > /dev/null || die "CI didn't pass: $(gh run view "$run" --json url --jq .url)"
  # A commit that changes no app code passes without these.
  jobs="$(gh run view "$run" --json jobs --jq '.jobs[] | select(.conclusion == "success") | .name')"
  for job in "Android app" "Android unit tests" "Android lint" "Connected tests 1"; do
    grep -qxF "$job" <<< "$jobs" || die "CI skipped \"$job\" for this commit. Run all of it with: gh workflow run ci.yml --ref $(git branch --show-current)"
  done
}

check_licenses() {
  local name
  for name in ghostty-MIT tailscale-BSD jsch-BSD; do
    unzip -p "$1" "assets/licenses/$name.txt" | cmp -s - "app/src/main/assets/licenses/$name.txt" ||
      die "Missing or outdated license in $1 ($name). Rebuild the APK."
  done
}

build() {
  unpublished
  local props=keystore.properties
  [ -f "$props" ] || die "There's no $props. See docs/building.md."
  prop() { sed -n "s/^$1=//p" "$props"; }
  local store lineage alias sdk tools
  store="$(prop storeFile)"
  lineage="$(prop lineage)"
  alias="$(prop keyAlias)"
  STORE_PASS="$(prop storePassword)"
  KEY_PASS="$(prop keyPassword)"
  export STORE_PASS KEY_PASS
  sdk="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties)}"
  tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"

  ./gradlew :app:testDebugUnitTest :app:assembleRelease "$@"

  mkdir -p dist
  # Only arm64 is published. The x86_64 build is for emulators, which can build their own.
  out="dist/$apk"
  # Older signature schemes would need the old key each time. Every Android that runs Rexile reads v3, which has the lineage.
  "$tools/apksigner" sign --ks "$store" --ks-key-alias "$alias" --ks-pass env:STORE_PASS --key-pass env:KEY_PASS \
    ${lineage:+--lineage "$lineage" --rotation-min-sdk-version 28 --v1-signing-enabled false --v2-signing-enabled false} --v4-signing-enabled false \
    --out "$out" app/build/outputs/apk/release/app-arm64-v8a-release.apk
  "$tools/apksigner" verify --min-sdk-version 29 "$out"
  check_licenses "$out"
  (cd dist && sha256sum "$apk" | tee SHA256SUMS.txt)
}

publish() {
  unpublished
  [ -z "$(git status --porcelain)" ] || die "There are changes that aren't committed."
  git fetch -q origin
  [ "$(git rev-parse HEAD)" = "$(git rev-parse '@{upstream}')" ] || die "Push this branch first, so the tag points at a commit that's on GitHub."
  (cd dist && sha256sum -c --quiet SHA256SUMS.txt)
  check_licenses "dist/$apk"
  ci_passed
  local body kind=()
  body="$(notes)"
  [[ "$version" == *-* ]] && kind=(--prerelease --latest=false)
  git tag -a "$tag" -m "Rexile $tag"
  git push -q origin "$tag"
  printf '%s\n' "$body" | gh release create "$tag" --verify-tag --draft "${kind[@]}" --title "Rexile $tag" --notes-file - \
    "dist/$apk" "$sums"
  echo "That's a draft. Read it on GitHub and publish it."
}

case "$command" in
  build) build "$@" ;;
  notes) notes ;;
  publish) publish ;;
  *) die "usage: scripts/release.sh [build|notes|publish]" ;;
esac
