terraform {
  required_providers {
    # Pinned once, by modules/ogcloud-hetzner, which calls this module.
    hcloud = {
      source = "hetznercloud/hcloud"
    }
  }
}
