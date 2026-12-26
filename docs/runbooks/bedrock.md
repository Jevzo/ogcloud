# Bedrock players

With `bedrock.enabled`, Bedrock players join the same network as Java players (D-0283 to D-0286). It is off by default.

## How a player gets in

1. The client sends its join to the Minecraft hostname, TCP port 19132: one HTTP request, over HTTPS first and over
   plain HTTP when that fails. OgCloud's load balancer passes it to a Geyser.
2. Geyser's answer names a UDP address: its node's own public address and node port. The game runs there, past every
   load balancer.
3. Geyser logs in to a proxy as a Java client, through a port of the load balancer that only Geyser reaches. Floodgate on
   the proxy checks who the player is.

Names start with a dot (`.Steve`), so they never clash with Java names. Floodgate keeps only a gamertag's first 15
characters, so two longer ones can share a name; look such players up by UUID. Ranks, moves, kicks and maintenance work as for
Java players.

**Not supported:** clients older than 26.60, consoles (they cannot add a server by its address), and linking a Bedrock
player to a Java account.

## Turning it on

- **Hetzner:** `bedrock = { enabled = true }` for `modules/ogcloud-hetzner` (`bedrock = true` in `envs/prod`). It adds a
  small node with an address and a firewall of its own, and sets the values below. Players reach it over IPv4 only.
- **Elsewhere:** set these chart values, and let UDP `bedrock.nodePort` (30130, one more per further replica) and TCP 19132
  through to the nodes:

  ```yaml
  bedrock:
    enabled: true
    hostname: play.example.com # the Minecraft address; it gets a certificate
    advertiseAddresses: [203.0.113.7] # public addresses of the nodes Geyser may run on
  ```

Without `hostname`, players join over plain HTTP and confirm the server's key once.

**Turning Bedrock on or off replaces every proxy** through a rollout, since their runtime bundle changes, and the load
balancer for its new ports. Both keep the players they have: an old proxy until its last player left, an old load balancer
for at most an hour (`loadbalancer.drainSeconds`). Pick a quiet hour.

A first install with Bedrock on, or a restore onto an empty bucket, starts its proxies only after Floodgate was downloaded
from GeyserMC. While that fails, Java players cannot join either.

Players see the UDP address. Keep Geyser on a node of its own (`bedrock.nodePool`), away from the databases.

## How many players

One Geyser at the default 2 GiB limit held 95 players standing in one spot, the worst case, with 1.4 to 1.75 GiB and
about 1.4 cores (measured on k3d on a laptop, not on Hetzner). At 1 GiB it held 78, and ran out of heap near 90 in
one of two runs. Out of heap, it exits and restarts, and its players rejoin.

For more players, raise `bedrock.resources.limits.memory`, or `bedrock.replicas`: joins spread over the replicas, and nobody
else notices. On Hetzner there is one Geyser on one node, whose firewall opens one port: raise `bedrock.server_type` (2 vCPUs
and 4 GB by default) and the resources instead.

## What reaches GeyserMC

Geyser sends each Bedrock player's signed Xbox login and skin data to `api.geysermc.org`, which returns a skin Java players
can see. Name this in your network's privacy notice. It gives skins only: who a player is comes from the Xbox login, never
from GeyserMC.

## When Bedrock updates

Bedrock clients update themselves, and a Geyser that does not know the new version refuses them. OgCloud's releases bring new
builds. To run one sooner, name it with its SHA-256, from <https://geysermc.org/download>:

```yaml
bedrock:
  geyser:
    url: https://download.geysermc.org/v2/projects/geyser/versions/<version>/builds/<build>/downloads/standalone
    sha256: <sha256>
  floodgate:
    url: https://download.geysermc.org/v2/projects/floodgate/versions/<version>/builds/<build>/downloads/velocity
    sha256: <sha256>
```

A new Geyser restarts only Geyser: Bedrock players rejoin, Java players notice nothing. A new Floodgate replaces the proxies.
Remove the override once a release brings a newer build, or it stays on yours.

## Rotating the keys

Both live in Infisical's `ogcloud` project.

- **`FLOODGATE_KEY`:** whoever holds it can log in as any Bedrock player. Replace it with 16 random bytes in base64
  (`openssl rand -base64 16`). Geyser restarts by itself. Proxies read the key only when they start, so roll out the Velocity
  runtime (Network, Runtimes, "Roll out"). Bedrock players cannot join between the two.
- **`GEYSER_IDENTITY`:** the key players confirm when they join over plain HTTP. Replace it with a new P-384 key
  (`openssl ecparam -name secp384r1 -genkey -noout`). Geyser restarts by itself, and those players confirm it once more.

## When players cannot join

| What they see | Likely cause |
| --- | --- |
| The server is in the list, but the join fails | UDP does not get through: check the firewall for `bedrock.nodePort`, and that `bedrock.advertiseAddresses` names the node Geyser runs on |
| The server is not in the list | TCP 19132 is closed, or no Geyser is ready (`kubectl -n ogcloud get pods -l app.kubernetes.io/component=geyser`) |
| "Outdated server" or "outdated client" | The client's version and Geyser's do not match: see above |
| A key to confirm on every new device | Joins go over plain HTTP: `kubectl -n ogcloud describe certificate ogcloud-bedrock` says why there is no certificate |
| Java players cannot join either, and no proxy starts | Floodgate's download failed: the controller logs "Runtime bundle of velocity-… is not updated" with the reason. Turn Bedrock off, or fix the `bedrock.floodgate` override |
| "Already logged in" after a crash | The network drops a client that vanished after about 25 seconds |
| The join takes several seconds | Clients also try port 443 of the hostname. A firewall that drops it instead of refusing it makes them wait |

The load balancer counts requests no Geyser answered in `ogcloud_lb_connections_total`, outcome `bedrock_no_geyser`.
