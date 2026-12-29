{{/*
Every secret OgCloud keeps in Infisical (D-0044), defined once: bootstrap generates them (D-0114) and the
Secrets Operator copies them into the Secrets each workload mounts. Keys are unique across folders, so one
recursive source per project serves every target. The forwarding tokens have a project of their own (D-0152).
*/}}
{{- define "ogcloud.generatedSecrets" -}}
- {path: /, name: API_SETUP_TOKEN, generate: base64url, bytes: 32}
- {path: /, name: API_PSEUDONYM_KEY, generate: base64, bytes: 32}
{{- range .Values.api.keys.totp }}
- {path: /, name: {{ include "ogcloud.apiKeyName" (dict "name" "API_TOTP_KEY" "id" .) }}, generate: base64, bytes: 32}
{{- end }}
{{- range .Values.api.keys.signing }}
- {path: /, name: {{ include "ogcloud.apiKeyName" (dict "name" "API_SIGNING_KEY" "id" .) }}, generate: rsa, bits: 3072}
{{- end }}
{{- range $service := list "api" "controller" }}
- {path: /, name: POSTGRES_{{ upper $service }}_PASSWORD, generate: alnum, length: 40}
{{- end }}
{{- range $service := include "ogcloud.dependencyUsers" . | fromYamlArray }}
- {path: /, name: VALKEY_{{ upper $service }}_PASSWORD, generate: alnum, length: 40}
- {path: /, name: KAFKA_{{ upper $service }}_PASSWORD, generate: alnum, length: 40}
{{- end }}
{{- /* SeaweedFS's keys are ours to make; an external S3's come from the seed. */}}
{{- if .Values.s3.inCluster }}
- {path: /, name: S3_ACCESS_KEY, generate: alnum, length: 20}
- {path: /, name: S3_SECRET_KEY, generate: alnum, length: 40}
{{- end }}
{{- if include "ogcloud.grafanaSso" . }}
- {path: /, name: GRAFANA_CLIENT_SECRET, generate: alnum, length: 48}
{{- end }}
{{- if .Values.bedrock.enabled }}
{{- /* AES-128, as Floodgate makes its own; Geyser's identity is what players without a certificate confirm (D-0286). */}}
- {path: /, name: FLOODGATE_KEY, generate: base64, bytes: 16}
- {path: /, name: GEYSER_IDENTITY, generate: ec-p384}
{{- end }}
{{- if .Values.moderation.secondAccounts.enabled }}
- {path: /, name: CONTROLLER_ADDRESS_KEY, generate: base64, bytes: 32}
{{- end }}
- {project: {{ .Values.infisical.forwardingProject }}, path: /, name: TOKENS, generate: alnum, length: 48}
{{- end -}}

{{/* A rotatable key's name in Infisical (D-0330); the first one, k1, predates the others and carries no id. */}}
{{- define "ogcloud.apiKeyName" -}}
{{ .name }}{{ if ne .id "k1" }}_{{ upper .id }}{{ end }}
{{- end -}}

{{/* Services with their own Valkey and Kafka users; names match the generated KafkaUsers (ogcloud-<service>). */}}
{{- define "ogcloud.dependencyUsers" -}}
- api
- controller
- gateway
- loadbalancer
{{- end -}}

{{/*
What each Secret receives, by target name: Secret key -> Infisical key. Spring services read theirs as a
config tree, so their keys are property names.
*/}}
{{- define "ogcloud.syncedSecrets" -}}
ogcloud-api-config:
  namespace: {{ .Release.Namespace }}
  keys:
    {{- if include "ogcloud.grafanaSso" . }}
    ogcloud.auth.clients.grafana.client-secret: GRAFANA_CLIENT_SECRET
    {{- end }}
    ogcloud.auth.setup-token: API_SETUP_TOKEN
    ogcloud.privacy.pseudonym-key: API_PSEUDONYM_KEY
    {{- range .Values.api.keys.totp }}
    ogcloud.auth.totp.keys.{{ . }}: {{ include "ogcloud.apiKeyName" (dict "name" "API_TOTP_KEY" "id" .) }}
    {{- end }}
    spring.datasource.password: POSTGRES_API_PASSWORD
    ogcloud.valkey.password: VALKEY_API_PASSWORD
    ogcloud.kafka.scram.password: KAFKA_API_PASSWORD
    ogcloud.s3.access-key: S3_ACCESS_KEY
    ogcloud.s3.secret-key: S3_SECRET_KEY
ogcloud-api-signing:
  namespace: {{ .Release.Namespace }}
  keys:
    {{- range .Values.api.keys.signing }}
    {{ . }}.pem: {{ include "ogcloud.apiKeyName" (dict "name" "API_SIGNING_KEY" "id" .) }}
    {{- end }}
ogcloud-controller-config:
  namespace: {{ .Release.Namespace }}
  keys:
    {{- if .Values.moderation.secondAccounts.enabled }}
    ogcloud.controller.addresses.key: CONTROLLER_ADDRESS_KEY
    {{- end }}
    spring.datasource.password: POSTGRES_CONTROLLER_PASSWORD
    ogcloud.valkey.password: VALKEY_CONTROLLER_PASSWORD
    ogcloud.kafka.scram.password: KAFKA_CONTROLLER_PASSWORD
    ogcloud.s3.access-key: S3_ACCESS_KEY
    ogcloud.s3.secret-key: S3_SECRET_KEY
ogcloud-gateway-secrets:
  namespace: {{ .Release.Namespace }}
  keys:
    valkey-password: VALKEY_GATEWAY_PASSWORD
    kafka-password: KAFKA_GATEWAY_PASSWORD
    s3-access-key: S3_ACCESS_KEY
    s3-secret-key: S3_SECRET_KEY
ogcloud-loadbalancer-secrets:
  namespace: {{ .Release.Namespace }}
  keys:
    valkey-password: VALKEY_LOADBALANCER_PASSWORD
    kafka-password: KAFKA_LOADBALANCER_PASSWORD
{{- range $service := include "ogcloud.dependencyUsers" . | fromYamlArray }}
ogcloud-kafka-{{ $service }}:
  namespace: {{ $.Release.Namespace }}
  keys:
    password: KAFKA_{{ upper $service }}_PASSWORD
{{- end }}
{{- range $service := list "api" "controller" }}
ogcloud-postgres-{{ $service }}:
  namespace: {{ $.Release.Namespace }}
  type: kubernetes.io/basic-auth
  # CloudNativePG retries a managed role only when its labelled Secret appears or changes.
  labels:
    cnpg.io/reload: "true"
  literals:
    username: ogcloud_{{ $service }}
  keys:
    password: POSTGRES_{{ upper $service }}_PASSWORD
{{- end }}
ogcloud-forwarding:
  namespace: {{ include "ogcloud.serversNamespace" . }}
  project: {{ .Values.infisical.forwardingProject }}
  keys:
    tokens: TOKENS
{{- if .Values.bedrock.enabled }}
{{- /* Whoever holds Floodgate's key logs in as any Bedrock player, so only Geyser and the proxies mount it (D-0286). */}}
ogcloud-floodgate:
  namespace: {{ include "ogcloud.serversNamespace" . }}
  keys:
    key.pem: FLOODGATE_KEY
ogcloud-geyser:
  namespace: {{ .Release.Namespace }}
  keys:
    key.pem: FLOODGATE_KEY
    identity.pem: GEYSER_IDENTITY
{{- end }}
ogcloud-valkey-users:
  namespace: {{ .Release.Namespace }}
  templates:
    users.acl: |
      {{- range $service := include "ogcloud.dependencyUsers" . | fromYamlArray }}
      user ogcloud-{{ $service }} on >{{ printf "{{ .VALKEY_%s_PASSWORD.Value }}" (upper $service) }} {{ include "ogcloud.valkeyRules" $service }}
      {{- end }}
{{- if include "ogcloud.grafanaSso" . }}
{{- /* Grafana's sign-in through OgCloud (D-0153), as the environment its chart loads (deploy/platform-deps.yaml). */}}
{{- $origin := .Values.publicOrigin }}
ogcloud-grafana-oauth:
  namespace: {{ .Values.networkPolicies.namespaces.monitoring }}
  literals:
    GF_SERVER_ROOT_URL: {{ include "ogcloud.grafanaUrl" . }}
    GF_AUTH_GENERIC_OAUTH_ENABLED: "true"
    GF_AUTH_GENERIC_OAUTH_NAME: OgCloud
    GF_AUTH_GENERIC_OAUTH_CLIENT_ID: ogcloud-grafana
    GF_AUTH_GENERIC_OAUTH_SCOPES: openid profile email
    GF_AUTH_GENERIC_OAUTH_AUTH_URL: {{ $origin }}/oauth2/authorize
    GF_AUTH_GENERIC_OAUTH_TOKEN_URL: {{ $origin }}/oauth2/token
    GF_AUTH_GENERIC_OAUTH_API_URL: {{ $origin }}/oauth2/userinfo
    GF_AUTH_GENERIC_OAUTH_USE_PKCE: "true"
    GF_AUTH_GENERIC_OAUTH_ALLOW_SIGN_UP: "true"
    GF_AUTH_GENERIC_OAUTH_LOGIN_ATTRIBUTE_PATH: preferred_username
    GF_AUTH_GENERIC_OAUTH_EMAIL_ATTRIBUTE_PATH: email
    # The API names the role (owners administer, logs:read looks); without one Grafana refuses (D-0185, D-0303).
    GF_AUTH_GENERIC_OAUTH_ROLE_ATTRIBUTE_PATH: grafana_role
    GF_AUTH_GENERIC_OAUTH_ROLE_ATTRIBUTE_STRICT: "true"
    # Grafana asks for the role at sign-in only, and by itself keeps a session for up to 30 days, so this is how long an
    # account that lost its rights may still look (D-0308).
    GF_AUTH_LOGIN_MAXIMUM_LIFETIME_DURATION: {{ include "ogcloud.grafanaSession" . }}
    {{- if .Values.admin.grafana.publicHost }}
    # In public, people sign in through OgCloud only (D-0236); the generated admin password stays for the sidecars.
    GF_AUTH_DISABLE_LOGIN_FORM: "true"
    {{- end }}
  keys:
    GF_AUTH_GENERIC_OAUTH_CLIENT_SECRET: GRAFANA_CLIENT_SECRET
{{- end }}
{{- if .Values.backup.enabled }}
{{- /* The backup target's credentials (D-0166), imported from the seed; the region is the plugin's to read too. */}}
ogcloud-backup-s3:
  namespace: {{ .Release.Namespace }}
  literals:
    REGION: {{ .Values.backup.s3.region | quote }}
  keys:
    ACCESS_KEY_ID: BACKUP_S3_ACCESS_KEY
    ACCESS_SECRET_KEY: BACKUP_S3_SECRET_KEY
{{- /* The template copy reads the data bucket and writes the target. */}}
ogcloud-backup-secrets:
  namespace: {{ .Release.Namespace }}
  keys:
    s3-access-key: S3_ACCESS_KEY
    s3-secret-key: S3_SECRET_KEY
    backup-access-key: BACKUP_S3_ACCESS_KEY
    backup-secret-key: BACKUP_S3_SECRET_KEY
{{- end }}
{{- if .Values.edge.tls.letsEncrypt.enabled }}
{{- /* Let's Encrypt's DNS-01 token (D-0160), imported from the seed; a ClusterIssuer reads cert-manager's namespace. */}}
ogcloud-cloudflare-dns:
  namespace: {{ .Values.certManager.namespace }}
  keys:
    api-token: CLOUDFLARE_API_TOKEN
{{- end }}
{{- if .Values.s3.inCluster }}
{{- /* SeaweedFS's S3 users: OgCloud's identity may use its bucket and nothing else. */}}
ogcloud-seaweedfs-s3:
  namespace: {{ .Release.Namespace }}
  templates:
    seaweedfs_s3_config: |
      {{- $bucket := .Values.s3.bucket }}
      {{- $identity := dict "name" "ogcloud" "credentials" (list (dict "accessKey" "{{ .S3_ACCESS_KEY.Value }}" "secretKey" "{{ .S3_SECRET_KEY.Value }}")) "actions" (list (printf "Read:%s" $bucket) (printf "Write:%s" $bucket) (printf "List:%s" $bucket) (printf "Tagging:%s" $bucket)) }}
      {{ dict "identities" (list $identity) | toJson }}
{{- end }}
{{- end -}}

{{/*
What each service may do in Valkey: the API and the controller write but never administer, the gateway and the
load balancer only read (D-0109), and only what they work with (contracts/livestate/keys.yaml). They face the internet,
and a login session's key holds its cookie, so they cannot list keys either, nor pause or close other clients. Sentinel
clients check the primary they find with ROLE.
*/}}
{{- define "ogcloud.valkeyRules" -}}
{{- if has . (list "gateway" "loadbalancer") -}}
~servers ~servers:group:* ~server:* {{ if eq . "gateway" }}~readmodel:* ~players:online ~session:* {{ else }}~readmodel:network-settings:* ~readmodel:server-icon:* {{ end -}}
-@all +@read +@connection -@admin -@dangerous +info +role -scan -randomkey
{{- else -}}
~* &* +@all -flushall -flushdb -debug -config -shutdown -acl -monitor -replicaof -slaveof -failover -save -bgsave -bgrewriteaof -sync -psync
{{- end -}}
{{- end -}}
