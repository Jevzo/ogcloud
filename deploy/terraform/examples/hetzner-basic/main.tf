# The smallest OgCloud on Hetzner: no VPN box, so the kube API and SSH answer only your allowlist, and Infisical and
# Grafana are reached by port-forward (D-0045). State stays local; envs/prod shows the VPN and a remote state.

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

  hcloud_token            = var.hcloud_token
  ssh                     = { public_key = file(pathexpand(var.ssh_public_key_file)) }
  game_pool               = { max = 3 }
  vpn                     = { enabled = false }
  admin_allowlist         = var.admin_allowlist
  minecraft_eula_accepted = var.minecraft_eula_accepted
  hostnames               = var.hostnames
  cloudflare_zone_id      = var.cloudflare_zone_id
  ogcloud                 = { version = var.ogcloud_version }
  buckets                 = var.buckets
  delete_protection       = false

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

output "kubeconfig" {
  value     = module.ogcloud.kubeconfig
  sensitive = true
}
