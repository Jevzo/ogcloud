#!/usr/bin/env bash
# Installs or upgrades OgCloud from this checkout on a k3s cluster that Terraform does not provision (D-0156, D-0157)
# and waits until everything converges. KUBECONFIG names the cluster; images.sh says which images it gets. OGCLOUD_VALUES
# and OGCLOUD_SEED_FILES (YAML maps of seed keys, D-0188) add files, separated by spaces.
set -euo pipefail

# shellcheck source=deploy/k3s/images.sh
source deploy/k3s/images.sh
images=$(image_values)

work=build/k3s
timeout_seconds=2700

mkdir -p "$work"
export TF_DATA_DIR="$PWD/$work/terraform"

diagnose() {
  echo "== HelmCharts and their jobs"
  kubectl -n kube-system get helmcharts,jobs || true
  echo "== Pods that are not running or done"
  kubectl get pods -A --field-selector=status.phase!=Running,status.phase!=Succeeded || true
  for job in $(kubectl -n kube-system get jobs -o name 2>/dev/null | grep helm-install); do
    if [ "$(kubectl -n kube-system get "$job" -o jsonpath='{.status.succeeded}')" != 1 ]; then
      echo "== $job"
      kubectl -n kube-system logs "$job" --tail=40 || true
    fi
  done
}
finish() {
  local status=$?
  # They hold the seed, which must not outlive bootstrap's import (D-0188). Only seed.yaml stays: nothing else has the
  # password for Infisical's UI.
  rm -f "$work"/render.tfstate* "$work/manifest.yaml" "$work/cloudflare-seed.yaml"
  if [ "$status" -ne 0 ]; then
    diagnose
  fi
  exit "$status"
}
trap finish EXIT

# shellcheck source=deploy/k3s/converged.sh
source deploy/k3s/converged.sh

rm -f "$work"/ogcloud-*.tgz
# A release's chart carries its version, as the published one does, and with it the tag of its images.
helm package deploy/helm/ogcloud ${OGCLOUD_VERSION:+--version "$OGCLOUD_VERSION" --app-version "$OGCLOUD_VERSION"} \
  --destination "$work" >/dev/null
chart_archive=$(ls "$work"/ogcloud-*.tgz)

api_server=$(api_server_cidrs)
if [ "${OGCLOUD_MONITORING:-false}" = true ]; then
  # Prometheus reads every node's kubelet and node exporter.
  api_server=$(printf '%s\n' "$api_server" "$(node_cidrs)" | sort -u)
fi
api_server=$(paste -sd , - <<< "$api_server")

# OGCLOUD_PUBLIC_ORIGIN is the dashboard's origin. OGCLOUD_PROXY_ONLINE_MODE=false lets bots join, on private test
# clusters only (D-0162). OGCLOUD_MONITORING=true installs the monitoring stack (D-0025), whose Grafana
# OGCLOUD_GRAFANA_HOST serves on the public Gateway (D-0236).
umask 077
cat > "$work/install.yaml" <<EOF
$images
${OGCLOUD_PUBLIC_ORIGIN:+publicOrigin: $OGCLOUD_PUBLIC_ORIGIN}
minecraft:
  proxyOnlineMode: ${OGCLOUD_PROXY_ONLINE_MODE:-true}
monitoring:
  enabled: ${OGCLOUD_MONITORING:-false}
networkPolicies:
  apiServer:
    cidrs: [${api_server:?the cluster names no address of its API server}]
EOF
if [ -n "${OGCLOUD_GRAFANA_HOST:-}" ]; then
  printf 'admin:\n  grafana:\n    publicHost: %s\n' "$OGCLOUD_GRAFANA_HOST" >> "$work/install.yaml"
fi
# Infisical's first admin (D-0114), made up once per checkout; it reaches the cluster as the seed Secret, never as a
# value (D-0188), and bootstrap deletes that after the import.
if [ ! -f "$work/seed.yaml" ]; then
  printf 'INFISICAL_ADMIN_EMAIL: admin@ogcloud.localhost\nINFISICAL_ADMIN_PASSWORD: %s\n' "$(openssl rand -hex 24)" \
    > "$work/seed.yaml"
fi

values_files="\"$PWD/deploy/helm/ogcloud/ci/minikube.yaml\",\"$PWD/deploy/k3s/values.yaml\",\"$PWD/$work/install.yaml\""
seed_files="\"$PWD/$work/seed.yaml\""
rm -f "$work/letsencrypt.yaml"
# With the token, the origin's certificate comes from Let's Encrypt (D-0160).
if [ -n "${OGCLOUD_CLOUDFLARE_API_TOKEN:-}" ]; then
  printf 'edge:\n  tls:\n    letsEncrypt:\n      enabled: true\n' > "$work/letsencrypt.yaml"
  printf 'CLOUDFLARE_API_TOKEN: %s\n' "$OGCLOUD_CLOUDFLARE_API_TOKEN" > "$work/cloudflare-seed.yaml"
  values_files="$values_files,\"$PWD/$work/letsencrypt.yaml\""
  seed_files="$seed_files,\"$PWD/$work/cloudflare-seed.yaml\""
fi
for extra in ${OGCLOUD_VALUES:-}; do
  values_files="$values_files,\"$extra\""
done
for extra in ${OGCLOUD_SEED_FILES:-}; do
  seed_files="$seed_files,\"$extra\""
done
terraform -chdir=deploy/terraform/render init -input=false >/dev/null
terraform -chdir=deploy/terraform/render apply -input=false -auto-approve -state="$PWD/$work/render.tfstate" \
  -var target=k3s -var "monitoring=${OGCLOUD_MONITORING:-false}" -var "chart_archive=$PWD/$chart_archive" \
  -var "values_files=[$values_files]" -var "seed_files=[$seed_files]" >/dev/null
terraform -chdir=deploy/terraform/render output -state="$PWD/$work/render.tfstate" -raw crds > "$work/crds.yaml"
terraform -chdir=deploy/terraform/render output -state="$PWD/$work/render.tfstate" -raw manifest > "$work/manifest.yaml"

start=$(date +%s)
deadline=$((start + timeout_seconds))
elapsed() { echo "$(($(date +%s) - start))s"; }
remaining() { echo "$((deadline - $(date +%s)))s"; }

# A chart reruns only when its documents change, and its finished job would pass the wait, so the ones that change wait
# for the job that replaces theirs. A fixed differ keeps the headers parseable, whatever KUBECTL_EXTERNAL_DIFF says. A
# first install has no finished jobs, nor the namespace a dry run needs.
set +e
if kubectl get namespace ogcloud >/dev/null 2>&1; then
  KUBECTL_EXTERNAL_DIFF="diff -u -N" kubectl diff --server-side -f "$work/manifest.yaml" > "$work/diff.txt" 2>&1
  status=$?
else
  : > "$work/diff.txt"
  status=0
fi
set -e
if [ "$status" -gt 1 ]; then
  cat "$work/diff.txt"
  echo "kubectl diff failed, so nothing was applied"
  exit 1
fi
# By kubectl's directory, not by the flags, which macOS's diff repeats wrongly.
if [ "$status" -eq 1 ] && ! grep -q '^diff .*/LIVE-' "$work/diff.txt"; then
  echo "kubectl diff reported changes in a form this script cannot read, so it would not know which charts to wait for"
  exit 1
fi
sed -n -e 's|^diff .*/helm\.cattle\.io\.v1\.HelmChart\.kube-system\.\([^ /]*\)$|\1|p' \
  -e 's|^diff .*/v1\.Secret\.kube-system\.ogcloud-values$|ogcloud|p' "$work/diff.txt" | sort -u > "$work/changed.txt"
kubectl -n kube-system get jobs -o go-template='{{range .items}}{{.metadata.name}} {{.metadata.uid}}{{"\n"}}{{end}}' \
  > "$work/jobs-before.txt"

# The pinned CRDs first and forced, since Helm's server-side installs co-own the CRDs a chart ships (D-0244); then
# everything else at once, as kube-hetzner applies its kustomizations. Server-side, since the CRDs outgrow the
# annotation client-side apply keeps.
kubectl apply --server-side --force-conflicts -f "$work/crds.yaml" >/dev/null
kubectl apply --server-side -f "$work/manifest.yaml" >/dev/null

for chart in $(kubectl -n kube-system get helmcharts -o jsonpath='{.items[*].metadata.name}'); do
  until installed "$chart"; do
    if [ "$(kubectl -n kube-system get helmchart "$chart" -o jsonpath='{.status.conditions[?(@.type=="Failed")].status}')" = True ]; then
      echo "HelmChart $chart failed after $(elapsed)"
      exit 1
    fi
    if [ "$(date +%s)" -ge "$deadline" ]; then
      echo "HelmChart $chart was not installed within ${timeout_seconds}s"
      exit 1
    fi
    sleep 10
  done
  echo "HelmChart $chart installed after $(elapsed)"
done

# Ready only once its operator has seen the current spec: after an upgrade the condition is still the old one's.
ready() {
  local resource=$1 generation
  generation=$(kubectl -n ogcloud get "$resource" -o jsonpath='{.metadata.generation}')
  if [ -n "$(kubectl -n ogcloud get "$resource" -o jsonpath='{.status.observedGeneration}')" ]; then
    kubectl -n ogcloud wait --for=jsonpath='{.status.observedGeneration}'="$generation" "$resource" --timeout="$(remaining)"
  fi
  kubectl -n ogcloud wait --for=condition=Ready "$resource" --timeout="$(remaining)"
}
ready kafka/ogcloud
ready cluster.postgresql.cnpg.io/ogcloud-postgres
# Rollouts, not Available, which the replaced pods still report during an upgrade.
for namespace in $release_namespaces; do
  for workload in $(kubectl -n "$namespace" get deployments,statefulsets -o name); do
    kubectl -n "$namespace" rollout status "$workload" --timeout="$(remaining)"
  done
done
# Listed again each round, not kubectl wait: that follows the pods it found at the start, and one deleted meanwhile
# keeps it waiting until the timeout.
until unready=$(unready_pods) && [ -z "$unready" ]; do
  if [ "$(date +%s)" -ge "$deadline" ]; then
    echo "Pods not Ready within ${timeout_seconds}s: ${unready:-none listed, kubectl failed}"
    exit 1
  fi
  sleep 10
done
# Bootstrap deletes the seed when OgCloud's release upgrades. A run that changed nothing upgraded nothing, and Infisical
# already holds this seed.
kubectl -n ogcloud delete secret ogcloud-seed --ignore-not-found
# Last, since a public issuer may take minutes, or refuse: without it only the dashboard is away.
kubectl -n ogcloud-edge wait --for=condition=Ready certificate --all --timeout="$(remaining)"
echo "OgCloud converged on k3s after $(elapsed)"
