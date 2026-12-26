#!/usr/bin/env bash
# Adds, lists and removes WireGuard peers on OgCloud's VPN box (D-0045).
#
#   ogcloud-vpn-peer add <name> [client-pubkey]         split tunnel: only OgCloud's admin addresses
#   ogcloud-vpn-peer add <name> [client-pubkey] --ops   full IPv4 tunnel, for Terraform applies after lockdown
#   ogcloud-vpn-peer list
#   ogcloud-vpn-peer remove <name>
#
# Peers live in wg0.conf, not in Terraform: a user_data change would replace the box and every key with it.
set -euo pipefail

CONF=/etc/wireguard/wg0.conf
ALLOWED_IPS_FILE=/etc/ogcloud-vpn/client-allowed-ips
# TUNNEL_CIDR and WG_PORT, written by cloud-init.
# shellcheck source=/dev/null
. /etc/ogcloud-vpn/vpn.env
BASE="${TUNNEL_CIDR%.*}"
# People take the lower half of the /24; the upper half is CI's, whose forward rule is narrower, so a laptop landing
# there would silently lose everything else.
LAST_PERSON=126

usage() {
  echo "usage: ogcloud-vpn-peer {add <name> [client-pubkey] [--ops]|list|remove <name>}" >&2
  exit 2
}

# The box's own address, from Hetzner's metadata service rather than a lookup on the internet.
box_address() {
  curl -fsS --max-time 5 http://169.254.169.254/hetzner/v1/metadata/public-ipv4
}

next_address() {
  local used host=2
  used="$(grep -oE "AllowedIPs = ${BASE//./\\.}\.[0-9]+/32" "$CONF" | grep -oE '[0-9]+/32$' | cut -d/ -f1 || true)"
  while grep -qx "$host" <<<"$used"; do
    host=$((host + 1))
  done
  if [ "$host" -gt "$LAST_PERSON" ]; then
    echo "the people's half of $TUNNEL_CIDR is full" >&2
    exit 1
  fi
  printf '%s.%s' "$BASE" "$host"
}

add() {
  local name="${1:-}" client_pub="" client_priv="" allowed address config box
  [ -n "$name" ] || usage
  shift
  allowed="$(tr -d '[:space:]' < "$ALLOWED_IPS_FILE" | sed 's/,/, /g')"
  for arg in "$@"; do
    case "$arg" in
      --ops) allowed="0.0.0.0/0" ;;
      *) client_pub="$arg" ;;
    esac
  done
  if [ -n "$client_pub" ] && ! [[ $client_pub =~ ^[A-Za-z0-9+/]{43}=$ ]]; then
    echo "not a WireGuard public key: $client_pub" >&2
    usage
  fi
  if grep -qx "# peer: $name" "$CONF"; then
    echo "peer exists: $name" >&2
    exit 1
  fi
  address="$(next_address)"
  if ! box="$(box_address)" || [ -z "$box" ]; then
    echo "Hetzner's metadata service does not name the box's address" >&2
    exit 1
  fi
  if [ -z "$client_pub" ]; then
    client_priv="$(wg genkey)"
    client_pub="$(printf '%s' "$client_priv" | wg pubkey)"
  fi
  # Written down only once WireGuard has taken it: a file it cannot read keeps the tunnel down after the next reboot.
  wg set wg0 peer "$client_pub" allowed-ips "$address/32"
  printf '\n# peer: %s\n[Peer]\nPublicKey = %s\nAllowedIPs = %s/32\n' "$name" "$client_pub" "$address" >> "$CONF"
  echo "added $name -> $address" >&2

  config="$(cat <<CLIENT
[Interface]
PrivateKey = ${client_priv:-<your-private-key>}
Address = ${address}/32

[Peer]
PublicKey = $(wg show wg0 public-key)
Endpoint = ${box}:${WG_PORT}
AllowedIPs = ${allowed}
PersistentKeepalive = 25
CLIENT
)"
  printf '%s\n' "$config"
  # The private key is printed once and kept nowhere; a QR code carries it to a phone.
  if [ -n "$client_priv" ]; then
    printf '%s' "$config" | qrencode -t ansiutf8
  fi
}

list() {
  grep -E '^# peer: |^AllowedIPs = ' "$CONF" | sed 's/^# peer: /\n/'
  echo
  wg show wg0
}

remove() {
  local name="${1:-}" pub tmp
  [ -n "$name" ] || usage
  pub="$(awk -v n="# peer: $name" '$0 == n { found = 1 } found && /^PublicKey/ { print $3; exit }' "$CONF")"
  if [ -z "$pub" ]; then
    echo "no such peer: $name" >&2
    exit 1
  fi
  wg set wg0 peer "$pub" remove
  # The comment and the three lines of its [Peer] block; cat -s keeps blank lines from piling up.
  tmp="$(mktemp)"
  awk -v n="# peer: $name" '$0 == n { skip = 3; next } skip > 0 { skip--; next } { print }' "$CONF" | cat -s > "$tmp"
  install -m 600 "$tmp" "$CONF"
  rm -f "$tmp"
  echo "removed $name" >&2
}

case "${1:-}" in
  add)
    shift
    add "$@"
    ;;
  list) list ;;
  remove) remove "${2:-}" ;;
  *) usage ;;
esac
