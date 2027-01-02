{{/*
How both of the web image's Deployments start their pods' spec: (dict "root" $ "service" component). What the kernel holds
of a connection, up to 32 MB on current Linux, counts towards the container's memory, and large uploads fill it (D-0387).
*/}}
{{- define "ogcloud.caddyPod" -}}
{{- $sysctls := list
  (dict "name" "net.ipv4.tcp_rmem" "value" "4096 131072 1048576")
  (dict "name" "net.ipv4.tcp_wmem" "value" "4096 16384 1048576") }}
{{- include "ogcloud.platformPod" (dict "root" .root "service" .service "sysctls" $sysctls) }}
{{- end -}}

{{/* What both of them run (D-0214, D-0376): (dict "root" $ "resources" values). */}}
{{- define "ogcloud.caddyContainer" -}}
image: {{ include "ogcloud.image" (dict "root" .root "name" "web") }}
imagePullPolicy: {{ .root.Values.image.pullPolicy }}
ports:
  - name: http
    containerPort: 8080
readinessProbe:
  httpGet:
    path: /healthz
    port: http
  periodSeconds: 10
livenessProbe:
  httpGet:
    path: /healthz
    port: http
  periodSeconds: 20
{{ include "ogcloud.preStop" .root }}
securityContext:
  {{- include "ogcloud.containerSecurity" .root | nindent 2 }}
resources:
  {{- toYaml .resources | nindent 2 }}
{{- end -}}

{{/* The Service in front of one of them: (dict "root" $ "component" "web"). */}}
{{- define "ogcloud.caddyService" -}}
apiVersion: v1
kind: Service
metadata:
  name: ogcloud-{{ .component }}
  namespace: {{ include "ogcloud.edgeNamespace" .root }}
  labels:
    {{- include "ogcloud.componentLabels" . | nindent 4 }}
spec:
  selector:
    {{- include "ogcloud.selector" . | nindent 4 }}
  ports:
    - name: http
      port: 8080
      targetPort: http
{{- end -}}
