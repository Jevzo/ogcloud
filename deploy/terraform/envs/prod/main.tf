# OgCloud's one environment of its own (D-0023): NBG1 with backups in HEL1 (D-0252), three CX23 control planes, three
# CX43 system nodes and the CX53 game pool (D-0250), the VPN box guarding the admin surface (D-0045).

provider "hcloud" {
  token = var.hcloud_token
}

provider "cloudflare" {
  api_token = var.cloudflare_api_token
}

provider "minio" {
  alias          = "data"
  minio_server   = "nbg1.your-objectstorage.com"
  minio_region   = "nbg1"
  minio_ssl      = true
  minio_user     = var.s3.data_access_key
  minio_password = var.s3.data_secret_key
}

provider "minio" {
  alias          = "backup"
  minio_server   = "hel1.your-objectstorage.com"
  minio_region   = "hel1"
  minio_ssl      = true
  minio_user     = var.s3.backup_access_key
  minio_password = var.s3.backup_secret_key
}

module "ogcloud" {
  source = "../../modules/ogcloud-hetzner"

  providers = {
    hcloud       = hcloud
    cloudflare   = cloudflare
    minio.data   = minio.data
    minio.backup = minio.backup
  }

  hcloud_token = var.hcloud_token
  # The private key stays in ssh-agent.
  ssh       = { public_key = file(pathexpand(var.ssh_public_key_file)) }
  game_pool = { max = var.game_pool_max }
  bedrock   = { enabled = var.bedrock }
  vpn = {
    enabled        = true
    lockdown       = var.lockdown
    ssh_source_ips = var.admin_allowlist
  }
  admin_allowlist         = var.lockdown ? [] : var.admin_allowlist
  break_glass_allowlist   = var.break_glass_allowlist
  minecraft_eula_accepted = var.minecraft_eula_accepted
  hostnames               = var.hostnames
  cloudflare_zone_id      = var.cloudflare_zone_id
  ogcloud                 = { version = var.ogcloud_version }
  buckets                 = { data = "ogcloud-prod-data", backup = "ogcloud-prod-backups" }

  seed = {
    infisical_admin_email    = var.infisical_admin.email
    infisical_admin_password = var.infisical_admin.password
    cloudflare_api_token     = var.cloudflare_api_token
    s3_access_key            = var.s3.data_access_key
    s3_secret_key            = var.s3.data_secret_key
    backup_s3_access_key     = var.s3.backup_access_key
    backup_s3_secret_key     = var.s3.backup_secret_key
  }
}

output "access" {
  value = module.ogcloud.access
}

output "vpn" {
  value = module.ogcloud.vpn
}

output "kubeconfig" {
  value     = module.ogcloud.kubeconfig
  sensitive = true
}
