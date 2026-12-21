variable "wg_port" {
  description = "WireGuard's UDP port."
  type        = number
  nullable    = false
}

variable "tunnel_cidr" {
  description = "The tunnel's subnet; the box is its first address, people take the lower half and CI peers the upper."
  type        = string
  nullable    = false
}

variable "client_allowed_ips" {
  description = "What a peer's split tunnel routes through the box, written to an editable file on the box."
  type        = list(string)
  nullable    = false
}

variable "forward_destinations" {
  description = "What people's peers may reach through the box."
  type        = list(string)
  nullable    = false
}

variable "ci_destinations" {
  description = "What CI peers may reach through the box."
  type        = list(string)
  nullable    = false
}

variable "proxy_hosts" {
  description = "SNI passthrough targets on the tunnel address: hostname to ip:port."
  type        = map(string)
  nullable    = false
}

variable "reboot_time" {
  description = "When unattended-upgrades may reboot the box after an update that needs it, as HH:MM in UTC."
  type        = string
  nullable    = false
}
