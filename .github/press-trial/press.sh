#!/usr/bin/env bash
set -uo pipefail
app=$PWD/$1
data=$LOCALAPPDATA/io.ogwars.cloud.desktop
log=$data/logs/OgCloud.log
mkdir -p seen
node -e '
const update = { url: "http://127.0.0.1:8765/none.exe", signature: "none" };
require("http").createServer((asked, answer) => {
  if (asked.url !== "/updates.json") { answer.statusCode = 404; return answer.end(); }
  answer.end(JSON.stringify({ version: "0.0.2", platforms: { "windows-x86_64": update, "windows-x86_64-nsis": update } }));
}).listen(8765, "127.0.0.1");
' &
script() { powershell -NoProfile -ExecutionPolicy Bypass -File "$@"; }
says() {
  local seconds
  for ((seconds = $2; seconds > 0; seconds--)); do
    ! grep -qF "$1" "$log" 2>/dev/null || return 0
    sleep 1
  done
  return 1
}
missed=0
for turn in $(seq 1 16); do
  taskkill //F //IM ogcloud-desktop.exe >/dev/null 2>&1
  sleep 2
  # The first twelve start as on a new machine.
  ((turn > 12)) || rm -rf "$data"
  rm -f "$log"
  "$app" >/dev/null 2>&1 &
  says "The networks window shows" 60 || echo "TURN $turn no window"
  sleep 2
  script .github/press-trial/press.ps1 >"seen/$turn-press.txt" 2>&1
  if says "Fetching version" 8; then
    echo "TURN $turn worked"
  else
    missed=$((missed + 1))
    echo "TURN $turn MISSED"
    script apps/desktop/picture.ps1 "$(cygpath -w "$PWD/seen/$turn.png")"
    echo "-- again" >>"seen/$turn-press.txt"
    script .github/press-trial/press.ps1 >>"seen/$turn-press.txt" 2>&1
    says "Fetching version" 8 && echo "TURN $turn worked when pressed again" || echo "TURN $turn MISSED again"
  fi
  cp "$log" "seen/$turn-app.log"
done
echo "MISSED $missed of 16"
