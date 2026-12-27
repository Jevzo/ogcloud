#!/usr/bin/env bash
set -uo pipefail
app=$PWD/$1
machine=$2
data=$LOCALAPPDATA/io.ogwars.cloud.desktop
log=$data/logs/OgCloud.log
ways=(apps/desktop/press-update.ps1 .github/press-trial/waited.ps1 .github/press-trial/stays.ps1)
node -e '
const update = { url: "http://127.0.0.1:8765/none.exe", signature: "none" };
require("http").createServer((asked, answer) => {
  if (asked.url !== "/updates.json") { answer.statusCode = 404; return answer.end(); }
  answer.end(JSON.stringify({ version: "0.0.2", platforms: { "windows-x86_64": update, "windows-x86_64-nsis": update } }));
}).listen(8765, "127.0.0.1");
' &
until curl -fsS http://127.0.0.1:8765/updates.json >/dev/null 2>&1; do sleep 1; done
script() { powershell -NoProfile -ExecutionPolicy Bypass -File "$@"; }
says() {
  local seconds
  for ((seconds = $2; seconds > 0; seconds--)); do
    ! grep -qF "$1" "$log" 2>/dev/null || return 0
    sleep 1
  done
  return 1
}
for turn in $(seq 1 18); do
  taskkill //F //IM ogcloud-desktop.exe >/dev/null 2>&1
  sleep 2
  rm -rf "$data"
  "$app" >/dev/null 2>&1 &
  says "Version 0.0.2 is there" 60 || echo "RESULT turn=$turn no offer"
  says "The networks window shows" 60 || echo "RESULT turn=$turn no window"
  sleep 2
  way=${ways[$(((turn + machine) % 3))]}
  result=missed
  script "$way" && says "Fetching version" 8 && result=worked
  again=
  if [[ $result == missed ]]; then
    again=" again=missed"
    script "$way" && says "Fetching version" 8 && again=" again=worked"
  fi
  echo "RESULT turn=$turn way=$(basename "$way") $result$again"
done
