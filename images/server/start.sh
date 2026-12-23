#!/bin/sh
# Starts the server in /data (D-0119) with the image's JVM flags, then the group's, which win (D-0139).
# No globbing: the flags are split into words below, and a `*` in one must stay as typed (D-0143).
set -euf
# Proxies forward with the newest token (D-0065); Velocity reads it once, from a file of its own.
if [ -n "${OGCLOUD_FORWARDING_SECRET_FILE:-}" ]; then
  token=$(grep -v '^[[:space:]]*$' "${OGCLOUD_FORWARDING_TOKENS_FILE}" | tail -n 1)
  if [ -z "${token}" ]; then
    echo "no forwarding token in ${OGCLOUD_FORWARDING_TOKENS_FILE}" >&2
    exit 1
  fi
  mkdir -p "$(dirname "${OGCLOUD_FORWARDING_SECRET_FILE}")"
  (umask 077 && printf '%s' "${token}" > "${OGCLOUD_FORWARDING_SECRET_FILE}")
fi
# Geyser rewrites a config older than itself and sets its identity file's mode, so it gets copies of the mounted ones
# (D-0286).
if [ -n "${OGCLOUD_GEYSER_CONFIG_FILE:-}" ]; then
  mkdir -p nethernet
  cat "${OGCLOUD_GEYSER_CONFIG_FILE}" > config.yml
  (umask 077 && cat "${OGCLOUD_GEYSER_IDENTITY_FILE}" > nethernet/identity.pem)
fi
# The heap's share of the memory limit. Beside its heap a server needs up to 500 MB for classes, compiled code, the
# garbage collector and native memory, whatever its limit is, so a flat share would leave a small one nothing (D-0281).
# It comes first: flags that name a share or a size of their own win, the proxies' and a group's.
heap_reserve_mb=700
heap_permille=500
limit=$(cat /sys/fs/cgroup/memory.max 2>/dev/null || echo max)
if [ "${limit}" != max ]; then
  limit_mb=$((limit / 1048576))
  heap_permille=$(((limit_mb - heap_reserve_mb) * 1000 / limit_mb))
  [ "${heap_permille}" -ge 500 ] || heap_permille=500
  [ "${heap_permille}" -le 750 ] || heap_permille=750
fi
heap_share="$((heap_permille / 10)).$((heap_permille % 10))"
# Each variable holds space-separated flags, so word splitting is wanted.
# shellcheck disable=SC2086
exec java "-XX:InitialRAMPercentage=${heap_share}" "-XX:MaxRAMPercentage=${heap_share}" ${DEFAULT_JVM_FLAGS} ${OGCLOUD_JVM_FLAGS:-} ${SERVER_ARGS}
