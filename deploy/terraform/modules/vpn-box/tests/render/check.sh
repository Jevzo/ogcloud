#!/usr/bin/env bash
# Runs in the box's Ubuntu: the rendered cloud-init must pass cloud-init's schema, and the files it writes must pass
# `nft -c` and `nginx -t`, the gotchas madstack's box hit (a comment before #cloud-config, a missing stream module).
set -euo pipefail

user_data="$1"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq >/dev/null
apt-get install -y -qq cloud-init nftables nginx libnginx-mod-stream python3-yaml iproute2 >/dev/null

if [ "$(head -n 1 "$user_data")" != "#cloud-config" ]; then
  echo "the user data does not start with #cloud-config" >&2
  exit 1
fi
cloud-init schema --config-file "$user_data"

# Writes every file cloud-init would, then checks the two configs as the box loads them.
python3 - "$user_data" <<'PY'
import os, sys, yaml
for entry in yaml.safe_load(open(sys.argv[1]))["write_files"]:
    os.makedirs(os.path.dirname(entry["path"]), exist_ok=True)
    with open(entry["path"], "w") as out:
        out.write(entry["content"])
PY
nft -c -f /etc/nftables.d/ogcloud-vpn.nft
printf 'stream {\n    include /etc/nginx/stream.d/*.conf;\n}\n' >> /etc/nginx/nginx.conf
# On the box wg0 holds the tunnel address before runcmd's `nginx -t`; here the loopback stands in for wg0.
address=$(sed -n 's/^ *listen \([0-9.]*\):443;$/\1/p' /etc/nginx/stream.d/ogcloud-admin.conf)
if [ -z "$address" ]; then
  echo "the nginx stream config listens on no tunnel address" >&2
  exit 1
fi
ip address add "$address/32" dev lo
nginx -t
bash -n /usr/local/sbin/ogcloud-vpn-peer
echo "the box's cloud-init, nftables rules and nginx config are valid"
