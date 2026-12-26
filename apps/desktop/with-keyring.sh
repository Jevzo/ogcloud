#!/usr/bin/env bash
# Runs a command beside an unlocked secret service of its own, which a Linux desktop has and a CI runner lacks.
set -euo pipefail

# shellcheck disable=SC2016 # The inner shell expands them.
exec dbus-run-session -- bash -euo pipefail -c '
  echo | gnome-keyring-daemon --unlock --components=secrets >/dev/null
  exec "$@"' bash "$@"
