# OgCloud on Hetzner (D-0003, D-0255): kube-hetzner provisions the cluster in a network this module owns, the cluster
# installs OgCloud from the k3s HelmCharts (D-0159), and the optional VPN box guards the admin surface (D-0045).

locals {
  # A pin of its own, so a bump of the tests' k3s never reaches a live cluster (D-0302); a test keeps both on one minor.
  # Only new nodes start on a raised one; docs/site/content/run/hetzner.mdx upgrades those that run (D-0337).
  # renovate: datasource=github-releases depName=k3s-io/k3s
  k3s_version = "v1.37.4+k3s1"

  lockdown = var.vpn.enabled && var.vpn.lockdown

  # Who the node firewalls admit for SSH and the kube API (D-0045), the VPN box aside.
  admin_sources = distinct(concat(local.lockdown ? [] : var.admin_allowlist, var.break_glass_allowlist))

  # Subnets next to kube-hetzner's: it counts node pools up from 0 and control planes down from 255, and keeps 200
  # and 201 for its NAT router and vSwitch.
  edge_subnet = cidrsubnet(var.network_cidr, 8, 210)
  box_subnet  = cidrsubnet(var.network_cidr, 8, 211)
}

resource "hcloud_network" "cluster" {
  name              = var.cluster_name
  ip_range          = var.network_cidr
  delete_protection = var.delete_protection
}

resource "hcloud_network_subnet" "edge" {
  network_id   = hcloud_network.cluster.id
  type         = "cloud"
  network_zone = var.network_zone
  ip_range     = local.edge_subnet
}
