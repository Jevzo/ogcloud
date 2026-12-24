locals {
  game_pool = "game"
}

module "vpn_box" {
  count  = var.vpn.enabled ? 1 : 0
  source = "../vpn-box"

  name               = "${var.cluster_name}-vpn"
  location           = var.location
  server_type        = var.vpn.server_type
  ssh_key_ids        = [module.kube_hetzner.ssh_key_id]
  admin_source_ips   = var.vpn.ssh_source_ips
  network            = { id = hcloud_network.cluster.id, zone = var.network_zone, subnet = local.box_subnet }
  tunnel_cidr        = var.vpn.tunnel_cidr
  client_allowed_ips = [var.vpn.tunnel_cidr, var.network_cidr]
  proxy_hosts = {
    (var.hostnames.infisical) = "${local.load_balancers.admin.ip}:443"
    (var.hostnames.grafana)   = "${local.load_balancers.admin.ip}:443"
  }
  delete_protection = var.delete_protection
}

# The box's way to the nodes' SSH and kube API. kube-hetzner counts resources by the sources it is given, so an address
# that exists only after the apply cannot be one of them.
resource "hcloud_firewall" "vpn_box" {
  # The autoscaler gives its nodes kube-hetzner's firewall only, so theirs finds them by the label it puts on them. It
  # is one of its own, since a firewall with a selector would drop the nodes attached to it by id.
  for_each = { for name, selector in {
    nodes = null
    game  = "hcloud/node-group=${var.cluster_name}-${local.game_pool}"
  } : name => selector if var.vpn.enabled }

  name = "${var.cluster_name}-vpn-box-${each.key}"

  dynamic "apply_to" {
    for_each = each.value == null ? [] : [each.value]
    content {
      label_selector = apply_to.value
    }
  }

  dynamic "rule" {
    for_each = { "SSH" = 22, "Kube API" = 6443 }
    content {
      description = "${rule.key} from the VPN box"
      direction   = "in"
      protocol    = "tcp"
      port        = tostring(rule.value)
      source_ips  = ["${module.vpn_box[0].ipv4}/32"]
    }
  }
}
