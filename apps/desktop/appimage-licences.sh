#!/usr/bin/env bash
# Names the system's packages that Tauri's tools copied into an AppImage's folder, and puts their licences and those of the
# AppImage's own runtime in (D-0360). The .deb and the .rpm use the system's instead.
set -euo pipefail

folder=${1:?usage: appimage-licences.sh <folder of the AppImage> <version of its runtime>}
runtime=${2:?usage: appimage-licences.sh <folder of the AppImage> <version of its runtime>}
licences=$folder/usr/lib/OgCloud/licenses
[[ -d $licences ]] || { echo "appimage-licences: the app's licences are not in $folder" >&2; exit 1; }
notices=$PWD/$licences
[[ $licences != /* ]] || notices=$licences

files=()
while IFS= read -r file; do
  files+=("*/${file#"$folder"/usr/lib/}")
done < <(find "$folder/usr/lib" -type f \( -name '*.so' -o -name '*.so.*' -o -name 'WebKit*Process' \) | sort -u)
# "package:architecture, another: /path" for each file of that name; -dev packages only hold links to it.
owners=$(dpkg-query --search "${files[@]}" | grep -v '^diversion by')
packages=$(sed 's/: .*//; s/, /\n/g' <<<"$owners" | sed 's/:.*//' | grep -v -e '-dev$' | sort -u)
for file in "${files[@]}"; do
  grep -qF -- "${file#\*}" <<<"$owners" || { echo "appimage-licences: whose is $file?" >&2; exit 1; }
done

# shellcheck source=/dev/null
system=$(. /etc/os-release && echo "$PRETTY_NAME")
{
  echo "Packages of $system in this AppImage, each under its own licence: usr/share/doc/<package>/copyright in it, and for the"
  echo "texts many of them share usr/share/common-licenses. Their source is at the address behind each."
  echo
  for package in $packages; do
    dpkg-query --show --showformat \
      '${Package} ${Version}\n  https://launchpad.net/ubuntu/+source/${source:Package}/${source:Version}\n' "$package"
  done
} >"$licences/SYSTEM-PACKAGES.txt"
for package in $packages; do
  mkdir -p "$folder/usr/share/doc/$package"
  cp -L "/usr/share/doc/$package/copyright" "$folder/usr/share/doc/$package/copyright"
done
cp -RL /usr/share/common-licenses "$folder/usr/share/"

cd "$(dirname "$0")/../.."
go run ./data-plane/pkg/cmd/notices -separate \
  -other "AppImage runtime|$runtime|MIT AND LGPL-2.1 AND BSD-2-Clause AND BSD-3-Clause AND Zlib|https://github.com/AppImage/type2-runtime|" \
  "$notices/THIRD-PARTY-APPIMAGE.txt"
