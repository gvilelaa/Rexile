#!/usr/bin/env bash
# Runs a throwaway Rex server for the connected tests, apart from your own.
# It listens on loopback only, but anyone on this computer can use it.
set -euo pipefail
dir="$(mktemp -d)"
trap 'rm -rf "$dir"' EXIT
mkdir -p "$dir"/{run,state,config}
env -i HOME="$dir" PATH="$PATH" SHELL=/bin/bash LANG=C.UTF-8 \
  XDG_RUNTIME_DIR="$dir/run" XDG_STATE_HOME="$dir/state" XDG_CONFIG_HOME="$dir/config" \
  rex server run --listen "unix://$dir/rex.sock" --extra-listen "http://127.0.0.1:${1:-7399}" \
  --allow-anonymous --state-dir "$dir/state"
