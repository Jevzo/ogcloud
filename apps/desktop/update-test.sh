#!/usr/bin/env bash
# Builds this system's packages twice, installs the older version and has it update itself to the newer one, as somebody
# does who clicks "Update" (D-0319). It installs the app for real and ends every one that runs, so it is for CI.
set -euo pipefail
cd "$(dirname "$0")/../.."

readonly OLD=0.0.1 NEW=0.0.2 PORT=8765
readonly BUTTON_WAIT=120 UPDATE_WAIT=180
packages=$PWD/build/desktop
work=$(mktemp -d)

fail() {
  echo "update-test: $*" >&2
  [[ ! -f $log ]] || tail -n 50 "$log" >&2
  exit 1
}

finish() {
  kill "$server" 2>/dev/null || true
  stop
}

# press: puts the keyboard on the first button of the app's window, which is "Update", and presses it.
case $(uname -s) in
  Darwin)
    kinds=(macos.app.tar.gz)
    log=$HOME/Library/Logs/io.ogwars.cloud.desktop/OgCloud.log
    stop() { pkill -x ogcloud-desktop || true; }
    install_package() { tar -xzf "$1" -C "$work"; }
    start() { open "$work/OgCloud.app"; }
    # Safari's engine leaves buttons out of a plain Tab.
    press() {
      osascript -e 'tell application "System Events"' \
        -e 'set frontmost of process "ogcloud-desktop" to true' \
        -e 'key code 48 using option down' -e 'delay 1' -e 'key code 49' -e 'end tell'
    }
    ;;
  Linux)
    arch=$([[ $(uname -m) == aarch64 ]] && echo arm64 || echo x64)
    kinds=("linux-$arch.AppImage" "linux-$arch.deb")
    log=${XDG_DATA_HOME:-$HOME/.local/share}/io.ogwars.cloud.desktop/logs/OgCloud.log
    stop() { pkill -f ogcloud-desktop || true; }
    install_package() {
      case $1 in
        *.deb) sudo apt-get install --yes "$1" && app=/usr/bin/ogcloud-desktop ;;
        *) app=$work/OgCloud.AppImage && cp "$1" "$app" && chmod +x "$app" ;;
      esac
    }
    start() { APPIMAGE_EXTRACT_AND_RUN=1 "$app" >/dev/null 2>&1 & }
    press() {
      xdotool windowfocus --sync "$(xdotool search --onlyvisible --name '^OgCloud$' | head -n 1)"
      xdotool key --delay 500 Tab space
    }
    ;;
  *)
    kinds=("windows-$([[ $(rustc -vV) == *"host: aarch64"* ]] && echo arm64 || echo x64).exe")
    log=$LOCALAPPDATA/io.ogwars.cloud.desktop/logs/OgCloud.log
    stop() { taskkill //F //IM ogcloud-desktop.exe >/dev/null 2>&1 || true; }
    install_package() { "$1" //S; }
    start() { "$LOCALAPPDATA/OgCloud/ogcloud-desktop.exe" >/dev/null 2>&1 & }
    # shellcheck disable=SC2016 # PowerShell expands them.
    press() {
      powershell -NoProfile -Command '
        $shell = New-Object -ComObject WScript.Shell
        if (-not $shell.AppActivate("OgCloud")) { throw "no window to press a key in" }
        Start-Sleep 1; $shell.SendKeys("{TAB}"); Start-Sleep 1; $shell.SendKeys(" ")'
    }
    ;;
esac

# Waits until the app's log says that.
says() {
  local text=$1 seconds=$2
  for ((; seconds > 0; seconds--)); do
    ! grep -qF "$text" "$log" 2>/dev/null || return 0
    sleep 1
  done
  fail "the app never said '$text'"
}

pnpm --filter @ogcloud/desktop exec tauri signer generate --ci --force --write-keys "$work/key" >/dev/null
TAURI_SIGNING_PRIVATE_KEY=$(cat "$work/key")
export TAURI_SIGNING_PRIVATE_KEY TAURI_SIGNING_PRIVATE_KEY_PASSWORD=
config=$work/updates.json
cat >"$config" <<EOF
{
  "plugins": {
    "updater": {
      "pubkey": "$(cat "$work/key.pub")",
      "endpoints": ["http://127.0.0.1:$PORT/updates.json"],
      "dangerousInsecureTransportProtocol": true
    }
  }
}
EOF
for version in "$OLD" "$NEW"; do
  rm -rf "${packages:?}/$version"
  env -u TAURI_SIGNING_PRIVATE_KEY apps/desktop/package.sh "$version" "$packages/$version" --config "$config"
done
deploy/release/desktop.sh sign "$NEW" "$packages/$NEW"
deploy/release/desktop.sh updates "$NEW" "$packages/$NEW" "http://127.0.0.1:$PORT" "$config" -partial

node apps/desktop/node_modules/vite/bin/vite.js preview --outDir "$packages/$NEW" --host 127.0.0.1 \
  --port "$PORT" --strictPort &
server=$!
trap finish EXIT
for kind in "${kinds[@]}"; do
  echo "Updating $kind"
  stop
  rm -f "$log"
  install_package "$packages/$OLD/ogcloud-desktop-$OLD-$kind"
  start
  says "OgCloud $OLD starts" "$BUTTON_WAIT"
  says "Version $NEW is there" "$BUTTON_WAIT"
  says "The networks window shows" "$BUTTON_WAIT"
  sleep 2
  press
  says "OgCloud $NEW starts" "$UPDATE_WAIT"
  echo "$kind updated itself"
done
