# The edge's load balancers (D-0255): Terraform creates them, so their addresses are known for DNS in the same apply,
# and the cloud controller adopts each by the name the Service annotations give (platform-deps.yaml's hetzner target,
# the chart's loadbalancer.service). The controller owns their services and targets.

locals {
  load_balancers = merge(
    {
      https     = { name = "ogcloud-https", public = true, ip = cidrhost(local.edge_subnet, 10) }
      minecraft = { name = "ogcloud-minecraft", public = true, ip = cidrhost(local.edge_subnet, 11) }
    },
    # The internal Gateway's admin UIs, reached only through the VPN box (D-0045).
    var.vpn.enabled ? { admin = { name = "ogcloud-admin", public = false, ip = cidrhost(local.edge_subnet, 12) } } : {},
  )

  public_records = merge([
    for name, host in { https = var.hostnames.public, minecraft = var.hostnames.minecraft } : {
      "${name}-a"             = { name = host, type = "A", content = hcloud_load_balancer.edge[name].ipv4 }
      "${name}-aaaa"          = { name = host, type = "AAAA", content = hcloud_load_balancer.edge[name].ipv6 }
    }
  ]...)

  # The admin UIs' names resolve publicly to the tunnel address, so only a peer can reach them, and DNS-01 still
  # issues their certificates (D-0045).
  internal_records = var.vpn.enabled ? {
    infisical = { name = var.hostnames.infisical, type = "A", content = module.vpn_box[0].tunnel_address }
    grafana   = { name = var.hostnames.grafana, type = "A", content = module.vpn_box[0].tunnel_address }
  } : {}
}

resource "hcloud_load_balancer" "edge" {
  for_each = local.load_balancers

  name               = each.value.name
  load_balancer_type = "lb11"
  location           = var.location
  delete_protection  = var.delete_protection

  lifecycle {
    # The cloud controller sets these from the Service annotations.
    ignore_changes = [algorithm, labels]
  }
}

resource "hcloud_load_balancer_network" "edge" {
  for_each = local.load_balancers

  load_balancer_id        = hcloud_load_balancer.edge[each.key].id
  subnet_id               = hcloud_network_subnet.edge.id
  ip                      = each.value.ip
  enable_public_interface = each.value.public
}

# DNS only: Cloudflare's proxy carries no Minecraft TCP, caps uploads and hides client addresses from the rate limits.
resource "cloudflare_dns_record" "edge" {
  for_each = merge(local.public_records, local.internal_records)

  zone_id = var.cloudflare_zone_id
  name    = each.value.name
  type    = each.value.type
  content = each.value.content
  ttl     = 300
  proxied = false
}
