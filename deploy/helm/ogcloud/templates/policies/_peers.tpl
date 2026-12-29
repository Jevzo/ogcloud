{{/*
Building blocks of the NetworkPolicies (D-0154). Peers are list items for `from` or `to`; rules are list items for
`ingress` or `egress`.
*/}}

{{/* Pods of one of our components in the release namespace: (dict "root" $ "component" "api"). */}}
{{- define "ogcloud.np.component" -}}
- podSelector:
    matchLabels:
      {{- include "ogcloud.selector" . | nindent 6 }}
{{- end -}}

{{/* Every pod of a namespace, by name. */}}
{{- define "ogcloud.np.namespace" -}}
- namespaceSelector:
    matchLabels:
      kubernetes.io/metadata.name: {{ . }}
{{- end -}}

{{/* Addresses outside the cluster and private networks: Mojang's session servers, Modrinth, a public S3 (D-0154,
D-0254). */}}
{{- define "ogcloud.np.public" -}}
- ipBlock:
    cidr: 0.0.0.0/0
    except: [10.0.0.0/8, 100.64.0.0/10, 127.0.0.0/8, 169.254.0.0/16, 172.16.0.0/12, 192.168.0.0/16]
- ipBlock:
    cidr: ::/0
    except: ["::1/128", "fc00::/7", "fe80::/10"]
{{- end -}}

{{/* Game pods' public :443, for Mojang's session servers and services (D-0154, D-0240); off for offline development. */}}
{{- define "ogcloud.np.mojang" -}}
{{- if .Values.networkPolicies.mojang }}
- to:
    {{- include "ogcloud.np.public" . | nindent 4 }}
  ports:
    - {protocol: TCP, port: 443}
{{- end }}
{{- end -}}

{{- define "ogcloud.np.cidrs" -}}
{{- range . }}
- ipBlock:
    cidr: {{ . | quote }}
{{- end }}
{{- end -}}

{{- define "ogcloud.np.coreDns" -}}
- namespaceSelector:
    matchLabels:
      kubernetes.io/metadata.name: kube-system
  podSelector:
    matchLabels:
      k8s-app: kube-dns
{{- end -}}

{{/* Egress to CoreDNS, which every pod needs. */}}
{{- define "ogcloud.np.dns" -}}
- to:
    {{- include "ogcloud.np.coreDns" . | nindent 4 }}
  ports:
    - {protocol: UDP, port: 53}
    - {protocol: TCP, port: 53}
{{- end -}}

{{- define "ogcloud.np.apiServer" -}}
{{- $api := .Values.networkPolicies.apiServer }}
- to:
    {{- include "ogcloud.np.cidrs" $api.cidrs | nindent 4 }}
  ports:
    {{- range $api.ports }}
    - {protocol: TCP, port: {{ . }}}
    {{- end }}
{{- end -}}

{{/* Egress to the S3 API: SeaweedFS in the cluster, or an external endpoint at the addresses named for it, else at
any public address, since a public S3 such as Hetzner Object Storage has none fixed (D-0254); on the endpoint's port. */}}
{{- define "ogcloud.np.s3" -}}
{{- if .Values.s3.inCluster }}
- to:
    - namespaceSelector:
        matchLabels:
          kubernetes.io/metadata.name: {{ .Release.Namespace }}
      podSelector:
        matchLabels:
          app.kubernetes.io/name: seaweedfs
  ports:
    - {protocol: TCP, port: 8333}
{{- else }}
{{- $endpoint := urlParse (include "ogcloud.s3Endpoint" . | trim) }}
{{- $port := regexFind ":[0-9]+$" $endpoint.host | trimPrefix ":" | default (eq $endpoint.scheme "http" | ternary "80" "443") }}
{{- include "ogcloud.np.external" (dict "root" . "cidrs" .Values.networkPolicies.externalS3Cidrs "port" $port) }}
{{- end }}
{{- end -}}

{{/* An external endpoint: its named addresses, or every public one: (dict "root" $ "cidrs" list "port" int). */}}
{{- define "ogcloud.np.external" -}}
- to:
    {{- if .cidrs }}
    {{- include "ogcloud.np.cidrs" .cidrs | nindent 4 }}
    {{- else }}
    {{- include "ogcloud.np.public" .root | nindent 4 }}
    {{- end }}
  ports:
    - {protocol: TCP, port: {{ .port }}}
{{- end -}}

{{/* Egress to the pods with one label: (dict "label" "name: value" "ports" list). */}}
{{- define "ogcloud.np.pods" -}}
- to:
    - podSelector:
        matchLabels:
          {{ .label }}
  ports:
    {{- range .ports }}
    - {protocol: TCP, port: {{ . }}}
    {{- end }}
{{- end -}}

{{/* What the Spring and Go services share: Valkey and Kafka. */}}
{{- define "ogcloud.np.platformDependencies" -}}
- to:
    {{- include "ogcloud.np.component" (dict "root" . "component" "valkey") | nindent 4 }}
  ports:
    - {protocol: TCP, port: 6379}
    - {protocol: TCP, port: 26379}
{{ include "ogcloud.np.pods" (dict "label" (printf "strimzi.io/cluster: %s" .Values.kafka.clusterName) "ports" (list 9093)) }}
{{- end -}}

{{- define "ogcloud.np.postgres" -}}
{{- include "ogcloud.np.pods" (dict "label" "cnpg.io/cluster: ogcloud-postgres" "ports" (list 5432)) }}
{{- end -}}

{{/* The services that send traces, with monitoring (D-0025). */}}
{{- define "ogcloud.np.tempo" -}}
{{- if .Values.monitoring.enabled }}
- to:
    {{- include "ogcloud.np.namespace" .Values.networkPolicies.namespaces.monitoring | nindent 4 }}
  ports:
    - {protocol: TCP, port: 4318}
{{- end }}
{{- end -}}

{{/* Prometheus scrapes a metrics port, with monitoring. */}}
{{- define "ogcloud.np.metrics" -}}
{{- if .root.Values.monitoring.enabled }}
- from:
    {{- include "ogcloud.np.namespace" .root.Values.networkPolicies.namespaces.monitoring | nindent 4 }}
  ports:
    - {protocol: TCP, port: {{ .port }}}
{{- end }}
{{- end -}}

{{/* A whole namespace of the platform's, up to its first ingress rule, which admits its own pods; the caller adds more
rules and the egress ones: (dict "root" $ "namespace" name). */}}
{{- define "ogcloud.np.closed" -}}
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata:
  name: ogcloud-platform
  namespace: {{ .namespace }}
  labels:
    {{- include "ogcloud.labels" .root | nindent 4 }}
spec:
  podSelector: {}
  policyTypes: [Ingress, Egress]
  ingress:
    - from:
        - podSelector: {}
{{- end -}}

{{- define "ogcloud.np.closedEgress" -}}
- to:
    - podSelector: {}
{{ include "ogcloud.np.dns" . }}
{{- include "ogcloud.np.apiServer" . }}
{{- end -}}

{{/* Ingress from every address to some ports: a list of them. */}}
{{- define "ogcloud.np.anyone" -}}
- ports:
    {{- range . }}
    - {protocol: TCP, port: {{ . }}}
    {{- end }}
{{- end -}}

{{/* Pods of the release, seen from another namespace, by one label: (dict "root" $ "label" "name: value"
["namespace" name, where not the release's]). */}}
{{- define "ogcloud.np.releasePods" -}}
- namespaceSelector:
    matchLabels:
      kubernetes.io/metadata.name: {{ .namespace | default .root.Release.Namespace }}
  podSelector:
    matchLabels:
      {{ .label }}
{{- end -}}

{{/* One of the edge namespace's Deployments: only Traefik reaches it; the caller adds the egress rules after DNS:
(dict "root" $ "component" "web"). */}}
{{- define "ogcloud.np.edge" -}}
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata:
  name: ogcloud-{{ .component }}
  namespace: {{ include "ogcloud.edgeNamespace" .root }}
  labels:
    {{- include "ogcloud.labels" .root | nindent 4 }}
spec:
  podSelector:
    matchLabels:
      {{- include "ogcloud.selector" . | nindent 6 }}
  policyTypes: [Ingress, Egress]
  ingress:
    - from:
        {{- include "ogcloud.np.namespace" .root.Values.networkPolicies.namespaces.traefik | nindent 8 }}
      ports:
        - {protocol: TCP, port: 8080}
  egress:
    {{- include "ogcloud.np.dns" .root | nindent 4 }}
{{- end -}}

{{/* Egress from game pods to the gateway in the release namespace. */}}
{{- define "ogcloud.np.gateway" -}}
- to:
    - namespaceSelector:
        matchLabels:
          kubernetes.io/metadata.name: {{ .Release.Namespace }}
      podSelector:
        matchLabels:
          {{- include "ogcloud.selector" (dict "root" . "component" "gateway") | nindent 10 }}
  ports:
    - {protocol: TCP, port: 9443}
{{- end -}}

{{/* Egress to the backup target (D-0166) at the addresses named for it, else at any public one (D-0254); nothing
while backups are off. */}}
{{- define "ogcloud.np.backupTarget" -}}
{{- if .Values.backup.enabled }}
{{- include "ogcloud.np.external" (dict "root" . "cidrs" .Values.backup.s3.cidrs "port" .Values.backup.s3.port) }}
{{- end }}
{{- end -}}
