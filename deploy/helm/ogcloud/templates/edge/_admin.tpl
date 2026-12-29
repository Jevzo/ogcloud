{{/* An admin UI's route, to the proxy that passes it on: (dict "root" $ "name" "infisical" "gateway" name "host" host). */}}
{{- define "ogcloud.adminRoute" -}}
apiVersion: gateway.networking.k8s.io/v1
kind: HTTPRoute
metadata:
  name: ogcloud-{{ .name }}
  namespace: {{ include "ogcloud.edgeNamespace" .root }}
  labels:
    {{- include "ogcloud.labels" .root | nindent 4 }}
spec:
  parentRefs:
    - name: {{ .gateway }}
      sectionName: {{ .name }}
  hostnames:
    - {{ .host }}
  rules:
    - backendRefs:
        - name: ogcloud-admin-proxy
          port: 8080
{{- end -}}

{{/* The admin proxy's Caddyfile: each UI by its host, whatever published it. Infisical answers over TLS from the internal
CA (D-0149); both know themselves by the host people use. */}}
{{- define "ogcloud.adminProxyConfig" -}}
{
	admin off
	persist_config off
	auto_https off
	log {
		output stdout
		format json
	}
	servers {
		# Only Traefik reaches this port, by the chart's network policy.
		trusted_proxies static private_ranges 100.64.0.0/10
	}
	grace_period 30s
}

:8080 {
	header {
		-Server
		-Via
		defer
	}
	handle /healthz {
		respond 200
	}
	{{- if .Values.admin.gateway.enabled }}
	@infisical host {{ required "admin.gateway.infisicalHost is required" .Values.admin.gateway.infisicalHost }}
	handle @infisical {
		reverse_proxy {{ include "ogcloud.infisicalUrl" . }} {
			header_up Host {hostport}
			transport http {
				dial_timeout 3s
				tls_trust_pool file /etc/ogcloud/ca/ca.crt
			}
		}
	}
	{{- end }}
	{{- if include "ogcloud.grafanaSso" . }}
	@grafana host {{ include "ogcloud.grafanaHost" . }}
	handle @grafana {
		reverse_proxy {{ .Values.admin.grafana.service }}.{{ .Values.networkPolicies.namespaces.monitoring }}.svc:{{ .Values.admin.grafana.port }} {
			transport http {
				dial_timeout 3s
			}
		}
	}
	{{- end }}
	handle {
		respond 404
	}
}
{{- end -}}
