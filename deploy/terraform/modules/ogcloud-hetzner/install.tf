# What the cluster installs by itself (D-0156, D-0159): platform-deps.yaml's charts with their hetzner target, and
# OgCloud from its registry with the values below.

locals {
  # The node label and taint of the game and Bedrock pools (D-0047, D-0283), shared by kube-hetzner's pools and the chart.
  pool_label = "ogcloud.io/pool"

  # Keeps the cloud controller from adding a node to the load balancers.
  no_load_balancer_label = "node.kubernetes.io/exclude-from-external-load-balancers"

  ogcloud_values = {
    publicOrigin         = "https://${var.hostnames.public}"
    image                = { registry = var.ogcloud.registry }
    allowedImagePrefixes = ["${var.ogcloud.registry}/"]
    minecraft            = { eulaAccepted = var.minecraft_eula_accepted }
    platformNodes        = var.system_pool.count
    controller = {
      pods = { gamePool = { nodeLabel = local.pool_label, nodeLabelValue = "game", taintKey = local.pool_label, taintValue = "game" } }
      # A full game pool needs a new node first (D-0302).
      lifecycle = { timeouts = { preparing = "10m" } }
    }
    valkey     = { sentinel = true }
    infisical  = { replicas = 2 }
    monitoring = { enabled = true }
    # The VPN's internal Gateway comes in a values file of its own below: a conditional between objects of different
    # shapes would turn every value into a string.
    admin = { gateway = { enabled = false } }
    s3 = {
      inCluster = false
      endpoint  = "https://${var.location}.your-objectstorage.com"
      region    = var.location
      bucket    = minio_s3_bucket.data.bucket
      pathStyle = false
    }
    # The kubernetes Service leads to the control planes' private addresses.
    networkPolicies = { apiServer = { cidrs = [var.network_cidr], ports = [443, 6443] } }
    loadbalancer = {
      service = {
        annotations = {
          "load-balancer.hetzner.cloud/name"               = local.load_balancers.minecraft.name
          "load-balancer.hetzner.cloud/use-private-ip"     = "true"
          "load-balancer.hetzner.cloud/uses-proxyprotocol" = "true"
          # Nodes without one of the pods fail this check and get nobody, so a pod that moved is noticed soon.
          "load-balancer.hetzner.cloud/health-check-interval" = "5s"
          "load-balancer.hetzner.cloud/health-check-timeout"  = "3s"
          "load-balancer.hetzner.cloud/health-check-retries"  = "2"
        }
        # PROXY headers are trusted by their sender's address, which the default policy would rewrite.
        externalTrafficPolicy = "Local"
      }
      # Only the Hetzner load balancer, in the network, may send PROXY headers (D-0118).
      trustedProxies = [var.network_cidr]
    }
    edge = { tls = { letsEncrypt = { enabled = true } } }
    backup = {
      enabled = true
      s3 = {
        endpoint = "https://${var.buckets.backup_location}.your-objectstorage.com"
        region   = var.buckets.backup_location
        bucket   = minio_s3_bucket.backup.bucket
      }
    }
  }

  # With the VPN, Infisical and Grafana sit on the internal Gateway behind the private admin load balancer (D-0045).
  admin_values = { admin = { gateway = { enabled = true, infisicalHost = var.hostnames.infisical, grafanaHost = var.hostnames.grafana } } }

  ogcloud_values_files = concat(
    [yamlencode(local.ogcloud_values)],
    var.vpn.enabled ? [yamlencode(local.admin_values)] : [],
    [for values in local.bedrock_values : yamlencode(values)],
  )

  # Values only this module knows, layered on platform-deps.yaml's (k3s-helmcharts' chart_values).
  chart_values = {
    traefik = yamlencode(merge(
      # Traefik takes client addresses from the PROXY headers of the Hetzner load balancer only (T-0610).
      { ports = { for entrypoint in ["web", "websecure"] : entrypoint => { proxyProtocol = { trustedIPs = [var.network_cidr] } } } },
      # Without the VPN nothing reaches the admin entrypoint but a port-forward (D-0045).
      var.vpn.enabled ? {} : { service = { additionalServices = { admin = { spec = { type = "ClusterIP" } } } } },
    ))
  }

  seed = {
    INFISICAL_ADMIN_EMAIL    = var.seed.infisical_admin_email
    INFISICAL_ADMIN_PASSWORD = var.seed.infisical_admin_password
    CLOUDFLARE_API_TOKEN     = var.seed.cloudflare_api_token
    S3_ACCESS_KEY            = var.seed.s3_access_key
    S3_SECRET_KEY            = var.seed.s3_secret_key
    BACKUP_S3_ACCESS_KEY     = var.seed.backup_s3_access_key
    BACKUP_S3_SECRET_KEY     = var.seed.backup_s3_secret_key
  }
}

module "helmcharts" {
  source = "../k3s-helmcharts"

  target         = "hetzner"
  monitoring     = true
  ogcloud_chart  = { chart = var.ogcloud.chart, version = var.ogcloud.version }
  ogcloud_values = concat(local.ogcloud_values_files, var.values)
  seed           = local.seed
  chart_values   = local.chart_values
}
