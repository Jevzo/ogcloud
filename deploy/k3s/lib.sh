# shellcheck shell=bash
# Shared by the k3s scripts (sourced, not run): a k3d cluster at the pinned k3s with OgCloud's images, and
# port-forwards that outlive broken connections. KUBECONFIG names where the cluster's kubeconfig goes.

registry=ogcloud-local
tag=k3s
# Smaller CPU requests for the k3d test clusters, which a CI runner's four CPUs must hold.
# shellcheck disable=SC2034 # read by the test scripts that source this file
k3d_values="$PWD/deploy/k3s/k3d.yaml"

# k3d_cluster <name> [network]: a fresh single-node cluster at the k3s line the Kotlin and Go tests pin (D-0070,
# D-0113). k3s's own Traefik and Gateway API CRDs stay off, since platform-deps brings both.
k3d_cluster() {
  local name=$1 network=${2:-} image
  local args=(--servers 1 --agents 0 --no-lb --kubeconfig-update-default=false --kubeconfig-switch-context=false)
  if [ -n "$network" ]; then
    args+=(--network "$network")
  fi
  image=$(sed -n 's/^k3s=//p' testing/images.properties)
  k3d cluster delete "$name" >/dev/null 2>&1 || true
  k3d cluster create "$name" --image "$image" "${args[@]}" \
    --k3s-arg '--disable=traefik@server:0' --k3s-arg '--disable=gateway-api-crd@server:0' --wait --timeout 300s
  k3d kubeconfig get "$name" > "$KUBECONFIG"
  chmod 600 "$KUBECONFIG"
}

built=" "

# k3d_images <name> [tag] [checkout]: builds the checkout's images (this one by default) tagged <tag> once per run,
# unless OGCLOUD_K3S_SKIP_IMAGES=true, then imports them. Platform images are tagged <tag>, server images
# <platform version>-<tag>; the contract-test gateway stays out.
k3d_images() {
  local name=$1 version=${2:-$tag} checkout=${3:-.} images
  if [ "${OGCLOUD_K3S_SKIP_IMAGES:-}" != true ] && [[ $built != *" $version "* ]]; then
    (cd "$checkout" && REGISTRY=$registry VERSION=$version mise run images:build)
    built="$built$version "
  fi
  images=$(docker images --format '{{.Repository}}:{{.Tag}}' | grep -E "^$registry/[^:]+:([^:]*-)?$version\$" \
    | grep -v contracttest || true)
  if [ -z "$images" ]; then
    echo "no $registry images tagged $version to import; build them, or unset OGCLOUD_K3S_SKIP_IMAGES" >&2
    return 1
  fi
  xargs k3d image import --cluster "$name" <<< "$images"
}

# forward <log> <port-forward args>: kubectl's port-forward ends for good after one broken connection, which refused
# players cause, so it runs in a loop, as Tilt's do. Run it in the background.
forward() {
  local log=$1
  shift
  while true; do
    kubectl port-forward "$@" >>"$log" 2>&1 || true
    # When it ended is the evidence a scenario whose player was cut off needs (docs/testing/flaky-tests.md).
    echo "$(date -u +%FT%TZ) port-forward ended; restarting" >>"$log"
    sleep 1
  done
}

# forward_ogcloud <work dir>: the public origin and the Minecraft edge on the ports the suite expects (testing/e2e).
# A port another process holds, such as a forward left over from an earlier run, would serve the wrong cluster.
forward_ogcloud() {
  local port deadline
  for port in 8443 25565; do
    # Forwards stopped a moment ago may still be closing.
    deadline=$((SECONDS + 10))
    while [ "$SECONDS" -lt "$deadline" ]; do
      (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null || continue 2
      sleep 1
    done
    echo "port $port is taken, maybe by a port-forward an earlier run left behind" >&2
    return 1
  done
  forward "$1/forward-https.log" --namespace traefik svc/traefik 8443:443 &
  forward "$1/forward-minecraft.log" --namespace ogcloud svc/ogcloud-loadbalancer 25565:25565 &
  await_origin
}

# await_origin: until the public origin answers through its forward, which reconnects when Traefik's pod changes.
await_origin() {
  local deadline=$((SECONDS + 300))
  until curl -fsk --resolve ogcloud.localhost:8443:127.0.0.1 -o /dev/null \
    https://ogcloud.localhost:8443/.well-known/openid-configuration; do
    if [ "$SECONDS" -ge "$deadline" ]; then
      echo "the origin did not answer through its forward within 300 s" >&2
      return 1
    fi
    sleep 1
  done
}

stop_forwards() {
  local job
  for job in $(jobs -p); do
    pkill -P "$job" 2>/dev/null || true
    kill "$job" 2>/dev/null || true
  done
}

# save_logs <dir>: every pod's log (all containers) and the events of OgCloud's namespaces, kube-system, where k3s
# runs the HelmChart jobs, and default, where the nodes' land; then the nodes, the kubelet's image and eviction lines,
# the port-forwards' logs, the disk and the memory. The scripts call it when they fail, before the cluster goes; CI keeps the directory.
save_logs() {
  local dir=$1 namespace pod node
  rm -rf "$dir"
  mkdir -p "$dir"
  for namespace in ogcloud ogcloud-servers kube-system default; do
    kubectl get events --namespace "$namespace" --sort-by=.lastTimestamp >"$dir/$namespace-events.txt" 2>&1 || true
    for pod in $(kubectl get pods --namespace "$namespace" --output name 2>/dev/null); do
      kubectl logs --namespace "$namespace" "$pod" --all-containers --prefix --timestamps \
        >"$dir/$namespace-${pod#pod/}.log" 2>&1 || true
    done
  done
  kubectl describe nodes >"$dir/nodes.txt" 2>&1 || true
  # k3d runs each node as a container of the node's name, whose log is k3s's, the kubelet's included.
  for node in $(kubectl get nodes --output name 2>/dev/null); do
    node=${node#node/}
    docker logs "$node" 2>&1 | grep -E 'image_gc_manager|eviction_manager' >"$dir/kubelet-$node.log" || true
  done
  # The forwards' logs sit in the work directory beside it.
  cp "$(dirname "$dir")"/forward-*.log "$dir/" 2>/dev/null || true
  df -h >"$dir/disk.txt" 2>&1 || true
  # The host's memory and its largest processes, since the node and the runner share it.
  { free -m; ps -eo rss=,args= | sort -rn | head -20 | cut -c1-200; } >"$dir/memory.txt" 2>&1 || true
  echo "Pod logs and events saved in $dir" >&2
}
