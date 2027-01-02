#!/usr/bin/env bash
# Runs a throwaway Rex server for the connected tests, apart from your own.
# It listens on loopback only, but anyone on this computer can use it.
# Usage: scripts/test-server.sh [PORT [MAX_SESSIONS]]
set -euo pipefail
limits=()
if [[ -n ${2:-} ]]; then limits+=(--max-sessions "$2"); fi
dir="$(mktemp -d)"
trap 'rm -rf "$dir"' EXIT
mkdir -p "$dir"/{run,state,config}
# The same shell on every computer: a short prompt, so that long lines wrap in the same place, and a title, which
# some distributions set for all shells and others don't.
cat > "$dir/.bash_profile" <<'EOF'
PS1='$ '
PROMPT_COMMAND='printf "\033]0;%s\007" "$PWD"'
EOF
env -i HOME="$dir" PATH="$PATH" SHELL=/bin/bash LANG=C.UTF-8 \
  XDG_RUNTIME_DIR="$dir/run" XDG_STATE_HOME="$dir/state" XDG_CONFIG_HOME="$dir/config" \
  rex server run --listen "unix://$dir/rex.sock" --extra-listen "http://127.0.0.1:${1:-7399}" \
  --allow-anonymous --state-dir "$dir/state" "${limits[@]}"
