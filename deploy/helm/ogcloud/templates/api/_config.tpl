{{- define "ogcloud.apiSettings" -}}
spring:
  datasource:
    url: {{ include "ogcloud.jdbcUrl" . }}
    username: ogcloud_api
  # Migrations have a connection of their own, without a query's time limit.
  flyway:
    url: {{ include "ogcloud.jdbcAddress" . }}
    user: ogcloud_api
    password: ${spring.datasource.password}
ogcloud:
  web:
    trusted-proxies: {{ .Values.api.trustedProxies | squote }}
  auth:
    issuer: {{ required "publicOrigin is required, e.g. https://cloud.example.com" .Values.publicOrigin }}
    {{- if include "ogcloud.grafanaSso" . }}
    clients:
      grafana:
        redirect-uri: {{ include "ogcloud.grafanaUrl" . }}/login/generic_oauth
        session: {{ include "ogcloud.grafanaSession" . }}
    {{- end }}
    signing:
      active-key-id: {{ first .Values.api.keys.signing }}
    totp:
      active-key-id: {{ first .Values.api.keys.totp }}
  minecraft:
    eula-accepted: {{ .Values.minecraft.eulaAccepted }}
  groups:
    allowed-image-prefixes: {{ toJson .Values.allowedImagePrefixes }}
    allowed-pull-secrets: {{ toJson .Values.allowedPullSecrets }}
  templates:
    max-upload-size: {{ .Values.api.templates.maxUploadSize }}
  reports:
    allowed: {{ int .Values.moderation.reports.allowed }}
    window: {{ .Values.moderation.reports.window }}
    reportable-for: {{ .Values.moderation.reports.reportableFor }}
  case-files:
    max-size: {{ .Values.moderation.files.maxSize }}
    max-per-case: {{ int .Values.moderation.files.maxPerCase }}
  second-accounts:
    max-accounts: {{ int .Values.moderation.secondAccounts.maxAccounts }}
  {{- include "ogcloud.springDependencies" (dict "root" . "user" "api") | nindent 2 }}
{{- include "ogcloud.springMonitoring" . }}
{{- end -}}

{{- define "ogcloud.apiConfig" -}}
{{- include "ogcloud.springConfig" (dict "settings" (include "ogcloud.apiSettings" .) "extra" .Values.api.config) }}
{{- end -}}
