#!/usr/bin/env bash
# Prepares the desktop app's packages for its updates (D-0319); apps/desktop/package.sh builds them.
#   sign <version> <folder>                          signs every package an update uses, with the key in
#                                                    TAURI_SIGNING_PRIVATE_KEY
#   updates <version> <folder> <url> [-partial]      writes updates.json into the folder: what tells the app of that
#                                                    version, whose packages are published below url
set -euo pipefail

fail() {
  echo "desktop: $*" >&2
  exit 1
}

sign() {
  local version=$1 folder=$2 package
  : "${TAURI_SIGNING_PRIVATE_KEY:?TAURI_SIGNING_PRIVATE_KEY holds the key that signs updates}"
  for package in "$folder"/ogcloud-desktop-"$version"-*; do
    case $package in
      # Only opened by hand: an update of a Mac uses the archive beside it.
      *.dmg | *.sig) ;;
      *) pnpm --filter @ogcloud/desktop exec tauri signer sign --app-version "$version" "$package" >/dev/null ;;
    esac
  done
}

updates() {
  local version=$1 folder=$2 url=$3
  shift 3
  (cd data-plane && go run ./pkg/cmd/release updates "$@" "$version" "$url" "$folder") >"$folder/updates.json"
}

command=${1:-}
shift || true
case $command in
  sign) [[ $# -eq 2 ]] || fail "usage: sign <version> <folder>" ;;
  updates) [[ $# -eq 3 || ($# -eq 4 && $4 == -partial) ]] || fail "usage: updates <version> <folder> <url> [-partial]" ;;
  *) fail "usage: desktop.sh sign|updates …" ;;
esac
version=$1
folder=$(cd "$2" && pwd)
shift 2
cd "$(dirname "$0")/../.."
"$command" "$version" "$folder" "$@"
