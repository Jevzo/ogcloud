# Renders the box's cloud-init with sample values for `mise run check:vpn-box`, which validates it in the box's Ubuntu.
# It has no provider, so an apply creates nothing.

module "cloud_init" {
  source = "../../cloud-init"

  wg_port              = 51820
  tunnel_cidr          = "10.81.0.0/24"
  client_allowed_ips   = ["10.81.0.0/24", "10.80.0.0/16"]
  forward_destinations = ["0.0.0.0/0"]
  ci_destinations      = []
  proxy_hosts          = { "infisical.internal.example.test" = "10.80.255.10:443", "grafana.internal.example.test" = "10.80.255.10:443" }
  reboot_time          = "03:30"
}

output "user_data" {
  value = module.cloud_init.user_data
}
