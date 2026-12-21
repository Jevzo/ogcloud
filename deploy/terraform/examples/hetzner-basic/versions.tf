terraform {
  required_providers {
    # Their versions are pinned once, in modules/ogcloud-hetzner.
    hcloud = {
      source = "hetznercloud/hcloud"
    }
    cloudflare = {
      source = "cloudflare/cloudflare"
    }
    minio = {
      source = "aminueza/minio"
    }
  }
}
