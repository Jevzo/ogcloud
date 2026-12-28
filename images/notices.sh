#!/usr/bin/env bash
# Lists the software of others in the platform images, with its licences, in <folder>/notices (D-0360); `mise run
# images:stage` has built it there. The server images list theirs themselves, once their server is installed.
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
  local service=$1 module tools flags=()
  shift
  for module in "$@"; do
    flags+=(-gradle "$module/build/licenses.tsv")
  done
  tools=$(basename "$folder/$service"/dependencies/BOOT-INF/lib/spring-boot-jarmode-tools-*.jar .jar)
  for module in spring-boot-jarmode-tools spring-boot-loader; do
    flags+=(-other "org.springframework.boot:$module|${tools##*-}|Apache-2.0|https://spring.io/projects/spring-boot|")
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
cp -R "$folder/notices/gateway" "$folder/notices/gateway-contracttest"

# Caddy comes built, and its binary names what is in it. The dashboard beside it has a list of its own.
docker buildx build --quiet --target caddy --output "type=local,dest=$work/caddy" images/platform
read -r _ version < <(go version "$work/caddy/caddy")
go version -m "$work/caddy/caddy" | awk '$1 == "dep" { print $2 "@" $3 } $1 == "=>" { print "Caddy replaces a module: " $0 >"/dev/stderr"; exit 1 }' >"$work/modules"
xargs go mod download -json <"$work/modules" >"$work/caddy.json"
list web -go-modules "$work/caddy.json" \
  -other "Go|${version#go}|BSD-3-Clause|https://go.dev/dl/|$goroot/LICENSE"
