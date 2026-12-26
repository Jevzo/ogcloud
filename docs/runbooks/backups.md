# Backups and restores

With `backup.enabled`, OgCloud backs up into an S3 bucket of its own, which should live somewhere else than the data
(D-0166):

- **PostgreSQL** sends its log there all the time and a full base backup every night. A restore can stop at any moment in
  between.
- **Templates**, STATIC servers' worlds included, are copied every hour (D-0336). A running STATIC server saves its files
  every 30 minutes (D-0323), so a lost world is at most about an hour and a half old.
- Both are kept for `retention.backups`, 14 days by default. Of the saves a server makes while it runs only the newest is
  kept; the ones it makes when it stops or has crashed are kept like uploads. The group's own list of versions keeps only the
  newest save after a crash, too (D-0342).
- Every copy also checks that nothing of the saves already copied is missing, and copies again what is.
- The copy may use 512 MiB of memory, enough for worlds of about 4 TB, the largest that can be saved.

Export Infisical's root key once after the first install, and again after an upgrade that changes it, and keep the file
where you keep passwords. No restore works without it:

```sh
mise run backup:root-key
```

## When something is wrong

The controller looks every 5 minutes. What it finds shows under **Activity › Alerts** in the dashboard, and with
monitoring on Prometheus raises `OgCloudBackupProblem`.

| Problem | What to do |
| --- | --- |
| `LOG_NOT_ARCHIVED` | PostgreSQL cannot send its log. Usually the bucket, its keys or the network: `kubectl -n ogcloud describe cluster.postgresql.cnpg.io ogcloud-postgres`. Do not leave it for days: the log piles up on PostgreSQL's volume until that is full, and PostgreSQL stops. |
| `DATABASE_NOT_BACKED_UP` | The last base backup failed, or is older than `backup.maxAge` (2 days). `kubectl -n ogcloud get backups` lists them; `kubectl -n ogcloud describe backup <name>` says why one failed. |
| `TEMPLATES_NOT_BACKED_UP` | The last copy failed, or is older than `backup.templates.maxAge` (3 hours). `kubectl -n ogcloud get jobs` lists the failed ones; their pods keep the log. |
| `TEMPLATES_GONE` | None of the templates copied before is in the data bucket any more (D-0298): somebody emptied or replaced it. Bring them back [as below](#bringing-the-templates-back) before the copies run out after 14 days. |
| `TEMPLATES_LOST` | Only after a restore, see below. |

## Bringing the templates back

When only the data bucket lost its templates, the cluster stays as it is. One Job copies back whatever is missing:

```sh
kubectl -n ogcloud create job bring-templates-back --from=cronjob/ogcloud-backup-templates --dry-run=client -o json \
  | jq '.spec.template.spec.containers[0].args = ["bring-templates-back"]' | kubectl apply -f -
kubectl -n ogcloud wait --for=condition=Complete job/bring-templates-back --timeout=1h
```

A STATIC group whose newest save had no copy yet keeps it as its template as long as its volume is there, since that holds the
same world. Its next save is stored whole again.

Do not set `restore.fromServer` for this: that is for a new cluster.

## Restoring

Into a fresh cluster, whose bucket for the data is empty or still there:

1. Apply the exported root key: `mise run backup:restore-root-key <file>`.
2. Install with the backup's values, a new server name, and the old one to restore from:

   ```yaml
   backup:
     serverName: ogcloud-postgres-2 # never the name you restore from
   restore:
     fromServer: ogcloud-postgres
     targetTime: "" # or a moment, such as 2026-12-25T10:00:00Z
   ```

PostgreSQL comes back as it was at that moment. Choose one before the last change that reached the backup, or it does not
start.

The templates come back as they were at their last copy, which can be newer than the moment you restore the database to:

- A group starts from the version it used at that moment, if the backup has it. A STATIC group's newer save is in its list of
  templates too; make it active to start from that one.
- If the backup does not have it, the group goes back to its newest version that is there, also one from after
  `targetTime`. That happens to a template made after the last copy, and to a save a server made while it ran, once it made
  the next one. Activity names those groups as `TEMPLATES_LOST` for 3 days.
- A group with none left keeps its entry and starts no server until you upload a template.

To start from another version, make it active before you start the group's server.

The `restore` values may stay in the install: later upgrades restore nothing again.

`mise run test:restore` plays all of this through on k3d.
