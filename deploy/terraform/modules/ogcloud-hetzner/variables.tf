variable "hcloud_token" {
  description = "Hetzner Cloud API token (read and write); the cloud controller, CSI driver and autoscaler get it too."
  type        = string
  sensitive   = true
  nullable    = false
}

variable "cluster_name" {
  description = "Names the cluster, its network, nodes and SSH key in the Hetzner project. One OgCloud per project: its load balancers have fixed names the chart's annotations know."
  type        = string
  default     = "ogcloud"
  nullable    = false

  validation {
    condition     = can(regex("^[a-z0-9-]+$", var.cluster_name))
    error_message = "cluster_name uses lowercase letters, digits and dashes."
  }
}

variable "location" {
  description = "Hetzner location of the nodes, load balancers, VPN box and data bucket (D-0252)."
  type        = string
  default     = "nbg1"
  nullable    = false
}

variable "network_zone" {
  description = "The location's network zone."
  type        = string
  default     = "eu-central"
  nullable    = false
}

variable "network_cidr" {
  description = "The cluster's private network (D-0255). kube-hetzner cuts a /24 per node pool from it; the load balancers and the VPN box take two more."
  type        = string
  default     = "10.80.0.0/16"
  nullable    = false

  validation {
    condition     = can(cidrhost(var.network_cidr, 0)) && endswith(var.network_cidr, "/16")
    error_message = "network_cidr is a /16, so every subnet is a /24."
  }
}

variable "ssh" {
  description = "The key Terraform and admins use on every node and the VPN box; private_key null means ssh-agent."
  type = object({
    public_key  = string
    private_key = optional(string)
  })
  sensitive = true
  nullable  = false
}

variable "control_plane" {
  description = "Control-plane nodes: three CX23 apart from the platform (D-0250)."
  type = object({
    server_type = optional(string, "cx23")
    count       = optional(number, 3)
  })
  default  = {}
  nullable = false

  validation {
    condition     = var.control_plane.count >= 1 && var.control_plane.count % 2 == 1
    error_message = "control_plane.count is odd, for etcd's quorum."
  }
}

variable "system_pool" {
  description = "Agents for the platform: three, so PostgreSQL, Kafka and Valkey spread their replicas (D-0250)."
  type = object({
    server_type = optional(string, "cx43")
    count       = optional(number, 3)
  })
  default  = {}
  nullable = false

  validation {
    condition     = var.system_pool.count >= 1
    error_message = "system_pool.count is at least 1."
  }
}

variable "game_pool" {
  description = "The tainted game pool the cluster autoscaler scales between min and max (D-0047, D-0250)."
  type = object({
    server_type = optional(string, "cx53")
    min         = optional(number, 1)
    max         = number
  })
  nullable = false

  validation {
    condition     = var.game_pool.min >= 0 && var.game_pool.max >= 1 && var.game_pool.min <= var.game_pool.max
    error_message = "game_pool takes 0 <= min <= max and max >= 1."
  }
}

variable "bedrock" {
  description = "Bedrock players through Geyser (D-0286), on a small node of its own with a public address (D-0283). They join at hostnames.minecraft. A larger server_type needs higher bedrock.resources in values."
  type = object({
    enabled     = optional(bool, false)
    server_type = optional(string, "cx23")
  })
  default  = {}
  nullable = false
}

variable "vpn" {
  description = "The optional WireGuard box (D-0045). With it the kube API sits behind a private load balancer; lockdown then limits SSH and the kube API to the box and the break-glass list. ssh_source_ips may SSH into the box itself."
  type = object({
    enabled        = bool
    lockdown       = optional(bool, false)
    tunnel_cidr    = optional(string, "10.81.0.0/24")
    server_type    = optional(string, "cx23")
    ssh_source_ips = optional(list(string), [])
  })
  nullable = false

  validation {
    condition     = var.vpn.enabled || !var.vpn.lockdown
    error_message = "vpn.lockdown needs vpn.enabled: without the box nothing could reach the nodes."
  }

  validation {
    condition     = !var.vpn.enabled || length(var.vpn.ssh_source_ips) > 0
    error_message = "vpn.ssh_source_ips names who may SSH into the box, the one door that cannot sit behind it."
  }
}

variable "admin_allowlist" {
  description = "Admin CIDRs the node firewalls admit for SSH and the kube API until lockdown; required then, and never the whole internet (D-0045)."
  type        = list(string)
  default     = []
  nullable    = false

  validation {
    condition     = alltrue([for cidr in var.admin_allowlist : can(cidrhost(cidr, 0)) && !contains(["0.0.0.0/0", "::/0"], cidr)])
    error_message = "admin_allowlist holds CIDRs, never 0.0.0.0/0 or ::/0."
  }

  validation {
    condition     = (var.vpn.enabled && var.vpn.lockdown) || length(var.admin_allowlist) > 0
    error_message = "admin_allowlist is required until vpn.lockdown, or nobody could reach the nodes."
  }
}

variable "break_glass_allowlist" {
  description = "CIDRs the node firewalls always admit, also after lockdown; empty by default (D-0045)."
  type        = list(string)
  default     = []
  nullable    = false

  validation {
    condition     = alltrue([for cidr in var.break_glass_allowlist : can(cidrhost(cidr, 0)) && !contains(["0.0.0.0/0", "::/0"], cidr)])
    error_message = "break_glass_allowlist holds CIDRs, never 0.0.0.0/0 or ::/0."
  }
}

variable "minecraft_eula_accepted" {
  description = "You accept the Minecraft EULA for the network (D-0046, D-0100); servers start only then."
  type        = bool
  nullable    = false

  validation {
    condition     = var.minecraft_eula_accepted
    error_message = "minecraft_eula_accepted must be true: the server images carry Mojang's jars (D-0046)."
  }
}

variable "hostnames" {
  description = "public serves the dashboard and API (D-0098), minecraft is the players' address; with the VPN, infisical and grafana are the internal names that point at the tunnel."
  type = object({
    public    = string
    minecraft = string
    infisical = optional(string)
    grafana   = optional(string)
  })
  nullable = false

  validation {
    condition     = !var.vpn.enabled || (var.hostnames.infisical != null && var.hostnames.grafana != null)
    error_message = "With the VPN, hostnames.infisical and hostnames.grafana name the admin UIs."
  }
}

variable "cloudflare_zone_id" {
  description = "The Cloudflare zone that holds every hostname (D-0024)."
  type        = string
  nullable    = false
}

variable "ogcloud" {
  description = "The OgCloud release the cluster installs, from its OCI chart and image registry."
  type = object({
    version  = string
    chart    = optional(string, "oci://ghcr.io/jevzo/ogcloud/charts/ogcloud")
    registry = optional(string, "ghcr.io/jevzo/ogcloud")
  })
  nullable = false
}

variable "buckets" {
  description = "Object Storage buckets: data beside the cluster, backups in another location (D-0166, D-0252)."
  type = object({
    data            = string
    backup          = string
    backup_location = optional(string, "hel1")
  })
  nullable = false

  validation {
    condition     = var.buckets.backup_location != var.location
    error_message = "buckets.backup_location differs from location, so losing one location keeps the backups (D-0166)."
  }
}

variable "seed" {
  description = "What only the operator brings (D-0114, D-0188): Infisical's first admin, the Cloudflare token for DNS-01 (D-0160), the Object Storage keys for the data and backup buckets."
  type = object({
    infisical_admin_email    = string
    infisical_admin_password = string
    cloudflare_api_token     = string
    s3_access_key            = string
    s3_secret_key            = string
    backup_s3_access_key     = string
    backup_s3_secret_key     = string
  })
  sensitive = true
  nullable  = false
}

variable "values" {
  description = "More OgCloud values files, after the module's own."
  type        = list(string)
  default     = []
  nullable    = false

  validation {
    condition     = alltrue([for values in var.values : try(yamldecode(values).bedrock.replicas, 1) == 1])
    error_message = "bedrock.replicas must stay 1: the firewall of Bedrock's one node opens one Geyser's port. A larger bedrock.server_type and bedrock.resources hold more players."
  }
}

variable "snapshot_id" {
  description = "The Leap Micro snapshot new nodes boot from, to pin one or go back to it; empty, the newest (mise run hetzner:snapshots)."
  type        = string
  default     = ""
}

variable "kured_window" {
  description = "When kured may reboot nodes after OS updates (kured's reboot-days, start-time, end-time, time-zone)."
  type = object({
    days      = optional(list(string), ["mo", "tu", "we", "th", "fr", "sa", "su"])
    start     = optional(string, "4am")
    end       = optional(string, "7am")
    time_zone = optional(string, "Europe/Vienna")
  })
  default  = {}
  nullable = false
}

variable "delete_protection" {
  description = "Delete protection on nodes, load balancers and the VPN box. The volumes with PostgreSQL, Kafka and the STATIC worlds come from the CSI driver, which protects none."
  type        = bool
  default     = true
  nullable    = false
}
