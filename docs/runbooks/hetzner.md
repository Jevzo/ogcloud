# Running a cluster on Hetzner

For clusters made with `deploy/terraform/modules/ogcloud-hetzner`. The commands need the cluster's kubeconfig
(`terraform output -raw kubeconfig`). Nothing here has run on a live cluster yet.

## Upgrading Kubernetes

Raising `k3s_version` in the module changes no node that exists: OgCloud leaves kube-hetzner's automatic upgrades off
(D-0255), and only new game nodes start on the new version. Finish an upgrade by hand soon after the apply, since
Kubernetes does not support a node that is newer than the control plane (D-0337). Take one minor version at a time, and
raise the cluster autoscaler and the tests' k3s with it; a test keeps the three together.

1. Take a PostgreSQL backup, as in [the upgrade runbook](upgrades.md#before-you-start).
2. Raise the version and run `terraform apply`. It hands the version to the cluster's two upgrade plans, which wait for
   nodes with a label:

   ```sh
   kubectl -n system-upgrade get plans -o custom-columns=PLAN:.metadata.name,VERSION:.spec.version
   ```

3. The control planes first. They upgrade one after the other:

   ```sh
   kubectl label node -l node-role.kubernetes.io/control-plane k3s_upgrade=true --overwrite
   kubectl get nodes -w
   ```

   Go on once all three show the new version and are `Ready`.
4. Then the platform's nodes, and Geyser's if Bedrock is on. Each is drained first, one after the other; its
   services move, and players stay connected:

   ```sh
   kubectl label node -l '!node-role.kubernetes.io/control-plane,ogcloud.io/pool!=game' k3s_upgrade=true --overwrite
   ```

5. The game nodes last, never with that label: their servers are pods that nobody starts again elsewhere. Cordon the old
   ones instead. OgCloud drains their servers and starts new ones, and the autoscaler removes a node once it is empty and
   makes new ones on the new version:

   ```sh
   kubectl cordon -l ogcloud.io/pool=game
   ```

   A server with players stops when they have left or its group's drain time is over.
6. Take the label off again, so that the next version does not start by itself:

   ```sh
   kubectl label node --all k3s_upgrade-
   ```

## What delete protection covers

`delete_protection` guards nodes, load balancers and the VPN box. It does not guard the volumes with PostgreSQL, Kafka and the
STATIC worlds, which the cluster's CSI driver makes: whoever deletes one in Hetzner's console deletes what is on it, also
while it looks unused because its server is off.

## Removing a cluster

`terraform destroy` knows only what Terraform made. The game nodes come from the autoscaler and the volumes from the
cluster; left alone they keep the network in use, so the destroy stops, and they go on costing money. This deletes every
world, backup and setting for good.

1. Keep what you want: download the groups' templates in the dashboard, or copy the backup bucket.
2. Turn off delete protection, if it is on (`delete_protection = false`, then `terraform apply`).
3. Stop what starts servers and nodes, then remove the servers and wait until the game nodes are gone, about ten minutes:

   ```sh
   kubectl -n ogcloud scale deployment ogcloud-controller --replicas=0
   kubectl -n ogcloud-servers delete pods --all
   kubectl get nodes -l ogcloud.io/pool=game -w
   ```

   The autoscaler keeps the pool's minimum. Stop it (`kubectl -n kube-system get deployments` shows its name), and delete
   the last game nodes in Hetzner's console:

   ```sh
   kubectl -n kube-system scale deployment cluster-autoscaler --replicas=0
   ```

4. Delete everything that holds a volume. The namespaces may hang while they end, which does not matter:

   ```sh
   kubectl delete namespace ogcloud ogcloud-servers monitoring --wait=false
   kubectl get persistentvolumes -w
   ```

   Go on once the list is empty.
5. Empty both buckets in the console. Terraform refuses to delete one that holds anything, on purpose.
6. `terraform destroy`, then look through the project in the console: servers, volumes, load balancers, primary IPs,
   snapshots and buckets. Whatever is left there is still billed. The snapshots from `mise run hetzner:snapshots`, the
   Object Storage keys and the bucket for Terraform's state were made outside of this setup and stay until you delete them.
