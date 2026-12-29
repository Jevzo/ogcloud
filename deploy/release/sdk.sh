#!/usr/bin/env bash
# Takes the SDK to Maven Central (D-0195), with the Portal token and the signing key the build reads from ORG_GRADLE_PROJECT_*.
#   try                 uploads it, waits for Central's verdict and drops it again
#   publish <version>   publishes it for good, unless Central has that version already, as when a job is run again
set -euo pipefail
cd "$(dirname "$0")/../.."

readonly PORTAL=https://central.sonatype.com/api/v1/publisher
readonly CENTRAL=https://repo1.maven.org/maven2/io/ogwars/cloud/ogcloud-sdk
readonly ATTEMPTS=60 PAUSE=10

fail() {
  echo "sdk: $*" >&2
  exit 1
}

# No configuration cache, which would keep the Portal token it read.
gradle() { mise x -- ./gradlew ":integrations:sdk:$1" --no-configuration-cache; }

portal() {
  local token
  token=$(printf '%s:%s' "${ORG_GRADLE_PROJECT_mavenCentralUsername:?}" "${ORG_GRADLE_PROJECT_mavenCentralPassword:?}" |
    base64 | tr -d '\n')
  curl -fsS --retry 5 --request "$1" --header @- "$PORTAL/$2" <<<"Authorization: Bearer $token"
}

# Gradle ends well whatever Central makes of an upload it does not publish.
try() {
  local log id answer state=
  log=$(mktemp)
  gradle publishToMavenCentral | tee "$log"
  id=$(sed -n 's/^Uploaded bundle to Central Portal as USER_MANAGED, deployment id: *//p' "$log")
  [[ $id =~ ^[0-9a-f-]+$ ]] || fail "the build named no deployment"
  for ((i = 0; i < ATTEMPTS; i++)); do
    answer=$(portal POST "status?id=$id")
    state=$(jq -r .deploymentState <<<"$answer")
    [[ $state != VALIDATED && $state != FAILED ]] || break
    sleep "$PAUSE"
  done
  case $state in
    VALIDATED) echo "Maven Central would take it" ;;
    FAILED) jq .errors <<<"$answer" >&2 ;;
    *) fail "Maven Central gave no verdict on deployment $id, which is $state" ;;
  esac
  portal DELETE "deployment/$id"
  [[ $state == VALIDATED ]] || fail "Maven Central refuses it"
}

publish() {
  local status
  status=$(curl -sS --retry 5 --output /dev/null --head --write-out '%{http_code}' "$CENTRAL/$1/ogcloud-sdk-$1.pom")
  case $status in
    200) echo "Maven Central has $1 already" ;;
    404) gradle publishAndReleaseToMavenCentral ;;
    *) fail "Maven Central answered $status" ;;
  esac
}

case ${1:-} in
  try) try ;;
  publish) publish "${2:?name the version}" ;;
  *) fail "usage: sdk.sh try | publish <version>" ;;
esac
