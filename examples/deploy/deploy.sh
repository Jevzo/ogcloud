#!/usr/bin/env bash
# Starts the example plugins' PostgreSQL in the cluster that kubectl points at, and writes what the plugins need to log in
# to the file named first: examples/deploy/deploy.sh database.properties. KUBECTL may hold another way to call kubectl,
# such as "ssh root@host kubectl". Run again, it changes no password and no data.
set -euo pipefail

settings=${1:?name the file for the plugins\' settings, such as database.properties}
read -ra kubectl <<<"${KUBECTL:-kubectl}"
here=$(cd "$(dirname "$0")" && pwd)

"${kubectl[@]}" apply -f - <"$here/namespace.yaml"
if [ -z "$("${kubectl[@]}" -n games get secret games-db --ignore-not-found -o name)" ]; then
  # Through stdin, so that they stand on no command line.
  "${kubectl[@]}" create -f - <<MANIFEST
apiVersion: v1
kind: Secret
metadata: { name: games-db, namespace: games }
stringData: { password: "$(openssl rand -hex 24)", admin: "$(openssl rand -hex 24)" }
MANIFEST
fi
"${kubectl[@]}" apply -f - <"$here/games-db.yaml"
"${kubectl[@]}" -n games rollout status statefulset/games-db --timeout=5m

password=$("${kubectl[@]}" -n games get secret games-db -o 'jsonpath={.data.password}' | base64 --decode)
(umask 077 && printf 'password = %s\n' "$password" >"$settings")
echo "The plugins' settings are in $settings. Whoever reads them can change coins and stats, so keep them out of git."
