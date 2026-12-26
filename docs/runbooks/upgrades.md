# Upgrading OgCloud

An upgrade changes up to three things: CRDs, the cluster-wide operators and charts in
`deploy/platform-deps.yaml`, and OgCloud itself (its images and chart). `mise run test:upgrade` installs the
previous version on k3d, upgrades it to the checkout and runs the end-to-end suite; run it before every release.

## Before you start

1. Take a PostgreSQL backup, because migrations cannot be undone. It needs `backup.enabled`; without it there is no way
   back. Note the time: it is what a restore goes back to.

   ```sh
   backup=before-upgrade-$(date -u +%Y%m%d%H%M)
   kubectl -n ogcloud create -f - <<EOF
   apiVersion: postgresql.cnpg.io/v1
   kind: Backup
   metadata:
     name: $backup
   spec:
     cluster:
       name: ogcloud-postgres
     method: plugin
     pluginConfiguration:
       name: barman-cloud.cloudnative-pg.io
   EOF
   kubectl -n ogcloud wait --for=jsonpath='{.status.phase}'=completed "backup/$backup" --timeout=15m
   date -u +%Y-%m-%dT%H:%M:%SZ
   ```

2. Make sure your copy of `mise run backup:root-key` is current. It changes only when bootstrap adds root keys or
   identities, but a restore without it cannot decrypt Infisical.

## Order

Upgrade in this order: CRDs, then the operators, then OgCloud.

- **Terraform and k3s** apply everything at once and converge through retries (D-0159). The CRD manifests are plain
  documents, so the API server takes them before any helm job runs.
- **Tilt** installs `platform-deps.yaml` in its order and the chart last.
- **Plain Helm**: apply `deploy/priority-class.yaml`, then the manifests in `platform-deps.yaml` server-side with
  `--force-conflicts`, then `helm upgrade` each chart in file order, then OgCloud's.

## CRDs

Helm never changes the CRDs a chart keeps in `crds/`. For the charts whose CRDs OgCloud uses (Strimzi, and the
Prometheus operator with monitoring), `platform-deps.yaml` pins the CRDs as a manifest that `follows` the chart
(D-0171). When Renovate bumps one of those charts, CI fails until the manifest is bumped too: take the new release's
CRD file, and set its `url`, `sha256` and `follows.version`.

Helm's server-side install applies a chart's `crds/` as well, so Helm co-owns the fields the manifest pins. The
installers therefore apply these manifests server-side with `--force-conflicts`, before everything else, on every
install and upgrade (D-0244); `deploy/k3s/install.sh` does. A plain Helm install does the same:

```sh
kubectl apply --server-side --force-conflicts -f <the manifest's url>
```

## Operators and dependencies

- **Strimzi:** upgrade the operator first. Raise `kafka.version` in OgCloud's values only to a Kafka version the new
  operator supports, and raise the Kafka test image with it (D-0113). Strimzi then rolls the brokers one by one and
  raises the metadata version once all of them run the new Kafka. After that there is no way back to the old one.
- **CloudNativePG:** a new operator restarts the instances, switching the primary over first. A minor PostgreSQL
  version is a new `postgres.image`. A major version (D-0067) is a new image of the next major: CloudNativePG
  upgrades the data in place while the database is down. Take the backup above first.
- **cert-manager and trust-manager** render their CRDs from templates, so `helm upgrade` changes them.
- **Upgrading from 2.0.0-alpha.10 or older** changes what the charts run with:
  - With monitoring on, Prometheus and Tempo get volumes (D-0297) and start empty once. Kubernetes cannot add a volume to
    Tempo's StatefulSet, so its upgrade fails and retries until you delete that one:
    `kubectl -n monitoring delete statefulset tempo`.
  - The edge, the operators and the monitoring rank above game servers (D-0299), but a pod gets its priority when it is
    created. To have it at once, replace them, which takes the edge away for some seconds:
    `for ns in cert-manager traefik strimzi cnpg-system infisical-operator monitoring; do kubectl -n "$ns" delete pods --all; done`.

## Infisical

The new Infisical image migrates its database when it starts. With one replica (`infisical.replicas`, the default)
it is unavailable for a short time; with two, as on Hetzner, the pods are replaced one at a time and the old one may
fail requests against the migrated schema until it is gone. Workloads keep the Secrets the operator already synced. Migrations cannot be undone, so a rollback means
restoring PostgreSQL. Its root Secrets never change on an upgrade.

## OgCloud

- The API runs the Flyway migrations when it starts (D-0009). A new controller stays unready, reads no events
  and does not campaign to lead until the schema has the version it was built for, so it never runs against an old schema.
- Every release, and every changed password of the load balancer, replaces its pods. An old one takes nobody new and
  keeps its players for at most an hour, which `loadbalancer.drainSeconds` sets (D-0321); whoever still plays then is
  disconnected. Until then the pod shows as `Terminating`, and draining its node (`kubectl drain`, kured) waits for it.
- Every release brings new plugins, whose version is the release's, so the controller replaces each profile's servers
  through a rollout job (D-0079); the replacements also run the release's server images.
- Upgrading from 2.0.0-alpha.1 or older moves every in-game text from `&` colour codes to the tag format (D-0200,
  D-0201): migration V5 rewrites the stored network settings, permission groups and NPC titles and subtitles, turns
  the groups' name colours into name formats with `{name}` (D-0203), and the `%name%` placeholders of the tablist
  and NPC lines into `{name}`. Expect during the rollout:
  - V5 drops `permission_groups.name_color` (D-0206). Until the new API and controller pods replace the old ones,
    the old pods' permission-group reads fail, logins included, so players cannot join for that minute or two.
  - The load balancer shows an empty MOTD until the new controller renders the server list's texts, and warns once.
  - Servers that still run the older plugins show the new texts' tags as written until the bundle rollout replaces
    them.
- Upgrading from 2.0.0-alpha.8 or older: proxy groups need a memory limit of at least 768Mi (D-0282). A smaller group
  keeps running, but the API refuses edits to its settings until the limit is raised.
- Upgrading from 2.0.0-alpha.9 or older: proxies give Java half their memory limit instead of 60%, and ViaVersion no
  longer keeps every block and the light around players on 1.8.8 servers (D-0289). Fences and glass panes there stop
  connecting to walls for players on 1.13 and newer. Give a proxy
  group whose players switch to 1.8.8 servers at least 2 GiB: 12 switching at once have still got a 1 GiB proxy killed.
  New groups get 2 GiB; existing ones keep their limit.
- Upgrading from 2.0.0-alpha.10 or older limits what plugins on backends may do:
  - Velocity's BungeeCord channel is off (D-0294), so plugins that send players with its `Connect` stop working. Use
    the SDK's `transferPlayer` or `transferPlayerToGroup`.
  - The SDK moves only players on the plugin's own server, as it kicks only those (D-0296). A plugin on a proxy still
    moves anyone.
  - A plugin gets no server beyond its group's most servers, and may ask 10 times a minute (D-0295).
- Upgrading from 2.0.0-alpha.10 or older changes the API for custom roles and scripts:
  - Grafana lets in holders of `logs:read` instead of `overview:read` (D-0303) and asks everyone to sign in again
    after an hour (D-0308). Someone with `users:write` can no longer reset the password of a user who may do more than
    they may (D-0304).
  - Groups' CPU, memory and storage values are checked when a group is saved (D-0301). An existing group with a value
    Kubernetes cannot read keeps it until its next edit, which the API refuses until the value is right.
  - `GET /api/v1/jobs/{id}` and `GET /api/v1/groups/{id}/crash-loop` are gone; the job list and the overview say the
    same. A group's active template is in its template list alone, runtime artifacts lose their download address, and
    resuming a crash-looping group or asking for a link code answers without a body.
- Upgrading from 2.0.0-alpha.10 or older: a STATIC server that still runs the old release's template agent cannot save
  its files when it stops, since the gateway takes only uploads that name their size. Its world stays on its volume, and
  the next server saves it. To have a version of it before the upgrade, push the template from the dashboard first.
- Upgrading a k3s install (`deploy/k3s/install.sh`) from 2.0.0-alpha.10 or older: Traefik's and the load balancer's
  Services no longer open node ports, which answered from the internet past `ufw` (D-0290). Kubernetes keeps the ports
  a Service already has, so close them once, after the upgrade:

  ```sh
  for service in traefik/traefik ogcloud/ogcloud-loadbalancer; do
    kubectl -n "${service%/*}" get service "${service#*/}" -o json \
      | jq 'del(.spec.ports[].nodePort)' | kubectl replace -f -
  done
  ```

  Players also come under their own addresses there (D-0310), so one address may again hold 8 connections and open 10 a
  second. Where many players or bots share one, raise `loadbalancer.limits`.

- Rolling the chart back with Helm is safe only if no migration ran. Otherwise, restore the backup from above into a fresh
  install, as the restore drill does (`mise run test:restore`), with `restore.targetTime` set to the time you noted (D-0336).
  Without it PostgreSQL replays everything up to the last moment, the migration included. The templates come back from
  their own copies, as they were last. [The backup runbook](backups.md) has the steps.
- The seed (Infisical's first admin, the Cloudflare token, the backup target's keys) is the Secret `ogcloud-seed`
  that the installer applies, never a chart value (D-0188). A release installed before that kept the seed in its
  values, so Helm's release history (`sh.helm.release.v1.ogcloud.*` in the release namespace) still holds it until
  those revisions roll out of the history; delete the old revisions once the upgrade has converged.

## From 2.0.0-alpha.12 or older

This step changes more than most, and there is no way back from it: the older release's chart cannot restore to the moment
before its migrations ran (D-0336).

Upgrade to 2.0.0-alpha.13 first and to a later release from there. Later ones take away Kafka rights and database columns that
the pods of 2.0.0-alpha.12 still use until they are replaced.

### Before it

- The chart refuses values it does not know, which it ignored before, and times in `retention` without a unit. The switches
  for an external PostgreSQL, Kafka or Valkey, which never worked, are gone (D-0334), and so is `retention.staleCredentials`,
  which nothing read.
- Every entry of `allowedImagePrefixes` ends in `/`, `:` or `@`, so `ghcr.io/me` no longer lets in `ghcr.io/someone-else`'s
  images. The chart refuses an entry without; write `ghcr.io/me/`.
- Groups with an image pull secret start only once `allowedPullSecrets` names it (D-0327).
- An install with a `backup.schedule` or `backup.templates.schedule` of its own also sets the `maxAge` beside it, to more than
  the time between two runs, and one with its own `backup.templates.resources` gives the copy at least 512Mi: templates are
  copied every hour now, and failed or missing backups are reported ([backups](backups.md), D-0336).
- With the default `networkPolicies.platformNamespaces`, the namespaces of cert-manager, Traefik, the operators and the
  monitoring stack let in and out only what OgCloud's parts need (D-0337). Set it to `false` where other software uses them.
- An owner whose only second factor is a passkey on a device that checks no PIN, fingerprint or the like adds an
  authenticator: such a passkey no longer signs in (D-0329).
- Look through the ranks for permissions such as `essentials.*` and ones with capitals. They granted nothing or not
  everything before, and do now (D-0326).

### While it runs

- Every player is disconnected once, since the old load balancer does not wait for them yet.
- Migration V8 renames the proxies' runtime profile from `velocity-4.3.0` to `velocity` (D-0338). The new gateway no longer
  knows the proxies that already run, so they lose their connection to it and are replaced; nobody can join for two or three
  minutes. The new proxies need their plugins stored anew, for which the controller has to reach Modrinth, and GeyserMC with
  Bedrock on. While network maintenance is on the autoscaler starts none: request a proxy yourself, or end the maintenance.
- Migration V9 turns stored tokens into hashes (D-0329). Whoever renews their login at an API pod of the old release
  meanwhile, or signs in there, signs in once more.
- Servers that started before the upgrade send one archive when they stop, and save nothing until then.

### After it

- Look at the proxy group. If the old controller tried to replace its proxies, their failures may have paused the group;
  resume it on its page. So for a group whose pull secret was missing.
- Reload the dashboard in tabs that were open.
- Servers save their files in parts and send only what changed (D-0323). STATIC servers do so every 30 minutes while they run
  (`controller.pods.staticSaveInterval`) and when they stop, for which they get up to 10 minutes
  (`controller.pods.staticTerminationGracePeriod`):
  - Draining a node, or a restart or rollout of such a group, can take that much longer.
  - A save made while the server runs becomes the group's active version, so it replaces an upload you made meanwhile.
    To change such a group's template, start its maintenance, stop its server, wait until the server is gone, and then
    upload or choose the template.
  - For the moment the files are read, the server does not save its worlds. A plugin that switches a world's saving off for
    itself, as some do for lobbies, finds it on again afterwards.
  - The two helpers in a STATIC server's pod may use up to 512Mi each, but ask for no more than before.
- A STATIC group's volume carries no note yet that its files were saved, so its next server keeps the files even if another
  template was chosen meanwhile (D-0320), and what it saves when it stops becomes the active version. Choose the other
  template again after that.
- A second login with the same account ends the first (D-0325), and Paper and Folia servers no longer pause while they are
  empty (D-0326).
- A group keeps what the API no longer takes until its next edit, which is refused with the reason: JVM flags other than for
  memory, garbage collection and a few named `-D` settings (D-0328), more than 1,000 servers, waiting times of more than a
  day, thresholds with more than three decimals.
- The Users page shows each user's last sign-in, counted from this upgrade on.
- Scripts:
  - Those that create proxy groups name the profile `velocity`.
  - Those that save NPCs or OAuth clients send the `version` they read, as for groups; a stale one answers 409 (D-0331).
  - One's own password is changed through `PUT /api/v1/me/password`, with the current one, and no longer through
    `PUT /api/v1/users/{id}/password`.
  - Audit entries lose `summary` (`metadata` says more now), scaling entries `details`, and runtime profiles `protocol`.
