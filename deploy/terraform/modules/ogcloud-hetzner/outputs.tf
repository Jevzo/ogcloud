output "access" {
  description = "What the module enforces (D-0045): how the kube API is reached, who the node firewalls admit, and the load balancers."
  value = {
    vpn              = var.vpn.enabled
    lockdown         = local.lockdown
    kube_api         = var.vpn.enabled ? "private control-plane load balancer" : "first control plane, behind the node firewall"
    firewall_sources = concat(local.admin_sources, var.vpn.enabled ? ["${module.vpn_box[0].ipv4}/32"] : [])
    load_balancers   = local.load_balancers
  }
}

output "values" {
  description = "OgCloud's values files and the platform charts' extra values this module installs; they hold no secret."
  value = {
    ogcloud = local.ogcloud_values_files
    charts  = local.chart_values
  }
}

output "load_balancer_ips" {
  description = "The public edge's addresses, which the DNS records name."
  value       = { for name in ["https", "minecraft"] : name => { ipv4 = hcloud_load_balancer.edge[name].ipv4, ipv6 = hcloud_load_balancer.edge[name].ipv6 } }
}

output "bedrock" {
  description = "Where Bedrock players' game traffic goes: Geyser's node and its UDP port; null without Bedrock."
  value       = var.bedrock.enabled ? { ipv4 = hcloud_primary_ip.bedrock[0].ip_address, udp_port = local.bedrock_port } : null
}

output "vpn" {
  description = "The VPN box, to onboard devices with its ogcloud-vpn-peer; null without it."
  value = var.vpn.enabled ? {
    ipv4           = module.vpn_box[0].ipv4
    endpoint       = module.vpn_box[0].endpoint
    tunnel_address = module.vpn_box[0].tunnel_address
    peer_command   = module.vpn_box[0].peer_command
  } : null
}

output "kubeconfig" {
  description = "The cluster's admin kubeconfig; with the VPN it points at the private control-plane load balancer."
  value       = module.kube_hetzner.kubeconfig
  sensitive   = true
}
