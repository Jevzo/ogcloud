# Releasing OgCloud

The whole platform shares one version (D-0029). Until 2.0 every release is a pre-release `2.0.0-alpha.N` (D-0193).
Each release publishes:

- every image for linux/amd64 and linux/arm64 (D-0194): the platform images as `ghcr.io/jevzo/ogcloud/<name>:<version>`
  and the server images as `ghcr.io/jevzo/ogcloud/<platform>:<platform version>-<version>`, each with an SBOM and
  provenance;
- the chart as `oci://ghcr.io/jevzo/ogcloud/charts/ogcloud` at `<version>`;
- the desktop app for macOS, Windows and Linux ([desktop-app.md](desktop-app.md)) on the GitHub release, with an SBOM and
  signed checksums;
- the SDK as `io.ogwars.cloud:ogcloud-sdk` on Maven Central, for real releases only (D-0195, D-0198).

Images and the chart are signed keyless with cosign by the publish workflow (D-0197).

## Cutting a release

1. Every push to `v2` updates release-please's pull request, which bumps `.release-please-manifest.json` and
   `CHANGELOG.md` from the Conventional Commits since the last release.
2. Check `v2` before merging. The newest commit that changed more than documentation must have a finished `Heavy tests`
   run with every job green, `images` on both architectures included, and the newest commit a green `CI` run:

   ```sh
   gh run list --branch v2 --workflow heavy.yml --limit 3
   gh run list --branch v2 --workflow ci.yml --limit 3
   ```

   Pushes that touch only `docs/` or a Markdown file at the root start no heavy tests (D-0339). A merge cancels a run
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
6. A real release, or a dry run, then asks once more, for the SDK: what is on Maven Central can never be taken back.
7. Last, the desktop packages go into the draft, the release becomes public, and the branch `desktop-updates` tells
   installed apps of it (D-0347). This repository's releases are immutable: from then on nothing in it can change.

## When a publish fails

- **An outage** (a registry or a download answering with an error): rerun the failed jobs of the same Release run. Record
  it in `docs/testing/flaky-tests.md`.
- **The tagged commit cannot build:** a rerun builds the same commit and fails again. Never move the tag. Fix it on
  `v2`, release the next version, and delete the broken release's draft; its tag stays. `v2.0.0-alpha.6` failed this way
  before releases were drafts: Fabric Loom adds a repository on Linux arm64 only, which the build refuses, and CI had
  built the images on amd64 only.
- **The release is public, but installed desktop apps hear nothing of it:** rerun the `release` job. It leaves the public
  release alone and writes the branch.

## Verifying an artifact

```sh
IDENTITY='^https://github\.com/Jevzo/ogcloud/\.github/workflows/publish\.yml@refs/heads/(v2|main)$'
ISSUER=https://token.actions.githubusercontent.com
cosign verify --certificate-identity-regexp "$IDENTITY" --certificate-oidc-issuer "$ISSUER" ghcr.io/jevzo/ogcloud/api:<version>
cosign verify --certificate-identity-regexp "$IDENTITY" --certificate-oidc-issuer "$ISSUER" ghcr.io/jevzo/ogcloud/charts/ogcloud:<version>
docker buildx imagetools inspect ghcr.io/jevzo/ogcloud/api:<version> --format '{{json .SBOM}}'
```

The desktop packages' checksums are signed the same way:

```sh
gh release download v<version> --repo Jevzo/ogcloud --pattern 'ogcloud-desktop-*'
cosign verify-blob --certificate-identity-regexp "$IDENTITY" --certificate-oidc-issuer "$ISSUER" \
  --bundle ogcloud-desktop-<version>.sha256.sigstore.json ogcloud-desktop-<version>.sha256
sha256sum --check ogcloud-desktop-<version>.sha256
```

## Dry run

Start the Release workflow by hand on `v2` (`gh workflow run release.yml --ref v2`) and approve it. It publishes the
images and the chart as `0.0.0-dryrun-<commit>`, verifies them, and uploads the SDK to the Central Portal as a
deployment that is never released: drop it under Deployments in the Portal afterwards. The weekly cleanup deletes the
dry run's images and chart. The desktop packages, signed and with their `updates.json`, stay with the run as the artifact
`signed-desktop`; no release and no installed app sees them.

## Cleanup

`GHCR cleanup` runs every Monday (D-0043, D-0196). It deletes dry-run tags, keeps the newest 10 pre-releases per package
and every real release, and deletes untagged images that no kept image refers to. GitHub runs schedules only from the
default branch, so until 2.0 the `Schedules` workflow on `main` starts it, together with the weekly plugin and server
bump (D-0199). Started by hand (`gh workflow run schedules.yml --ref main`), the cleanup only logs what it would delete
unless you untick the dry run; the bump runs either way and may open its pull request. GitHub never deletes a
package's last version, so a package that held only dry runs keeps one piece until a release lands in it.

## One-time setup

- **The `release` environment** names you as its required reviewer and admits `v2` and `main` only.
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
