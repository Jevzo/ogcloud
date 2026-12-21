# OgCloud

A Kubernetes-native control plane for Minecraft networks: it starts, scales and
stops game servers and proxies automatically, routes every player to the right
server, and ships the network features owners otherwise assemble from plugins.

> **Status:** OgCloud 2 is being rebuilt from scratch on the `v2` branch.
> OgCloud 1.x lives on `main` until the 2.0 release.

## Repository layout

| Path | Contents |
| --- | --- |
| `contracts/` | Protobuf events and gRPC services, Kafka topics, runtime profiles, generated OpenAPI |
| `control-plane/` | Kotlin: API and controller plus shared domain and adapter modules |
| `data-plane/` | Go: node gateway, load balancer, template loader, bootstrap |
| `integrations/` | JVM plugins and mods (Velocity, Paper and Folia, PandaSpigot, Fabric, NeoForge) and the SDK |
| `apps/`, `packages/` | Web and desktop apps (mobile later, optional) and shared TypeScript packages |
| `images/` | Server and platform container images, their bake files and smoke tests (`mise run images:build`, `mise run check:images`) |
| `deploy/` | Helm chart, Terraform modules and local development config |
| `docs/` | Architecture, runbooks and the docs site |

## Development

Every tool version is pinned in `mise.toml` and installed with [mise](https://mise.jdx.dev):

```sh
mise install             # JDK, Go, Node, pnpm, Terraform, Helm, minikube, Tilt, linters
mise run hooks:install   # commit-msg hook: Conventional Commits
mise run check           # all quality gates
mise run gen             # regenerate code from contracts/
```

## Hetzner

`deploy/terraform` provisions a Hetzner Cloud cluster with
[kube-hetzner](https://registry.terraform.io/modules/kube-hetzner/kube-hetzner/hcloud) and lets it install OgCloud itself:

| Path | Contents |
| --- | --- |
| `modules/ogcloud-hetzner` | The cluster, its network, load balancers, Object Storage buckets, Cloudflare records and the OgCloud install |
| `modules/vpn-box` | An optional WireGuard box for admin access (kube API, SSH, Infisical, Grafana) |
| `modules/k3s-helmcharts` | The k3s HelmCharts that install OgCloud and its dependencies |
| `examples/hetzner-basic` | A cluster without the VPN, on local state |
| `envs/prod` | OgCloud's own environment, with the VPN and its state on Object Storage |

`mise run hetzner:snapshots` builds the Leap Micro snapshot kube-hetzner boots its nodes from.

> **Not tested live yet.** To save costs, the Hetzner setup has not been applied to a real Hetzner project. It is
> checked offline only: `terraform test` with mock providers, `terraform validate` of the roots, chart render tests
> and the VPN box's cloud-init validated in a container (`mise run check:terraform`, `mise run check:vpn-box`).

## License

OgCloud is licensed under the [OgCloud License v1.1](LICENSE). The developer
SDK, public APIs and generated clients are licensed under [MIT](LICENSE-MIT).
