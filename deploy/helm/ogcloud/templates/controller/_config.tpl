{{- define "ogcloud.controllerSettings" -}}
{{- $pods := .Values.controller.pods -}}
spring:
  datasource:
    url: {{ include "ogcloud.jdbcUrl" . }}
    username: ogcloud_controller
  ssl:
    bundle:
      pem:
        internal-ca:
          truststore:
            certificate: /etc/ogcloud/ca/ca.crt
ogcloud:
  controller:
    pods:
      image-registry: {{ .Values.image.registry }}
      platform-version: {{ .Values.image.tag | default .Chart.AppVersion }}
      gateway-address: ogcloud-gateway.{{ .Release.Namespace }}.svc:9443
      namespace: {{ include "ogcloud.serversNamespace" . }}
      allowed-image-prefixes: {{ toJson .Values.allowedImagePrefixes }}
      allowed-pull-secrets: {{ toJson .Values.allowedPullSecrets }}
      static-storage-size: {{ $pods.staticStorageSize }}
      static-save-interval: {{ $pods.staticSaveInterval }}
      static-termination-grace-period: {{ $pods.staticTerminationGracePeriod }}
      loader-log-level: {{ $pods.loaderLogLevel }}
      {{- with $pods.staticStorageClass }}
      static-storage-class: {{ . }}
      {{- end }}
      {{- with $pods.gamePool }}
      game-pool:
        node-label: {{ .nodeLabel }}
        node-label-value: {{ .nodeLabelValue }}
        taint-key: {{ .taintKey }}
        taint-value: {{ .taintValue }}
      {{- end }}
      priority-classes:
        proxy: {{ .Values.priorityClasses.proxy.name }}
        default-group: {{ .Values.priorityClasses.defaultGroup.name }}
        game: {{ .Values.priorityClasses.game.name }}
    runtime:
      proxy-online-mode: {{ .Values.minecraft.proxyOnlineMode }}
    bedrock:
      enabled: {{ .Values.bedrock.enabled }}
      {{- with .Values.bedrock.floodgate }}
      {{- if include "ogcloud.bedrockBuild" (dict "name" "floodgate" "build" .) }}
      floodgate:
        url: {{ .url }}
        sha256: {{ .sha256 | quote }}
      {{- end }}
      {{- end }}
    imports:
      max-size: {{ .Values.controller.imports.maxSize }}
      max-files: {{ int .Values.controller.imports.maxFiles }}
    cases:
      holder-away-after: {{ .Values.moderation.caseFreedAfter }}
    {{- with .Values.controller.lifecycle.timeouts }}
    lifecycle:
      timeouts:
        {{- range $key, $value := . }}
        {{ kebabcase $key }}: {{ $value | quote }}
        {{- end }}
    {{- end }}
    # Watches that they succeed (D-0336).
    backups:
      enabled: {{ .Values.backup.enabled }}
      database-max-age: {{ .Values.backup.maxAge }}
      templates-max-age: {{ .Values.backup.templates.maxAge }}
      {{- if .Values.restore.fromServer }}
      restored-as: {{ .Values.backup.serverName | quote }}
      {{- end }}
    # Rotates the forwarding tokens in their own project (D-0078, D-0152).
    infisical:
      url: {{ include "ogcloud.infisicalUrl" . }}
      identity-id-file: /var/run/secrets/ogcloud-infisical/identity
      token-file: /var/run/secrets/ogcloud-infisical/token
      project: {{ .Values.infisical.forwardingProject }}
      environment: {{ .Values.infisical.environment }}
      ssl-bundle: internal-ca
    grpc-tls:
      certificate: /var/run/secrets/ogcloud-tls/tls.crt
      private-key: /var/run/secrets/ogcloud-tls/tls.key
    grpc-auth:
      allowed-callers:
        - system:serviceaccount:{{ .Release.Namespace }}:ogcloud-gateway
    cleanup:
      dry-run: {{ .Values.retention.dryRun }}
      retention:
        template-versions-to-keep: {{ .Values.retention.templateVersionsToKeep }}
        deleted-group-grace: {{ .Values.retention.deletedGroupGrace }}
        ages:
          audit-log: {{ .Values.retention.auditLog }}
          scaling-log: {{ .Values.retention.scalingLog }}
          finished-job: {{ .Values.retention.finishedJobs }}
          address: {{ ternary .Values.retention.addressFingerprints "0s" .Values.moderation.secondAccounts.enabled }}
  second-accounts:
    max-accounts: {{ int .Values.moderation.secondAccounts.maxAccounts }}
  {{- include "ogcloud.springDependencies" (dict "root" . "user" "controller") | nindent 2 }}
{{- include "ogcloud.springMonitoring" . }}
{{- end -}}

{{- define "ogcloud.controllerConfig" -}}
{{- include "ogcloud.springConfig" (dict "settings" (include "ogcloud.controllerSettings" .) "extra" .Values.controller.config) }}
{{- end -}}
