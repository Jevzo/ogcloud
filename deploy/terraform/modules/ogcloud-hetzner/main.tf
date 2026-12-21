# OgCloud on Hetzner (D-0003, D-0255): kube-hetzner provisions the cluster in a network this module owns, the cluster
# installs OgCloud from the k3s HelmCharts (D-0159), and the optional VPN box guards the admin surface (D-0045).

locals {
  # The k3s line the tests pin (D-0070), so Hetzner runs what k3d and Testcontainers do.
  k3s_version = replace(
    one(regex("(?m)^k3s=rancher/k3s:(\\S+)$", file("${path.module}/../../../../testing/images.properties"))),
    "-k3s", "+k3s",
  )

  lockdown = var.vpn.enabled && var.vpn.lockdown

  # Who the node firewalls admit for SSH and the kube API (D-0045).
  admin_sources = distinct(concat(
    local.lockdown ? [] : var.admin_allowlist,
    var.vpn.enabled ? ["${module.vpn_box[0].ipv4}/32"] : [],
    var.break_glass_allowlist,
  ))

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

resource "hcloud_ssh_key" "admin" {
  name       = var.cluster_name
  public_key = var.ssh.public_key
}
