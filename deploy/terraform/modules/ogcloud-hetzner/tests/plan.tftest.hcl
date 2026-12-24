# First plans into an empty Hetzner project, with kube-hetzner's own code: it counts resources by some of its inputs, so
# those must be known before anything exists. module.tftest.hcl replaces kube-hetzner and cannot see that.

mock_provider "hcloud" {
  mock_data "hcloud_network" {
    defaults = { id = 100, ip_range = "10.80.0.0/16" }
  }
}

mock_provider "cloudflare" {}

mock_provider "minio" {
  alias = "data"
}

mock_provider "minio" {
  alias = "backup"
}

override_module {
  target  = module.helmcharts
  outputs = { crds = "crds", manifest = "manifest", documents = {} }
}

variables {
  hcloud_token = "token"
  # A mocked lookup of the newest snapshot finds no id.
  snapshot_id             = "700"
  ssh                     = { public_key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample test" }
  game_pool               = { max = 10 }
  vpn                     = { enabled = false }
  admin_allowlist         = ["198.51.100.0/24"]
  minecraft_eula_accepted = true
  cloudflare_zone_id      = "zone"
  ogcloud                 = { version = "2.0.0-alpha.10" }
  buckets                 = { data = "ogcloud-data", backup = "ogcloud-backups" }
  hostnames = {
    public    = "cloud.example.test"
    minecraft = "play.example.test"
    infisical = "infisical.internal.example.test"
    grafana   = "grafana.internal.example.test"
  }
  seed = {
    infisical_admin_email    = "admin@example.test"
    infisical_admin_password = "password" # gitleaks:allow (a test fixture, not a credential)
    cloudflare_api_token     = "cloudflare"
    s3_access_key            = "data-key"
    s3_secret_key            = "data-secret"
    backup_s3_access_key     = "backup-key"
    backup_s3_secret_key     = "backup-secret"
  }
}

run "plans_without_the_vpn" {
  command = plan
}

run "plans_with_the_vpn" {
  command = plan

  variables {
    vpn = { enabled = true, ssh_source_ips = ["198.51.100.7/32"] }
  }
}

run "plans_the_lockdown" {
  command = plan

  variables {
    vpn             = { enabled = true, lockdown = true, ssh_source_ips = ["198.51.100.7/32"] }
    admin_allowlist = []
  }
}

run "plans_bedrocks_node" {
  command = plan

  variables {
    bedrock = { enabled = true }
  }
}
