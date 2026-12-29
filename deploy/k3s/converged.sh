# shellcheck shell=bash
# Sourced by install.sh: when a k3s HelmChart counts as installed and which of OgCloud's pods are not Ready yet. $work
# holds changed.txt (the charts whose documents changed) and jobs-before.txt (each chart job's uid before the apply).

# Where the pods of OgCloud's own release run; game servers are the controller's.
release_namespaces="ogcloud ogcloud-edge"

# The addresses of the API server, one CIDR per line: the kubernetes Service's and, behind it, the server's own.
api_server_cidrs() {
  {
    kubectl -n default get service kubernetes -o jsonpath='{range .spec.clusterIPs[*]}{@}{"\n"}{end}' &&
      kubectl -n default get endpointslices -l kubernetes.io/service-name=kubernetes \
        -o jsonpath='{range .items[*].endpoints[*].addresses[*]}{@}{"\n"}{end}'
  } | as_cidrs
}

# The nodes' own addresses, one CIDR per line.
node_cidrs() {
  kubectl get nodes \
    -o jsonpath='{range .items[*].status.addresses[?(@.type=="InternalIP")]}{.address}{"\n"}{end}' | as_cidrs
}

as_cidrs() {
  sed -e '/:/s|$|/128|' -e '/:/!s|$|/32|'
}

# Done once the chart's job succeeded and its newest release is deployed, and for a changed chart only once that job
# is a new one. k3s may replace a job that succeeded, as when it retries a failed release as an upgrade, and the new
# one still runs the release's hooks.
installed() {
  local chart=$1 job prior
  : "${work:?install.sh sets work}"
  job=$(kubectl -n kube-system get job "helm-install-$chart" -o jsonpath='{.metadata.uid} {.status.succeeded}' 2>/dev/null) ||
    return 1
  [ "${job#* }" = 1 ] || return 1
  deployed "$chart" || return 1
  grep -qx "$chart" "$work/changed.txt" || return 0
  prior=$(sed -n "s/^helm-install-$chart //p" "$work/jobs-before.txt")
  [ "${job% *}" != "$prior" ]
}

# Whether the chart's newest Helm release is deployed, read from Helm's release Secrets in its target namespace.
deployed() {
  local chart=$1 namespace newest
  namespace=$(kubectl -n kube-system get helmchart "$chart" -o jsonpath='{.spec.targetNamespace}') || return 1
  newest=$(kubectl -n "${namespace:-kube-system}" get secrets -l "owner=helm,name=$chart" \
    -o jsonpath='{range .items[*]}{.metadata.labels.version} {.metadata.labels.status}{"\n"}{end}' | sort -n | tail -1)
  [ "${newest#* }" = deployed ]
}

# The names of OgCloud's pods that are not Ready yet, one per line. Pods being deleted are left out, such as a replaced
# revision's that is still shutting down: it never turns Ready again and is gone a moment later. So are finished pods.
unready_pods() {
  local namespace pods
  for namespace in $release_namespaces; do
    pods=$(kubectl -n "$namespace" get pods --field-selector=status.phase!=Succeeded,status.phase!=Failed \
      -o jsonpath='{range .items[*]}{.metadata.name}{"\t"}{.metadata.deletionTimestamp}{"\t"}{.status.conditions[?(@.type=="Ready")].status}{"\n"}{end}') ||
      return 1
    awk -F '\t' '$1 != "" && $2 == "" && $3 != "True" { print $1 }' <<<"$pods"
  done
}
