#!/usr/bin/env bash
# Kills the controller leader, then the Valkey primary, on the test server (T-0609, D-0175), reinstalled for it with two
# controllers and Sentinel (D-0048), and puts the usual install back. Runs there as root from /opt/ogcloud.
# OGCLOUD_VALUES names the usual install's values files; the Cloudflare token comes on stdin.
set -euo pipefail

: "${OGCLOUD_TAG:?OGCLOUD_TAG names the images to install}"
origin=${OGCLOUD_PUBLIC_ORIGIN:?OGCLOUD_PUBLIC_ORIGIN is the public origin of the install}
usual_values=${OGCLOUD_VALUES:-}
work=build/k3s

IFS= read -r OGCLOUD_CLOUDFLARE_API_TOKEN || true
# Without it the reinstalls would drop the public certificate's Let's Encrypt issuer (D-0160).
if [ -z "$OGCLOUD_CLOUDFLARE_API_TOKEN" ]; then
  echo "the Cloudflare API token must come on stdin" >&2
  exit 2
fi
export OGCLOUD_CLOUDFLARE_API_TOKEN
export OGCLOUD_E2E_ORIGIN="$origin" OGCLOUD_E2E_KUBE_CONTEXT=default OGCLOUD_E2E_STATE="$PWD/$work/e2e"

mkdir -p "$work"
cat > "$work/failover.yaml" <<'EOF'
controller:
  replicas: 2
valkey:
  sentinel: true
EOF

restore() {
  local status=$?
  trap - EXIT
  echo "== Putting the usual install back"
  OGCLOUD_VALUES="$usual_values" deploy/k3s/install.sh || status=1
  exit "$status"
}

trap restore EXIT
echo "== Installing with two controllers and Valkey behind Sentinel"
OGCLOUD_VALUES="$usual_values $PWD/$work/failover.yaml" deploy/k3s/install.sh
pnpm install --frozen-lockfile
mise run seed
pnpm --filter @ogcloud/e2e run failover
