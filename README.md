<p align="center">
  <img src="packages/ui/src/assets/mascot-256.png" alt="" width="128">
</p>

<h1 align="center">OgCloud</h1>

<p align="center">
  Run a Minecraft network on Kubernetes. OgCloud starts, scales and stops the servers,<br>
  sends every player to the right one, and gives you one dashboard for all of it.
</p>

<p align="center">
  <a href="https://ogcloud.dev"><b>Website</b></a> &nbsp;&nbsp;
  <a href="https://demo.ogcloud.dev"><b>Demo</b></a> &nbsp;&nbsp;
  <a href="https://docs.ogcloud.dev"><b>Documentation</b></a>
</p>

<p align="center">
  <a href="https://github.com/Jevzo/ogcloud/releases"><img alt="Newest release" src="https://img.shields.io/github/v/release/Jevzo/ogcloud?include_prereleases&filter=v2.*&label=release"></a>
  <a href="https://github.com/Jevzo/ogcloud/actions/workflows/ci.yml?query=branch%3Amain"><img alt="CI on main" src="https://github.com/Jevzo/ogcloud/actions/workflows/ci.yml/badge.svg?branch=main"></a>
  <a href="https://github.com/Jevzo/ogcloud/actions/workflows/heavy.yml?query=branch%3Amain"><img alt="Heavy tests on main" src="https://github.com/Jevzo/ogcloud/actions/workflows/heavy.yml/badge.svg?branch=main"></a>
  <a href="https://discord.gg/pE9gCBm822"><img alt="Join the Discord" src="https://img.shields.io/badge/Discord-join-5865F2?logo=discord&logoColor=white"></a>
</p>

> **OgCloud 2 is written from scratch** and replaces 1.x, which gets no further updates and stays on the branch `v1`.
> [Moving from 1.x](https://docs.ogcloud.dev/install/moving-from-1x/) says what you can bring along, and
> [what is done and what is coming](#progress) is listed below.

Questions, ideas or trouble with an install? Come to the [Discord](https://discord.gg/pE9gCBm822): `/ask` finds the right page of
the docs, and `/ticket` reaches somebody who helps.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/dashboard-overview-dark.png">
  <img src="docs/images/dashboard-overview-light.png" alt="The dashboard's overview: players online, running servers, groups by state and recent scaling (demo data)">
</picture>

## What it does

**Servers**
- Groups of servers scale with their players: dynamic ones start from a template, static ones keep their world, proxies
  scale the same way.
- Servers drain before they stop, restarts and updates roll through in batches, and a group whose servers keep crashing
  is paused instead of restarted forever.
- Templates are versioned: promote one, roll back, or import a modpack from Modrinth or a CurseForge server pack.

**Players**
- One address for every version, with four routing strategies. Whoever stands on a server that goes down lands on another
  one.
- Ranks with prefixes, gradients, permissions and an end date, shown in chat, tablist and nametags.
- NPCs that send players to a group, with live player counts, set up in the dashboard or in game.
- Nether and end portals of any shape that take players to a group, painted in game block by block. `/hub` brings
  everybody back.
- Mutes, kicks and bans by templates that last longer each time, or for a reason and a length of your own, in game and in
  the dashboard.
- Reports with `/report` become cases with the chat before them, pictures and videos, which one moderator at a time works
  on, in game or in the dashboard.
- A chat filter for words, links, repetitions and shouting, which can punish whoever keeps trying.
- Maintenance for the whole network or a single group.

**Running it**
- A web dashboard, a REST API with an [OpenAPI contract](contracts/openapi/openapi.yaml), and `/ogcloud` in game.
- Sign-in with passkeys or an authenticator app, roles with fine-grained permissions, an audit log, and export and erasure
  of personal data.
- Game servers hold no database, Kafka or storage passwords; plugins only talk to a gateway. Secrets live in a
  self-hosted Infisical.
- Optional metrics, logs, traces and alerts in Grafana, [optional backups](https://docs.ogcloud.dev/run/backups/) to a bucket of your
  own with a tested restore, and automatic cleanup of old data.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/dashboard-network-dark.png">
  <img src="docs/images/dashboard-network-light.png" alt="The network page: server icon and message of the day beside a preview of how they look in game (demo data)">
</picture>

## What it runs

| | Versions |
| --- | --- |
| Java players | 1.8 to 26.3 |
| Bedrock players | 26.60 and newer on phones and PCs, through Geyser ([how it works](https://docs.ogcloud.dev/run/bedrock/), off by default) |
| Servers | Paper, Folia, Fabric and NeoForge 26.3, and PandaSpigot 1.8.8 |
| Proxy | Velocity 4.4.1 with ViaVersion, ViaBackwards and ViaRewind |

## How it works

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/how-it-works-dark.png">
  <img src="docs/images/how-it-works-light.png" width="656" alt="Players reach the game servers through the load balancer and the Velocity proxies. Proxies and servers talk to the gateway only. Gateway, controller, dashboard and API exchange events over Kafka, and the controller starts and stops proxies and servers through Kubernetes.">
</picture>

The blue parts are OgCloud's own: the controller and the API are written in Kotlin, the gateway and the load balancer in
Go. PostgreSQL holds what must last, Valkey the live state, and S3 storage the templates. One Helm chart installs
everything, dependencies included. [The architecture overview](docs/architecture/overview.md) goes into detail.

## Try it on your machine

You need Docker with about 6 CPUs and 14 GB of memory to spare, and [mise](https://mise.jdx.dev), which installs every
other tool in its pinned version.

```sh
git clone https://github.com/Jevzo/ogcloud.git && cd ogcloud
mise install
mise run dev         # OgCloud on minikube, rebuilt while you work
```

Then open <https://ogcloud.localhost:8443>. The certificate comes from a local CA, so the browser warns you. The setup
wizard shows the command for the setup token and creates your account; Minecraft listens on `localhost:25565`.
`mise run dev:clean` removes it all again.

The local setup accepts the [Minecraft EULA](https://www.minecraft.net/eula) for you. Everywhere else you accept it
yourself.

## Install it on a server

[The docs](https://docs.ogcloud.dev/install/requirements/) lead from an empty Linux server to the first player: one machine with k3s, as the
test network runs, or a cluster on [Hetzner Cloud](https://docs.ogcloud.dev/install/hetzner/). They also say how to [upgrade](https://docs.ogcloud.dev/run/upgrades/),
back up and watch it.

> **The Hetzner setup is not tested live yet.** To save costs it has not been applied to a real Hetzner project, only
> checked offline: `terraform test` with mock providers, `terraform validate`, chart render tests, and the VPN box's
> cloud-init in a container.

Images for amd64 and arm64 and the chart are on GHCR, signed with cosign
([how to verify them](https://docs.ogcloud.dev/install/verify/)).

## Write plugins for it

One SDK covers Paper, Folia, PandaSpigot, Fabric and NeoForge, and Velocity through `OgCloud.proxy()`:

```java
OgCloudServer server = OgCloud.server();

// This round has started, so the server no longer counts as a free lobby.
server.setGameState(GameState.INGAME);

// Start one more server of a group, or send a player to one.
server.requestServer("bedwars").thenAccept(serverId -> getLogger().info("Started " + serverId));
server.transferPlayerToGroup(player.getUniqueId(), "lobby", RoutingStrategy.LEAST_FILLED);

// Talk to your plugin on every other server and proxy.
server.getLiveChannels().subscribe("party", message -> handle(message.payload()));
```

It is on Maven Central as `io.ogwars.cloud:ogcloud-sdk`. [The docs](https://docs.ogcloud.dev/plugins/set-up/) show what it
can do, with a page for [every class and method](https://docs.ogcloud.dev/sdk/).

## Progress

**Done**
- [x] The core: control plane, gateway, load balancer, plugins and the Helm chart, with backups, upgrades and load tests
- [x] Signed releases, the first on 2026-11-10
- [x] The web dashboard
- [x] Folia, Fabric and NeoForge servers
- [x] Modpack import from Modrinth and CurseForge server packs
- [x] Bedrock players, tested with an automated client
- [x] World saves that send only what changed, every 30 minutes while a server runs
- [x] Desktop app with tray status and notifications, not signed by Apple or Microsoft yet
- [x] [Website](https://ogcloud.dev) with a small network to play with
- [x] [Demo](https://demo.ogcloud.dev) of the dashboard with made-up players, open to everybody
- [x] [Documentation](https://docs.ogcloud.dev): installing, running, the dashboard, plugins, every API call, and moving from 1.x
- [x] Nether and end portals that take players to another group, and `/hub`
- [x] Moderation: mutes, kicks and bans, reports that become cases, joining a reported player unseen, pictures and videos on
  cases, hints at second accounts, a chat filter, and the SDK's part for plugins
- [x] **2.0**, which replaces 1.x, with the SDK on Maven Central
- [x] [Example plugins](https://docs.ogcloud.dev/plugins/examples/): friends, parties, coins, stats and a lobby

**Later**
- [ ] Bedrock with a real device and Xbox sign-in
- [ ] The first live install on Hetzner: built and checked offline, paused to save costs
- [ ] Minecraft 26.4, once Paper, Folia and NeoForge have stable builds for it
- [ ] Mobile app with push alerts

Coming from 1.x: version 2 has a new API, plugin API and data model, and takes over no data from 1.x.

The [changelog](CHANGELOG.md) lists what each release brought.

## Development

```sh
mise run hooks:install   # commit-msg hook: Conventional Commits
mise run check           # all quality gates
mise run gen             # regenerate code from contracts/
```

Before you send in code, read [CONTRIBUTING.md](CONTRIBUTING.md).

| Path | Contents |
| --- | --- |
| `contracts/` | Protobuf events and gRPC services, Kafka topics, runtime profiles, generated OpenAPI |
| `control-plane/` | Kotlin: API and controller plus shared domain and adapter modules |
| `data-plane/` | Go: gateway, load balancer, template loader, bootstrap, backup |
| `integrations/` | JVM plugins and mods (Velocity, Paper and Folia, PandaSpigot, Fabric, NeoForge) and the SDK |
| `apps/`, `packages/` | The web dashboard, the desktop app, the website, the support server's bot, and what they share |
| `examples/` | Plugins made with the SDK: friends, parties, coins, stats and a lobby |
| `images/` | Server and platform container images, their bake files and smoke tests |
| `deploy/` | Helm chart, Terraform modules, k3s scripts and local development config |
| `testing/` | The end-to-end suite and the pinned test images |
| `docs/` | The documentation site, the code its pages show, and the architecture |

## License

OgCloud is licensed under the [OgCloud License v1.1](LICENSE): run your own servers and network with it and earn from
your players, but do not sell OgCloud or offer it as a hosting service. The SDK, the public APIs, the generated clients
and the example plugins are under [MIT](LICENSE-MIT).

Whatever OgCloud hands out names the software of others in it, with the licences: every image in `/licenses`, the desktop app
in its `licenses` folder, the websites and the dashboard at `/third-party.txt`.

OgCloud is not affiliated with Mojang or Microsoft.
