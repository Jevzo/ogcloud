# shellcheck shell=bash
# Sourced by install.sh: which images it installs. OGCLOUD_VERSION names a release, whose published images the cluster
# pulls; OGCLOUD_TAG names images that were built here and handed to the cluster.

# The chart's image values; none for a release, whose chart names its own images. Refuses a release this checkout is not,
# since a chart fits only its own images.
image_values() {
  if [ -n "${OGCLOUD_VERSION:-}" ] && [ -n "${OGCLOUD_TAG:-}" ]; then
    refuse "OGCLOUD_VERSION installs a release, OGCLOUD_TAG images built here; name one, not both"
  elif [ -n "${OGCLOUD_VERSION:-}" ]; then
    this_release "$OGCLOUD_VERSION"
  elif [ -n "${OGCLOUD_TAG:-}" ]; then
    # Only the cluster's own image store has them.
    printf 'image:\n  registry: ogcloud-local\n  tag: %s\n  pullPolicy: Never\n' "$OGCLOUD_TAG"
  else
    refuse "OGCLOUD_VERSION names the release to install, such as 2.0.0"
  fi
}

this_release() {
  local version=$1 commit
  [[ $version != v* ]] || refuse "OGCLOUD_VERSION is a release without the v: ${version#v}"
  commit=$(git rev-parse --quiet --verify "v$version^{commit}") ||
    refuse "this checkout knows no release $version; get it with: git fetch --tags && git checkout v$version"
  [ "$(git rev-parse HEAD)" = "$commit" ] ||
    refuse "this checkout is not release $version; change to it with: git checkout v$version"
}

refuse() {
  echo "$1" >&2
  exit 2
}
