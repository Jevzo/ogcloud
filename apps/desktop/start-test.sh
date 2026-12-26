#!/usr/bin/env bash
# Starts the built desktop app and waits until its first window shows its page; the heavy tests run this on every system.
set -euo pipefail

app=${1:?usage: start-test.sh <path of the built app>}
log=$(mktemp)

"$app" >"$log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT

for _ in $(seq 60); do
  if grep "The networks window shows" "$log"; then exit 0; fi
  kill -0 "$pid" 2>/dev/null || break
  sleep 1
done
echo "The app did not show its first window:" >&2
cat "$log" >&2
exit 1
