{{/*
The backup command's pod (D-0166): both buckets' credentials and the backups' retention in days, running
(dict "root" $ "subcommand" "templates" or "restore-templates" "restartPolicy" "Never" or "OnFailure").
*/}}
{{- define "ogcloud.backupPod" -}}
{{- include "ogcloud.platformPod" (dict "root" .root "restartPolicy" .restartPolicy) }}
containers:
  - name: backup
    image: {{ include "ogcloud.image" (dict "root" .root "name" "backup") }}
    imagePullPolicy: {{ .root.Values.image.pullPolicy }}
    args: [{{ .subcommand }}]
    env:
      {{- include "ogcloud.s3Env" (dict "prefix" "OGCLOUD_S3" "endpoint" (include "ogcloud.s3Endpoint" .root) "region" .root.Values.s3.region "bucket" .root.Values.s3.bucket "pathStyle" .root.Values.s3.pathStyle "keyFiles" "s3") | nindent 6 }}
      {{- include "ogcloud.s3Env" (dict "prefix" "OGCLOUD_BACKUP_S3" "endpoint" (required "backup.s3.endpoint is required" .root.Values.backup.s3.endpoint) "region" .root.Values.backup.s3.region "bucket" (required "backup.s3.bucket is required" .root.Values.backup.s3.bucket) "pathStyle" .root.Values.backup.s3.pathStyle "keyFiles" "backup") | nindent 6 }}
      {{- if .root.Values.restore.fromServer }}
      # The copy waits for the restore Job, which leaves a mark under this name.
      - name: OGCLOUD_BACKUP_RESTORED_AS
        value: {{ .root.Values.backup.serverName | quote }}
      {{- end }}
      - name: GOMEMLIMIT
        value: {{ include "ogcloud.goMemoryLimit" .root.Values.backup.templates.resources.limits.memory | quote }}
      - name: OGCLOUD_BACKUP_RETENTION_DAYS
        value: {{ trimSuffix "d" .root.Values.retention.backups | quote }}
      {{- $variables := dict "logLevel" "OGCLOUD_LOG_LEVEL" "timeout" "OGCLOUD_BACKUP_TIMEOUT" }}
      {{- with include "ogcloud.goSettings" (dict "settings" .root.Values.backup.templates.settings "variables" $variables) }}
      {{- . | nindent 6 }}
      {{- end }}
    securityContext:
      {{- include "ogcloud.containerSecurity" .root | nindent 6 }}
    resources:
      {{- toYaml .root.Values.backup.templates.resources | nindent 6 }}
    volumeMounts:
      - name: secrets
        mountPath: /var/run/secrets/ogcloud/secrets
        readOnly: true
      - name: tmp
        mountPath: /tmp
volumes:
  - name: secrets
    secret:
      secretName: ogcloud-backup-secrets
  - name: tmp
    emptyDir: {}
{{- end -}}
