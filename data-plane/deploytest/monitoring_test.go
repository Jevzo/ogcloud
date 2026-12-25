package deploytest

import (
	"encoding/json"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"testing"
)

// Services send traces to Tempo only with the monitoring stack (D-0025): on for Hetzner, off on minikube.
func TestServicesExportTracesOnlyWithTheMonitoringStack(t *testing.T) {
	for values, monitored := range map[string]bool{hetznerValues: true, minikubeValues: false} {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			for _, service := range []string{"ogcloud-api", "ogcloud-controller"} {
				config := str(objects.find(t, "ConfigMap", service), "data", "application.yaml")
				if exports := strings.Contains(config, "endpoint: http://tempo.monitoring.svc:4318/v1/traces"); exports != monitored {
					t.Errorf("%s exports traces: %v, want %v\n%s", service, exports, monitored, config)
				}
			}
			// The load balancer passes bytes on and makes no gRPC calls, so it has nothing to trace.
			for service, traced := range map[string]bool{"ogcloud-gateway": monitored, "ogcloud-loadbalancer": false} {
				env := podEnv(t, firstContainer(t, objects.find(t, "Deployment", service)), nil)
				if _, exports := env["OTEL_EXPORTER_OTLP_ENDPOINT"]; exports != traced {
					t.Errorf("%s exports traces: %v, want %v", service, exports, traced)
				}
			}
		})
	}
}

var ownMetric = regexp.MustCompile(`\bogcloud_[a-z_]+`)

// exports tells whether a service has the metric; the Spring services' code spells it with dots.
func exports(t *testing.T) func(metric string) bool {
	t.Helper()
	var code strings.Builder
	read := func(path string) {
		content, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		code.Write(content)
	}
	read("../gateway/metrics.go")
	read("../loadbalancer/metrics.go")
	for _, module := range []string{"controller", "messaging"} {
		err := filepath.WalkDir("../../control-plane/"+module+"/src/main/kotlin", func(path string, entry fs.DirEntry, err error) error {
			if err == nil && !entry.IsDir() {
				read(path)
			}
			return err
		})
		if err != nil {
			t.Fatal(err)
		}
	}
	return func(metric string) bool {
		name := strings.TrimSuffix(metric, "_total")
		return strings.Contains(code.String(), `"`+name) ||
			strings.Contains(code.String(), `"`+strings.ReplaceAll(name, "_", ".")+`"`)
	}
}

// A renamed metric would leave a dashboard panel empty without a word.
func TestDashboardsQueryOnlyMetricsTheServicesExport(t *testing.T) {
	exported := exports(t)
	dashboards := 0
	for _, configMap := range render(t, hetznerValues).all("ConfigMap") {
		if str(configMap, "metadata", "labels", "grafana_dashboard") != "1" {
			continue
		}
		data, _ := get(configMap, "data").(map[string]any)
		for name, content := range data {
			dashboards++
			var dashboard struct {
				Panels []struct {
					Title   string
					Targets []struct{ Expr string }
				}
			}
			if err := json.Unmarshal([]byte(content.(string)), &dashboard); err != nil {
				t.Fatalf("%s: %v", name, err)
			}
			for _, panel := range dashboard.Panels {
				for _, target := range panel.Targets {
					for _, metric := range ownMetric.FindAllString(target.Expr, -1) {
						if !exported(metric) {
							t.Errorf("%s panel %q queries %s, which no service exports", name, panel.Title, metric)
						}
					}
				}
			}
		}
	}
	if dashboards == 0 {
		t.Error("monitoring renders no dashboard")
	}
}

// And an alert on one would never fire (D-0336).
func TestAlertsWatchOnlyMetricsTheServicesExport(t *testing.T) {
	exported := exports(t)
	var alerts []string
	groups, _ := get(render(t, hetznerValues).find(t, "PrometheusRule", "ogcloud"), "spec", "groups").([]any)
	for _, group := range groups {
		rules, _ := get(group, "rules").([]any)
		for _, rule := range rules {
			alerts = append(alerts, str(rule, "alert"))
			metrics := ownMetric.FindAllString(str(rule, "expr"), -1)
			if len(metrics) == 0 {
				t.Errorf("%s watches no metric of OgCloud's", str(rule, "alert"))
			}
			for _, metric := range metrics {
				if !exported(metric) {
					t.Errorf("%s watches %s, which no service exports", str(rule, "alert"), metric)
				}
			}
			if str(rule, "annotations", "summary") == "" || str(rule, "labels", "severity") == "" {
				t.Errorf("%s says neither what is wrong nor how bad it is", str(rule, "alert"))
			}
		}
	}
	for _, want := range []string{"OgCloudNoLeader", "OgCloudLeaderWithoutWork", "OgCloudHeartbeatsStalled", "OgCloudMessagesLost", "OgCloudBackupProblem"} {
		if !slices.Contains(alerts, want) {
			t.Errorf("no alert %s among %v", want, alerts)
		}
	}
	if rules := render(t, minikubeValues).all("PrometheusRule"); len(rules) != 0 {
		t.Error("alerts render without the monitoring stack, whose CRD then does not exist")
	}
}

// Grafana takes the role the API names and keeps no refresh token, since its tokens may reach data sources (D-0185).
func TestGrafanaSignsInWithTheAPIsRoleAndNoRefreshToken(t *testing.T) {
	targets, _ := get(render(t, hetznerValues).find(t, "InfisicalStaticSecret", "ogcloud-grafana-oauth"), "spec", "targets").([]any)
	if len(targets) != 1 {
		t.Fatalf("Grafana's OAuth settings sync to %d targets, want 1", len(targets))
	}
	data, _ := get(targets[0], "template", "data").(map[string]any)
	if got := data["GF_AUTH_GENERIC_OAUTH_ROLE_ATTRIBUTE_PATH"]; got != "grafana_role" {
		t.Errorf("Grafana's role path = %v, want the API's grafana_role claim", got)
	}
	if got := data["GF_AUTH_GENERIC_OAUTH_ROLE_ATTRIBUTE_STRICT"]; got != "true" {
		t.Errorf("Grafana admits users without a role: strict = %v", got)
	}
	if _, refresh := data["GF_AUTH_GENERIC_OAUTH_USE_REFRESH_TOKEN"]; refresh {
		t.Error("Grafana still asks for refresh tokens")
	}
}
