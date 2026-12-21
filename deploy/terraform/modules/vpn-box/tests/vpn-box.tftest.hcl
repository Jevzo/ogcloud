mock_provider "hcloud" {
  mock_resource "hcloud_primary_ip" {
    defaults = { id = "11", ip_address = "203.0.113.5" }
  }
  mock_resource "hcloud_firewall" {
    defaults = { id = "12" }
  }
  mock_resource "hcloud_network_subnet" {
    defaults = { id = "13-10.80.210.0/24" }
  }
  mock_resource "hcloud_server" {
    defaults = { id = "14" }
  }
}

variables {
  name               = "ogcloud-vpn"
  location           = "nbg1"
  ssh_key_ids        = ["21"]
  admin_source_ips   = ["198.51.100.7/32"]
  network            = { id = "31", zone = "eu-central", subnet = "10.80.210.0/24" }
  client_allowed_ips = ["10.81.0.0/24", "10.80.0.0/16"]
  proxy_hosts        = { "grafana.internal.example.test" = "10.80.255.10:443" }
}

run "keeps_its_address_apart_from_the_box" {
  command = apply

  assert {
    condition     = hcloud_primary_ip.box.auto_delete == false && one(hcloud_server.box.public_net).ipv4 == hcloud_primary_ip.box.id
    error_message = "the box's address would go with the box, breaking every allowlist and Endpoint (D-0045)"
  }

  assert {
    condition     = !one(hcloud_server.box.public_net).ipv6_enabled
    error_message = "peers dial IPv4 only, so the box needs no IPv6"
  }

  assert {
    condition     = output.ipv4 == "203.0.113.5" && output.endpoint == "203.0.113.5:51820"
    error_message = "the box's address and Endpoint are not its primary IP's"
  }

  assert {
    condition     = hcloud_server_network.box.ip == "10.80.210.2" && output.private_ip == "10.80.210.2"
    error_message = "the box is not at its subnet's first host after the gateway"
  }

  assert {
    condition     = output.tunnel_address == "10.81.0.1"
    error_message = "the box is not the tunnel's first address"
  }
}

run "opens_wireguard_to_all_and_ssh_to_the_admins" {
  command = apply

  assert {
    condition = [for rule in hcloud_firewall.box.rule : [rule.direction, rule.protocol, rule.port, rule.source_ips]] == [
      ["in", "udp", "51820", toset(["0.0.0.0/0", "::/0"])],
      ["in", "tcp", "22", toset(["198.51.100.7/32"])],
    ]
    error_message = "the firewall is not WireGuard for everyone and SSH for the admin sources, with no egress rules"
  }
}

run "boots_from_the_rendered_cloud_init" {
  command = apply

  assert {
    condition     = startswith(hcloud_server.box.user_data, "#cloud-config\n")
    error_message = "cloud-init ignores user data that does not start with #cloud-config"
  }

  assert {
    condition     = strcontains(hcloud_server.box.user_data, "listen 10.81.0.1:443;")
    error_message = "the SNI proxy does not listen on the tunnel address alone"
  }

  assert {
    condition     = strcontains(hcloud_server.box.user_data, "grafana.internal.example.test 10.80.255.10:443;")
    error_message = "the proxied names are not in nginx's map"
  }

  assert {
    condition     = strcontains(hcloud_server.box.user_data, "define ogcloud_vpn_people = { 10.81.0.0/25 }") && strcontains(hcloud_server.box.user_data, "define ogcloud_vpn_ci = { 10.81.0.128/25 }")
    error_message = "people and CI do not split the tunnel in halves"
  }

  assert {
    condition     = strcontains(hcloud_server.box.user_data, "define ogcloud_vpn_ci_destinations = { 127.0.0.1/32 }")
    error_message = "CI peers reach something although nothing was named for them"
  }

  assert {
    condition     = strcontains(hcloud_server.box.user_data, "      10.81.0.0/24, 10.80.0.0/16\n")
    error_message = "the split tunnel's addresses are not in the editable file"
  }

  assert {
    condition     = strcontains(hcloud_server.box.user_data, "Unattended-Upgrade::Automatic-Reboot-Time \"03:30\";")
    error_message = "unattended upgrades may not reboot the box in its window"
  }

  assert {
    condition     = strcontains(hcloud_server.box.user_data, "      LAST_PERSON=126\n")
    error_message = "the peer helper is not installed from its script"
  }
}

run "refuses_ssh_from_the_whole_internet" {
  command = plan

  variables {
    admin_source_ips = ["0.0.0.0/0"]
  }

  expect_failures = [var.admin_source_ips]
}

run "refuses_a_box_nobody_may_ssh_into" {
  command = plan

  variables {
    admin_source_ips = []
  }

  expect_failures = [var.admin_source_ips]
}

run "refuses_a_tunnel_the_peer_helper_cannot_split" {
  command = plan

  variables {
    tunnel_cidr = "10.81.0.0/16"
  }

  expect_failures = [var.tunnel_cidr]
}
