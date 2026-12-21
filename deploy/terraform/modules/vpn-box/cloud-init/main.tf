# The box's cloud-init (D-0045, madstack's vpn-box generalized): WireGuard, nftables NAT, the SNI proxy into the
# private admin load balancer, the peer helper and unattended upgrades. Pure, so tests render it without a provider.

locals {
  # An nft set cannot be empty; 127.0.0.1/32 stands for "nothing" without dropping anything real.
  nothing = ["127.0.0.1/32"]

  user_data = templatefile("${path.module}/cloud-init.yaml.tftpl", {
    wg_port              = var.wg_port
    tunnel_cidr          = var.tunnel_cidr
    box_address          = cidrhost(var.tunnel_cidr, 1)
    prefix_length        = split("/", var.tunnel_cidr)[1]
    people               = cidrsubnet(var.tunnel_cidr, 1, 0)
    ci                   = cidrsubnet(var.tunnel_cidr, 1, 1)
    forward_destinations = join(", ", var.forward_destinations)
    ci_destinations      = join(", ", length(var.ci_destinations) > 0 ? var.ci_destinations : local.nothing)
    client_allowed_ips   = join(", ", var.client_allowed_ips)
    reboot_time          = var.reboot_time
    proxy_hosts          = join("\n", [for host, target in var.proxy_hosts : "${host} ${target};"])
    peer_script          = file("${path.module}/ogcloud-vpn-peer.sh")
  })
}
