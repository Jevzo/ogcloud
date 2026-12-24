# shellcheck shell=bash
# Shared by the k3s scripts (sourced, not run): a k3d cluster at the pinned k3s with OgCloud's images, reached on the
# host's loopback. KUBECONFIG names where the cluster's kubeconfig goes.

registry=ogcloud-local
tag=k3s
# Smaller CPU requests for the k3d test clusters, which a CI runner's four CPUs must hold.
# shellcheck disable=SC2034 # read by the test scripts that source this file
k3d_values="$PWD/deploy/k3s/k3d.yaml"
# Where k3d_cluster publishes the Bedrock join; the UDP port of the game itself is in bedrock.yaml too.
# shellcheck disable=SC2034 # as above
k3d_bedrock=ogcloud.localhost:19132

# k3d_cluster <name> [network]: a fresh single-node cluster at the k3s line the Kotlin and Go tests pin (D-0070,
# D-0113). k3s's own Traefik and Gateway API CRDs stay off, since platform-deps brings both. The node publishes
# ServiceLB's ports for Traefik and the load balancer on the ports the suite expects (testing/e2e), so players reach the
# edge as on k3s. kubectl's port-forward exits when a player the proxies kick breaks its connection, and cuts off
# everyone else it carries.
k3d_cluster() {
  local name=$1 network=${2:-} image port
  local args=(--servers 1 --agents 0 --no-lb --kubeconfig-update-default=false --kubeconfig-switch-context=false
    --port "127.0.0.1:8443:443@server:0:direct" --port "127.0.0.1:25565:25565@server:0:direct"
    --port "127.0.0.1:19132:19132@server:0:direct" --port "127.0.0.1:30130:30130/udp@server:0:direct")
  if [ -n "$network" ]; then
    args+=(--network "$network")
  fi
  image=$(sed -n 's/^k3s=//p' testing/images.properties)
  k3d cluster delete "$name" >/dev/null 2>&1 || true
  for port in 8443 25565 19132; do
    if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
      echo "port $port is taken, maybe by a cluster an earlier run kept (k3d cluster list) or a port-forward" >&2
      return 1
    fi
  done
  k3d cluster create "$name" --image "$image" "${args[@]}" \
    --k3s-arg '--disable=traefik@server:0' --k3s-arg '--disable=gateway-api-crd@server:0' --wait --timeout 300s
  k3d kubeconfig get "$name" > "$KUBECONFIG"
  chmod 600 "$KUBECONFIG"
  keep_logs "$name"
}

# Where a node keeps the pods' logs; a hard link needs the filesystem of /var/log/pods.
kept_logs=/var/log/kept

# keep_logs <name>: links every pod's log on the node as it appears, until the node goes. The kubelet deletes a log with
# its pod, and by the time a run fails, later scenarios have replaced the proxies and servers of the one that did. The
# inode in the name keeps a log and the one that follows it when the kubelet rotates it.
keep_logs() {
  # shellcheck disable=SC2016 # expanded on the node
  docker exec --detach "k3d-$1-server-0" sh -c 'mkdir -p "$1"
    while sleep 2; do
      for log in /var/log/pods/*/*/*.log; do
        inode=$(ls -i "$log" 2>/dev/null) || continue
        name=$(echo "${log#/var/log/pods/}" | tr / _)
        name=${name%.log}.$(echo $inode | cut -d " " -f 1).log
        [ -e "$1/$name" ] || ln "$log" "$1/$name"
      done
    done' sh "$kept_logs"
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
  k3d_import "$name" "$images"
}

# k3d_import <name> <images>: k3d says "Successfully imported" even when the node could not read the archive it saved,
# and the install then waits for an image that never comes. So the node itself is asked, and a failed import tried again.
k3d_import() {
  local name=$1 images=$2 attempt present missing
  for attempt in 1 2 3; do
    xargs k3d image import --cluster "$name" <<< "$images"
    present=$(docker exec "k3d-$name-server-0" ctr -n k8s.io images ls -q | sed 's|^docker.io/||')
    missing=$(grep -vxF "$present" <<< "$images" || true)
    if [ -z "$missing" ]; then
      return 0
    fi
    echo "attempt $attempt left images out of the cluster: ${missing//$'\n'/ }" >&2
  done
  return 1
}

# await_origin: until the public origin answers on the node's published port.
await_origin() {
  local deadline=$((SECONDS + 300))
  until curl -fsk --resolve ogcloud.localhost:8443:127.0.0.1 -o /dev/null \
    https://ogcloud.localhost:8443/.well-known/openid-configuration; do
    if [ "$SECONDS" -ge "$deadline" ]; then
      echo "the origin did not answer within 300 s" >&2
      return 1
    fi
    sleep 1
  done
}

# save_logs <dir>: the log of every pod there was (keep_logs) and the events of OgCloud's namespaces, kube-system, where
# k3s runs the HelmChart jobs, and default, where the nodes' land; then the nodes, the kubelet's image and eviction
# lines, the disk and the memory. The scripts call it when they fail, before the cluster goes; CI keeps the directory.
save_logs() {
  local dir=$1 namespace node
  rm -rf "$dir"
  mkdir -p "$dir"
  for namespace in ogcloud ogcloud-servers kube-system default; do
    kubectl get events --namespace "$namespace" --sort-by=.lastTimestamp >"$dir/$namespace-events.txt" 2>&1 || true
  done
  kubectl describe nodes >"$dir/nodes.txt" 2>&1 || true
  # k3d runs each node as a container of the node's name, whose log is k3s's, the kubelet's included.
  for node in $(kubectl get nodes --output name 2>/dev/null); do
    node=${node#node/}
    docker logs "$node" 2>&1 | grep -E 'image_gc_manager|eviction_manager' >"$dir/kubelet-$node.log" || true
    docker cp "$node:$kept_logs" "$dir/pods" || true
  done
  df -h >"$dir/disk.txt" 2>&1 || true
  # The host's memory and its largest processes, since the node and the runner share it.
  { free -m; ps -eo rss=,args= | sort -rn | head -20 | cut -c1-200; } >"$dir/memory.txt" 2>&1 || true
  echo "Pod logs and events saved in $dir" >&2
}
