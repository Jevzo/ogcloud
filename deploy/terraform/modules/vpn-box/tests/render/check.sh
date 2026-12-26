#!/usr/bin/env bash
# Runs in the box's Ubuntu: the rendered cloud-init must pass cloud-init's schema, and the files it writes must pass
# `nft -c` and `nginx -t`, the gotchas madstack's box hit (a comment before #cloud-config, a missing stream module).
# Then the rules and the peer helper are tried: what a CI peer reaches, and what a mistyped peer leaves behind.
set -euo pipefail

user_data="$1"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq >/dev/null
apt-get install -y -qq cloud-init nftables nginx libnginx-mod-stream python3-yaml iproute2 curl >/dev/null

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

# A namespace stands in for a peer, with the address the box would have given it: a person's, then CI's.
nft -f /etc/nftables.d/ogcloud-vpn.nft
ip address del "$address/32" dev lo
ip netns add peer
ip link add wg0 type veth peer name peer0 netns peer
ip address add "$address/24" dev wg0
ip link set wg0 up
ip -n peer link set peer0 up
python3 -m http.server 443 --bind "$address" >/dev/null 2>&1 &
server=$!
reaches_the_box() {
  ip -n peer address flush dev peer0
  ip -n peer address add "$1/24" dev peer0
  ip netns exec peer curl -s -o /dev/null --retry 5 --retry-connrefused --retry-delay 1 --connect-timeout 2 "http://$address:443/"
}
if ! reaches_the_box "${address%.*}.2"; then
  echo "a person's peer does not reach the box's own port" >&2
  exit 1
fi
if reaches_the_box "${address%.*}.130"; then
  echo "a CI peer reaches the box itself, which nobody named for it" >&2
  exit 1
fi
kill "$server"

conf=/etc/wireguard/wg0.conf
stubs=$(mktemp -d)
mkdir -p /etc/wireguard
printf '[Interface]\n' > "$conf"
# As the real one: `wg set` takes nothing but a key.
cat > "$stubs/wg" <<'WG'
#!/bin/sh
case "$1 $2" in
  "set wg0") [ "${#4}" -eq 44 ] ;;
  "show wg0") echo SERVERKEY ;;
esac
WG
# shellcheck disable=SC2016 # expanded by the stub
printf '#!/bin/sh\n[ -n "$METADATA" ] && echo "$METADATA"\n' > "$stubs/curl"
chmod +x "$stubs"/* /usr/local/sbin/ogcloud-vpn-peer
peer() {
  METADATA=$1 PATH="$stubs:$PATH" ogcloud-vpn-peer add "${@:2}" 2>&1
}
key=$(printf 'A%.0s' {1..43})=
if peer 203.0.113.7 laptop ops || peer 203.0.113.7 laptop "${key%?}" || peer "" laptop "$key"; then
  echo "a peer without a key or an endpoint was added" >&2
  exit 1
fi
if grep -q Peer "$conf"; then
  echo "a refused peer stands in $conf, so the tunnel would not come up after a reboot" >&2
  exit 1
fi
config=$(peer 203.0.113.7 laptop "$key")
grep -qx "Endpoint = 203.0.113.7:51820" <<<"$config"
grep -qx "PublicKey = $key" "$conf"
echo "the box's cloud-init, nftables rules, nginx config and peer helper hold"
