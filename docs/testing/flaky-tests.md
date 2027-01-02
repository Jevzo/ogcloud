# Flaky tests and CI flakes

Every test or CI step that failed and then passed with no change to the code it ran is recorded here with its count, so
failures that keep coming back stand out.

**Recording one:** find its row, add 1 to the count, and add the date (with the run id in the commit or PR that
records it). A new flake gets a new row. When its fix lands, the row goes; the fix's commit keeps the count and the
cause. A flake that comes back after its fix gets a new row naming the fix that did not hold. A test that fails because
of a real bug is not a flake: fix it and leave it out.

**Evidence:** a failed `jvm` job uploads `jvm-test-reports`: each test class's report with its output, the services'
logs included, and a Playwright trace of each failed browser login test (open it with `pnpm dlx playwright show-trace`).

**Counting:** one per failed job, so a rerun that fails again counts twice. The first counts come from the GitHub
Actions logs from 2026-10-26 to 2026-12-21: every failed job on `v2` and `main`, every job that failed before a rerun
passed, and the failed jobs of pull request runs. Cancelled runs are not in them, apart from the rows marked *noted*,
whose runs left no log.

## Tests

| Test | Where | Count | Dates (2026) | What it shows | Status |
|---|---|---|---|---|---|
| `BrowserLoginTest` › a login page never shows its step | `control-plane/api`, jvm | 3 | 11-15, 12-19, 12-21 | The page loads, but its form or buttons do not appear within 30 s: "Username or email" in the CSRF sign-out test (the class's first), the enrolment's "Passkey" button in the passkey test. Not reproduced locally, also not with every CPU busy | Open; traces and reports are kept from now on |
| `BrowserLoginTest` › initializationError | `control-plane/api`, jvm | 1 | 11-10 | `PortInUseException`: the test's port was taken | Open |
| every `@ApiTest` class (144 tests) | `control-plane/api`, a local run on macOS | 2 | 12-22, 12-26 | The first context failed and Spring skipped the rest: Valkey's client read an HTTP answer (`Invalid first byte: 72 (H)`) on its container's mapped port. The same code passed in the next run | Shown on 12-26: a local program (Freelens' proxy) listened on 127.0.0.1 at the very port Docker had picked on all addresses, which macOS allows, and `localhost` reached that one. Only a developer's machine has this; run it again |
| `ControllerConsumersTest` › a requested server starts running once its heartbeats arrive; a request for an unknown group is dead-lettered | `control-plane/controller`, a local run on macOS beside four other modules' containers | 1 | 12-26 | `Topic ogcloud.server.command not present in metadata after 5000 ms`, twice in a row; the same code passed in the runs before and after | Open; the machine was busy, the cause is not shown |
| `KafkaIntegrationTest` › malformed records skip retries | `control-plane/messaging`, jvm | 1 | 2027-01-02 | `Topic ogcloud.server.command not present in metadata after 5000 ms`, and the broker said `UnknownTopicOrPartitionException`; the class's other 8 tests passed (run 53268048008, passed on its rerun) | Open |
| `TestEveryBroadcastHearsAllRecordsFromItsStartOnAndNoOldOnes` | `data-plane/pkg/kafka`, go | 1 | 12-26 | `replica 0 never heard the record published after its start`, the same for replica 1 (run 52008342043) | Open; the cause is shown and reported as twmb/franz-go#1679, with a test that fails every time. franz-go asks Kafka for the first record since the start and then for the end of the log (`buildListReq`, in 1.22.5 too), and a record that lands between the two is skipped. Reproduced on 12-26, once in 600 starts with a record published at the same moment. A gateway that starts in that moment misses that one message |
| the desktop app starts and stops (`start-test.sh`) | `apps/desktop`, desktop build on Windows | 1 | 12-30 | The step never ended, until GitHub cancelled the job after an hour (run 52656732830; passed on its rerun in the same run). A cancelled job keeps no log. Every wait in the script ends within a minute but one: `wait` for the app after `kill` | Open; the cause is not shown |

### End-to-end scenarios (k3d jobs: k3s, restore, upgrade)

| Scenario | Count | Dates (2026) | What it shows | Status |
|---|---|---|---|---|
| a gradient prefix reaches 1.16+ clients in hex and 1.8 clients in named colours | 4 | 11-16, 12-19 ×3 | Failed after 123 s on 11-16 | Open; 12-19's came with the node freeze |
| the API moves a Bedrock player to modded and 1.8.8 backends and kicks them | 2 | 12-24 ×2 | Moving from the 1.8.8 server to the lobby, the proxy ended the player's connection: `An internal error occurred in your connection`, runs 51466169894 and 51497464458. The second run's proxy log: `A packet did not decode successfully` in the player's configuration phase, 4.3 s after the lobby took the player. Java players make the same move without trouble. The seeded proxy names the packet from the next run on | Open |
| a player on a legacy server that is stopped goes on to the lobby | 1 | 12-28 | `ended: socketClosed` (run 52340186191). The proxy's log: the server kicked the player with `Server closed`, and 16 ms later Velocity ended their connection with `IllegalStateException: Not connected to server!` | Open; the cause is shown and lies in Velocity 4.4.1, its development branch included: `ClientPlaySessionHandler.handle(ClientSettingsPacket)` does not expect a player between two servers, as its neighbours do. A client that sends its settings in that moment is thrown off. Not reported yet |
| a muted player writes nowhere on PandaSpigot and stays there | 1 | 12-29 | `Event updateSlot:36 did not fire` (run 52523802450, `upgrade`). As the player sent their second book, the 1.8.8 server ended the connection with `IllegalReferenceCountException: refCnt: 0, decrement: 1`, so the book was never answered | Open; the cause is not shown: the server logs no stack trace. About 12,000 books written to PandaSpigot with only PacketEvents beside it, by up to 40 players at once, went through. If it comes back, seed the legacy group with `debug=true` in `server.properties`, which prints the trace |
| restore drill: the first request to the restored API | 1 | 12-24 | `GET /api/v1/setup answered 504: Gateway Timeout` after 30 s, run 51497464458. Counting back those 30 s, it went out about 4 s after the API's rollout had finished and 1 to 2 s after the old pod had shut down | Open; the cause is not shown. Not reproduced on the test server on 12-24: 3 API rollouts under 5 calls a second, all 973 answered 200 |

## CI infrastructure

| Cause | Count | Dates (2026) | What it shows | Status |
|---|---|---|---|---|
| Maven Central or Plugin Portal rate limit | 16 | 11-20, 11-23, 11-29, 12-01, 12-16, 12-17, 12-19 ×5, 12-20 (noted), 12-27 ×2, 12-29 ×2 | `Received status code 429 from server: Too Many Requests` while Gradle resolves | Mitigated by the Gradle cache on pushes (D-0249, 12-20) |
| Docker Hub refusing pulls | 9 | 12-16 ×7, 12-24, 12-26 | `401 authentication required` for every Testcontainers image; on 12-24 `403 Forbidden` from auth.docker.io for the restore drill's SeaweedFS (run 51552462329, passed on its rerun); on 12-26 `502 Bad Gateway` for the server images' Temurin base on arm64 (run 51944202404) | Outage |
| GitHub release downloads | 4 | 12-01 ×4 | `helm pull` of a chart from GitHub releases: `618 jwt:expired` | Outage |
| Plugin Portal without `kotlin-stdlib` | 2 | 11-19, 11-20 | build-logic's `kotlin-stdlib` not found on plugins.gradle.org while Central answered 429 | Mitigated by D-0249 |
| GHCR refusing a chart tag | 1 | 12-22 | `helm push`: `failed to perform "Tag" on destination: sha256:…: not found` for the manifest it had just pushed (Release run 51054728343); the same helm 4.3.3 pushed alpha.5 a day before | Outage |
| GitHub's raw file host refusing downloads | 6 | 12-26, 12-27 ×3, 12-29 ×2 | `check:chart`: kubeconform got none of 126 pinned schemas from raw.githubusercontent.com, `giving up after 3 attempt(s)` (run 52000516992); the same job passed half an hour before. On 12-27 it stopped in the middle of the job, after two value sets had passed (run 52045345898), and twice in a row in runs 52110610022 and 52110785888, while the same files answered elsewhere. On 12-29 it refused 2 files (run 52585216837) and 7 (run 52618175363), both without a cache: GitHub keeps 10 GB of them for the repository, and one evening's Gradle caches took 12, so the schemas were gone within hours | Mitigated on 12-27: 39 downloads instead of one per kind and value set, and CI keeps them. Since 12-30 the check waits a minute and asks for the missing ones again, up to four times. The refusal's status is not in the logs |
| HTTP 502 from a repository | 2 | 11-16, 12-29 | `Received status code 502 from server: Bad Gateway`; on 12-29 github.com for Terraform's Hetzner provider: `bad response code: 502` (run 52460205822) | Outage |
| repo.papermc.io outage | 1 | 11-16 (noted) | The server images' Paper download failed | Outage |
| The runner failing to hash a file | 1 | 12-27 | `hashFiles('apps/desktop/src-tauri/Cargo.lock') failed` in the clean-up of the cache step on Windows x64, after the job's own steps had passed (run 52043583748) | Not shown |
| The desktop app's update test ending at once | 1 | 2027-01-02 | On Windows on ARM `apps/desktop/update-test.sh` ended with code 4 a second after it began, without a message; its first command sends its output to `/dev/null` (run 53268048008, passed on its rerun) | Not shown |
| No macOS runner | 62 | 12-26 ×2, 12-27 ×21, 12-28 ×20, 12-29 ×16, 12-30 ×2, 12-31 | `The job was not acquired by Runner of type hosted even after multiple attempts` after 15 minutes, with GitHub's note on short macOS arm64 capacity (runs 52003687057, 52015144230, 52031978472, 52048012029, 52102710816, 52111288005, 52132497873, 52148248522, 52179340036, 52194599975, 52277877189, 52288653957, 52332431755, 52338803783, 52459182425, 52460206529, 52485912380, 52495275586, 52510626989, 52544250236, 52587608605, 52599141773, 52648166286, 52705978019, 52862283390 and, several times in a row, 52559088335, 52505221521, 52489411021, 52116624367, 52132497879, 52154133692, 52194600010, 52289158141, 52340186191, 52363290156 and 52393952540, the desktop app's macOS build) | Outage |
| Runner lost or stopped | 3 | 12-19 ×3 (noted) | A stalled runner, a lost runner after 72 minutes, a SIGTERM after 51 minutes, without logs | Two of them probably the same memory starvation as the node freeze |
