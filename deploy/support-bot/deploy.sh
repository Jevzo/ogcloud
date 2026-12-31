#!/usr/bin/env bash
# Builds the support server's bot (D-0384) here and starts it in the k3s cluster of a host. OGCLOUD_SSH holds the ssh
# arguments of the host, e.g. "root@host -p 2222". With --token the bot's Discord token is read from stdin.
set -euo pipefail

read -ra ssh_args <<<"${OGCLOUD_SSH:?OGCLOUD_SSH holds the ssh arguments of the host}"
cd "$(dirname "$0")/../.."
# shellcheck disable=SC2029 # What stands in a command is filled in here, on purpose.
on_host() { ssh "${ssh_args[@]}" "$@"; }

on_host kubectl apply -f - <deploy/support-bot/namespace.yaml
if [ "${1:-}" = --token ]; then
  # From stdin into the file kubectl reads, so it stands on no command line.
  on_host 'set -euo pipefail
    tr -d "[:space:]" | kubectl -n ogcloud-support create secret generic support-bot-discord --from-file=token=/dev/stdin \
      --dry-run=client -o yaml | kubectl apply -f -'
fi

case $(on_host uname -m) in
  x86_64) platform=linux/amd64 ;;
  aarch64) platform=linux/arm64 ;;
  *) echo "the host is neither x86-64 nor arm64" >&2 && exit 1 ;;
esac
pnpm --filter @ogcloud/support-bot run build
image=ogcloud-local/support-bot
# Named by what is in it: the same image restarts nothing.
tag=$(docker buildx build --quiet --provenance=false --platform "$platform" --load --tag "$image:build" apps/support-bot)
tag=${tag#sha256:} tag=${tag:0:12}
docker tag "$image:build" "$image:$tag"
docker save "$image:$tag" | on_host k3s ctr -n k8s.io images import -

sed "s|$image:TAG|$image:$tag|" deploy/support-bot/support-bot.yaml | on_host kubectl apply -f -
# A pod keeps the token it started with.
[ "${1:-}" != --token ] || on_host kubectl -n ogcloud-support rollout restart statefulset/support-bot
on_host kubectl -n ogcloud-support rollout status statefulset/support-bot --timeout=5m

on_host "k3s ctr -n k8s.io images ls -q name~=$image: | grep -v ':$tag\$' | xargs -r k3s ctr -n k8s.io images rm"
