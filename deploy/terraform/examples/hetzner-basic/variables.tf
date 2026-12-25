# Secrets come from TF_VAR_* or a git-ignored terraform.tfvars (AGENTS.md §14); see terraform.tfvars.example.

variable "hcloud_token" {
  description = "Hetzner Cloud API token with read and write."
  type        = string
  sensitive   = true
}

variable "cloudflare_api_token" {
  description = "Cloudflare token that may edit the zone's DNS; cert-manager's DNS-01 uses it too (D-0160)."
  type        = string
  sensitive   = true
}

variable "s3" {
  description = "Object Storage keys from the Hetzner console: data for the bucket beside the cluster, backup for the backups."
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
  description = "Public half of the key in your ssh-agent, which Terraform uses on the nodes."
  type        = string
  default     = "~/.ssh/id_ed25519.pub"
}

variable "admin_allowlist" {
  description = "Your addresses, which may SSH to the nodes and reach the kube API."
  type        = list(string)
}

variable "hostnames" {
  description = "The dashboard and API host, and the players' address."
  type = object({
    public    = string
    minecraft = string
  })
}

variable "cloudflare_zone_id" {
  description = "The Cloudflare zone holding both hostnames."
  type        = string
}

variable "buckets" {
  description = "Object Storage bucket names; they are unique across Hetzner."
  type = object({
    data   = string
    backup = string
  })
}

variable "ogcloud_version" {
  description = "The OgCloud release to install: its tag without the v."
  type        = string
}

variable "minecraft_eula_accepted" {
  description = "Accept the Minecraft EULA for the network (D-0046)."
  type        = bool
}
