#!/usr/bin/env bash
# Lists the software of others in the platform images, with its licences, in <folder>/notices (D-0360), once Gradle has
# written its lists (writeLicenses). The server images list theirs themselves, when their server is installed.
set -euo pipefail

folder=${1:?usage: notices.sh <folder> <architecture>}
arch=${2:?usage: notices.sh <folder> <architecture>}
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
go build -o "$work/notices" ./data-plane/pkg/cmd/notices

# list <image> [flags]
list() {
  local image=$1
  shift
  mkdir -p "$folder/notices/$image"
  "$work/notices" "$@" "$folder/notices/$image/THIRD-PARTY.txt"
}

# spring <service> <module>...: lists the libraries in those modules' jars, and what Spring Boot adds to a service itself.
spring() {
  local service=$1 module boot flags=()
  shift
  for module in "$@"; do
    flags+=(-gradle "$module/build/licenses.tsv")
  done
  boot=$(awk -F '\t' '$1 == "org.springframework.boot:spring-boot" { print $2 }' "$1/build/licenses.tsv")
  for module in spring-boot-jarmode-tools spring-boot-loader; do
    flags+=(-other "org.springframework.boot:$module|$boot|Apache-2.0|https://spring.io/projects/spring-boot|")
  done
  list "$service" "${flags[@]}"
}

spring api control-plane/api
# The controller hands out OgCloud's plugins, so its image answers for what they hold too.
spring controller control-plane/controller integrations/{paper,legacy-paper,velocity,fabric,neoforge}

goroot=$(go env GOROOT)
for binary in gateway loadbalancer template-loader bootstrap backup; do
  (cd data-plane && CGO_ENABLED=0 GOOS=linux GOARCH="$arch" go list -deps -json=Dir,Module "./cmd/$binary") >"$work/$binary.json"
  list "$binary" -goroot "$goroot" -go "$work/$binary.json"
done
# Never published, but built by the same Dockerfile.
mkdir -p "$folder/notices/gateway-contracttest"
cp "$folder/notices/gateway/THIRD-PARTY.txt" "$folder/notices/gateway-contracttest/"

# Caddy comes built. Its binary says from what, so its source tells which packages are in it. The dashboard beside it has a
# list of its own.
docker buildx build --quiet --target caddy --output "type=local,dest=$work/caddy" images/platform
read -r _ version < <(go version "$work/caddy/caddy")
go version -m "$work/caddy/caddy" >"$work/about"
caddy=github.com/caddyserver/caddy/v2
release=$(awk -v caddy="$caddy" '$1 == "dep" && $2 == caddy { print $3 }' "$work/about")
tags=$(sed -n 's/^\tbuild\t-tags=//p' "$work/about")
source=$(GOWORK=off go mod download -json "$caddy@$release" | sed -n 's/^\t"Dir": "\(.*\)",$/\1/p')
in_caddy() {
  (cd "$source" && GOWORK=off CGO_ENABLED=0 GOOS=linux GOARCH="$arch" go list -mod=readonly -tags "$tags" -deps "$@" ./cmd/caddy)
}
diff <(awk -v caddy="$caddy" '($1 == "dep" && $2 != caddy) || $1 == "=>" { print $2, $3 }' "$work/about" | sort) \
  <(in_caddy -f '{{with .Module}}{{if not .Main}}{{.Path}} {{.Version}}{{end}}{{end}}' | sed '/^$/d' | sort -u) ||
  { echo "notices: Caddy's binary holds other modules than its source" >&2; exit 1; }
in_caddy -json=Dir,Module >"$work/caddy.json"
list web -go "$work/caddy.json" \
  -other "$caddy|$release|Apache-2.0|https://github.com/caddyserver/caddy|$source/LICENSE" \
  -other "Go|${version#go}|BSD-3-Clause|https://go.dev/dl/|$goroot/LICENSE"
