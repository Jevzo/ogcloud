# OgCloud's WireGuard box (D-0045), after madstack's vpn-box. Peers dial in and leave through the box's address, so
# the cluster's firewalls trust that one /32, and its SNI proxy is the only way into the private admin load balancer.
# `ogcloud-vpn-peer` on the box adds, lists and removes peers.

locals {
  private_ip = cidrhost(var.network.subnet, 2)
}

module "cloud_init" {
  source = "./cloud-init"

  wg_port              = var.wg_port
  tunnel_cidr          = var.tunnel_cidr
  client_allowed_ips   = var.client_allowed_ips
  forward_destinations = var.forward_destinations
  ci_destinations      = var.ci_destinations
  proxy_hosts          = var.proxy_hosts
  reboot_time          = var.reboot_time
}

# The address is in every firewall allowlist and every peer's Endpoint, so it outlives a rebuilt box.
resource "hcloud_primary_ip" "box" {
  name              = var.name
  type              = "ipv4"
  location          = var.location
  auto_delete       = false
  delete_protection = var.delete_protection
}

resource "hcloud_firewall" "box" {
  name = var.name

  rule {
    description = "WireGuard"
    direction   = "in"
    protocol    = "udp"
    port        = tostring(var.wg_port)
    source_ips  = ["0.0.0.0/0", "::/0"]
  }

  rule {
    description = "admin SSH"
    direction   = "in"
    protocol    = "tcp"
    port        = "22"
    source_ips  = var.admin_source_ips
  }

  # No out rules: Hetzner allowlists per direction, and a box forwarding to 6443 and 22 needs egress open.
}

resource "hcloud_network_subnet" "box" {
  network_id   = var.network.id
  type         = "cloud"
  network_zone = var.network.zone
  ip_range     = var.network.subnet
}

resource "hcloud_server" "box" {
  name               = var.name
  server_type        = var.server_type
  location           = var.location
  image              = var.image
  ssh_keys           = var.ssh_key_ids
  firewall_ids       = [hcloud_firewall.box.id]
  delete_protection  = var.delete_protection
  rebuild_protection = var.delete_protection
  labels             = { role = "ogcloud-vpn" }
  user_data          = module.cloud_init.user_data

  public_net {
    ipv4_enabled = true
    ipv4         = hcloud_primary_ip.box.id
    ipv6_enabled = false
  }

  lifecycle {
    # cloud-init runs once and the box makes its keys on first boot; a new user_data would replace the box and every
    # peer with it. Peers, the forward list and the proxied names are edited on the box.
    ignore_changes = [user_data, ssh_keys]
  }
}

resource "hcloud_server_network" "box" {
  server_id = hcloud_server.box.id
  subnet_id = hcloud_network_subnet.box.id
  ip        = local.private_ip
}
