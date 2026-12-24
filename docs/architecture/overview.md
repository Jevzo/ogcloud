# Architecture overview

OgCloud 2 is a Kubernetes-native control plane for Minecraft networks. This page describes the
target design of the v2 rebuild; each section notes what is already built.

**Built so far:**

- Repository tooling: toolchain, build conventions, contract generators, CI.
- Contracts: event, node-gateway, template-agent, login and live-state Protobufs; the Kafka topic
  catalog; the runtime profile catalog (Paper, Folia, Fabric and NeoForge 26.3, PandaSpigot 1.8.8, Velocity 4.3.0,
  forwarding in BungeeGuard mode) with Bedrock's Geyser and Floodgate builds; the in-game text format (`contracts/text`, D-0200).
- Control-plane and data-plane modules, each tested against a real dependency:

| Module | Contents |
| --- | --- |
| `control-plane/domain` | Pure rules: server state machine and lifecycle deadlines, autoscaler, drain and game states, permissions and rank durations, restart planning, retention, crash-loop breaker, pseudonymizer, the in-game text checks writes run (D-0205); the store ports |
| `control-plane/persistence` | PostgreSQL 18 schema (Flyway) and stores (Spring Data JDBC, `JdbcClient`) |
| `control-plane/livestate` | Valkey stores for servers, sessions, locks, cooldowns, crash failures and read models; Lua compare-and-set; Sentinel, ACL users and TLS with the private CA (`ogcloud.valkey.tls.ca-certificate-path`), applied to every Sentinel connection too |
| `control-plane/messaging` | Kafka publisher (idempotent, observed results; the shared producer is replaced after an authentication failure, or once nothing but timeouts went through for the delivery timeout), listener error handling with retries and dead-letter topics, SCRAM and TLS settings |
| `control-plane/storage` | S3 object store: multipart streaming uploads, downloads, stale-upload cleanup (the gateway presigns the URLs pods get) |
| `control-plane/service-support` | Shared service plumbing (D-0088): Clock, UUIDv7 ids, secrets, default service configuration; golden-file test fixtures |
| `control-plane/api` | Owns Flyway, ProblemDetail errors, cursor pagination, audit interceptor (actor from the access token), trusted proxies (`ogcloud.web.trusted-proxies`, D-0108), OpenAPI contract (`contracts/openapi/openapi.yaml`, drift-tested; served only in the API's tests, D-0241). OIDC provider (Spring Authorization Server, JDBC storage): PKCE apps `ogcloud-web`, `ogcloud-desktop` (any loopback port), `ogcloud-mobile`; client credentials for machines; 5-minute `at+jwt` access tokens carrying `actor` and `permissions`; rotating refresh tokens for every app with reuse detection in Valkey; RS256 keys from mounted PEM files (one active kid, all published); login sessions in Valkey (Spring Session, indexed by user, and only on `/login`, `/oauth2`, `/webauthn` and `/.well-known`, so dashboard calls never keep one alive, D-0220); access tokens of a user name their login (D-0221); cleanup of expired authorizations every 15 minutes. Users, custom roles and machine clients under `/api/v1/users`, `/roles`, `/oauth-clients`, `/me`; the sign-in rule requiring a linked Minecraft account under `/api/v1/users/sign-in-rules`, changed by owners only and kept in the network settings row, whose own endpoint no longer carries it (D-0229) (one's own passkeys, renamed or removed with the password, D-0217, and logins, the current one marked by the token's login claim, revoked one by one with the login sessions, D-0213); removals of second factors take turns per user under a row lock, so an owner always keeps one; first owner via `/api/v1/setup` with a setup token from Infisical; permissions are owner-only; every handler declares its permission (fail closed). Login pages (D-0212): the web app's login build, which the API image carries in `/app/login` and serves at `/login`, `/login/mfa` and `/login/passkeys/new` (adding a passkey for a full login, behind the MFA gate, D-0218) with a strict CSP and a fresh style nonce per response (D-0219), reading `/login/state` (step and CSRF token) and the TOTP setup as JSON from the contract; Spring's form, TOTP and WebAuthn endpoints take the sign-in, its default pages are off. MFA: owners need TOTP or a passkey, passkeys sign in alone, TOTP secrets AES-256-GCM sealed; per-IP token buckets in Valkey: strict for sign-in posts, a looser one for token refreshes (D-0233), one of their own for loading the sign-in pages (D-0222), none for their hashed assets. Create bodies carry the domain's id rules as patterns in the contract, which the apps' forms check with the generated schemas. Groups (`/api/v1/groups`, soft delete and restore, restart; JVM flags must be plain flags, D-0143), network settings and EULA (`/api/v1/network`), jobs (`/api/v1/jobs`); changes are committed, then announced on `config.changed` / `job.requested`. Live servers and players from Valkey (online players searchable by name prefix, D-0223, and by server or proxy, D-0232), server commands, transfers and console commands to Kafka, search, crash-loop status and resume. Permission groups and player ranks (`/api/v1/permission-groups`, `/api/v1/players/{uuid}/rank`). Template versions: streamed `.tar.gz` uploads into S3, download, promote or roll back, delete. Modpack imports into groups with a mod loader (`/api/v1/groups/{id}/templates/imports`, a raw `.mrpack` staged under `imports/`, `/imports/server-pack` with a CurseForge server pack's `.zip`, or `/imports/modrinth` with a version id) start a `template.import` job, visible with `templates:read` (D-0273). NPCs (also edited in game: `npc.change` from the gateway, whose updates patch only the fields they name, D-0140, applied only within the sending server's group and audited as the player, D-0129), in-game group and network maintenance and rank changes from `admin.change` (D-0132), runtime profiles (with their minimum memory limit, D-0271) and bundle rollouts, audit (filtered by actor, action, target and time, D-0213) and scaling logs, overview and its 24-hour history (`/api/v1/overview/history`, the network's or one group's players and running servers a minute apart, D-0213). Live updates over SSE (`/api/v1/events`) with single-use tickets from Valkey, sent from a queue per stream, ended at the stream's lifetime and before the API shuts down, after which the replica refuses new streams with 503, so the graceful shutdown never waits on them; each replica reads lifecycle, job progress, scaling and alert events with its own uncommitted consumer group and filters them by permission. Minecraft account link (`/api/v1/me/minecraft-link`): a one-try code in Valkey, shown in game through `account.link`; linked usernames follow Minecraft names from `player.activity` (shared consumer group). Privacy (`/api/v1/privacy`): JSON exports of players and users; erasure deletes their records and pseudonymises audit entries, job and template authors with an HMAC key from Infisical (D-0107) |
| `control-plane/controller` | Lease leader election; readiness gated on the schema version; metrics, traces, JSON logs; internal gRPC over TLS. Lifecycle: `LifecycleService` (compare-and-set transitions, `ServerLifecycleChanged` events), leader-only `Provisioner` (rate limit, PREPARING cap, EULA and crash-loop gates), `DeadlineSweeper`, `PodWatcher` (pod informer, cordoned-node drain), `CrashLoopBreaker`, `Reconciler` (adopts or deletes orphan pods, ends servers without pods, drops sessions on vanished proxies, keeps each pod's safe-to-evict annotation in step with its players; runs on every leader change), `AutoscalerLoop` (domain autoscaler per group, cooldown in Valkey, scaling log in PostgreSQL, `ScalingDecided` events; no drains in a group a running job is rolling, D-0242). Kafka consumers on every replica (one group per topic): server commands, heartbeats, game states, player activity, proxy player snapshots (restore lost sessions without replacing one a login created meanwhile; drop that proxy's unlisted sessions more than 30 s older than the snapshot, re-checked before removal, D-0130), config changes. Read models (node messages, D-0077, plus the group and permission-group lists for in-game queries, D-0132) with `node.broadcast` fan-out, rank expiry, login resolution over internal gRPC authenticated by TokenReview. `JobRunner` with resumable, fenced jobs: group and network restarts (rolling, in batches), group deletes, forwarding-token rotation (tokens in their own Infisical project, reached with Kubernetes auth and a token bound to Infisical's audience, D-0152), bundle rollouts, modpack imports. `imports`: the leader's `PackImportWorker` runs up to two imports beside the job runner; a `PackFormat` maps every path of a pack to its source and `PackRules` checks it against the group's profile (D-0263) and keeps the bundle's own paths out, while a pack's own copy of a mod the bundle ships stays, as the loader runs the newer one (D-0279); a `.mrpack`'s files come from the format's hosts with both hashes checked, a server pack's from its zip, without what the image provides and without player lists (D-0280), and the archive's bytes depend on the pack alone, so an attempt repeated after an outage or a takeover (three at most) ends the same; limits under `ogcloud.controller.imports` (4 GB and 20,000 files). `RuntimeBundles`: third-party plugins from Modrinth (Via plugins for Velocity, PacketEvents for Paper and PandaSpigot, D-0137; pinned SHA-512), OgCloud plugins and generated configs in S3 (stored objects checked again hourly), manifests as `runtime-bundle` read models. `TemplateVersions`: pushes registered over internal gRPC, STATIC auto-promotion, `template` read models. `CleanupLoop` (D-0043): retention per category with a dry run and metrics. `LoadSampler` records the online players and each group's running, pending and players once a minute into the `history:load` sorted set, kept 24 hours (D-0213). `ReadModelResync` rebuilds the config read models and online players' ranks every 5 minutes, replacing only the copy it read before PostgreSQL (Valkey compare-and-set), and broadcasts only differences (D-0100) |
| `data-plane/pkg` | One Go module (D-0110): positive-only config, JSON logs, metrics and traces, a shared process start with an admin port (health, metrics), reloading TLS files, Kafka (franz-go producer with a 5 s publish deadline (D-0121), per-replica broadcasts, client logs in slog), read-only Valkey (records, read models, Sentinel; corrupt records are skipped in lists), presigned S3 URLs, TokenReview with a verdict cache and audience check, a token-file gRPC credential, UUIDv7 ids and event metadata. Generated: the Valkey key layout (D-0111), pod labels, permission nodes, fixed Kafka keys, the template object layout, and the runtime catalog with loader overlays |
| `data-plane/bootstrap` | `bootstrap root` creates the secrets root and adds missing keys, never changing a value; `bootstrap infisical` checks its whole config first, bootstraps Infisical once, retries every later step in process, swaps the admin token for a Kubernetes-auth identity (D-0112), ensures the project, identities with their roles and generated secrets, and imports the seed when it changed, then deletes it; the admin credentials are never stored (D-0114). The seed is the Secret `ogcloud-seed` that the installer (Tilt, `deploy/k3s/install.sh`, Terraform) applies next to the chart, never a chart value, so Helm's release history never holds it; a hash of it and of every document applied with it is the value `bootstrap.seedChecksum`, so whatever change brings the seed again also upgrades the release, and bootstrap deletes it (D-0188). Bootstrap fails while Infisical lacks a key only the seed brings and the install syncs (`seed.requiredKeys`). Every run stores the current cluster's API CA on each identity, so Infisical verifies the API server; API-audience logins review themselves, and only the controller's audience-bound identity keeps a reviewer token (D-0167). Bootstrap's own identity also holds a Universal Auth break-glass credential in a root-labelled Secret, used only when Infisical refuses its Kubernetes login, as after a restore onto a new cluster, to re-point every identity; it checks that credential on every run and replaces a dead one (D-0173) |
| `data-plane/backup` | `backup templates` (daily CronJob) copies new template archives into the backup target in 16 MiB parts, checking each against its announced size; it marks a copy whose source is gone and prunes it once the mark is past the retention, and refuses to run when the data bucket holds none of the copied archives (D-0186); `backup restore-templates` copies them back after a restore (D-0166) |
| `data-plane/gateway` | gRPC over TLS, with keepalive enforced from `contracts/session-keepalive.yaml`. Every call carries the pod's projected token (audience `ogcloud-gateway`), checked by TokenReview and bound to a live, controller-managed pod in `ogcloud-servers` through a pod informer. One session per server and node type with a bounded queue: a slow node is dropped, a reconnect replaces the old session. Hello is checked against the pod's role; Welcome comes from Valkey (network settings; for proxies every server with its group's maintenance). Each replica reads lifecycle, broadcasts, console commands, transfers, link codes, live channels and template pushes with its own uncommitted consumer group and routes each record only to the sessions that need it (D-0116); player-targeted records find the player's proxy and backend through the Valkey session. Transfers, console commands, link codes and template pushes are deliveries the node acknowledges (30 s timeout, metrics only). Inbound messages are checked against the node type: heartbeats, game states, player activity (proxy id forced), transfers of single players (whole servers move only by the controller; a backend kicks only its own players, D-0208), live publishes (64 KiB, 200/s, 64 subscriptions), player snapshots from proxies (D-0130), console commands, which only proxies send for an admin connected through them who holds `ogcloud.admin.command` (D-0115), and NPC edits, which only backends send for an admin playing on them who holds `ogcloud.admin.npc`; a new NPC gets its id from the gateway (D-0129), an update is a patch (D-0140). Admin requests (group or network maintenance, ranks) from an admin connected through the sending proxy with `ogcloud.admin.group`, `.network` or `.permission` are checked against the read models, answered with an `AdminRequestResult` and published on `admin.change` (D-0132). Per-node game metrics (players, TPS, MSPT, memory) come from heartbeats and vanish with the session. Queries (servers, players, a server's players, groups, profiles, permission groups, NPCs) answer from Valkey; `ResolveLogin` (proxies only) and template registration go to the controller's internal gRPC with the gateway's projected token for `ogcloud-controller`. Server commands get a `ServerCommandResult`: the plugin API may request servers and stop, kill or push only its own server, an admin on the sending proxy with `ogcloud.admin.server` may target any (D-0117). `TemplateAgentService` presigns the group's active template and the profile's runtime bundle, and uploads under `templates/<group>/<uuid>.tar.gz` |
| `data-plane/loadbalancer` | Minecraft TCP edge in front of Velocity. Membership is the RUNNING proxies in Valkey, refreshed every 2 s and nudged by `server.lifecycle` (a proxy that stops running leaves at once) and `node.broadcast`; heartbeats never add a proxy (v1 bug 1). Status pings are answered locally (MOTD, version, maintenance variants, max and online players) from texts the controller rendered into the network-settings read model: chat-component JSON for 1.16+ clients, legacy text in the nearest named colours for older ones (D-0202, D-0204). Logins outside the catalog's client range are refused; the rest go to the least-filled proxy with room, or round robin, with a PROXY v2 header and the handshake as sent. Bounded handshake parsing (fuzzed), per-IP limits, and PROXY headers required from trusted CIDRs only (D-0118). With Bedrock on (D-0286), a second public listener on 19132 takes Bedrock joins over HTTPS and plain HTTP alike and passes only the two requests of a join to a Geyser, with the client's address, trying the next one when one does not answer; an internal Java port, which only Geyser reaches, always requires a PROXY header |
| `data-plane/template-loader` | `load` (init container): asks the gateway for the pod's assets, keeps a STATIC volume that already holds the active template (SHA-256 marker) and otherwise wipes and extracts the template while checking its hash, installs the runtime bundle files atomically, then applies the platform's overlays from the catalog (D-0119). `agent` (native sidecar): a TEMPLATE_AGENT session that packs `/data` without bundle files and churn on a `push_template` delivery, and on shutdown for STATIC servers, uploads it to a presigned URL and registers it; a promoted push updates the marker. Every operation on `/data` goes through `os.Root`, so archives and links cannot escape it |
| `integrations/sdk` | MIT plugin API (D-0131, D-0141): `OgCloud.server()`/`proxy()`, lookups, transfers, kicks (a proxy kicks anyone, a backend only its own players, D-0208) and server requests as futures, live channels (a payload copy per call), game state, template push, runtime NPCs; interfaces and enums only, the public API dump `api/sdk.api` is checked on every build (D-0127) |
| `integrations/node-client` | The gateway client every plugin shares (D-0008): a TLS channel trusting the internal CA, the pod's projected token reread from its file, one session with Hello and Welcome, reconnects with backoff, keepalive pings (`contracts/session-keepalive.yaml`), acknowledged deliveries, server commands correlated with their results (D-0068), live subscriptions restored on every Welcome, and the query stub; a listener that throws costs only its message; settings come from `OGCLOUD_GATEWAY_*` |
| `integrations/node-core` | Platform-neutral plugin logic (D-0050, D-0132): the English message catalog in the tag format (D-0200), parsed once, with placeholders filled as literal text, network and group state from the Welcome and broadcasts (older versions ignored, deleted groups kept as tombstones), the proxy's backend directory and routing (strategies over network-wide player counts refreshed every 5 s, D-0142, with this proxy's own players counted live and those on their way for up to 15 s, D-0176; full and draining backends, and one that just refused a player as full, are left out; a transfer without room leaves the player in place; maintenance with the default group as fallback), the rank cache from the gateway's read models (failed loads retried every 30 s), chat heads and tablist teams, the runtimes (`ProxyRuntime`, `ServerRuntime`: heartbeats, logins with the proxy's own bypass check while the permission system is off, player activity and 60-second snapshots, transfers, link codes, console commands, maintenance kicks, admin notifications; every Welcome reloads ranks, NPCs and group flags), the SDK implementation with plugin callbacks on virtual threads and ordered live-channel deliveries, and `/ogcloud` with every v1 subcommand, whose gateway-checked changes carry the acting player |
| `integrations/npc` | NPCs for every backend (D-0136), platform-neutral: the group's managed NPCs from the read model and the SDK's runtime NPCs, shown to nearby players with title and subtitle lines (live player and server counts), turning to players, click transfers, and `/ogcloud npc`, whose changes go to the API (D-0129); each platform sends the packets to its own connection type (`NpcPackets`): PacketEvents on Paper, Folia and PandaSpigot (D-0137), Minecraft's own packets on Fabric and NeoForge (D-0267) |
| `integrations/velocity` | Velocity plugin over node-core: backends registered under their server id with their protocol given to ViaVersion (D-0133), logins checked by the controller and refused when the proxy is full (D-0134), a player a full backend turns away mid-switch rerouted within its group (vanilla's key or PandaSpigot's plain text), OgCloud's permissions through Velocity's provider, the tablist header and footer, `/ogcloud` (`/oc`), and `/ogcloud npc` passed through to backends; the proxy stops if OgCloud cannot start |
| `integrations/bukkit` | What Paper and PandaSpigot share (D-0138), built against the 1.8 API: the backend node (pod settings, gateway session, SDK, `/ogcloud` from plugin.yml), BungeeGuard tokens checked in the handshake from the mounted Secret (D-0065), OgCloud's nodes added to each player's permissions, tablist teams by weight, TPS and MSPT from tick events, and where players stand for the NPCs, whose packets and clicks go through the PacketEvents plugin for 1.8 and the current line; a `BukkitLine` holds what differs per server line (threads, teleports, command trees, text) |
| `integrations/vanilla` | What Fabric and NeoForge share on Minecraft 26.3's own classes (D-0261, D-0262), compiled with ModDevGradle's vanilla mode: Java mixins that check BungeeGuard logins with node-core's verifier and the mounted token list, hook ticks, max players, joins, respawns, leaves, chat (after Fabric API's chat events, so mods can mute) and entity clicks into a `VanillaNode` (the backend node: platform, rank chat, rank teams as packets, `/ogcloud` on Brigadier, NPCs with vanilla's packets); a failing hook is logged, never thrown into Minecraft's loop; vanilla's dimensions go by Paper's world names (D-0270) |
| `integrations/fabric` | Fabric mod over the vanilla module, shading it with node-core, the npc module and Adventure (everything but Gson relocated, `ogcloud.mod`): the server entrypoint, lifecycle and command events, and fabric-permissions-api both ways; Fabric API and fabric-permissions-api come in the runtime bundle under `mods/` |
| `integrations/neoforge` | NeoForge mod over the vanilla module, shaded the same way: the mod class, lifecycle and command events, and a permission handler (`ogcloud:ranks`, selected by a TOML overlay in `config/neoforge-synced.toml`) that grants a rank's nodes and leaves the rest to NeoForge's default |
| `integrations/paper` | Paper 26.3 plugin over the bukkit module: Paper's region-aware schedulers and async teleports only, so Folia can run it (D-0135), rank chat heads as components, rank teams as packets (Paper rebuilds a whole team's locator bar on every scoreboard change), max players from the group; on Folia, the slowest region's ticks |
| `integrations/legacy-paper` | PandaSpigot 1.8.8 plugin over the bukkit module: the main thread, every text as legacy codes in the nearest named colours (D-0204) by the Adventure the PacketEvents plugin brings, rank chat heads in the chat format, rank teams on a scoreboard per player, their prefixes with gradients collapsed and cut to 16 characters before the name colour, the group's player limit checked at login (1.8 cannot set max players), NPC packets for 1.8 |
| `packages/tokens` | The dashboard's design tokens (D-0231): Ink & Honey on the warm admin guidelines (colours, type, one compact size set (D-0235), motion durations and easings, effects), typed in TS for code that needs numbers (charts, Motion, the desktop window) and generated into one stylesheet: `--og-*` variables for light and dark (by the OS or `data-theme`), plus Tailwind 4's `@theme`, which replaces Tailwind's defaults so only the tokens exist as utilities. A test holds every text colour at 4.5:1 on every surface, status on its tint, and controls and chart series at 3:1 |
| `packages/ui` | The dashboard's component kit on Radix (shadcn/ui's patterns, D-0015) and the tokens: one Button for text and icon-only use, fields, choices, Select, a searchable Combobox and MultiSelect (cmdk), a DateTimePicker with quick picks (react-day-picker), a ColourPicker for solid colours, Minecraft's names and gradients (react-colorful), menus, dialogs including the typed-name confirmation, a right-hand Drawer, a FilterBar that keeps every filter in view, KPI tiles with sparklines, toasts (failures stay, at most three), the save bar, a DataTable (TanStack Table v9, virtualised from 100 rows, numeric columns right-aligned, row icon actions plus a ⋯ menu, rows that open a drawer), charts on d3 (time series that draw in once with fading fills, dimming the series not hovered, a crosshair and a screen-reader table; meters), a `Loading` scope that draws every part marked `data-skeleton` as a skeleton of its own size (D-0228), and the in-game pieces: spans drawn like the game in Monocraft, a server-list row laid out in game pixels whose MOTD wraps where the game's splitter does (glyph widths in `minecraft.ts`), and the tag-text editor with highlighting and the API's problems underlined (D-0209 to D-0211). Strings come from the `ui` namespace of `packages/i18n`. `mise run ui:screenshots` captures its component sheet in both themes and densities at 1280 × 800 and 2560 × 1440 |
| `packages/auth` | The apps' sign-in client (D-0212): PKCE with S256 against the API's authorization server, access tokens only in memory and renewed 30 s before they expire, the rotating refresh token and the ID token in IndexedDB, renewals serialised across the origin's tabs by a Web Lock so no tab presents a used refresh token (D-0090), and sign-out: the dashboard first posts `/login/logout` with the login pages' CSRF token, so it needs no ID token and a failed post keeps the login rather than let the browser sign in again through the session, then revokes the refresh token; other apps revoke and go through `/oauth2/logout` (D-0227). A sign-out reaches the origin's other tabs over a BroadcastChannel, which drop their access token and reload into sign-in. Its I/O is injected, so the desktop app reuses it with its own redirect |
| `apps/web` | The dashboard (D-0015): a Vite SPA on code-based TanStack Router routes and TanStack Query over the generated hooks. The shell is an attached sidebar (sliding to a remembered icon rail, live player and server counts), a 56 px glass top bar with the way back to a detail page's list and a search button for ⌘K over recent targets, pages and `/api/v1/search`, a branded failure page when the profile cannot load, and the live state of the event stream, which reopens with a fresh ticket and backoff and marks cached reads stale per event (D-0105). Navigation follows the token's permissions; a user without any is offered the Minecraft link flow (D-0094, D-0106). The theme is remembered per device. List rows open a drawer with key facts, everyday actions and the way to the page, which stays the editor (D-0231). Lists filter in one row above their tables (D-0235). Pages: overview (KPI tiles against an hour ago with drawn-in sparklines, groups by state as a stroke, a day of players from the history), servers (a server's own players, D-0232), groups (searchable by name, state and type; settings edited in place, templates in a tab, where Fabric and NeoForge groups import modpacks: a release found on Modrinth, which the browser reads itself (D-0268), or a file, followed through its job; the create page can start a group from a pack, in maintenance until its operator ends that), players (ranks, moves, kicks; a player's page leads with their skin from mc-heads.net and shows their rank's in-game look with their own name, D-0238), permission groups, network, NPCs, activity (audit with filters, scaling, jobs, alerts kept for the session), and administration: users (with the owner-only sign-in rule requiring a linked Minecraft account, D-0229), roles and OAuth clients (owner-only changes, one permission picker), privacy exports and erasure (one search for players or dashboard users, recent requests from the audit log), and the account (what the role allows, password, authenticator, passkeys added through `/login/passkeys/new` behind a full sign-in, signed-in devices, the Minecraft link with the player's head from mc-heads.net, which the web image's CSP admits, D-0235, and the theme). A fresh install's first visitor, who would otherwise be sent to sign in while no owner exists, lands on `/setup` (setup token and first owner through anonymous calls), signs in with the owner's second-factor enrolment and finishes on `/welcome` (Minecraft EULA, starter proxy and lobby groups). Editors share one TanStack Form kit over the contract's zod schemas, a save bar with a leave guard, and in-game text fields that the API checks and draws (D-0202, D-0211); in-game previews switch between 1.16+ and older clients. Page headers carry a title and state badges, no subtitle; editor and create pages use the full width, form and side panel two to one. While data loads, a page renders its real layout from placeholders typed by the generated contract (`placeholders.ts`) inside a `Loading` scope, so values, inputs, badges, previews, charts and table rows show as skeletons of their own size (D-0228); the shell waits for the profile with its static parts drawn. Signed out, queries send the browser to sign in (`packages/auth`). `pnpm mocks` runs it against orval's msw mocks with fixed fixtures, and `mise run web:screenshots` captures it in both themes at both review sizes |

Each adapter ships a Spring Boot auto-configuration (`ogcloud.valkey.*`, `ogcloud.kafka.*`, `ogcloud.s3.*`, the DataSource), so a service gets its ports by adding the dependency (D-0074).

## Components

```
Bedrock player ─join (HTTPS)─▶ loadbalancer ─▶ Geyser ; ─game (UDP)─▶ Geyser at its node's address ─▶ loadbalancer (as Java)
Player ─TCP─▶ cloud LB (PROXY) ─▶ loadbalancer (Go) ─PROXY v2─▶ Velocity ─▶ Paper / Folia / PandaSpigot / Fabric / NeoForge
                                                            └──── gRPC + TLS + SA token ───┘
                                                                           ▼
Web / Electron / Expo ─HTTPS (same origin)─▶ public Gateway ─▶ api ─Kafka─▶ controller ◀─gRPC─ gateway
Admin ─WireGuard (optional)─▶ internal Gateway ─▶ Infisical, Grafana            controller ─▶ Kubernetes API
```

| Component | Language | Role |
| --- | --- | --- |
| `api` | Kotlin, Spring MVC on virtual threads | REST API, built-in OIDC provider (users and OAuth client credentials), RBAC, audit log, Server-Sent Events, template uploads, privacy export and erasure. Owns the database schema. Never talks to Kubernetes. Scales horizontally. |
| `controller` | Kotlin, Spring | Server lifecycle and autoscaling. The Lease-elected leader runs the singleton loops: autoscaler, reconciler, deadline sweeper, job runner, runtime bundles, cleanup and crash-loop breaker. Kafka consumers run on every replica. Publishes read models to Valkey and resolves player logins for the gateway. |
| `gateway` | Go | The only endpoint plugins and mods talk to: one authenticated gRPC stream per server and node type. Serves queries from read models, forwards commands to Kafka, fans out events and live channels, hands presigned URLs to the template agent, exports game metrics. Scales horizontally. |
| `loadbalancer` | Go | Minecraft-protocol-aware TCP edge in front of the Velocity proxies. Membership comes only from lifecycle state. Answers status pings (MOTD, maintenance, online count) and enforces the supported protocol range. |
| `geyser` | Java (GeyserMC, pinned) | Bedrock players' way in, off by default (D-0283, D-0286): a StatefulSet whose pods answer joins, play with clients over UDP at their node's own address (one NodePort per pod) and log in to the proxies as Java clients. Floodgate on the proxies checks the player with a key both share from Infisical. |
| `template-loader` | Go | Pod init container that pulls a template and the runtime bundle, plus a push agent that uploads new template versions; `fetch` downloads a Geyser build an operator names (D-0284). |
| `bootstrap` | Go | Install and upgrade jobs that create the secrets root and set up Infisical. |
| `web` | Caddy | Serves the dashboard's build behind the public Gateway's catch-all route (D-0214): every app route is `index.html`, sent with a strict CSP whose style nonce is fresh in every response and written into the page (D-0219), and which admits images from mc-heads.net for Minecraft heads (D-0235) and calls to api.modrinth.com for the modpack picker (D-0268); hashed assets are cached for a year. Reaches nothing; only Traefik reaches it. |
| Integrations | Kotlin/JVM | MIT-licensed SDK, a shaded gRPC node client, platform-neutral `node-core`, and thin adapters for Velocity, Paper (also on Folia, D-0135), PandaSpigot, Fabric and NeoForge. |
| Apps | TypeScript | Web dashboard (Vite, React, TanStack) and Electron desktop app, both for screens from a 14-inch laptop to 32-inch monitors, the desktop window no smaller than the smallest layout (D-0170); an Expo mobile app is an optional goal after 2.0 (D-0145). |

## Game server pods

The controller builds every game server pod (`PodSpecBuilder`); images (T-0508) and the chart (T-0601) follow this contract.

| Aspect | Contract |
| --- | --- |
| Namespace and identity | `ogcloud-servers`, service account `ogcloud-server` with no RBAC, `automountServiceAccountToken: false`, bare pod with `restartPolicy: Never`, name `<group>-<32 hex>` |
| Labels | `cloud.ogwars.io/{server-id,group,group-type,profile,role}`, `app.kubernetes.io/{name,managed-by}`; `role` is `backend` or `proxy` |
| Images | `<registry>/<platform>:<mc-version>-<platform-version>`, run as uid and gid 1000, read-only root filesystem; a group may override the image only within the allowed prefixes. Server images come from one multi-stage `images/server/Dockerfile` (D-0139): Temurin 25 on Ubuntu, the profile's pinned server jar checked against its SHA-256 and patched at build time (no Mojang download in pods), or for an installer platform (Fabric, NeoForge) its pinned installer, which installs the pinned loader and Minecraft's server at build time (NeoForge's gets Mojang's server jar pinned in the catalog); the platform's license text and a source offer in `/licenses`, by the license the catalog names; `start.sh` runs Java in `/data` with a heap that leaves 700 MB of the memory limit free, at least half and at most 75% of it (D-0281), then the catalog's JVM flags, which give proxies half of it (D-0289), then `OGCLOUD_JVM_FLAGS` (no globbing), of which the later win; a fixed `MALLOC_MMAP_THRESHOLD_` makes glibc return the network buffers Netty frees (D-0282); and on proxies first writes the newest forwarding token to `OGCLOUD_FORWARDING_SECRET_FILE` for Velocity |
| Files | server files in `/data` (emptyDir, or the `static-<group>` volume for STATIC) with OgCloud's state in `/data/.ogcloud` (template marker, bundle list), `/tmp` (server and agent), the gateway token and the internal CA in `/var/run/secrets/ogcloud/gateway/{token,ca.crt}` (projected: audience `ogcloud-gateway`, ConfigMap `ogcloud-internal-ca`), forwarding tokens in `/var/run/secrets/ogcloud/forwarding` |
| Environment | `OGCLOUD_SERVER_ID`, `OGCLOUD_GROUP_ID`, `OGCLOUD_GROUP_TYPE`, `OGCLOUD_GATEWAY_ADDRESS`, `OGCLOUD_GATEWAY_TOKEN_FILE`, `OGCLOUD_GATEWAY_CA_FILE` in every container; the server also gets `OGCLOUD_JVM_FLAGS`, `OGCLOUD_MAX_PLAYERS` and `OGCLOUD_FORWARDING_TOKENS_FILE`, proxies `OGCLOUD_FORWARDING_SECRET_FILE`; the loader gets `OGCLOUD_PROFILE_ID`, the agent `OGCLOUD_PUSH_ON_SHUTDOWN` (true for STATIC) |
| Containers | `template-loader` (init, `load`), `template-agent` (native sidecar, `agent`), `server` (port 25565 `minecraft`, TCP readiness probe) |
| Scheduling | PriorityClass `ogcloud-proxy`, `ogcloud-default-group` or `ogcloud-game`; on Hetzner the game-pool toleration and node affinity; `safe-to-evict` is `false` while players are online |

## Contracts

| Contract | Source of truth | Consumers |
| --- | --- | --- |
| REST API | Spring controllers; `contracts/openapi/openapi.yaml` is generated and drift-checked; running installs do not serve it (D-0241) | `packages/api-client`, generated by orval and drift-checked (D-0163) into one model folder and three entry points: the fetch client (each call names its origin, token and optionally its own fetch), TanStack Query hooks (`./react`) whose calls take the origin and a fresh token from an `ApiConnectionContext`, with msw mocks (`./mocks`), and zod schemas (`./zod`) for forms (D-0211). Any answer outside 2xx throws an `ApiError` with the ProblemDetail (D-0189) |
| Kafka events, gRPC services | Protobuf in `contracts/proto`, checked with `buf lint` and `buf breaking` | Generated Go (committed) and JVM code (built) |
| Kafka topics | `contracts/kafka/topics.yaml` | Generated Go and Kotlin constants, Strimzi topics and users with ACLs |
| Runtime profiles | `contracts/runtime-profiles.yaml` | The platforms (role, server download prefix, image stage, bundle directory, OgCloud's own jar) as generated Go constants and the Kotlin `Platform` enum, generated accessors, loader overlays (incl. `eula.txt`), server port, protocol range, and `images/docker-bake.json` (one server image per profile: stage, jar pin, JVM flags); `codegen plugins` and `codegen servers` bump the bundle plugins and server builds in a weekly PR (D-0082, D-0139). Its `bedrock` section pins Geyser, an image of its own, and Floodgate, which joins the Velocity bundle only while Bedrock is on (D-0284) |
| Valkey keys | `contracts/livestate/keys.yaml` | Generated Go and Kotlin key builders and TTLs (D-0111) |
| Pod labels | `contracts/pod-labels.yaml` | Generated Go and Kotlin constants: the controller sets them, the gateway binds tokens with them |
| Permission nodes | `contracts/permission-nodes.yaml` | Generated Go and Kotlin constants for the plugins and the gateway's admin checks |
| Fixed Kafka keys | `contracts/kafka/keys.yaml` | Generated Go and Kotlin constants (`network` subject, `all` nodes) |
| Template object layout | `contracts/storage/templates.yaml` | Generated Go and Kotlin constants for `templates/<group>/<uuid>.tar.gz` |
| Live-channel limits, node refusal reasons | `contracts/live-channels.yaml`, `contracts/node-errors.yaml` | Generated Go and Kotlin constants for the gateway and the integrations |
| Pod environment | `contracts/pod-env.yaml` | Generated Go and Kotlin names of the variables the controller sets and the loader and node client read |
| Session keepalive | `contracts/session-keepalive.yaml` | Generated Go and Kotlin timings: node pings, their timeout, the gateway's minimum |
| In-game texts | `contracts/text`, its grammar in [text-format.md](text-format.md) | The one Kotlin parser and renderers (D-0202): Adventure components, legacy text, chat-component JSON; `TextField` names each stored text's placeholders and how old clients see it. The API checks every text on write (D-0205) and serves `POST /api/v1/text/preview` to any caller, unaudited; the plugins and the controller render with it, showing a bad stored text as written |

Code generators live in `data-plane/pkg/cmd/codegen`; `mise run check:generated` fails when
committed output is stale. `mise run check:images` (and its CI job) builds every image, boots the server images with
OgCloud's plugin and the bundle plugins it depends on, starts each platform image and Geyser's, fails on critical CVEs
in those (the server images are not scanned),
and runs the JVM node client against the gateway image (T-0510): a `contracttest` build of the gateway that takes
pods from a file instead of TokenReview, on real Kafka and Valkey seeded with the Kotlin adapters. Only that test
image carries the tag.

## Data stores

| Store | Holds |
| --- | --- |
| PostgreSQL 18 (CloudNativePG) | Groups, network settings, permission groups, players, NPCs, users and OAuth data, audit and scaling logs, jobs, template versions, runtime artifacts |
| Valkey | Live server records and player sessions (Protobuf `ServerRecord`/`PlayerSession` with a revision for compare-and-set), locks, cooldowns, crash-loop failures, read models. Every key except read models has a TTL or self-healing index. |
| Kafka (Strimzi) | Commands and events between services; retention 7 days, dead letters 14 days, and never more than four fifths of its volume, shared equally by the partitions (D-0287) |
| S3 (Hetzner Object Storage or SeaweedFS) | Templates and runtime bundles |
| Infisical | Every cluster secret except its own root |

Old data is deleted automatically under one retention policy (template versions, logs, tokens,
backups, orphaned objects).

## Security

- Workloads authenticate with projected Kubernetes service-account tokens; game pods hold no
  infrastructure credentials.
- In-cluster traffic uses TLS from a cert-manager private CA.
- NetworkPolicies deny everything in both namespaces and let each workload reach only what it uses (D-0154):
  backends reach the gateway, S3 and DNS, and only proxies reach them; game pods also reach public :443 for
  Mojang (D-0240); only Traefik reaches the API, and monitoring only the services' admin ports. The game namespace enforces
  the restricted Pod Security standard.
- Secrets live in Infisical and are synced into Kubernetes Secrets by its operator.
- People and machines use the API's built-in OIDC provider. Access tokens are short-lived JWTs
  whose permissions come from one role per user (or a machine client's scopes); refresh tokens
  rotate, and reusing an old one revokes the whole login.
- Owners must use a second factor (TOTP or passkey); sign-in endpoints are rate-limited per client
  address. Login sessions live only on the sign-in paths (D-0220).
- The dashboard and the login pages send a strict CSP whose style nonce is fresh in every response (D-0219).
- Admin surfaces (Kubernetes API, Infisical, Grafana) are reachable only over an optional WireGuard
  VPN, or by port-forward behind an IP allowlist.

## Deployment

- **One Helm chart** (`deploy/helm/ogcloud`) installs OgCloud and is reused everywhere (D-0019). Cluster-wide
  operators are separate releases pinned in `deploy/platform-deps.yaml`; SeaweedFS is a subchart and Infisical the
  chart's own Deployment, so the secrets install graph runs in one release (D-0150):
  - `bootstrap root` (pre-install hook) writes Infisical's root; `bootstrap infisical` (post-install Job) creates
    the projects (`ogcloud`, and `ogcloud-forwarding` with only the forwarding tokens, D-0152), the identities
    (`ogcloud-secrets-sync` views both, `ogcloud-controller` is a member of the second only), every generated
    secret, and publishes the identity ids.
  - The Secrets Operator logs in as that identity and syncs one Secret per workload from the chart's secret
    inventory: config trees for the Spring services, key files for the Go services, the Kafka and PostgreSQL user
    passwords, and `ogcloud-forwarding` in the game namespace.
  - cert-manager's private CA (a ClusterIssuer, D-0041) signs every in-cluster server certificate (gateway,
    controller, Kafka, PostgreSQL, both Valkeys, Infisical) from one helper, keys in PKCS#8; trust-manager publishes
    the CA as ConfigMap `ogcloud-internal-ca` in both namespaces (D-0147).
  - Dependencies run in the release, each replaceable by an external endpoint (D-0021):
    - Strimzi `Kafka` on KRaft, with the generated topics and SCRAM users.
    - A CloudNativePG `Cluster` (PostgreSQL 18): Infisical's database from initdb, managed roles for the API and
      the controller.
    - Valkey as our own StatefulSet: standalone, or three pods that each run Valkey and Sentinel (D-0048). It is
      TLS only and reloads renewed certificates; the default user is off. App users come from a synced ACL file
      that a sidecar loads live (the gateway's and load balancer's users only read). On Sentinels, app users may
      only discover the primary.
    - Infisical as the chart's own Deployment (D-0150), listening on 127.0.0.1 behind a ghostunnel sidecar that
      serves TLS from the internal CA and reloads renewed certificates (D-0149); the sidecar's liveness asks its own
      status port, so it neither fails while Infisical alone is down nor logs a half-made handshake. Its database is on
      CloudNativePG over TLS; its Valkey is a standalone instance of its own from the same template (D-0151).
      Bootstrap and the Secrets Operator trust the internal CA.
    - SeaweedFS from its subchart, as one all-in-one pod (off where Hetzner Object Storage serves S3). Its S3 users
      file is synced from Infisical: OgCloud's identity may read, write, list and tag its bucket, nothing else.
      Our own post-install Job creates the bucket after `bootstrap infisical`; every post-install hook must run
      after it, which a render test checks.
  - api, controller, gateway and load balancer run restricted (uid 1000, read-only root, no automounted token)
    with only the RBAC they use, which a test decides on a real API server (bootstrap may read, change and delete only
    the objects its config names); the public Gateway routes `/api`, `/oauth2`, `/.well-known`, `/login` and
    `/webauthn` to the API (D-0098).
  - With `monitoring.enabled` (Hetzner) the services send traces to Tempo and Prometheus scrapes them through
    PodMonitors on their admin ports (8081; the Spring services' actuator lives only there, so monitoring never
    reaches the API's own port, D-0190); Grafana loads the `OgCloud` dashboard. Grafana Alloy, one per node, tails every pod's log into Loki,
    a single binary that keeps 14 days (D-0187); Grafana shows Loki and Tempo next to Prometheus. Without it nothing
    is exported. `mise run check:chart` renders every platform chart with its values and each target's.
  - Admin UIs (D-0045): with the VPN, Infisical and Grafana sit on the internal Gateway on Traefik's private
    `admin` entrypoint; Grafana signs in through OgCloud as a confidential client (D-0153) that gets no refresh
    token; owners become Grafana Admins and readers of the overview Viewers, and Grafana's access tokens carry no
    permissions: the API takes users' tokens only for its own apps (D-0185). Without it, a
    port-forward; a private test cluster may instead publish Grafana at a host of its own on the public Gateway
    (`admin.grafana.publicHost`), with OgCloud's sign-in as the only way in (D-0236). The k3s installer turns the
    stack on with `OGCLOUD_MONITORING=true` and that host with `OGCLOUD_GRAFANA_HOST`. Values are checked against `values.schema.json`; replicated workloads have disruption budgets.
  - `mise run check:chart` lints every value set in `ci/` and validates it with kubeconform against pinned
    schemas; Go render tests in `data-plane/deploytest` check the invariants (D-0148).
- **Images:** `mise run images:stage` builds the artifacts with mise's toolchains (Spring boot jars unpacked into
  their layers, static Go binaries, the plugin jars) into `build/images`; `mise run images:build` then bakes every image
  from `images/docker-bake.json` (server images, generated from the catalog) and `images/docker-bake.hcl` (platform
  images).
  The api and controller run on distroless Java 25, the Go services and the web image (Caddy's binary, copied without
  the file capability its own image grants, D-0214) on distroless static, all as uid 1000 (D-0128);
  the controller image carries `ogcloud-<platform>.jar` in `/opt/ogcloud/plugins` (D-0079). Tags are
  `<registry>/<name>:<platform-version>`, as the controller expects.
- **Releases** (D-0193 to D-0199, `docs/runbooks/releases.md`): release-please keeps the one platform version in
  `.release-please-manifest.json` and cuts `2.0.0-alpha.N` pre-releases from `v2`. Each release runs the publish
  workflow after your approval in the `release` environment: every image of the `default` and `platform` bake groups is
  built on an amd64 and an arm64 runner and pushed by digest with an SBOM and provenance, `deploy/release/publish.sh`
  merges them into one manifest list per tag (the Go `release` command reads the bake file and the build metadata),
  signs the lists and the chart (`oci://ghcr.io/jevzo/ogcloud/charts/ogcloud`) keyless with cosign, and verifies
  every signature and attestation; real releases also put `io.ogwars.cloud:ogcloud-sdk` on Maven Central. A run by
  hand is a dry run under `0.0.0-dryrun-<commit>`. A weekly job keeps 10 pre-releases per GHCR package, every real
  release, and nothing else. Until 2.0 the `Schedules` workflow on `main` starts it and the weekly bump PR, since
  GitHub runs schedules only from the default branch.
- **Local development:** `mise run dev` starts the minikube profile `ogcloud` (Calico, the Docker runtime, D-0155)
  and Tilt. The `Tiltfile` installs `deploy/platform-deps.yaml` in order, builds the images into minikube's Docker
  and installs the chart with `deploy/dev/values.yaml`; the dashboard origin is `https://ogcloud.localhost:8443`
  through Traefik's port-forward. `mise run dev:ci` is `tilt ci`; `mise run dev:clean` deletes the profile.
- **k3s:** `deploy/terraform/modules/k3s-helmcharts` renders `platform-deps.yaml` and the chart as k3s HelmChart
  resources (D-0156): each chart's values plus its target's (one of the targets `platform-deps.yaml` names), the
  pinned manifests fetched and checked by sha256 (D-0158), OgCloud's values in a Secret, and the seed as a Secret
  of its own (D-0188). Everything is applied at once and converges because every HelmChart
  retries a failed release (D-0159). `mise run test:k3s` proves it on a fresh k3d cluster at the pinned k3s; the
  `deploy/terraform/render` root serves clusters Terraform does not provision.
- **Hetzner** (D-0250 to D-0255, built, not yet applied): `modules/ogcloud-hetzner` creates the network
  (`10.80.0.0/16`) and hands it to kube-hetzner 3.4.0: three control planes, three system agents and the tainted
  game pool under the cluster autoscaler, k3s at the line `testing/images.properties` pins, no ingress or cert-manager of
  kube-hetzner's own. Terraform creates the edge load balancers (`ogcloud-https`, `ogcloud-minecraft`, and with the VPN
  the private `ogcloud-admin`), which the cloud controller adopts by name, the Cloudflare records, and the Object
  Storage buckets (minio provider, D-0251). kube-hetzner applies `k3s-helmcharts`' streams as two kustomizations, the
  pinned CRDs first and forced (D-0244), then the HelmCharts, OgCloud's values (identical to the chart's
  `ci/hetzner.yaml`, which a test enforces) and the seed with the operator's Object Storage keys. With the VPN
  (`modules/vpn-box`, D-0045) the kube API sits behind a control-plane load balancer without a public interface, the
  node firewalls admit the admin allowlist and the box until `lockdown`, then only the box and the break-glass list;
  the box's SNI proxy is the only way to the admin load balancer, and peers come from `ogcloud-vpn-peer` on the box.
  `bedrock.enabled` adds one small tainted node for Geyser with a primary IP and a UDP firewall of its own (D-0283).
  Without the VPN the kube API is the first control plane behind the allowlist. `examples/hetzner-basic` runs without
  the VPN on local state; `envs/prod` runs it with its state on Object Storage in HEL1; `mise run hetzner:snapshots`
  builds kube-hetzner's Leap Micro image with Packer. With an external S3 the pods that use it reach public :443
  (D-0254).
- **End-to-end suite:** `testing/e2e` (TypeScript on Node's test runner, mineflayer bots, D-0161) runs against the
  minikube dev profile, or any cluster named by `OGCLOUD_E2E_*`. `mise run seed` creates the first owner through the
  dashboard's setup wizard in Chromium (setup token, login pages with an authenticator enrolled, EULA; it fails on
  any CSP refusal), the suite's machine client, a proxy, a Paper lobby and a group each on PandaSpigot, Folia, Fabric
  and NeoForge; `mise run test:e2e` covers joins with current and 1.8 clients, transfers, ranks and rich text, NPCs,
  maintenance, the server icon, the account link, autoscaling, the crash-loop pause, modpack imports through the API and
  the dashboard, the forwarding-token rotation and erasure. Private test clusters run proxies in
  offline mode for the bots (D-0162). Where `OGCLOUD_E2E_BEDROCK` names a Bedrock address, as on the k3d cluster, Bedrock
  clients (bedrock-protocol, D-0285) join over HTTPS and HTTP, chat with their rank, move and are kicked.
- **Backups and restore** (D-0166 to D-0168): with `backup.enabled`, CloudNativePG archives WAL and takes a daily
  base backup through the Barman Cloud plugin into an S3 target of its own, and the `backup` CronJob copies new
  template archives there; both are kept 14 days. `mise run backup:root-key` exports what no cluster can recreate:
  Infisical's root Secrets, bootstrap's identities, state and break-glass login, and the backup target's
  credentials, which PostgreSQL's recovery reads before Infisical runs; it fails when the root key, the state or the
  break-glass login is missing. A restore applies that file to a fresh
  cluster, then installs with `restore.fromServer`: PostgreSQL recovers from the backup and archives under a new
  server name, a Job copies the templates back, the controller stores runtime bundles again, and the resync rebuilds
  Valkey's read models. Bootstrap's first run after the restore logs in with its break-glass credential and re-points Infisical's
  identities at the new cluster (D-0173). `mise run test:restore` drills it on k3d.
- **Upgrades** (D-0171, D-0172, `docs/runbooks/upgrades.md`): CRDs first, then the operators, then OgCloud. CRDs
  that charts keep in `crds/`, which `helm upgrade` never changes (Strimzi's, the Prometheus operator's), are
  sha-pinned manifests in `platform-deps.yaml` that follow their chart's version, checked by a test. `install.sh`
  waits through upgrades too: it diffs the documents first (not on a first install, whose namespace does not exist
  yet), waits for the new jobs of the charts that change, then for Kafka and PostgreSQL to see their current spec
  and every Deployment and StatefulSet to finish rolling out. A render test refuses chart changes to fields an
  upgrade cannot change (selectors, claim templates), compared with the chart the change builds on.
  `mise run test:upgrade` installs N-1 (the newest v2 tag before the checkout) from a git worktree on k3d, upgrades it
  to the checkout and runs the restore check and the whole suite. It refuses an N-1 that is the checkout itself
  unless `OGCLOUD_UPGRADE_ALLOW_SAME=true` (D-0191); a manual CI run names N-1 in its `upgrade_from` input.
- **Load and failover** (T-0609, D-0174, D-0175, D-0180 to D-0184): `deploy/k3s/load-run.sh` runs the load on the
  test server: the Minecraft Service admits only the host while proxies run offline, two load groups (warmed by one
  bot per server) take bots from worker processes joining 5 a second, which then move between the groups a backend
  every 3 s; the report in `build/load` holds join, move and login-resolution latencies, Paper's own login time, the
  platform's usage idle and loaded and its extrapolation, with every pod's log beside it. On the test server (6 cores,
  HDDs) it passes on completed joins and moves and no lost sessions, at 16 backends and 250 players: all joined and
  moved both ways, 99.6% of logins resolved within 50 ms, and the platform extrapolates to about 6.7 cores and
  5.8 GiB at 5,000 players and 300 servers. The latency p99s (join and move under 2 s, login under 50 ms) are judged
  on Hetzner (`OGCLOUD_LOAD_JUDGE_LATENCY=true`). `mise run test:load` checks the load balancer's 500 new connections
  a second. `deploy/k3s/failover-run.sh` kills the controller leader (taken over in 12.7 s) and the Sentinel-managed
  Valkey primary (replaced in 8.7 s, every server kept its pod).
- **Bedrock** (`docs/runbooks/bedrock.md`): how to turn it on, name a newer Geyser build, rotate its keys, and what reaches
  GeyserMC.
- Game servers run in their own namespace on a dedicated, autoscaled node pool.
- Designed for 5,000 concurrent players and about 300 servers, with no singleton in the data path.
