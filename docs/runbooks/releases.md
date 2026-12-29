# Releasing OgCloud

The whole platform shares one version (D-0029). Each release publishes:

- every image for linux/amd64 and linux/arm64 (D-0194): the platform images as `ghcr.io/jevzo/ogcloud/<name>:<version>`
  and the server images as `ghcr.io/jevzo/ogcloud/<platform>:<platform version>-<version>`, each with an SBOM and
  provenance;
- the chart as `oci://ghcr.io/jevzo/ogcloud/charts/ogcloud` at `<version>`;
- the desktop app for macOS, Windows and Linux ([its page](../site/content/run/desktop-app.mdx)) on the GitHub release, with an SBOM and
  signed checksums;
- the SDK as `io.ogwars.cloud:ogcloud-sdk` on Maven Central with a page for every class and method (D-0373), for real
  releases only (D-0195, D-0198).

Images and the chart are signed keyless with cosign by the publish workflow (D-0197).

## Cutting a release

1. Every push to `main` updates release-please's pull request, which bumps `.release-please-manifest.json` and
   `CHANGELOG.md` from the Conventional Commits since the last release.
2. Check `main` before merging. The newest commit that changed more than documentation must have a finished `Heavy tests`
   run with every job green, `images` on both architectures included, and the newest commit a green `CI` run:

   ```sh
   gh run list --branch main --workflow heavy.yml --limit 3
   gh run list --branch main --workflow ci.yml --limit 3
   ```

   Pushes that touch only `docs/`, the landing page or a Markdown file at the root start no heavy tests (D-0339). A merge cancels a run
   still going, and the tag it creates can only publish what that commit builds (D-0276).
3. Merging that pull request tags `v<version>` and drafts the GitHub release, which nobody else sees yet (D-0346). GitHub
   does not run CI on pull requests opened with the workflow token; start CI by hand on the pull request's branch if the
   release should be checked again first.
4. The release workflow then calls the publish workflow. It first builds the desktop app on every system, about half an
   hour, and then waits for your approval in the `release` environment (D-0196). Two jobs wait, `approve` and
   `desktop-sign`: one approval of the environment lets both go on.
5. After approval it builds each architecture on its own runner, merges the images into one manifest list per tag,
   pushes the chart, signs the lists and the chart, and verifies every signature, SBOM and provenance. Beside that it
   signs the desktop packages with the key for updates (D-0345).
6. It then asks once more, for the SDK: what is on Maven Central can never be taken back.
7. Last, the desktop packages go into the draft, the release becomes public, and the branch `desktop-updates` tells
   installed apps of it (D-0347). This repository's releases are immutable: from then on nothing in it can change.
8. The docs are published again, since they name the newest release that is out.

## When a publish fails

- **An outage** (a registry or a download answering with an error): rerun the failed jobs of the same Release run. Record
  it in `docs/testing/flaky-tests.md`.
- **The tagged commit cannot build:** a rerun builds the same commit and fails again. Never move the tag. Fix it on
  `main`, release the next version, and delete the broken release's draft; its tag stays. `v2.0.0-alpha.6` failed this way
  before releases were drafts: Fabric Loom adds a repository on Linux arm64 only, which the build refuses, and CI had
  built the images on amd64 only.
- **The SDK's job fails after its upload:** look under Deployments in the Portal first, since Central may still publish what it
  got. Rerun the job once the version is on Maven Central, when it does nothing but let the release go on, or once the Portal
  says that it failed and you dropped it there.
- **The release is public, but installed desktop apps hear nothing of it:** rerun the `release` job. It leaves the public
  release alone and writes the branch.

## Verifying an artifact

[Check a download](../site/content/install/verify.mdx) in the docs has the commands.

## Dry run

Start the Release workflow by hand on `main` (`gh workflow run release.yml --ref main`) and approve it. It publishes the
images and the chart as `0.0.0-dryrun-<commit>`, verifies them, and uploads the SDK to the Central Portal, waits until
Central has checked it, and drops it again: the job is green only if Central would take it. When Central gives no verdict within
10 minutes, the upload stays under Deployments in the Portal; drop it there. The weekly cleanup deletes the dry run's images and chart. The desktop packages, signed and with their `updates.json`, stay with the run as the artifact
`signed-desktop`; no release and no installed app sees them.

## Raising what OgCloud runs on

`mise run test:upgrade` installs the previous version on k3d, upgrades it to the checkout and runs the end-to-end suite. Run
it before every release.

- **CRDs:** Helm never changes the CRDs a chart keeps in `crds/`. For the charts whose CRDs OgCloud uses (Strimzi, and the
  Prometheus operator with monitoring), `platform-deps.yaml` pins them as a manifest that `follows` the chart (D-0171). When
  Renovate raises such a chart, CI fails until the manifest follows: take the new release's CRD file, and set its `url`,
  `sha256` and `follows.version`. cert-manager and trust-manager render theirs from templates, so Helm does it.
- **Kafka:** raise Strimzi first, then `kafka.version` in the chart to one the new operator supports, with the test image
  (D-0113). Strimzi rolls the brokers one by one and raises the metadata version once all of them run the new Kafka. After that
  there is no way back.
- **PostgreSQL:** a new CloudNativePG restarts the instances, switching the primary over first. A minor version is a new
  `postgres.image`. A major one (D-0067) is an image of the next major: CloudNativePG upgrades the data in place while the
  database is down.
- **Infisical** migrates its database when it starts. With one replica it is away for a short time. With two, the old one may
  fail requests until it is gone. Workloads keep the Secrets they have.
- **Kubernetes on Hetzner:** `k3s_version`, the cluster autoscaler and the tests' k3s stay on one minor version; a test keeps the
  three together (D-0337).
- **What an operator has to know or do** goes into [the version notes](../site/content/run/version-notes.mdx), in the same pull
  request.

## Cleanup

`GHCR cleanup` runs every Monday (D-0043, D-0196). It deletes dry-run tags, keeps the newest 10 pre-releases per package
and every real release, and deletes untagged images that no kept image refers to. Started by hand
(`gh workflow run ghcr-cleanup.yml`), it only logs what it would delete unless you untick the dry run. GitHub never deletes a
package's last version, so a package that held only dry runs keeps one piece until a release lands in it.

## One-time setup

- **The `release` environment** names you as its required reviewer and admits `main` only.
- **The key for desktop updates** (D-0345) was made with `tauri signer generate`. The environment holds its private half as
  `DESKTOP_SIGNING_KEY` and the password as `DESKTOP_SIGNING_KEY_PASSWORD`; the public half stands in
  `apps/desktop/src-tauri/tauri.conf.json`. Keep both private parts in your password manager as well: GitHub never shows a
  secret again, and without the key installed apps can never update. A new key reaches only people who install the app
  anew.
- **Maven Central:** the namespace `io.ogwars`, which covers the group `io.ogwars.cloud` (D-0036), is verified in the
  Central Portal through a DNS TXT record on `ogwars.io`. The environment holds a Portal user token as `MAVEN_CENTRAL_USERNAME` and
  `MAVEN_CENTRAL_PASSWORD`, and the ASCII-armoured private signing key (`gpg --export-secret-keys --armor <key id>`)
  as `SIGNING_KEY`, with its passphrase as `SIGNING_KEY_PASSWORD`. Publish the public key to `keys.openpgp.org`, where
  Central looks it up.
- **GHCR:** a package the workflow creates is private. Make each one public in its package settings, or clusters need
  pull credentials; there also check that the repository holds the Admin role under "Manage Actions access", which the
  cleanup needs to delete versions.
