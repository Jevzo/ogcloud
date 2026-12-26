#!/usr/bin/env bash
# Publishes the desktop app's packages, which apps/desktop/package.sh built into <folder> (D-0345 to D-0347).
#   sign <version> <folder>       signs every package an update uses, with the key in TAURI_SIGNING_PRIVATE_KEY
#   updates <version> <folder> <url> <config.json> [-partial]
#                                 writes updates.json into the folder: what tells the app of that version, whose packages
#                                 are published below url; the app's config names the key they must be signed with
#   release <version> <folder>    adds the packages, their checksums, signed keyless, and an SBOM to the draft release of
#                                 that version and makes it public
#   announce <version> <folder>   tells installed apps of that version
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)

readonly REPOSITORY=https://github.com/Jevzo/ogcloud
readonly BRANCH=desktop-updates
# Keyless signatures (D-0197) carry the signing workflow as their identity.
readonly IDENTITY='^https://github\.com/Jevzo/ogcloud/\.github/workflows/publish\.yml@refs/heads/(v2|main)$'
readonly ISSUER=https://token.actions.githubusercontent.com

fail() {
  echo "desktop: $*" >&2
  exit 1
}

sign() {
  local package
  : "${TAURI_SIGNING_PRIVATE_KEY:?TAURI_SIGNING_PRIVATE_KEY holds the key that signs updates}"
  cd "$root"
  for package in "$folder/ogcloud-desktop-$version"-*; do
    case $package in
      # Only opened by hand: an update of a Mac uses the archive beside it.
      *.dmg | *.sig) ;;
      *) pnpm --filter @ogcloud/desktop exec tauri signer sign --app-version "$version" "$package" >/dev/null ;;
    esac
  done
}

updates() {
  local url=$1 config=$2
  shift 2
  cd "$root/data-plane"
  go run ./pkg/cmd/release updates "$@" "$version" "$url" "$folder" "$config" >"$folder/updates.json"
}

release() {
  local tag=v$version name=ogcloud-desktop-$version packages=() package draft
  # On a line of its own: a failed call inside a test or beside `local` would count as "public already".
  draft=$(gh release view "$tag" --repo "$REPOSITORY" --json isDraft --jq .isDraft)
  # A run that is repeated after the release went public has nothing left to add: it cannot change any more.
  if [[ $draft != true ]]; then
    echo "$tag is public already"
    return
  fi
  cd "$folder"
  for package in "$name"-*; do
    [[ $package == *.sig ]] || packages+=("$package")
  done
  trivy filesystem --quiet --format spdx-json --output "$name.spdx.json" "$root/apps/desktop/src-tauri"
  packages+=("$name.spdx.json")
  sha256sum "${packages[@]}" >"$name.sha256"
  cosign sign-blob --yes --bundle "$name.sha256.sigstore.json" "$name.sha256" >/dev/null
  cosign verify-blob --certificate-identity-regexp "$IDENTITY" --certificate-oidc-issuer "$ISSUER" \
    --bundle "$name.sha256.sigstore.json" "$name.sha256"
  gh release upload "$tag" --repo "$REPOSITORY" --clobber "${packages[@]}" "$name.sha256" "$name.sha256.sigstore.json"
  gh release edit "$tag" --repo "$REPOSITORY" --draft=false
}

# newer <a> <b>: whether version a comes after b. sort puts a "~" before the end of a version, as an alpha needs.
newer() {
  [[ $1 != "$2" && $(printf '%s\n' "${1/-/\~}" "${2/-/\~}" | sort --version-sort | tail -1) == "${1/-/\~}" ]]
}

announce() {
  local channels=(preview) channel known there=0
  # Whoever runs an alpha moves on to the real release.
  [[ $version == *-* ]] || channels+=(stable)
  cd "$(mktemp -d)"
  git init --quiet --initial-branch "$BRANCH"
  git remote add origin "$REPOSITORY.git"
  git ls-remote --exit-code --heads origin "$BRANCH" >/dev/null || there=$?
  case $there in
    0) git pull --quiet --depth 1 origin "$BRANCH" ;;
    2) echo "The first version that installed apps hear of" ;;
    *) fail "cannot reach $REPOSITORY" ;;
  esac
  for channel in "${channels[@]}"; do
    known=0
    [[ ! -f $channel.json ]] || known=$(jq --raw-output .version "$channel.json")
    # As when an older release's run is repeated.
    if newer "$known" "$version"; then
      echo "Installed apps on $channel know $known already"
    else
      cp "$folder/updates.json" "$channel.json"
    fi
  done
  git add .
  if git diff --cached --quiet; then
    echo "Installed apps know $version already"
    return
  fi
  git -c user.name='github-actions[bot]' -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
    commit --quiet --message "chore: tell desktop apps of $version"
  git push --quiet origin "$BRANCH"
}

command=${1:-}
[[ $# -ge 3 ]] || fail "usage: desktop.sh sign|updates|release|announce <version> <folder> …"
version=$2
folder=$(cd "$3" && pwd)
shift 3
case $command in
  updates) [[ $# -eq 2 || ($# -eq 3 && $3 == -partial) ]] || fail "usage: updates <version> <folder> <url> <config.json> [-partial]" ;;
  sign | release | announce) [[ $# -eq 0 ]] || fail "usage: $command <version> <folder>" ;;
  *) fail "no such command: $command" ;;
esac
if [[ $command == updates ]]; then
  updates "$1" "$(cd "$(dirname "$2")" && pwd)/$(basename "$2")" "${@:3}"
else
  "$command"
fi
