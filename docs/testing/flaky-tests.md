# Flaky tests and CI flakes

Every test or CI step that failed and then passed with no change to the code it ran is recorded here with its count, so
failures that keep coming back stand out.

**Recording one:** find its row, add 1 to the count, and add the date (with the run id in the commit or PR that
records it). A new flake gets a new row. When a fix lands, set the status to *Fixed* with the commit. The row stays, so
a flake that comes back after its fix shows. A test that fails because of a real bug is not a flake: fix it and leave it out.

**Counting:** one per failed job, so a rerun that fails again counts twice. The first counts come from the GitHub
Actions logs from 2026-10-26 to 2026-12-21: every failed job on `v2` and `main`, every job that failed before a rerun
passed, and the failed jobs of pull request runs. Cancelled runs are not in them, apart from the rows marked *noted*,
whose runs left no log.

## Tests

| Test | Where | Count | Dates (2026) | What it shows | Status |
|---|---|---|---|---|---|
| `KafkaIntegrationTest` › a broadcast listener skips what came before it and failures it meets | `control-plane/messaging`, jvm | 11 | 11-08 ×3, 11-12, 11-15 ×2, 12-11, 12-19 ×2, 12-20, 12-21 | `Expected "new" but actual was null`: the broadcast's first record never arrives | Open; attempted fixes 19165785, 4b392c8c |
| `BrowserLoginTest` › an owner enrolls a passkey and then signs in with it alone | `control-plane/api`, jvm | 7 | 11-12, 12-04 ×2, 12-11, 12-17, 12-19 ×2 | The navigation to `/oauth2/authorize` is interrupted by another to `/login` (6), or Playwright times out (1) | Open |
| `ControllerApplicationTest` › serves gRPC over TLS only | `control-plane/controller`, jvm | 6 | 11-08 ×6 | gRPC health answered before SERVING: Spring gRPC copies the actuator's health on a schedule | Fixed 19165785 |
| `BrowserLoginTest` › a sign-out without the login pages' CSRF token is refused | `control-plane/api`, jvm | 3 | 11-12, 11-15, 12-21 | Playwright times out waiting for "Username or email", or loses its driver | Open; attempted fix cc76c80f |
| `BrowserLoginTest` › the dashboard's own sign-out ends the login session without an id token | `control-plane/api`, jvm | 2 | 11-12 ×2 | The sign-in page still acted while the test signed out | Fixed cc76c80f |
| `TestValkeySentinelsFailOverAndTheOldPrimaryRejoins` | `data-plane/deploytest`, go | 2 | 11-23, 12-19 | `not within 1m0s: a replica promoted` | Open |
| `BrowserLoginTest` › initializationError | `control-plane/api`, jvm | 1 | 11-10 | `PortInUseException`: the test's port was taken | Open |
| `TestSetupBootstrapsOnceRevokesTheAdminAndNeverOverwrites` | `data-plane/bootstrap`, go | 1 | 12-17 | Testcontainers' reaper: `unexpected container status "removing"` | Open |
| `ReconcilerTest` › a terminating pod keeps its server until the pod is gone | `control-plane/controller`, jvm | 1 | 11-02 | `KubernetesClientException` patching the pod on k3s | Fixed dec584dd |
| `PodWatcherTest` › a deleted pod stops its server | `control-plane/controller`, jvm | 1 | 11-09 | Asserted the gone server before its STOPPED transition | Fixed 3bc1524a |
| `TestBadOpeningsAreRefused` › no token | `data-plane/gateway`, go | 1 | 11-10 | `send Hello: EOF` before the refusal was read | Fixed 5cb9961b |

### End-to-end scenarios (k3d jobs: k3s, restore, upgrade)

| Scenario | Count | Dates (2026) | What it shows | Status |
|---|---|---|---|---|
| a full lobby gets another server, which starts | 4 | 12-19 ×4 | The scenario ran while the upgrade's proxy rollout replaced the proxies, so the lobby's players dropped; later with the node freeze | Fixed 73125c75 (the suite waits until no job is at work) and d9ed18fa |
| network maintenance turns new players away until it ends | 4 | 11-11, 11-14, 12-19 ×2 | Failed after 120 s | Open; 11-14 came with the disk pressure, 12-19's with the node freeze |
| a gradient prefix reaches 1.16+ clients in hex and 1.8 clients in named colours | 4 | 11-16, 12-19 ×3 | Failed after 123 s on 11-16 | Open; 12-19's came with the node freeze |
| rotating the forwarding token rolls the proxies, and players still join | 3 | 12-19 ×3 | The only lobby server stopped itself before the new proxy took players ("No servers are available") | Open, cause unknown |

## CI infrastructure

| Cause | Count | Dates (2026) | What it shows | Status |
|---|---|---|---|---|
| Maven Central rate limit | 12 | 11-20, 11-23, 11-29, 12-01, 12-16, 12-17, 12-19 ×5, 12-20 (noted) | `Received status code 429 from server: Too Many Requests` while Gradle resolves | Mitigated by the Gradle cache on pushes (D-0249, 12-20) |
| Docker Hub refusing pulls | 7 | 12-16 ×7 | `401 authentication required` for every Testcontainers image | Outage |
| GitHub release downloads | 4 | 12-01 ×4 | `helm pull` of a chart from GitHub releases: `618 jwt:expired` | Outage |
| Plugin Portal without `kotlin-stdlib` | 2 | 11-19, 11-20 | build-logic's `kotlin-stdlib` not found on plugins.gradle.org while Central answered 429 | Mitigated by D-0249 |
| HTTP 502 from a repository | 1 | 11-16 | `Received status code 502 from server: Bad Gateway` | Outage |
| repo.papermc.io outage | 1 | 11-16 (noted) | The server images' Paper download failed | Outage |
| k3d node under disk pressure | 1 | 11-14 | `ErrImageNeverPull`: k3s' image GC removed a freshly imported image | Fixed by freeing the runner's disk (D-0234) |
| k3d node freezing | 1 | 12-19 | NodeNotReady for 7 minutes, Valkey and JDBC timeouts, every scenario after it fails | Fixed d9ed18fa: the heavy jobs build without a Gradle daemon |
| Runner lost or stopped | 3 | 12-19 ×3 (noted) | A stalled runner, a lost runner after 72 minutes, a SIGTERM after 51 minutes, without logs | Two of them probably the same memory starvation as the node freeze |
