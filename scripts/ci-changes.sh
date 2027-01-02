#!/usr/bin/env bash
# Compare the PR merge result with its base, or a push with the previous tip.
set -euo pipefail
base=${1:-}
android=true
bridge=true

# Manual runs, new branches and pushes beyond the shallow checkout run everything.
if [[ -n "$base" ]] && git cat-file -e "$base^{commit}" 2>/dev/null; then
  # Include both sides of renames. Unknown paths fall back to the full suite.
  changes=$(mktemp)
  trap 'rm -f "$changes"' EXIT
  git diff --no-renames --name-only -z "$base" HEAD > "$changes"
  android=false
  bridge=false
  while IFS= read -r -d '' path; do
    case "$path" in
      docs/*|art/*|*.md|.github/ISSUE_TEMPLATE/*|.github/CODEOWNERS) ;;
      tsbridge/*_test.go) bridge=true ;;
      app/*|gradle/*|gradlew*|*.gradle.kts|gradle.properties) android=true ;;
      scripts/connected-tests.py|scripts/connected-times.json|scripts/ci-emulator.sh|scripts/test-server.sh|scripts/test-ssh.sh) android=true ;;
      scripts/bootstrap.sh|scripts/build-ghostty-vt.sh|scripts/ghostty.commit) android=true ;;
      scripts/baseline-profile.sh|scripts/measure.sh|scripts/release.sh) ;;
      scripts/render-program-icons.mjs|scripts/themes.py) ;;
      *) android=true; bridge=true ;;
    esac
  done < "$changes"
fi

echo "android=$android"
echo "bridge=$bridge"
