terraform {
  required_providers {
    # The one pin for hcloud; vpn-box takes it from here.
    hcloud = {
      source  = "hetznercloud/hcloud"
      version = "1.72.0"
    }
    # Public DNS records (D-0024).
    cloudflare = {
      source  = "cloudflare/cloudflare"
      version = "5.30.0"
    }
    # The data and backup buckets (D-0251), one configuration per Object Storage location.
    minio = {
      source                = "aminueza/minio"
      version               = "3.49.0"
      configuration_aliases = [minio.data, minio.backup]
    }
  }
}
