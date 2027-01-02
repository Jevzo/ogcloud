package deploytest

import (
	"bytes"
	"cmp"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"
)

type platformDeps struct {
	InstallTargets []string `yaml:"targets"`
	Manifests      []struct {
		Name    string `yaml:"name"`
		When    string `yaml:"when"`
		URL     string `yaml:"url"`
		SHA256  string `yaml:"sha256"`
		Follows *struct {
			Chart   string `yaml:"chart"`
			Version string `yaml:"version"`
		} `yaml:"follows"`
	} `yaml:"manifests"`
	Charts []platformChart `yaml:"charts"`
}

type platformChart struct {
	Name       string         `yaml:"name"`
	When       string         `yaml:"when"`
	Namespace  string         `yaml:"namespace"`
	Repository string         `yaml:"repository"`
	Chart      string         `yaml:"chart"`
	Version    string         `yaml:"version"`
	Values     map[string]any `yaml:"values"`
	Targets    map[string]any `yaml:"targets"`
	// The release's name where a target needs another than Name.
	Names map[string]string `yaml:"names"`
}

var (
	exactVersion = regexp.MustCompile(`^v?\d+\.\d+\.\d+$`)
	sha256Hex    = regexp.MustCompile(`^[0-9a-f]{64}$`)
)

// Every dependency is pinned to one stable release (AGENTS.md §9), so Tilt, Terraform and k3s install the same.
func TestPlatformDependenciesArePinnedExactly(t *testing.T) {
	deps := loadPlatformDeps(t)
	for _, manifest := range deps.Manifests {
		if !strings.HasPrefix(manifest.URL, "https://") || !sha256Hex.MatchString(manifest.SHA256) {
			t.Errorf("manifest %s needs an https URL and its sha256", manifest.Name)
		}
		if manifest.When != "" && manifest.When != "monitoring" {
			t.Errorf("manifest %s: unknown toggle %q", manifest.Name, manifest.When)
		}
	}
	names := map[string]bool{}
	for _, chart := range deps.Charts {
		if names[chart.Name] {
			t.Errorf("chart %s is listed twice", chart.Name)
		}
		names[chart.Name] = true
		if !exactVersion.MatchString(chart.Version) {
			t.Errorf("chart %s version %q is not one stable release", chart.Name, chart.Version)
		}
		if !strings.HasPrefix(chart.Repository, "https://") || chart.Chart == "" || chart.Namespace == "" {
			t.Errorf("chart %s needs an https repository, a chart and a namespace", chart.Name)
		}
		if chart.When != "" && chart.When != "monitoring" {
			t.Errorf("chart %s: unknown toggle %q", chart.Name, chart.When)
		}
		for target := range chart.Targets {
			if !slices.Contains(deps.InstallTargets, target) {
				t.Errorf("chart %s: unknown install target %q", chart.Name, target)
			}
		}
	}
}

// helm upgrade never changes a chart's crds/, so those CRDs come from a manifest pinned to the chart's release
// (D-0171). A chart bump, Renovate's included, fails here until its manifest is bumped too.
func TestCRDManifestsFollowTheirCharts(t *testing.T) {
	deps := loadPlatformDeps(t)
	charts := map[string]string{}
	toggles := map[string]string{}
	for _, chart := range deps.Charts {
		charts[chart.Name] = chart.Version
		toggles[chart.Name] = chart.When
	}
	followed := map[string]bool{}
	for _, manifest := range deps.Manifests {
		if manifest.Follows == nil {
			continue
		}
		version, ok := charts[manifest.Follows.Chart]
		switch {
		case !ok:
			t.Errorf("manifest %s follows chart %q, which platform-deps.yaml does not list", manifest.Name, manifest.Follows.Chart)
		case manifest.Follows.Version != version:
			t.Errorf("manifest %s follows %s %s, but the chart is pinned to %s: bump its url, sha256 and follows.version",
				manifest.Name, manifest.Follows.Chart, manifest.Follows.Version, version)
		case manifest.When != toggles[manifest.Follows.Chart]:
			t.Errorf("manifest %s installs with %q, its chart with %q", manifest.Name, manifest.When, toggles[manifest.Follows.Chart])
		}
		followed[manifest.Follows.Chart] = true
	}
	// The charts that keep CRDs in crds/ and whose CRDs OgCloud uses.
	for _, chart := range []string{"strimzi", "kube-prometheus-stack"} {
		if !followed[chart] {
			t.Errorf("no manifest follows %s, so its CRDs would stay at their first install", chart)
		}
	}
}

func loadPlatformDeps(t *testing.T) platformDeps {
	t.Helper()
	data, err := os.ReadFile("../../deploy/platform-deps.yaml")
	if err != nil {
		t.Fatal(err)
	}
	var deps platformDeps
	decoder := yaml.NewDecoder(strings.NewReader(string(data)))
	decoder.KnownFields(true)
	if err := decoder.Decode(&deps); err != nil {
		t.Fatalf("platform-deps.yaml: %v", err)
	}
	return deps
}

// As the Minecraft Service (D-0290): no node ports for Traefik on k3s, while Hetzner's cloud controller needs them.
func TestTraefikKeepsClientAddressesAndOpensNoNodePortsOnK3s(t *testing.T) {
	for _, chart := range loadPlatformDeps(t).Charts {
		if chart.Name != "traefik" {
			continue
		}
		for target, want := range map[string]any{"k3s": false, "hetzner": nil} {
			if got := get(chart.Targets, target, "service", "spec", "allocateLoadBalancerNodePorts"); got != want {
				t.Errorf("Traefik on %s: allocateLoadBalancerNodePorts = %v, want %v", target, got, want)
			}
			// Otherwise kube-proxy puts the node's address in place of the visitor's, which the API's limits count by
			// (D-0292), and in place of the load balancer's, whose PROXY headers Traefik trusts.
			if policy := str(chart.Targets, target, "service", "spec", "externalTrafficPolicy"); policy != "Local" {
				t.Errorf("Traefik on %s: externalTrafficPolicy = %q, want Local", target, policy)
			}
		}
	}
}

// kube-hetzner (3.4.0, init.tf) deletes these HelmCharts whenever one of its add-ons changes, and k3s then uninstalls
// the release; nothing would bring it back.
func TestNoChartOnHetznerHasANameKubeHetznerDeletes(t *testing.T) {
	for _, chart := range loadPlatformDeps(t).Charts {
		name := chart.Name
		if other := chart.Names["hetzner"]; other != "" {
			name = other
		}
		if slices.Contains([]string{"traefik", "nginx", "haproxy"}, name) {
			t.Errorf("chart %s is installed as %s on Hetzner, which kube-hetzner deletes", chart.Name, name)
		}
	}
}

// Traefik ends a request whose body takes longer than a minute unless told otherwise, and worlds of many gigabytes
// come in through the dashboard (D-0336).
func TestTraefikWaitsHoursForAnUpload(t *testing.T) {
	for _, chart := range loadPlatformDeps(t).Charts {
		if chart.Name != "traefik" {
			continue
		}
		if got := str(chart.Values, "ports", "websecure", "transport", "respondingTimeouts", "readTimeout"); got != "6h" {
			t.Errorf("Traefik gives a request %q to arrive, want 6h", got)
		}
	}
}

// Every upload passes through Traefik, those the API refuses too, so it holds as little of each as the web pods (D-0389).
func TestTraefiksConnectionsHoldLittleMemory(t *testing.T) {
	for _, chart := range loadPlatformDeps(t).Charts {
		if chart.Name == "traefik" {
			wantSmallBuffers(t, "Traefik", chart.Values["podSecurityContext"])
		}
	}
}

// Traefik binds a Gateway listener only to an entrypoint on the same port, the one in its ports section, not
// the Service's 80 or 443; a mismatch leaves the Gateway unattached and the site unreachable.
func TestGatewaysListenOnTraefiksEntrypoints(t *testing.T) {
	var entrypoints []int
	for _, chart := range loadPlatformDeps(t).Charts {
		if chart.Name != "traefik" {
			continue
		}
		ports, _ := chart.Values["ports"].(map[string]any)
		for _, port := range ports {
			if number, ok := get(port, "port").(int); ok {
				entrypoints = append(entrypoints, number)
			}
		}
	}
	if len(entrypoints) == 0 {
		t.Fatal("platform-deps.yaml pins no Traefik entrypoint ports")
	}
	for _, values := range valueSets(t) {
		for _, gateway := range render(t, values).all("Gateway") {
			listeners, _ := get(gateway, "spec", "listeners").([]any)
			for _, listener := range listeners {
				port, _ := get(listener, "port").(int)
				if !slices.Contains(entrypoints, port) {
					t.Errorf("%s: Gateway %s listener %s is on port %d, no Traefik entrypoint's %v",
						values, gateway.name(), str(listener, "name"), port, entrypoints)
				}
			}
		}
	}
}

// renderPlatformChartsEnv opts into TestEveryPlatformChartRendersWithItsValues, which downloads every chart;
// `mise run check:chart` sets it.
const renderPlatformChartsEnv = "OGCLOUD_RENDER_PLATFORM_CHARTS"

var chartCache = filepath.Join("..", "..", "build", "charts")

// pull downloads the chart at its pin, once, and returns the archive.
func (c platformChart) pull(t *testing.T) string {
	t.Helper()
	// A directory per pin: an archive is named after the chart's own name, which may differ from c.Chart.
	dir := filepath.Join(chartCache, c.Name, c.Version)
	archives, _ := filepath.Glob(filepath.Join(dir, "*.tgz"))
	if len(archives) != 1 {
		if err := errors.Join(os.RemoveAll(dir), os.MkdirAll(dir, 0o750)); err != nil {
			t.Fatal(err)
		}
		// An empty list of repositories: Helm fails while the index of one on the developer's own list is missing.
		run(t, "helm", "pull", c.Chart, "--repo", c.Repository, "--version", c.Version, "--destination", dir,
			"--repository-config", filepath.Join(t.TempDir(), "repositories.yaml"))
		archives, _ = filepath.Glob(filepath.Join(dir, "*.tgz"))
	}
	if len(archives) != 1 {
		t.Fatalf("helm pull left %v in %s", archives, dir)
	}
	return archives[0]
}

// template renders the chart as target's installer does, or with its own values alone when target is empty.
func (c platformChart) template(t *testing.T, archive, target string) []byte {
	t.Helper()
	args := []string{"template", cmp.Or(c.Names[target], c.Name), archive, "--namespace", c.Namespace, "-f", writeYAML(t, c.Values)}
	if values, ok := c.Targets[target]; ok {
		args = append(args, "-f", writeYAML(t, values))
	}
	return run(t, "helm", args...)
}

// Every third-party chart renders with its values, alone and with each install target's (D-0187): a value a chart
// stopped taking, or a target's values that no longer fit, fails here instead of in a cluster.
func TestEveryPlatformChartRendersWithItsValues(t *testing.T) {
	if os.Getenv(renderPlatformChartsEnv) != "true" {
		t.Skipf("set %s=true; it downloads every chart in platform-deps.yaml", renderPlatformChartsEnv)
	}
	deps := loadPlatformDeps(t)
	policies := render(t, hetznerValues)
	// images/upstream-report.sh reads the images from here.
	manifests := filepath.Join(chartCache, "rendered")
	if err := errors.Join(os.RemoveAll(manifests), os.MkdirAll(manifests, 0o750)); err != nil {
		t.Fatal(err)
	}
	for _, chart := range deps.Charts {
		t.Run(chart.Name, func(t *testing.T) {
			archive := chart.pull(t)
			for _, target := range append([]string{""}, deps.InstallTargets...) {
				if _, ok := chart.Targets[target]; target != "" && !ok {
					continue
				}
				manifest := chart.template(t, archive, target)
				if err := os.WriteFile(filepath.Join(manifests, chart.Name+"-"+target+".yaml"), manifest, 0o600); err != nil {
					t.Fatal(err)
				}
				objects := decodeRendered(t, manifest)
				// A database without a volume starts empty with every new pod (D-0297).
				if claim, ok := monitoringVolumes[chart.Name]; ok && get(objects.find(t, claim.kind, claim.name), claim.path...) == nil {
					t.Errorf("%s %s keeps its data on no volume", claim.kind, claim.name)
				}
				for _, container := range objects.withoutMemoryRequest() {
					t.Errorf("%s requests no memory, so on a full node it goes before the game servers (D-0299)", container)
				}
				for _, alert := range objects.alerts() {
					if slices.Contains([]string{"KubeSchedulerDown", "KubeControllerManagerDown", "KubeProxyDown", "etcdMembersDown"}, alert) {
						t.Errorf("the alert %s never stops, since k3s shows no such component", alert)
					}
				}
				for _, webhook := range objects.webhooks(t, chart.Namespace) {
					if !policies.allows(t, endpoint{ip: "10.80.0.2"}, webhook.pod, webhook.port, "TCP") {
						t.Errorf("the API server cannot call the webhook on :%d, so nothing it checks can be saved (D-0337)", webhook.port)
					}
				}
				for _, role := range objects.readersOfEverySecret() {
					if !slices.Contains(readEverySecret[chart.Name], role) {
						t.Errorf("ClusterRole %s may read every Secret, Infisical's root key and the signing keys included", role)
					}
				}
			}
		})
	}
}

type webhook struct {
	pod  endpoint
	port int
}

// webhooks finds the pods and ports that the chart's admission webhooks lead the API server to.
func (r rendered) webhooks(t *testing.T, namespace string) []webhook {
	t.Helper()
	var found []webhook
	for _, configuration := range append(r.all("ValidatingWebhookConfiguration"), r.all("MutatingWebhookConfiguration")...) {
		hooks, _ := get(configuration, "webhooks").([]any)
		for _, hook := range hooks {
			service := r.find(t, "Service", str(hook, "clientConfig", "service", "name"))
			ports, _ := get(service, "spec", "ports").([]any)
			target := get(ports[0], "targetPort")
			selector, _ := get(service, "spec", "selector").(map[string]any)
			for _, deployment := range r.all("Deployment") {
				labels, _ := get(deployment, "spec", "template", "metadata", "labels").(map[string]any)
				pod := endpoint{namespace: namespace, labels: map[string]string{}}
				for key, value := range labels {
					pod.labels[key], _ = value.(string)
				}
				if !labelsMatch(selector, pod.labels) {
					continue
				}
				containers, _ := deployment.podSpec()["containers"].([]any)
				for _, container := range containers {
					open, _ := get(container, "ports").([]any)
					for _, port := range open {
						number, _ := get(port, "containerPort").(int)
						if target == number || target == str(port, "name") {
							found = append(found, webhook{pod, number})
						}
					}
				}
			}
		}
	}
	if len(found) == 0 && len(r.all("ValidatingWebhookConfiguration")) > 0 {
		t.Error("the chart has webhooks, but no pod that serves them was found")
	}
	return found
}

// withoutMemoryRequest names the long-running containers that do not say how much memory they take.
func (r rendered) withoutMemoryRequest() []string {
	type running struct {
		name string
		spec any
	}
	var all []running
	for _, o := range r {
		switch o.kind() {
		case "Deployment", "StatefulSet", "DaemonSet":
			containers, _ := o.podSpec()["containers"].([]any)
			for _, container := range containers {
				all = append(all, running{o.kind() + " " + o.name() + " " + str(container, "name"), container})
			}
		case "Prometheus":
			all = append(all, running{o.kind() + " " + o.name(), o["spec"]})
		}
	}
	var missing []string
	for _, container := range all {
		if get(container.spec, "resources", "requests", "memory") == nil {
			missing = append(missing, container.name)
		}
	}
	return missing
}

// alerts names every alert of the rendered PrometheusRules.
func (r rendered) alerts() []string {
	var names []string
	for _, rule := range r.all("PrometheusRule") {
		groups, _ := get(rule, "spec", "groups").([]any)
		for _, group := range groups {
			rules, _ := get(group, "rules").([]any)
			for _, one := range rules {
				if name := str(one, "alert"); name != "" {
					names = append(names, name)
				}
			}
		}
	}
	return names
}

// monitoringVolumes says where each monitoring database claims its volume, by chart.
var monitoringVolumes = map[string]struct {
	kind, name string
	path       []string
}{
	"kube-prometheus-stack": {"Prometheus", "kube-prometheus-stack-prometheus", []string{"spec", "storage", "volumeClaimTemplate"}},
	"loki":                  {"StatefulSet", "loki", []string{"spec", "volumeClaimTemplates"}},
	"tempo":                 {"StatefulSet", "tempo", []string{"spec", "volumeClaimTemplates"}},
}

// readEverySecret names the ClusterRoles, by chart, that need the cluster's Secrets: the operators write them.
var readEverySecret = map[string][]string{
	"cert-manager": {
		"cert-manager-cainjector", "cert-manager-controller-certificates", "cert-manager-controller-challenges",
		"cert-manager-controller-clusterissuers", "cert-manager-controller-issuers", "cert-manager-controller-orders",
	},
	"cloudnative-pg":             {"cloudnative-pg"},
	"barman-cloud":               {"barman-cloud-plugin-barman-cloud"},
	"infisical-secrets-operator": {"infisical-secre-manager-role"},
	"kube-prometheus-stack":      {"kube-prometheus-stack-operator"},
}

// readersOfEverySecret returns the ClusterRoles bound across the cluster that may read Secrets.
func (r rendered) readersOfEverySecret() []string {
	bound := map[string]bool{}
	for _, o := range r {
		if o.kind() == "ClusterRoleBinding" {
			bound[str(o, "roleRef", "name")] = true
		}
	}
	var readers []string
	for _, o := range r {
		rules, _ := get(o, "rules").([]any)
		if o.kind() != "ClusterRole" || !bound[o.name()] {
			continue
		}
		if slices.ContainsFunc(rules, func(rule any) bool {
			resources := stringList(get(rule, "resources"))
			return slices.Contains(resources, "secrets") || slices.Contains(resources, "*")
		}) {
			readers = append(readers, o.name())
		}
	}
	return readers
}

func writeYAML(t *testing.T, value any) string {
	t.Helper()
	data, err := yaml.Marshal(value)
	if err != nil {
		t.Fatal(err)
	}
	file := filepath.Join(t.TempDir(), "values.yaml")
	if err := os.WriteFile(file, data, 0o600); err != nil {
		t.Fatal(err)
	}
	return file
}

func run(t *testing.T, name string, args ...string) []byte {
	t.Helper()
	command := exec.CommandContext(t.Context(), name, args...)
	var stderr bytes.Buffer
	command.Stderr = &stderr
	output, err := command.Output()
	if err != nil {
		t.Fatalf("%s %s: %v\n%s%s", name, strings.Join(args, " "), err, output, stderr.Bytes())
	}
	return output
}
