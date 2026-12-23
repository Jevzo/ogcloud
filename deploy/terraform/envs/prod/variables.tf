# Secrets come from TF_VAR_* (AGENTS.md §14); the rest from a git-ignored prod.tfvars (see prod.tfvars.example).

variable "hcloud_token" {
  description = "The prod project's Hetzner Cloud API token with read and write."
  type        = string
  sensitive   = true
}

variable "cloudflare_api_token" {
  description = "The token that edits the zone's DNS, also cert-manager's for DNS-01 (D-0160, D-0237)."
  type        = string
  sensitive   = true
}

variable "s3" {
  description = "Object Storage keys from the Hetzner console for the data and the backup buckets."
  type = object({
    data_access_key   = string
    data_secret_key   = string
    backup_access_key = string
    backup_secret_key = string
  })
  sensitive = true
}

variable "infisical_admin" {
  description = "Infisical's first admin, used once by bootstrap and never stored (D-0114)."
  type = object({
    email    = string
    password = string
  })
  sensitive = true
}

variable "ssh_public_key_file" {
  description = "Public half of the key in your ssh-agent, which Terraform uses on the nodes and the VPN box."
  type        = string
  default     = "~/.ssh/id_ed25519.pub"
}

variable "lockdown" {
  description = "After the operator's device is on the tunnel, true leaves SSH and the kube API to the VPN box and the break-glass list (D-0045, T-0805)."
  type        = bool
  default     = false
}

variable "admin_allowlist" {
  description = "The operator's addresses: SSH and the kube API until lockdown, and SSH to the VPN box always."
  type        = list(string)
}

variable "break_glass_allowlist" {
  description = "Addresses that keep SSH and the kube API after lockdown; empty unless repairing (D-0045)."
  type        = list(string)
  default     = []
}

variable "bedrock" {
  description = "Admits Bedrock players, on one more CX23 (D-0283)."
  type        = bool
  default     = false
}

variable "hostnames" {
  description = "The dashboard and API host, the players' address, and the internal names of Infisical and Grafana."
  type = object({
    public    = string
    minecraft = string
    infisical = string
    grafana   = string
  })
}

variable "cloudflare_zone_id" {
  description = "The Cloudflare zone holding every hostname."
  type        = string
}

variable "game_pool_max" {
  description = "The most game nodes the autoscaler may run (D-0047)."
  type        = number
}

variable "ogcloud_version" {
  description = "The OgCloud release to install."
  type        = string
}

variable "minecraft_eula_accepted" {
  description = "The network accepts the Minecraft EULA (D-0046)."
  type        = bool
}
