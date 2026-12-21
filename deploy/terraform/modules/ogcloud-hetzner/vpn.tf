module "vpn_box" {
  count  = var.vpn.enabled ? 1 : 0
  source = "../vpn-box"

  name               = "${var.cluster_name}-vpn"
  location           = var.location
  server_type        = var.vpn.server_type
  ssh_key_ids        = [hcloud_ssh_key.admin.id]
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
