output "ipv4" {
  description = "The box's public address: the /32 the cluster's firewalls admit after lockdown (D-0045)."
  value       = hcloud_primary_ip.box.ip_address
}

output "endpoint" {
  description = "What a peer puts in Endpoint."
  value       = "${hcloud_primary_ip.box.ip_address}:${var.wg_port}"
}

output "tunnel_address" {
  description = "The box inside the tunnel, where the internal admin names point (D-0045)."
  value       = cidrhost(var.tunnel_cidr, 1)
}

output "private_ip" {
  description = "The box in the cluster network, the address the admin load balancer sees."
  value       = local.private_ip
}

output "peer_command" {
  description = "Run it to add a device; --ops gives the full tunnel for applies after lockdown."
  value       = "ssh root@${hcloud_primary_ip.box.ip_address} ogcloud-vpn-peer add <name>"
}
