#!/usr/bin/env bash
# What the images others make bring along (D-0339), for the weekly run: known holes with a fix in the images that
# OgCloud's chart and the platform's charts run and in the bases of our own, which only their makers can close.
#
# It fails only when the Java in our images is behind Adoptium's newest for over a week: Trivy finds no Java there, so no
# scan would say so.
set -euo pipefail

chart=deploy/helm/ogcloud
report=${GITHUB_STEP_SUMMARY:-/dev/stdout}
java_grace_days=7

manifests=$(mktemp -d)
trap 'rm -rf "$manifests"' EXIT
for values in "$chart"/ci/*.yaml; do
  helm template ogcloud "$chart" --namespace ogcloud -f "$values" > "$manifests/ogcloud-$(basename "$values")"
done
# Every chart in platform-deps.yaml, as check:chart renders it.
OGCLOUD_RENDER_PLATFORM_CHARTS=true go -C data-plane test -count=1 -run TestEveryPlatformChartRendersWithItsValues \
  ./deploytest/ >&2
cp build/charts/rendered/*.yaml "$manifests"

# Strimzi's operator starts Kafka from a list of images, one per version.
kafka=$(sed -nE '/^kafka:/,/^[a-z]/s/^  version: *"?([0-9.]+)"?$/\1/p' "$chart/values.yaml")
kafka_image=$(grep -ohE "[^ =]+/kafka:[^ ]+-kafka-${kafka//./\\.}$" "$manifests"/*.yaml | sort -u)
chart_images=$(sed -nE 's/^[- ]*image(Name)?: *["'"'"']?([^"'"'"' ]+:[^"'"'"' ]+)["'"'"']?$/\2/p' "$manifests"/*.yaml |
  grep -v '^ghcr.io/jevzo/')
base_images=$(sed -nE 's/^FROM ([^ ]+@sha256:[a-f0-9]+).*/\1/p' images/*/Dockerfile)
java_images=$(grep -E 'java|temurin' <<<"$base_images" | sort -u)
images=$(printf '%s\n' "$kafka_image" "$chart_images" "$base_images" | sort -u)

{
  echo "| Image | Critical holes with a fix | High ones | The critical ones |"
  echo "| --- | --- | --- | --- |"
} >> "$report"
for image in $images; do
  trivy image --severity HIGH,CRITICAL --ignore-unfixed --quiet --format json "$image" | jq -r --arg image "${image%@*}" '
    [.Results[]?.Vulnerabilities[]?] | unique_by(.VulnerabilityID)
    | map(select(.Severity == "CRITICAL").VulnerabilityID) as $critical
    | "| \($image) | \($critical | length) | \(length - ($critical | length)) | \($critical | join(", ")) |"' >> "$report"
done
echo >> "$report"

behind=0
for image in $java_images; do
  java=$(docker run --rm --quiet --entrypoint java "$image" -version 2>&1 | sed -nE 's/.*\(build ([^ ,)]+)\)$/\1/p' | head -n 1)
  read -r newest days < <(curl --fail --silent --show-error \
    "https://api.adoptium.net/v3/assets/latest/${java%%.*}/hotspot?architecture=x64&image_type=jre&os=linux&vendor=eclipse" |
    jq -r '.[0] | "\(.version.openjdk_version) \((now - (.binary.updated_at | fromdate)) / 86400 | floor)"')
  echo "- ${image%@*} runs Java $java; Adoptium's newest is $newest, $days days old." >> "$report"
  if [ "$java" != "$newest" ] && [ "$days" -gt "$java_grace_days" ]; then
    echo "::error::${image%@*} runs Java $java, but $newest has been out for $days days" >&2
    behind=1
  fi
done
exit "$behind"
