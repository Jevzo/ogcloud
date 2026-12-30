package deploytest

import (
	"fmt"
	"maps"
	"slices"
	"strconv"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"
	"k8s.io/apimachinery/pkg/api/resource"

	"github.com/jevzo/ogcloud/data-plane/bootstrap"
)

// workloads are the pods the release runs itself, subcharts included.
func (r rendered) workloads() []object {
	return slices.Concat(r.all("Deployment"), r.all("StatefulSet"), r.all("Job"), r.all("CronJob"))
}

// mountsToken tells whether pod gets a service-account token automounted, by its own setting or its account's.
func (r rendered) mountsToken(pod map[string]any) bool {
	if setting, ok := pod["automountServiceAccountToken"].(bool); ok {
		return setting
	}
	account := str(pod, "serviceAccountName")
	for _, o := range r.all("ServiceAccount") {
		if o.name() == account {
			return get(o, "automountServiceAccountToken") != false
		}
	}
	return true
}

func (o object) podSpec() map[string]any {
	if o.kind() == "CronJob" {
		spec, _ := get(o, "spec", "jobTemplate", "spec", "template", "spec").(map[string]any)
		return spec
	}
	spec, _ := get(o, "spec", "template", "spec").(map[string]any)
	return spec
}

func (r rendered) all(kind string) []object {
	var matching []object
	for _, o := range r {
		if o.kind() == kind {
			matching = append(matching, o)
		}
	}
	return matching
}

func TestPlatformPodsRunRestrictedWithResources(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			for _, workload := range objects.workloads() {
				pod := workload.podSpec()
				where := workload.kind() + " " + workload.name()
				if get(pod, "securityContext", "runAsNonRoot") != true || get(pod, "securityContext", "runAsUser") != 1000 {
					t.Errorf("%s does not run as uid 1000", where)
				}
				if objects.mountsToken(pod) {
					t.Errorf("%s automounts a service-account token", where)
				}
				if str(pod, "priorityClassName") != "ogcloud-platform" && !preInstallHook(workload) {
					t.Errorf("%s has priority %q, want ogcloud-platform (D-0056)", where, str(pod, "priorityClassName"))
				}
				containers, _ := pod["containers"].([]any)
				for _, container := range containers {
					// Jobs run to completion; only long-running containers need probes.
					longRunning := workload.kind() != "Job" && workload.kind() != "CronJob"
					checkContainer(t, where+" "+str(container, "name"), container, longRunning)
				}
			}
		})
	}
}

// A CPU limit slows a pod down while the node has time to spare, so none is set; SeaweedFS's chart brings one.
func TestNoPlatformPodHasACPULimit(t *testing.T) {
	for _, workload := range render(t, minikubeValues, k3sValues).workloads() {
		containers, _ := workload.podSpec()["containers"].([]any)
		for _, container := range containers {
			if limit := get(container, "resources", "limits", "cpu"); limit != nil {
				t.Errorf("%s %s may use only %v CPUs", workload.kind(), workload.name(), limit)
			}
		}
	}
}

// The operators make these pods; a container without a request is the first to go on a full node (D-0299).
func TestTheOperatorsPodsRequestMemory(t *testing.T) {
	objects := render(t, minikubeValues)
	kafka := objects.find(t, "Kafka", "ogcloud")
	for name, spec := range map[string]any{
		"Kafka's nodes":            get(objects.find(t, "KafkaNodePool", "nodes"), "spec"),
		"Strimzi's topic operator": get(kafka, "spec", "entityOperator", "topicOperator"),
		"Strimzi's user operator":  get(kafka, "spec", "entityOperator", "userOperator"),
		"PostgreSQL":               get(objects.find(t, "Cluster", "ogcloud-postgres"), "spec"),
	} {
		if get(spec, "resources", "requests", "memory") == nil {
			t.Errorf("%s requests no memory", name)
		}
	}
}

func checkContainer(t *testing.T, where string, container any, long bool) {
	t.Helper()
	security := get(container, "securityContext")
	if get(security, "readOnlyRootFilesystem") != true || get(security, "allowPrivilegeEscalation") != false {
		t.Errorf("%s is not read-only and unprivileged", where)
	}
	if drop, _ := get(security, "capabilities", "drop").([]any); len(drop) != 1 || drop[0] != "ALL" {
		t.Errorf("%s keeps capabilities", where)
	}
	if get(container, "resources", "requests", "memory") == nil || get(container, "resources", "limits", "memory") == nil {
		t.Errorf("%s has no memory request and limit", where)
	}
	// Without a readiness probe, a container is ready once its startup probe succeeded.
	ready := get(container, "readinessProbe") != nil || get(container, "startupProbe") != nil
	if long && (!ready || get(container, "livenessProbe") == nil) {
		t.Errorf("%s has no probes for being ready and alive", where)
	}
}

// Such a check starts a program in the container each time, which costs the node far more than its answer (D-0381).
// Only a startup probe may ask often, since it ends.
func TestChecksThatStartAProgramAreRare(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			for _, workload := range objects.workloads() {
				containers, _ := workload.podSpec()["containers"].([]any)
				for _, container := range containers {
					for _, probe := range []string{"readinessProbe", "livenessProbe"} {
						if get(container, probe, "exec") != nil {
							checkRare(t, workload.kind()+" "+workload.name()+" "+str(container, "name"), container, probe)
						}
					}
				}
			}
			// Strimzi runs scripts of its own for both.
			kafka := get(objects.find(t, "Kafka", "ogcloud"), "spec", "kafka")
			checkRare(t, "Kafka", kafka, "readinessProbe")
			checkRare(t, "Kafka", kafka, "livenessProbe")
		})
	}
}

func checkRare(t *testing.T, where string, container any, probe string) {
	t.Helper()
	const rare = 20
	if period, _ := get(container, probe, "periodSeconds").(int); period < rare {
		t.Errorf("%s: its %s starts a program every %d s, want at least %d s between them", where, probe, period, rare)
	}
}

func TestOnlyTheGatewayMayCallTheController(t *testing.T) {
	config := str(render(t, minikubeValues).find(t, "ConfigMap", "ogcloud-controller"), "data", "application.yaml")
	if !containsLine(config, "- system:serviceaccount:ogcloud:ogcloud-gateway") {
		t.Errorf("the controller's allowed callers are not the gateway's account:\n%s", config)
	}
}

// Hooks after install wait for what only `bootstrap infisical` creates, the synced secrets, so it must run first;
// Helm runs hooks one at a time, lowest weight first.
func TestBootstrapRunsBeforeEveryOtherPostInstallHook(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			weight := func(o object) int {
				w, _ := strconv.Atoi(str(o, "metadata", "annotations", "helm.sh/hook-weight"))
				return w
			}
			objects := render(t, values)
			bootstrap := weight(objects.find(t, "Job", "ogcloud-bootstrap-infisical"))
			for _, o := range objects {
				hook := str(o, "metadata", "annotations", "helm.sh/hook")
				if o.name() != "ogcloud-bootstrap-infisical" && strings.Contains(hook, "post-install") && weight(o) <= bootstrap {
					t.Errorf("%s %s runs after install with weight %d, not after bootstrap (%d)", o.kind(), o.name(), weight(o), bootstrap)
				}
			}
		})
	}
}

// A node drain may take only one pod at a time from a workload that runs several.
func TestWorkloadsWithSeveralPodsHaveADisruptionBudget(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			budgets := objects.all("PodDisruptionBudget")
			for _, workload := range append(objects.all("Deployment"), objects.all("StatefulSet")...) {
				replicas, _ := get(workload, "spec", "replicas").(int)
				if replicas < 2 {
					continue
				}
				labels, _ := get(workload, "spec", "template", "metadata", "labels").(map[string]any)
				covered := false
				for _, budget := range budgets {
					selector := get(budget, "spec", "selector")
					stringLabels := map[string]string{}
					for key, value := range labels {
						stringLabels[key], _ = value.(string)
					}
					covered = covered || (selects(t, selector, stringLabels) && get(budget, "spec", "maxUnavailable") == 1)
				}
				if !covered {
					t.Errorf("%s %s runs %d pods without a budget of one", workload.kind(), workload.name(), replicas)
				}
			}
		})
	}
}

func preInstallHook(o object) bool {
	return strings.Contains(str(o, "metadata", "annotations", "helm.sh/hook"), "pre-install")
}

// Helm runs pre-install hooks before it creates the release's other resources, so a hook's pod may use only what
// other pre-install hooks create; anything else would leave it pending forever and the install with it.
func TestPreInstallHooksUseOnlyWhatExistsBeforeTheRelease(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			early := map[string]bool{}
			for _, o := range objects {
				if preInstallHook(o) {
					early[o.kind()+"/"+o.name()] = true
				}
			}
			for _, job := range objects.all("Job") {
				if !preInstallHook(job) {
					continue
				}
				pod := job.podSpec()
				needs := []string{"ServiceAccount/" + str(pod, "serviceAccountName")}
				if class := str(pod, "priorityClassName"); class != "" {
					needs = append(needs, "PriorityClass/"+class)
				}
				volumes, _ := get(pod, "volumes").([]any)
				for _, volume := range volumes {
					if name := str(volume, "configMap", "name"); name != "" {
						needs = append(needs, "ConfigMap/"+name)
					}
					if name := str(volume, "secret", "secretName"); name != "" {
						needs = append(needs, "Secret/"+name)
					}
				}
				for _, need := range needs {
					if !early[need] {
						t.Errorf("pre-install Job %s needs %s, which Helm creates only after the hooks", job.name(), need)
					}
				}
			}
		})
	}
}

// Kubernetes resolves a probe's named port among its own container's ports only; any other name leaves the
// probe unable to run and the pod never ready.
func TestProbesNameOnlyTheirContainersPorts(t *testing.T) {
	for _, values := range valueSets(t) {
		for _, workload := range render(t, values).workloads() {
			containers, _ := get(workload.podSpec(), "containers").([]any)
			for _, container := range containers {
				var names []string
				ports, _ := get(container, "ports").([]any)
				for _, port := range ports {
					names = append(names, str(port, "name"))
				}
				for _, probe := range []string{"startupProbe", "readinessProbe", "livenessProbe"} {
					for _, handler := range []string{"httpGet", "tcpSocket", "grpc"} {
						if port, named := get(container, probe, handler, "port").(string); named && !slices.Contains(names, port) {
							t.Errorf("%s: %s %s container %s: %s names port %q, which the container does not declare",
								values, workload.kind(), workload.name(), str(container, "name"), probe, port)
						}
					}
				}
			}
		}
	}
}

// A migration that is cut off starts over with the next pod, so an API that is killed for it never comes up.
func TestTheAPIHasTimeToMigrateItsDatabase(t *testing.T) {
	api := firstContainer(t, render(t, hetznerValues).find(t, "Deployment", "ogcloud-api"))
	period, _ := get(api, "startupProbe", "periodSeconds").(int)
	attempts, _ := get(api, "startupProbe", "failureThreshold").(int)
	if seconds := period * attempts; seconds < 1800 {
		t.Errorf("the API gets %d s to start, want half an hour", seconds)
	}
}

// cert-manager writes PKCS#1 or SEC1 keys by default, which Java's PEM keystores, Kafka's among them, refuse.
func TestEveryCertificateKeyIsPKCS8(t *testing.T) {
	for _, values := range valueSets(t) {
		for _, certificate := range render(t, values).all("Certificate") {
			if got := str(certificate, "spec", "privateKey", "encoding"); got != "PKCS8" {
				t.Errorf("%s: Certificate %s has key encoding %q, want PKCS8", values, certificate.name(), got)
			}
		}
	}
}

// Kubernetes' service links put <SERVICE>_PORT=tcp://… into every pod, which Spring's relaxed binding reads as
// ogcloud.<service>.port: ogcloud-valkey's broke both Spring services.
func TestPodsGetNoServiceLinks(t *testing.T) {
	for _, values := range valueSets(t) {
		for _, workload := range render(t, values).workloads() {
			if get(workload.podSpec(), "enableServiceLinks") != false {
				t.Errorf("%s: %s %s keeps service links", values, workload.kind(), workload.name())
			}
		}
	}
}

// Proxies check players with Mojang on every install but the minikube dev profile, where bots join without accounts
// (D-0162).
func TestProxiesAreOnlineUnlessTheDevProfileTurnsItOff(t *testing.T) {
	config := func(values ...string) string {
		return str(render(t, values...).find(t, "ConfigMap", "ogcloud-controller"), "data", "application.yaml")
	}
	for _, values := range valueSets(t) {
		if !containsLine(config(values), "proxy-online-mode: true") {
			t.Errorf("%s: proxies are not in online mode", values)
		}
	}
	if !containsLine(config(minikubeValues, "../../deploy/dev/values.yaml"), "proxy-online-mode: false") {
		t.Error("the dev profile's proxies are in online mode")
	}
}

// The controller's RBAC allows each call it makes; a missing verb fails at run time only. It patches a game pod's
// safe-to-evict annotation when its players come or go (D-0047), and fabric8's leader election patches its Lease.
func TestTheControllerMayMakeEveryCallItMakes(t *testing.T) {
	objects := render(t, minikubeValues)
	for _, want := range []struct {
		role, resource string
		verbs          []string
	}{
		{"ogcloud-controller", "pods", []string{"get", "list", "watch", "create", "delete", "patch"}},
		{"ogcloud-controller", "persistentvolumeclaims", []string{"get", "list", "watch", "create", "patch", "delete"}},
		{"ogcloud-controller-leader", "leases", []string{"get", "create", "update", "patch"}},
	} {
		rules, _ := get(objects.find(t, "Role", want.role), "rules").([]any)
		for _, verb := range want.verbs {
			if !slices.ContainsFunc(rules, func(rule any) bool {
				return slices.Contains(stringList(get(rule, "resources")), want.resource) &&
					slices.Contains(stringList(get(rule, "verbs")), verb)
			}) {
				t.Errorf("Role %s does not let the controller %s %s", want.role, verb, want.resource)
			}
		}
	}
}

func loadBalancerEnv(t *testing.T, objects rendered) map[string]string {
	t.Helper()
	return podEnv(t, firstContainer(t, objects.find(t, "Deployment", "ogcloud-loadbalancer")), nil)
}

// The load balancer's per-address limits keep its own defaults unless set (D-0118); load runs raise them, since a
// test host's bots share one address (D-0175).
func TestTheLoadBalancerTakesOnlyTheLimitsItIsGiven(t *testing.T) {
	limits := func(values ...string) map[string]string {
		t.Helper()
		env := loadBalancerEnv(t, render(t, values...))
		set := map[string]string{}
		for _, name := range []string{"OGCLOUD_LB_MAX_OPEN_PER_IP", "OGCLOUD_LB_NEW_PER_SECOND", "OGCLOUD_LB_NEW_BURST"} {
			if value, ok := env[name]; ok {
				set[name] = value
			}
		}
		return set
	}
	if set := limits(minikubeValues); len(set) != 0 {
		t.Errorf("the chart sets limits nobody asked for: %v", set)
	}
	raised := valuesFile(t, "loadbalancer: {limits: {openPerAddress: 1000, newBurst: 500}}\n")
	if set := limits(minikubeValues, raised); !maps.Equal(set, map[string]string{
		"OGCLOUD_LB_MAX_OPEN_PER_IP": "1000", "OGCLOUD_LB_NEW_BURST": "500",
	}) {
		t.Errorf("raised limits = %v", set)
	}
}

// A live install has to be able to say more in its logs, or wait longer, without anybody editing its Deployments.
func TestTheGoProgramsTakeTheirSettingsFromTheValues(t *testing.T) {
	set := valuesFile(t, `
gateway: {settings: {logLevel: debug, queueSize: 512, pushTimeout: 20m}}
loadbalancer: {settings: {logLevel: warn, handshakeTimeout: 8s, clientTimeout: 45s, maxPacketBytes: 1048576}, limits: {newBurst: 40}}
bootstrap: {logLevel: debug}
backup:
  enabled: true
  s3: {endpoint: https://hel1.example.com, bucket: backups}
  templates: {settings: {logLevel: debug, timeout: 4h}}
controller: {pods: {loaderLogLevel: debug, staticSaveInterval: 0s, staticTerminationGracePeriod: 1h}}
`)
	objects := render(t, minikubeValues, set)

	for _, tt := range []struct {
		kind, name string
		want       map[string]string
	}{
		{"Deployment", "ogcloud-gateway", map[string]string{
			"OGCLOUD_LOG_LEVEL": "debug", "OGCLOUD_GATEWAY_QUEUE_SIZE": "512", "OGCLOUD_GATEWAY_PUSH_TIMEOUT": "20m",
		}},
		{"Deployment", "ogcloud-loadbalancer", map[string]string{
			"OGCLOUD_LOG_LEVEL": "warn", "OGCLOUD_LB_HANDSHAKE_TIMEOUT": "8s", "OGCLOUD_LB_NEW_BURST": "40", "OGCLOUD_LB_MAX_PACKET_BYTES": "1048576",
			"OGCLOUD_LB_CLIENT_TIMEOUT": "45s",
		}},
		{"Job", "ogcloud-bootstrap-infisical", map[string]string{"OGCLOUD_LOG_LEVEL": "debug"}},
		{"CronJob", "ogcloud-backup-templates", map[string]string{"OGCLOUD_LOG_LEVEL": "debug", "OGCLOUD_BACKUP_TIMEOUT": "4h"}},
	} {
		env := podEnv(t, firstContainer(t, objects.find(t, tt.kind, tt.name)), nil)
		for name, want := range tt.want {
			if env[name] != want {
				t.Errorf("%s: %s = %q, want %q", tt.name, name, env[name], want)
			}
		}
	}
	config := str(objects.find(t, "ConfigMap", "ogcloud-controller"), "data", "application.yaml")
	for _, setting := range []string{"loader-log-level: debug", "static-save-interval: 0s", "static-termination-grace-period: 1h"} {
		if !strings.Contains(config, setting) {
			t.Errorf("the controller's config lacks %q:\n%s", setting, config)
		}
	}
}

func TestAReplacedLoadBalancerKeepsItsPlayers(t *testing.T) {
	half := valuesFile(t, "loadbalancer: {drainSeconds: 1800}\n")
	for _, tt := range []struct {
		values []string
		drain  string
		grace  int
	}{{[]string{hetznerValues}, "3600s", 3645}, {[]string{hetznerValues, half}, "1800s", 1845}} {
		objects := render(t, tt.values...)
		// Beside the players' time it needs what every service gets to stop, or it is killed before their time is up.
		if grace, _ := objects.find(t, "Deployment", "ogcloud-loadbalancer").podSpec()["terminationGracePeriodSeconds"].(int); grace != tt.grace {
			t.Errorf("killed after %d seconds, want %d", grace, tt.grace)
		}
		if got := loadBalancerEnv(t, objects)["OGCLOUD_LB_DRAIN_TIMEOUT"]; got != tt.drain {
			t.Errorf("keeps players for %q, want %s", got, tt.drain)
		}
		if grace, _ := objects.find(t, "Deployment", "ogcloud-gateway").podSpec()["terminationGracePeriodSeconds"].(int); grace != 45 {
			t.Errorf("the gateway may take %d seconds to stop, want 45", grace)
		}
	}
}

// On k3s players come under their own addresses, so the limits are the load balancer's own again (D-0310); the k3d
// clusters raise them for the bots, which all come from one.
func TestOnK3sTheMinecraftServiceKeepsPlayersAddresses(t *testing.T) {
	const k3dValues = "../../deploy/k3s/k3d.yaml"
	k3s := render(t, minikubeValues, k3sValues)
	if got := get(k3s.find(t, "Service", "ogcloud-loadbalancer"), "spec", "externalTrafficPolicy"); got != "Local" {
		t.Errorf("externalTrafficPolicy = %v, want Local", got)
	}
	if got := loadBalancerEnv(t, k3s)["OGCLOUD_LB_MAX_OPEN_PER_IP"]; got != "" {
		t.Errorf("one address may hold %s connections, want the default", got)
	}
	if got := loadBalancerEnv(t, render(t, minikubeValues, k3sValues, k3dValues))["OGCLOUD_LB_MAX_OPEN_PER_IP"]; got == "" {
		t.Error("the bots of a k3d cluster share one player's limits")
	}
	render(t, minikubeValues, k3sValues, k3dValues, "../../deploy/k3s/bots.yaml")
}

// A load run admits only its own host to the Minecraft port (D-0175); by default the Service admits everyone.
func TestTheMinecraftServiceAdmitsOnlyTheGivenSources(t *testing.T) {
	ranges := func(values ...string) []string {
		t.Helper()
		return stringList(get(render(t, values...).find(t, "Service", "ogcloud-loadbalancer"), "spec", "loadBalancerSourceRanges"))
	}
	if got := ranges(minikubeValues); len(got) != 0 {
		t.Errorf("the Service limits its sources unasked: %v", got)
	}
	limited := valuesFile(t, "loadbalancer: {service: {sourceRanges: [198.51.100.7/32]}}\n")
	if got := ranges(minikubeValues, limited); !slices.Equal(got, []string{"198.51.100.7/32"}) {
		t.Errorf("source ranges = %v", got)
	}
}

// k3s's ServiceLB reaches the Service by its cluster address, so a node port there is only a second public way in, past
// the Service's source ranges (D-0290). Hetzner's cloud controller sends players to the node port.
func TestOnlyHetznersMinecraftServiceKeepsItsNodePorts(t *testing.T) {
	nodePorts := func(values ...string) any {
		t.Helper()
		return get(render(t, values...).find(t, "Service", "ogcloud-loadbalancer"), "spec", "allocateLoadBalancerNodePorts")
	}
	if got := nodePorts(minikubeValues, k3sValues); got != false {
		t.Errorf("on k3s allocateLoadBalancerNodePorts = %v, want false", got)
	}
	if got := nodePorts(hetznerValues); got != nil {
		t.Errorf("on Hetzner allocateLoadBalancerNodePorts = %v, want it unset", got)
	}
}

// The load balancer requires a PROXY header from its trusted proxies (D-0118), so on Hetzner the cloud's load
// balancer must send one, or every player is refused.
func TestHetznersMinecraftLoadBalancerSendsTheProxyProtocol(t *testing.T) {
	service := render(t, hetznerValues).find(t, "Service", "ogcloud-loadbalancer")
	if got := str(service, "metadata", "annotations", "load-balancer.hetzner.cloud/uses-proxyprotocol"); got != "true" {
		t.Errorf("uses-proxyprotocol = %q, want true behind loadbalancer.trustedProxies", got)
	}
}

// The controller's lifecycle timeouts are chart values (D-0179); unset ones keep the controller's own defaults.
func TestTheControllerTakesOnlyTheLifecycleTimeoutsGiven(t *testing.T) {
	timeouts := func(values ...string) any {
		t.Helper()
		return get(controllerSettings(t, render(t, values...)), "ogcloud", "controller", "lifecycle", "timeouts")
	}
	if got := timeouts(minikubeValues); got != nil {
		t.Errorf("the chart sets timeouts nobody asked for: %v", got)
	}
	given := valuesFile(t, "controller: {lifecycle: {timeouts: {starting: 7m, transferGrace: 45s}}}\n")
	want := map[string]any{"starting": "7m", "transfer-grace": "45s"}
	if got, _ := timeouts(minikubeValues, given).(map[string]any); !maps.Equal(got, want) {
		t.Errorf("timeouts = %v, want %v", got, want)
	}
}

func controllerSettings(t *testing.T, objects rendered) map[string]any {
	t.Helper()
	return serviceSettings(t, objects, "ogcloud-controller")
}

// serviceSettings is a Spring service's application.yaml.
func serviceSettings(t *testing.T, objects rendered, service string) map[string]any {
	t.Helper()
	var settings map[string]any
	data := str(objects.find(t, "ConfigMap", service), "data", "application.yaml")
	if err := yaml.Unmarshal([]byte(data), &settings); err != nil {
		t.Fatalf("%s's application.yaml does not parse: %v", service, err)
	}
	return settings
}

func TestTheControllerTakesTheImportLimits(t *testing.T) {
	given := valuesFile(t, "controller: {imports: {maxSize: 2GB, maxFiles: 2000000}}\n")

	got, _ := get(controllerSettings(t, render(t, minikubeValues, given)), "ogcloud", "controller", "imports").(map[string]any)

	if want := (map[string]any{"max-size": "2GB", "max-files": 2000000}); !maps.Equal(got, want) {
		t.Errorf("imports = %v, want %v", got, want)
	}
}

func TestTheModerationLimitsReachTheServices(t *testing.T) {
	given := valuesFile(t, "moderation: {reports: {allowed: 5, window: 30m, reportableFor: 2h}, "+
		"files: {maxSize: 2GB, maxPerCase: 5}, caseFreedAfter: 1h}\n")
	objects := render(t, minikubeValues, given)

	api := serviceSettings(t, objects, "ogcloud-api")
	reports, _ := get(api, "ogcloud", "reports").(map[string]any)
	if want := (map[string]any{"allowed": 5, "window": "30m", "reportable-for": "2h"}); !maps.Equal(reports, want) {
		t.Errorf("reports = %v, want %v", reports, want)
	}
	files, _ := get(api, "ogcloud", "case-files").(map[string]any)
	if want := (map[string]any{"max-size": "2GB", "max-per-case": 5}); !maps.Equal(files, want) {
		t.Errorf("case-files = %v, want %v", files, want)
	}
	if away := get(controllerSettings(t, objects), "ogcloud", "controller", "cases", "holder-away-after"); away != "1h" {
		t.Errorf("holder-away-after = %v", away)
	}
}

// Without second accounts nothing is made to fingerprint addresses with, and what is there goes at the next cleanup.
func TestSecondAccountsCanBeSwitchedOff(t *testing.T) {
	const key = "CONTROLLER_ADDRESS_KEY"
	for _, on := range []bool{true, false} {
		objects := render(t, minikubeValues, valuesFile(t, fmt.Sprintf(
			"moderation: {secondAccounts: {enabled: %t, maxAccounts: 5}}\nretention: {addressFingerprints: 7d}\n", on)))

		made := slices.ContainsFunc(bootstrapConfig(t, objects).Infisical.Secrets, func(secret bootstrap.GeneratedSecret) bool {
			return secret.Name == key
		})
		if made != on {
			t.Errorf("enabled %t: %s is generated: %t", on, key, made)
		}
		controller := controllerSettings(t, objects)
		want, from := "0s", ""
		if on {
			want, from = "7d", syncedFrom(key)
		}
		if synced := syncedInto(t, objects, "ogcloud-controller-config")["ogcloud.controller.addresses.key"]; synced != from {
			t.Errorf("enabled %t: the controller gets its key from %q, want %q", on, synced, from)
		}
		if kept := get(controller, "ogcloud", "controller", "cleanup", "retention", "ages", "address"); kept != want {
			t.Errorf("enabled %t: fingerprints are kept for %v, want %s", on, kept, want)
		}
		for service, settings := range map[string]map[string]any{
			"controller": controller, "api": serviceSettings(t, objects, "ogcloud-api"),
		} {
			if most := get(settings, "ogcloud", "second-accounts", "max-accounts"); most != 5 {
				t.Errorf("the %s's max-accounts = %v", service, most)
			}
		}
	}
}

// An install's own Spring settings merge into the chart's, so a key named in both is one key: Spring rejects a
// document with a key twice, and the chart's settings must not be lost either.
func TestTheServicesOwnSettingsMergeIntoTheCharts(t *testing.T) {
	extra := valuesFile(t, "api: {config: {ogcloud: {templates: {max-upload-size: 1GB}, rate-limits: {strict: {per-minute: 5}}}}}\n"+
		"controller: {config: {ogcloud: {controller: {provisioner: {rate: 2}}}}}\n")
	objects := render(t, minikubeValues, extra)
	for service, want := range map[string][]string{
		"ogcloud-api":        {"web", "auth", "rate-limits"},
		"ogcloud-controller": {"controller", "kafka", "valkey"},
	} {
		config := serviceSettings(t, objects, service)
		for _, key := range want {
			if get(config, "ogcloud", key) == nil {
				t.Errorf("%s's application.yaml lost ogcloud.%s", service, key)
			}
		}
	}
	var api map[string]any
	if err := yaml.Unmarshal([]byte(str(objects.find(t, "ConfigMap", "ogcloud-api"), "data", "application.yaml")), &api); err == nil {
		if got := get(api, "ogcloud", "templates", "max-upload-size"); got != "1GB" {
			t.Errorf("api.config did not override max-upload-size: %v", got)
		}
	}
}

// A PostgreSQL machine that dies ends no connection, and the driver waits for an answer without limit by default: the
// controller's loop that asked would stand still for good while the process keeps its Lease.
func TestTheServicesGiveUpOnADeadDatabase(t *testing.T) {
	objects := render(t, minikubeValues)
	configOf := func(service string) map[string]any {
		var config map[string]any
		if err := yaml.Unmarshal([]byte(str(objects.find(t, "ConfigMap", service), "data", "application.yaml")), &config); err != nil {
			t.Fatal(err)
		}
		return config
	}
	for _, service := range []string{"ogcloud-api", "ogcloud-controller"} {
		url, _ := get(configOf(service), "spring", "datasource", "url").(string)
		for _, option := range []string{"socketTimeout=60", "tcpKeepAlive=true"} {
			if !strings.Contains(url, option) {
				t.Errorf("%s's JDBC URL lacks %s", service, option)
			}
		}
	}
	// A migration cut off after a minute would start over with every restart, for ever.
	migrations, _ := get(configOf("ogcloud-api"), "spring", "flyway", "url").(string)
	if !strings.Contains(migrations, "sslmode=verify-full") || strings.Contains(migrations, "socketTimeout") {
		t.Errorf("migrations connect through %q", migrations)
	}
}

// Age alone does not bound a topic: a plugin may publish 12 MB a second (D-0116), and k3s's local volumes enforce no
// size, so Kafka would fill the node's disk (D-0287).
func TestKafkaNeverOutgrowsItsVolume(t *testing.T) {
	for _, values := range []string{hetznerValues, minikubeValues} {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			config := get(objects.find(t, "Kafka", "ogcloud"), "spec", "kafka", "config")
			volume := resource.MustParse(str(objects.find(t, "KafkaNodePool", "nodes"), "spec", "storage", "size"))
			// Kafka keeps the segment it writes on top of the limit.
			perPartition := number(t, config, "log.retention.bytes") + number(t, config, "log.segment.bytes")
			partitions := 0
			for _, topic := range objects.all("KafkaTopic") {
				partitions += number(t, get(topic, "spec"), "partitions")
				if overrides, _ := get(topic, "spec", "config").(map[string]any); overrides["retention.bytes"] != nil || overrides["segment.bytes"] != nil {
					t.Errorf("%s has a limit of its own", topic.name())
				}
			}
			if used, room := int64(partitions)*int64(perPartition), volume.Value()*8/10; partitions == 0 || used > room || used < room*9/10 {
				t.Errorf("%d partitions may take %d bytes of the %d meant for them", partitions, used, room)
			}
		})
	}
}

func number(t *testing.T, from any, key string) int {
	t.Helper()
	value, ok := get(from, key).(int)
	if !ok {
		t.Fatalf("%s is %v", key, get(from, key))
	}
	return value
}

// kube-proxy rewrites a node port's client to the node's own address in the pod network unless the policy is Local, so
// the PROXY headers of Hetzner's load balancer would come from an address nobody trusts, and every player be refused.
func TestHetznersLoadBalancersReachThePodsUnderTheirOwnAddress(t *testing.T) {
	if got := get(render(t, hetznerValues).find(t, "Service", "ogcloud-loadbalancer"), "spec", "externalTrafficPolicy"); got != "Local" {
		t.Errorf("the Minecraft Service's externalTrafficPolicy = %v, want Local", got)
	}
	for _, chart := range loadPlatformDeps(t).Charts {
		if chart.Name != "traefik" {
			continue
		}
		if got := get(chart.Targets, "hetzner", "service", "spec", "externalTrafficPolicy"); got != "Local" {
			t.Errorf("Traefik's externalTrafficPolicy on Hetzner = %v, want Local", got)
		}
	}
}
