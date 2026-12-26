#!/usr/bin/env bash
# Starts the built desktop app, once as somebody does and once as the computer does; the heavy tests run this on every
# system.
set -euo pipefail

app=${1:?usage: start-test.sh <path of the built app>}
log=$(mktemp)
shown="The networks window shows"

# Starts the app with the arguments after the first, waits for its log to say that, and ends the app again.
starts() {
  local expected=$1 seconds
  shift
  "$app" "$@" >"$log" 2>&1 &
  pid=$!
  trap 'kill "$pid" 2>/dev/null || true' EXIT
  for ((seconds = 0; seconds < 60; seconds++)); do
    if grep -E "$expected" "$log"; then
      # Whatever still goes wrong right after the start.
      sleep 3
      kill "$pid" 2>/dev/null || break
      wait "$pid" 2>/dev/null || true
      return
    fi
    kill -0 "$pid" 2>/dev/null || break
    sleep 1
  done
  echo "The app did not start with '$*':" >&2
  cat "$log" >&2
  exit 1
}

starts "$shown"
# Where there is no tray, somebody could not reach it without a window.
starts "Started without a window|$shown" --in-background
