# Offline plans and applies with mocked providers. kube-hetzner and the HelmChart renderer are replaced by their
# outputs; what this module decides for them shows in its access and values outputs, which these runs check.

mock_provider "hcloud" {
  mock_resource "hcloud_network" {
    defaults = { id = "100" }
  }
  mock_resource "hcloud_network_subnet" {
    defaults = { id = "100-10.80.210.0/24" }
  }
  mock_resource "hcloud_load_balancer" {
    defaults = { id = "300", ipv4 = "203.0.113.20", ipv6 = "2001:db8::20" }
  }
  mock_resource "hcloud_primary_ip" {
    defaults = { id = "400", ip_address = "203.0.113.5" }
  }
  mock_resource "hcloud_firewall" {
    defaults = { id = "500" }
  }
  mock_resource "hcloud_server" {
    defaults = { id = "600" }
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
  target  = module.kube_hetzner
  outputs = { kubeconfig = "kubeconfig", ssh_key_id = "200" }
}

override_module {
  target  = module.helmcharts
  outputs = { crds = "crds", manifest = "manifest", documents = {} }
}

variables {
  hcloud_token            = "token"
  ssh                     = { public_key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample test" }
  game_pool               = { max = 10 }
  vpn                     = { enabled = true, ssh_source_ips = ["198.51.100.7/32"] }
  admin_allowlist         = ["198.51.100.0/24"]
  minecraft_eula_accepted = true
  cloudflare_zone_id      = "zone"
  ogcloud                 = { version = "2.0.0-alpha.5" }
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

run "admits_the_admins_and_the_box_before_lockdown" {
  command = apply

  assert {
    condition     = output.access.firewall_sources == tolist(["198.51.100.0/24", "203.0.113.5/32"])
    error_message = "before lockdown the node firewalls admit the admin allowlist and the box (D-0045)"
  }

  assert {
    condition     = output.access.kube_api == "private control-plane load balancer"
    error_message = "with the VPN the kube API is not behind the private load balancer"
  }

  assert {
    condition     = output.vpn.tunnel_address == "10.81.0.1" && output.vpn.endpoint == "203.0.113.5:51820"
    error_message = "the box's tunnel address or Endpoint is off"
  }
}

# kube-hetzner cannot take the box's address, unknown before the first apply, so it has firewalls of its own.
run "admits_the_box_to_every_node" {
  command = apply

  assert {
    condition = alltrue([for firewall in hcloud_firewall.vpn_box : toset([
      for rule in firewall.rule : "${rule.direction} ${rule.protocol} ${rule.port} ${join(",", rule.source_ips)}"
    ]) == toset(["in tcp 22 203.0.113.5/32", "in tcp 6443 203.0.113.5/32"])])
    error_message = "the box's firewalls admit anyone else, or anything but SSH and the kube API"
  }

  assert {
    condition     = one(hcloud_firewall.vpn_box["game"].apply_to).label_selector == "hcloud/node-group=${var.cluster_name}-game"
    error_message = "the game nodes the autoscaler adds do not admit the box"
  }
}

run "admits_only_the_box_and_break_glass_after_lockdown" {
  command = apply

  variables {
    vpn                   = { enabled = true, lockdown = true, ssh_source_ips = ["198.51.100.7/32"] }
    admin_allowlist       = []
    break_glass_allowlist = ["192.0.2.9/32"]
  }

  assert {
    condition     = output.access.firewall_sources == tolist(["192.0.2.9/32", "203.0.113.5/32"])
    error_message = "after lockdown only the box and the break-glass list reach SSH and the kube API (D-0045)"
  }
}

run "keeps_the_admins_list_and_nothing_private_without_the_vpn" {
  command = apply

  variables {
    vpn = { enabled = false }
  }

  assert {
    condition     = output.access.firewall_sources == tolist(["198.51.100.0/24"]) && output.access.kube_api == "first control plane, behind the node firewall"
    error_message = "without the VPN the kube API is the first control plane behind the admin allowlist"
  }

  assert {
    condition     = keys(output.access.load_balancers) == ["https", "minecraft"] && output.vpn == null
    error_message = "without the VPN there is neither an admin load balancer nor a box"
  }

  assert {
    condition     = keys(cloudflare_dns_record.edge) == ["https-a", "https-aaaa", "minecraft-a", "minecraft-aaaa"]
    error_message = "without the VPN no internal name is published"
  }

  assert {
    condition     = yamldecode(output.values.charts.traefik).service.additionalServices.admin.spec.type == "ClusterIP"
    error_message = "without the VPN Traefik's admin entrypoint is still a load balancer"
  }

  assert {
    condition     = length(output.values.ogcloud) == 1 && yamldecode(output.values.ogcloud[0]).admin.gateway == { enabled = false }
    error_message = "without the VPN the internal Gateway is still rendered"
  }
}

run "puts_the_edge_in_its_subnet_with_only_the_public_entries_public" {
  command = apply

  assert {
    condition = { for name, lb in hcloud_load_balancer_network.edge : name => [lb.ip, lb.enable_public_interface] } == {
      https     = ["10.80.210.10", true]
      minecraft = ["10.80.210.11", true]
      admin     = ["10.80.210.12", false]
    }
    error_message = "the load balancers are not at their addresses, or the admin one has a public interface"
  }

  assert {
    condition     = toset([for lb in hcloud_load_balancer.edge : lb.name]) == toset(["ogcloud-https", "ogcloud-minecraft", "ogcloud-admin"])
    error_message = "the load balancers' names are not the ones the Service annotations adopt"
  }
}

run "points_the_names_at_the_edge_and_the_tunnel" {
  command = apply

  assert {
    condition = { for key, record in cloudflare_dns_record.edge : key => [record.name, record.type, record.content, record.proxied] } == {
      "https-a"        = ["cloud.example.test", "A", "203.0.113.20", false]
      "https-aaaa"     = ["cloud.example.test", "AAAA", "2001:db8::20", false]
      "minecraft-a"    = ["play.example.test", "A", "203.0.113.20", false]
      "minecraft-aaaa" = ["play.example.test", "AAAA", "2001:db8::20", false]
      infisical        = ["infisical.internal.example.test", "A", "10.81.0.1", false]
      grafana          = ["grafana.internal.example.test", "A", "10.81.0.1", false]
    }
    error_message = "the records do not name the edge's addresses and the tunnel, unproxied"
  }
}

run "gives_ogcloud_its_hetzner_values" {
  command = apply

  assert {
    condition = yamldecode(output.values.ogcloud[0]).s3 == {
      inCluster = false, endpoint = "https://nbg1.your-objectstorage.com", region = "nbg1", bucket = "ogcloud-data", pathStyle = false
    }
    error_message = "OgCloud does not use the data bucket beside the cluster"
  }

  assert {
    condition     = yamldecode(output.values.ogcloud[0]).backup.s3 == { endpoint = "https://hel1.your-objectstorage.com", region = "hel1", bucket = "ogcloud-backups" }
    error_message = "the backups do not go to the bucket in the other location (D-0166, D-0252)"
  }

  assert {
    condition     = yamldecode(output.values.ogcloud[0]).controller.pods.gamePool == { nodeLabel = "ogcloud.io/pool", nodeLabelValue = "game", taintKey = "ogcloud.io/pool", taintValue = "game" }
    error_message = "the game pods would not land on the tainted game pool (D-0047)"
  }

  assert {
    condition     = yamldecode(output.values.ogcloud[0]).loadbalancer.trustedProxies == ["10.80.0.0/16"] && yamldecode(output.values.ogcloud[0]).loadbalancer.service.annotations["load-balancer.hetzner.cloud/name"] == "ogcloud-minecraft"
    error_message = "the Minecraft load balancer is not adopted, or PROXY headers are trusted from elsewhere (D-0118)"
  }

  assert {
    condition     = yamldecode(output.values.ogcloud[0]).publicOrigin == "https://cloud.example.test" && yamldecode(output.values.ogcloud[0]).minecraft.eulaAccepted
    error_message = "the public origin or the EULA is off"
  }

  assert {
    condition     = yamldecode(output.values.ogcloud[1]).admin.gateway == { enabled = true, infisicalHost = "infisical.internal.example.test", grafanaHost = "grafana.internal.example.test" }
    error_message = "with the VPN the internal Gateway does not serve the admin names"
  }
}

# The chart's ci/hetzner.yaml is this module's output for these inputs, so the chart's render tests and kubeconform
# check what a Hetzner install really gets.
run "renders_the_charts_hetzner_values" {
  command = apply

  variables {
    buckets = { data = "ogcloud-data", backup = "ogcloud-backups" }
    hostnames = {
      public    = "cloud.example.com"
      minecraft = "play.example.com"
      infisical = "infisical.internal.example.com"
      grafana   = "grafana.internal.example.com"
    }
  }

  assert {
    condition     = yamldecode(output.values.ogcloud[0]) == merge(yamldecode(file("../../../helm/ogcloud/ci/hetzner.yaml")), { admin = { gateway = { enabled = false } } })
    error_message = "the module's OgCloud values differ from the chart's ci/hetzner.yaml"
  }

  assert {
    condition     = yamldecode(output.values.ogcloud[1]) == { admin = yamldecode(file("../../../helm/ogcloud/ci/hetzner.yaml")).admin }
    error_message = "the module's internal Gateway differs from the chart's ci/hetzner.yaml"
  }
}

# Hetzner's smallest load balancer takes 25 targets; once full, a new system node gets no players and no visitors.
run "keeps_game_nodes_out_of_the_load_balancers" {
  command = plan

  assert {
    condition     = local.autoscaler_nodepools[0].labels == { "ogcloud.io/pool" = "game", "node.kubernetes.io/exclude-from-external-load-balancers" = "true" }
    error_message = "every game node would take a target of each load balancer"
  }
}

run "has_no_bedrock_node_unless_asked" {
  command = apply

  assert {
    condition     = output.bedrock == null && length(hcloud_primary_ip.bedrock) == 0 && length(hcloud_firewall.bedrock) == 0 && local.agent_nodepools[*].name == ["system"]
    error_message = "Bedrock is off, but its node costs money (D-0283)"
  }
}

run "gives_bedrock_a_node_of_its_own_that_players_reach" {
  command = apply

  variables {
    bedrock = { enabled = true }
  }

  # kube-hetzner numbers the pools' subnets by position, so turning Bedrock on may only add one at the end.
  assert {
    condition     = local.agent_nodepools[*].name == ["system", "bedrock"]
    error_message = "the system nodes would move to another subnet, or Bedrock gets no node"
  }

  assert {
    condition     = local.agent_nodepools[1].primary_ipv4_id == 400 && local.agent_nodepools[1].extra_firewall_ids == [500] && local.agent_nodepools[1].count == 1
    error_message = "the node has neither its own address nor its firewall"
  }

  assert {
    condition     = local.agent_nodepools[1].labels[0] == "ogcloud.io/pool=bedrock" && local.agent_nodepools[1].taints == ["ogcloud.io/pool=bedrock:NoSchedule"]
    error_message = "other pods could run on the node whose address players see"
  }

  assert {
    condition     = contains(local.agent_nodepools[1].labels, "node.kubernetes.io/exclude-from-external-load-balancers=true")
    error_message = "the load balancers send Java players and the dashboard through the node whose address players see (D-0283)"
  }

  assert {
    condition     = [for rule in hcloud_firewall.bedrock[0].rule : "${rule.direction} ${rule.protocol} ${rule.port}"] == ["in udp 30130"]
    error_message = "the firewall opens anything but Geyser's UDP port"
  }

  assert {
    condition = yamldecode(output.values.ogcloud[2]) == {
      bedrock = {
        enabled            = true
        hostname           = "play.example.test"
        advertiseAddresses = ["203.0.113.5"]
        nodePort           = 30130
        nodePool           = { nodeLabel = "ogcloud.io/pool", nodeLabelValue = "bedrock", taintKey = "ogcloud.io/pool", taintValue = "bedrock" }
      }
    }
    error_message = "Geyser does not run on that node, or names another address or port"
  }
}

run "trusts_proxy_headers_from_the_network_only" {
  command = apply

  assert {
    condition = yamldecode(output.values.charts.traefik) == {
      ports = {
        web       = { proxyProtocol = { trustedIPs = ["10.80.0.0/16"] } }
        websecure = { proxyProtocol = { trustedIPs = ["10.80.0.0/16"] } }
      }
    }
    error_message = "Traefik does not take client addresses from the load balancer's PROXY headers alone (T-0610)"
  }
}

# The live cluster's k3s moves only with its own pin, but never away from the minor the tests run (D-0302).
run "runs_the_kubernetes_minor_the_tests_run" {
  command = plan

  assert {
    condition = regex("^v\\d+\\.\\d+", local.k3s_version) == one(regex(
      "(?m)^k3s=rancher/k3s:(v\\d+\\.\\d+)", file("${path.module}/../../../../testing/images.properties"),
    ))
    error_message = "local.k3s_version and the k3s in testing/images.properties are on different Kubernetes minors: raise both"
  }

  assert {
    condition = regex("^v\\d+\\.\\d+", local.k3s_version) == one(regex(
      "cluster_autoscaler_version += \"(v\\d+\\.\\d+)", file("${path.module}/cluster.tf"),
    ))
    error_message = "the cluster autoscaler is made for another Kubernetes minor than local.k3s_version: raise both"
  }
}

run "refuses_an_allowlist_open_to_the_world" {
  command = plan

  variables {
    admin_allowlist = ["0.0.0.0/0"]
  }

  expect_failures = [var.admin_allowlist]
}

run "refuses_no_allowlist_before_lockdown" {
  command = plan

  variables {
    admin_allowlist = []
  }

  expect_failures = [var.admin_allowlist]
}

run "refuses_lockdown_without_the_vpn" {
  command = plan

  variables {
    vpn = { enabled = false, lockdown = true }
  }

  expect_failures = [var.vpn]
}

run "refuses_a_vpn_nobody_may_ssh_into" {
  command = plan

  variables {
    vpn = { enabled = true }
  }

  expect_failures = [var.vpn]
}

run "refuses_the_vpn_without_internal_names" {
  command = plan

  variables {
    hostnames = { public = "cloud.example.test", minecraft = "play.example.test" }
  }

  expect_failures = [var.hostnames]
}

run "refuses_a_network_without_its_eula" {
  command = plan

  variables {
    minecraft_eula_accepted = false
  }

  expect_failures = [var.minecraft_eula_accepted]
}

run "refuses_backups_beside_the_data" {
  command = plan

  variables {
    buckets = { data = "ogcloud-data", backup = "ogcloud-backups", backup_location = "nbg1" }
  }

  expect_failures = [var.buckets]
}

run "refuses_a_geyser_whose_port_the_firewall_keeps_shut" {
  command = plan

  variables {
    bedrock = { enabled = true }
    values  = ["bedrock: {replicas: 2}"]
  }

  expect_failures = [var.values]
}

run "refuses_an_even_control_plane" {
  command = plan

  variables {
    control_plane = { count = 2 }
  }

  expect_failures = [var.control_plane]
}

run "refuses_a_game_pool_whose_minimum_passes_its_maximum" {
  command = plan

  variables {
    game_pool = { min = 5, max = 2 }
  }

  expect_failures = [var.game_pool]
}

run "refuses_a_network_that_is_not_a_16" {
  command = plan

  variables {
    network_cidr = "10.80.0.0/20"
  }

  expect_failures = [var.network_cidr]
}
