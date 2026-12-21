variable "name" {
  description = "The box's server, firewall and primary IP name."
  type        = string
  nullable    = false
}

variable "location" {
  description = "Hetzner location of the box and its primary IP, the cluster's (D-0252)."
  type        = string
  nullable    = false
}

variable "server_type" {
  description = "The box only forwards and NATs; WireGuard runs in the kernel, so the smallest x86 type does (D-0250)."
  type        = string
  default     = "cx23"
  nullable    = false
}

variable "image" {
  description = "The box's OS, the current Ubuntu LTS; tests/render checks its cloud-init in the same release (testing/images.properties)."
  type        = string
  default     = "ubuntu-26.04"
  nullable    = false
}

variable "ssh_key_ids" {
  description = "Hetzner SSH keys that get root on the box, e.g. the cluster's."
  type        = list(string)
  nullable    = false

  validation {
    condition     = length(var.ssh_key_ids) > 0
    error_message = "Name at least one SSH key, or nobody can repair the box."
  }
}

# SSH to the box is the one door that cannot sit behind the box: it is how the VPN gets repaired.
variable "admin_source_ips" {
  description = "CIDRs that may SSH into the box."
  type        = list(string)
  nullable    = false

  validation {
    condition     = length(var.admin_source_ips) > 0 && alltrue([for cidr in var.admin_source_ips : can(cidrhost(cidr, 0))])
    error_message = "admin_source_ips lists at least one CIDR, and only CIDRs."
  }

  validation {
    condition     = alltrue([for cidr in var.admin_source_ips : !contains(["0.0.0.0/0", "::/0"], cidr)])
    error_message = "admin_source_ips may not open SSH to the whole internet."
  }
}

variable "network" {
  description = "The cluster network the box joins: its id and zone, and the subnet the box gets to itself."
  type = object({
    id     = string
    zone   = string
    subnet = string
  })
  nullable = false
}

variable "wg_port" {
  description = "WireGuard's UDP port, open to everyone: an unauthenticated packet gets no answer at all."
  type        = number
  default     = 51820
  nullable    = false
}

variable "tunnel_cidr" {
  description = "The tunnel's /24, apart from the cluster network, pods and services (D-0255)."
  type        = string
  default     = "10.81.0.0/24"
  nullable    = false

  validation {
    condition     = can(cidrhost(var.tunnel_cidr, 0)) && endswith(var.tunnel_cidr, "/24")
    error_message = "tunnel_cidr is a /24; the peer helper hands out its lower half."
  }
}

variable "client_allowed_ips" {
  description = "What a peer's split tunnel routes through the box, e.g. the tunnel and the cluster network."
  type        = list(string)
  nullable    = false
}

variable "forward_destinations" {
  description = "What people's peers may reach through the box. Wide on purpose: the full-tunnel ops profile reaches node public IPs that change with the autoscaler; the peer key and the cluster's allowlists are the gate."
  type        = list(string)
  default     = ["0.0.0.0/0"]
  nullable    = false
}

variable "ci_destinations" {
  description = "What CI peers (the tunnel's upper half) may reach; nothing unless named."
  type        = list(string)
  default     = []
  nullable    = false
}

variable "proxy_hosts" {
  description = "SNI passthrough on the tunnel address: hostname to ip:port, e.g. the internal admin names to the private admin load balancer."
  type        = map(string)
  default     = {}
  nullable    = false
}

variable "reboot_time" {
  description = "When unattended-upgrades may reboot the box, HH:MM in UTC."
  type        = string
  default     = "03:30"
  nullable    = false

  validation {
    condition     = can(regex("^([01][0-9]|2[0-3]):[0-5][0-9]$", var.reboot_time))
    error_message = "reboot_time is HH:MM."
  }
}

variable "delete_protection" {
  description = "Protect the box and its primary IP from deletion."
  type        = bool
  default     = false
  nullable    = false
}
