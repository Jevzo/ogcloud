# kube-hetzner, its options read for its pinned release (AGENTS.md §14, D-0255). platform-deps.yaml owns Traefik,
# cert-manager and the Gateway API CRDs, so kube-hetzner installs no ingress and no cert-manager.

locals {
  # Bedrock's pool stays last: kube-hetzner numbers the pools' subnets by position.
  agent_nodepools = concat([{
    name              = "system"
    server_type       = var.system_pool.server_type
    location          = var.location
    labels            = ["${local.pool_label}=system"]
    taints            = []
    count             = var.system_pool.count
    delete_protection = var.delete_protection
  }], local.bedrock_pools)

  # The chart's controller.pods.gamePool matches these (D-0047).
  autoscaler_nodepools = [{
    name        = local.game_pool
    server_type = var.game_pool.server_type
    location    = var.location
    min_nodes   = var.game_pool.min
    max_nodes   = var.game_pool.max
    # A load balancer takes 25 targets, and no game node runs anything behind one.
    labels = { (local.pool_label) = "game", (local.no_load_balancer_label) = "true" }
    taints = [{ key = local.pool_label, value = "game", effect = "NoSchedule" }]
  }]
}

module "kube_hetzner" {
  source  = "kube-hetzner/kube-hetzner/hcloud"
  version = "3.4.0"

  # Some of its submodules name hcloud without a source, so it is passed explicitly, as its kube.tf.example does.
  providers = {
    hcloud = hcloud
  }

  hcloud_token    = var.hcloud_token
  ssh_public_key  = var.ssh.public_key
  ssh_private_key = var.ssh.private_key

  cluster_name              = var.cluster_name
  network_region            = var.network_zone
  existing_network          = { id = tonumber(hcloud_network.cluster.id) }
  network_ipv4_cidr         = var.network_cidr
  enabled_architectures     = ["x86"]
  leapmicro_x86_snapshot_id = var.snapshot_id

  k3s_version                      = local.k3s_version
  automatically_upgrade_kubernetes = false
  automatically_upgrade_os         = true
  # renovate: datasource=github-releases depName=kubereboot/kured
  kured_version = "1.23.0"
  kured_options = {
    "reboot-days" = join(",", var.kured_window.days)
    "start-time"  = var.kured_window.start
    "end-time"    = var.kured_window.end
    "time-zone"   = var.kured_window.time_zone
  }
  # renovate: datasource=github-releases depName=hetznercloud/hcloud-cloud-controller-manager
  hetzner_ccm_version = "v1.39.3"
  # renovate: datasource=github-releases depName=hetznercloud/csi-driver
  hetzner_csi_version = "v2.25.0"
  # renovate: datasource=github-releases depName=rancher/system-upgrade-controller
  system_upgrade_controller_version = "v0.21.1"
  # renovate: datasource=docker depName=registry.k8s.io/autoscaling/cluster-autoscaler
  cluster_autoscaler_version = "v1.37.0"

  ingress_controller    = "none"
  enable_cert_manager   = false
  enable_network_policy = true

  load_balancer_location = var.location
  # With the VPN the kube API sits behind a load balancer without a public interface: Hetzner load balancers cannot
  # be firewalled. Without it, the first control plane serves it behind the node firewall (D-0045).
  enable_control_plane_load_balancer                = var.vpn.enabled
  control_plane_load_balancer_enable_public_network = false
  # Without anyone to admit there is no rule at all; the box has a firewall of its own (vpn.tf).
  firewall_kube_api_source = length(local.admin_sources) > 0 ? local.admin_sources : null
  firewall_ssh_source      = length(local.admin_sources) > 0 ? local.admin_sources : null
  extra_firewall_ids       = var.vpn.enabled ? [tonumber(hcloud_firewall.vpn_box["nodes"].id)] : []

  enable_delete_protection = {
    floating_ip   = false
    load_balancer = var.delete_protection
    # Only for volumes kube-hetzner makes, of which there are none; the CSI driver protects nothing.
    volume = false
  }

  control_plane_nodepools = [{
    name              = "control-plane"
    server_type       = var.control_plane.server_type
    location          = var.location
    labels            = []
    taints            = []
    count             = var.control_plane.count
    delete_protection = var.delete_protection
  }]

  agent_nodepools = local.agent_nodepools

  # Without it the autoscaler never starts a pool's minimum by itself.
  cluster_autoscaler_extra_args = ["--enforce-node-group-min-size=true"]

  autoscaler_nodepools = local.autoscaler_nodepools

  # The pinned CRDs first, forced (D-0244), then everything else at once (D-0159).
  user_kustomizations = {
    "1" = {
      source_folder        = "${path.module}/kustomize"
      kustomize_parameters = { documents = module.helmcharts.crds }
      apply_options        = ["--server-side", "--force-conflicts"]
    }
    "2" = {
      source_folder        = "${path.module}/kustomize"
      kustomize_parameters = { documents = module.helmcharts.manifest }
      apply_options        = ["--server-side"]
    }
  }

  create_kubeconfig    = false
  create_kustomization = false
}
