#!/usr/bin/env bash
# Builds the desktop app's packages for this system (D-0317), unsigned, into <folder>; whatever follows goes to
# `tauri build`. No package carries a signature for updates yet: deploy/release/desktop.sh adds those, so that no build
# script ever sees the key.
set -euo pipefail

fail() {
  echo "package: $*" >&2
  exit 1
}

version=${1:?usage: package.sh <version> <folder> [arguments for tauri build]}
folder=${2:?usage: package.sh <version> <folder> [arguments for tauri build]}
shift 2
mkdir -p "$folder"
folder=$(cd "$folder" && pwd)
cd "$(dirname "$0")"

host=$(rustc -vV | sed -n 's/^host: //p')
case ${host%%-*} in
  x86_64) arch=x64 ;;
  aarch64) arch=arm64 ;;
  *) fail "no packages for $host" ;;
esac

# take <name> <bundle>: puts the one bundle there is into the folder under the name it is published as.
take() {
  local name=$1
  shift
  [[ $# -eq 1 && -f $1 ]] || fail "expected one bundle for $name: $*"
  cp "$1" "$folder/ogcloud-desktop-$version-$name"
}

# What every AppImage starts with.
readonly APPIMAGE_RUNTIME=20251108

# What Tauri would download without looking at it, each checked against its hash.
appimage_tools() {
  local arch=$1 from=https://github.com
  local plugin="$from/linuxdeploy/linuxdeploy-plugin-appimage/releases/download/1-alpha-20250213-1"
  local tauri="$from/tauri-apps/binary-releases/releases/download"
  local apprun linuxdeploy appimage runtime
  case $arch in
    x86_64)
      apprun=f30140a43a0a59e46db21bdefdf749b9e9f2c6946e92afabbacf98b8ae73fb4f
      linuxdeploy=36a2d7e274d12e1050d0e9ecfe11d339ed54720b2bec464c286d53f8b07f5c62
      appimage=992d502a248e14ab185448ddf6f6e7d25558cb84d4623c354c3af350c25fccb3
      runtime=2fca8b443c92510f1483a883f60061ad09b46b978b2631c807cd873a47ec260d
      ;;
    aarch64)
      apprun=072f17c0895a85c490282fe5395c5007e5fc75da727e553b3b8fb680feb11578
      linuxdeploy=556ab80baa98e600aa80f0dcedfb70bca0e1ce7e9f147fb345be3fcc3e91b2b1
      appimage=83c292149274965a865dcd44c135cfca8ba28c6b7de3eb628d4b8b5f248af17c
      runtime=00cbdfcf917cc6c0ff6d3347d59e0ca1f7f45a6df1a428a0d6d8a78664d87444
      ;;
  esac
  # The names Tauri looks for before it downloads anything.
  download "$tauri/apprun-old/AppRun-$arch" "$apprun" "$tools/AppRun-$arch"
  download "$tauri/linuxdeploy-07333c6/linuxdeploy-$arch.AppImage" "$linuxdeploy" \
    "$tools/linuxdeploy-07333c6-$arch/linuxdeploy-07333c6-$arch.AppImage"
  appimage_plugin=$tools/linuxdeploy-plugin-appimage-$arch/linuxdeploy-plugin-appimage.AppImage
  download "$plugin/linuxdeploy-plugin-appimage-$arch.AppImage" "$appimage" "$appimage_plugin"
  export LDAI_RUNTIME_FILE=$tools/runtime-$arch
  download "$from/AppImage/type2-runtime/releases/download/$APPIMAGE_RUNTIME/runtime-$arch" "$runtime" "$LDAI_RUNTIME_FILE"
}

download() {
  local url=$1 hash=$2 file=$3
  mkdir -p "$(dirname "$file")"
  curl -fsSL --retry 3 -o "$file" "$url"
  sha256sum --check --quiet <<<"$hash  $file" || fail "$url is not the file it was"
  chmod +x "$file"
}

# Packs the AppImage again, with the licences of what Tauri's tools took from this system into it (D-0360).
complete_appimage() {
  local images=("$built"/appimage/*.AppImage)
  [[ ${#images[@]} -eq 1 ]] || fail "expected one AppImage: ${images[*]}"
  ./appimage-licences.sh "$built/appimage/OgCloud.AppDir" "$APPIMAGE_RUNTIME"
  rm "${images[0]}"
  ARCH=$1 LDAI_OUTPUT=$PWD/${images[0]} "$appimage_plugin" --appimage-extract-and-run --appdir "$built/appimage/OgCloud.AppDir"
}

# Whatever Tauri had to download; the plugin for GStreamer comes with it.
tools_there() {
  find "$tools" -type f -not -path '*/gstreamer-1.0/*' | sort
}

# What the app holds of others, with its licences (D-0360): its Rust code here, its pages in a list of their own.
licences=src-tauri/target/third-party
mkdir -p "$licences"
cargo metadata --format-version 1 --locked --manifest-path src-tauri/Cargo.toml >"$licences/crates.json"
rust=$(rustc -vV | sed -n 's/^release: //p')
(cd ../.. && go run ./data-plane/pkg/cmd/notices -cargo "apps/desktop/$licences/crates.json" \
  -other "Rust|$rust|MIT OR Apache-2.0|https://github.com/rust-lang/rust|" "apps/desktop/$licences/THIRD-PARTY.txt")

# Otherwise a Mac arranges the disk image's window through Finder, which first asks whoever sits there.
export CI=true
# Where the app looks for newer versions (D-0347). Installed apps keep asking there, so it can never move.
channel=stable
[[ $version != *-* ]] || channel=preview
# A file, since Windows' shells take the quotes out of JSON on a command line.
config=$(mktemp -d)/version.json
cat >"$config" <<EOF
{
  "version": "$version",
  "bundle": {
    "resources": {
      "../../../LICENSE": "licenses/LICENSE",
      "target/third-party/THIRD-PARTY.txt": "licenses/THIRD-PARTY.txt",
      "../dist/third-party.txt": "licenses/THIRD-PARTY-PAGES.txt"
    }
  },
  "plugins": {
    "updater": { "endpoints": ["https://raw.githubusercontent.com/Jevzo/ogcloud/desktop-updates/$channel.json"] }
  }
}
EOF
arguments=(--config "$config")
built=src-tauri/target/release/bundle
# Where Tauri keeps its tools with useLocalToolsDir.
tools=$PWD/src-tauri/target/.tauri
case $host in
  *-apple-darwin)
    # One app for both kinds of Mac.
    target=universal-apple-darwin
    rustup target add aarch64-apple-darwin x86_64-apple-darwin
    built=src-tauri/target/$target/release/bundle
    arguments+=(--target "$target" --bundles "app,dmg")
    ;;
  *-linux-gnu)
    rm -rf "$tools"
    appimage_tools "${host%%-*}"
    pinned=$(tools_there)
    arguments+=(--config '{"bundle":{"useLocalToolsDir":true}}' --bundles "deb,rpm,appimage")
    ;;
  *-windows-msvc) arguments+=(--bundles nsis) ;;
  *) fail "no packages for $host" ;;
esac

rm -rf "$built"
pnpm exec tauri build "${arguments[@]}" "$@"

case $host in
  *-apple-darwin)
    take macos.dmg "$built"/dmg/*.dmg
    # What an update puts in place of the app.
    COPYFILE_DISABLE=1 tar -czf "$folder/ogcloud-desktop-$version-macos.app.tar.gz" -C "$built/macos" OgCloud.app
    ;;
  *-linux-gnu)
    complete_appimage "${host%%-*}"
    [[ $(tools_there) == "$pinned" ]] || fail "Tauri uses other tools than the ones above: $(tools_there)"
    take "linux-$arch.deb" "$built"/deb/*.deb
    take "linux-$arch.rpm" "$built"/rpm/*.rpm
    take "linux-$arch.AppImage" "$built"/appimage/*.AppImage
    ;;
  *-windows-msvc) take "windows-$arch.exe" "$built"/nsis/*.exe ;;
esac
ls -l "$folder"
