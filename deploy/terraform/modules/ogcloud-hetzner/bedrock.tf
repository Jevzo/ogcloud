# Bedrock's way in (D-0283): Hetzner's load balancers carry no UDP, so players reach Geyser at its node's own address.
# They see that address, so the node runs nothing else, and it exists only while Bedrock is on.

locals {
  # Geyser's UDP node port (the chart's bedrock.nodePort).
  bedrock_port = 30130

  bedrock_pools = [for name in var.bedrock.enabled ? ["bedrock"] : [] : {
    name        = name
    server_type = var.bedrock.server_type
    location    = var.location
    # Without the second label the load balancers would send a share of every player and dashboard user through it.
    labels             = ["${local.pool_label}=${name}", "node.kubernetes.io/exclude-from-external-load-balancers=true"]
    taints             = ["${local.pool_label}=${name}:NoSchedule"]
    count              = 1
    primary_ipv4_id    = tonumber(hcloud_primary_ip.bedrock[0].id)
    extra_firewall_ids = [tonumber(hcloud_firewall.bedrock[0].id)]
    # Nothing is stored on it, and turning Bedrock off removes it.
    delete_protection = false
  }]

  bedrock_values = [for ip in hcloud_primary_ip.bedrock : {
    bedrock = {
      enabled            = true
      hostname           = var.hostnames.minecraft
      advertiseAddresses = [ip.ip_address]
      nodePort           = local.bedrock_port
      nodePool           = { nodeLabel = local.pool_label, nodeLabelValue = "bedrock", taintKey = local.pool_label, taintValue = "bedrock" }
    }
  }]
}

# Known before the install, so Geyser can name it to its players.
resource "hcloud_primary_ip" "bedrock" {
  count = var.bedrock.enabled ? 1 : 0

  name        = "${var.cluster_name}-bedrock"
  type        = "ipv4"
  location    = var.location
  auto_delete = false
}

# Next to kube-hetzner's own firewall, which admits no players.
resource "hcloud_firewall" "bedrock" {
  count = var.bedrock.enabled ? 1 : 0

  name = "${var.cluster_name}-bedrock"

  rule {
    description = "Bedrock players"
    direction   = "in"
    protocol    = "udp"
    port        = tostring(local.bedrock_port)
    source_ips  = ["0.0.0.0/0", "::/0"]
  }
}
