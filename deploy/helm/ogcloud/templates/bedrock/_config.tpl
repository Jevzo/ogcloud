{{/*
One Geyser's config (D-0286): (dict "root" $ "index" int). Each pod tells its players the UDP port of its own Service.
Geyser keeps its defaults for what is not named here.
*/}}
{{- define "ogcloud.geyserConfig" -}}
{{- $bedrock := .root.Values.bedrock }}
{{- $port := include "ogcloud.geyserNodePort" . }}
{{- $addresses := list }}
{{- range required "bedrock.advertiseAddresses is required with Bedrock on" $bedrock.advertiseAddresses }}
{{- $addresses = append $addresses (printf "%s:%s" (contains ":" . | ternary (printf "[%s]" .) .) $port) }}
{{- end -}}
bedrock:
  port: 19132
  webrtc-port: 19133
  transport: nethernet
  signaling:
    mode: builtin
    advertise-addresses: {{ toJson $addresses }}
    stun-discovery: false
java:
  # The short name: Floodgate adds a player's login to the host in the handshake, which holds 255 characters.
  address: ogcloud-loadbalancer-internal
  port: 25566
  auth-type: floodgate
motd:
  secondary-motd: {{ $bedrock.serverName | quote }}
  passthrough-motd: true
  passthrough-player-counts: true
gameplay:
  server-name: {{ $bedrock.serverName | quote }}
notify-on-new-bedrock-update: false
advanced:
  floodgate-key-file: /var/run/secrets/ogcloud/geyser/key.pem
  java:
    use-haproxy-protocol: true
  bedrock:
    # Only the load balancer reaches the join port (network policy); it names the player's address.
    signaling-trusted-proxies: [10.0.0.0/8, 100.64.0.0/10, 172.16.0.0/12, 192.168.0.0/16, "fc00::/7"]
    prefer-signaling-proxy-address: true
    # Off only on private test clusters, whose bots have no Xbox accounts (D-0162).
    validate-bedrock-login: {{ .root.Values.minecraft.proxyOnlineMode }}
enable-metrics: false
config-version: 12
{{- end -}}

{{/* The UDP node port of one Geyser: (dict "root" $ "index" int). */}}
{{- define "ogcloud.geyserNodePort" -}}
{{- add (int .root.Values.bedrock.nodePort) .index -}}
{{- end -}}

{{/* Every Geyser's join endpoint, for the load balancer. */}}
{{- define "ogcloud.geysers" -}}
{{- $geysers := list }}
{{- range $index := until (int .Values.bedrock.replicas) }}
{{- $geysers = append $geysers (printf "ogcloud-geyser-%d.ogcloud-geyser:19132" $index) }}
{{- end }}
{{- join "," $geysers }}
{{- end -}}

{{/* A build a network names in place of the pinned one (D-0284), or nothing: (dict "name" "geyser" "build" dict). */}}
{{- define "ogcloud.bedrockBuild" -}}
{{- if and .build.url .build.sha256 }}true
{{- else if or .build.url .build.sha256 }}
{{- fail (printf "bedrock.%s needs both url and sha256" .name) }}
{{- end }}
{{- end -}}
