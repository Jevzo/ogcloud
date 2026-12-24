package deploytest

import (
	"fmt"
	"reflect"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"
)

const bedrockValues = chartDir + "/ci/bedrock.yaml"

func TestWithoutBedrockNothingOfItIsInstalled(t *testing.T) {
	objects := render(t, minikubeValues)

	for _, o := range objects {
		if strings.Contains(o.name(), "geyser") || strings.Contains(o.name(), "floodgate") || strings.Contains(o.name(), "bedrock") {
			t.Errorf("%s %s is rendered", o.kind(), o.name())
		}
	}
	if ports := servicePorts(objects.find(t, "Service", "ogcloud-loadbalancer")); fmt.Sprint(ports) != "[minecraft]" {
		t.Errorf("the load balancer's Service has %v", ports)
	}
	for _, secret := range bootstrapConfig(t, objects).Infisical.Secrets {
		if secret.Name == "FLOODGATE_KEY" || secret.Name == "GEYSER_IDENTITY" {
			t.Errorf("bootstrap makes %s", secret.Name)
		}
	}
}

// The load balancer hands a join to one pod, whose answer sends the player to that pod's own UDP port.
func TestEachGeyserIsReachedAtThePortItAdvertises(t *testing.T) {
	objects := render(t, bedrockValues)
	replicas, _ := get(objects.find(t, "StatefulSet", "ogcloud-geyser"), "spec", "replicas").(int)
	if replicas != 2 {
		t.Fatalf("%d Geysers, want 2", replicas)
	}
	for index := range replicas {
		service := objects.find(t, "Service", fmt.Sprintf("ogcloud-geyser-%d", index))
		if got := str(service, "spec", "selector", "apps.kubernetes.io/pod-index"); got != fmt.Sprint(index) {
			t.Errorf("Service %d selects pod %q", index, got)
		}
		// The player's own address, and no detour over a node Geyser does not run on.
		if got := str(service, "spec", "externalTrafficPolicy"); got != "Local" {
			t.Errorf("Service %d has externalTrafficPolicy %q", index, got)
		}
		// A Geyser too slow for its readiness probe still has players on it.
		if get(service, "spec", "publishNotReadyAddresses") != true {
			t.Errorf("Service %d drops the players of a Geyser that is not ready", index)
		}
		ports, _ := get(service, "spec", "ports").([]any)
		if len(ports) != 1 || str(ports[0], "protocol") != "UDP" {
			t.Fatalf("Service %d has ports %v", index, ports)
		}
		want := fmt.Sprintf("[203.0.113.7:%v [2001:db8::7]:%[1]v]", get(ports[0], "nodePort"))
		config := geyserConfig(t, objects, index)
		if got := fmt.Sprint(get(config, "bedrock", "signaling", "advertise-addresses")); got != want {
			t.Errorf("Geyser %d advertises %s, want %s", index, got, want)
		}
	}
	joins := objects.find(t, "Service", "ogcloud-geyser")
	if got := loadBalancerEnv(t, objects)["OGCLOUD_LB_GEYSERS"]; got != joins.name()+":19132" || str(joins, "spec", "clusterIP") != "None" {
		t.Errorf("the load balancer looks Geysers up at %q", got)
	}
	if get(joins, "spec", "publishNotReadyAddresses") == true {
		t.Error("joins go to a Geyser that is not ready")
	}
}

// Every player is connected through the load balancer, so its restart drops them all.
func TestAnotherGeyserDoesNotRestartTheLoadBalancer(t *testing.T) {
	two := render(t, bedrockValues).find(t, "Deployment", "ogcloud-loadbalancer")
	three := render(t, bedrockValues, valuesFile(t, "bedrock: {replicas: 3}")).find(t, "Deployment", "ogcloud-loadbalancer")

	if !reflect.DeepEqual(get(two, "spec", "template"), get(three, "spec", "template")) {
		t.Error("the load balancer's pods change with the number of Geysers")
	}
}

// Whoever reaches the internal port may name any address as the player's (D-0286).
func TestGeysersLoginPortIsNotPublic(t *testing.T) {
	objects := render(t, bedrockValues)

	if ports := servicePorts(objects.find(t, "Service", "ogcloud-loadbalancer")); fmt.Sprint(ports) != "[minecraft bedrock]" {
		t.Errorf("the public Service has %v", ports)
	}
	internal := objects.find(t, "Service", "ogcloud-loadbalancer-internal")
	if kind := str(internal, "spec", "type"); kind != "" && kind != "ClusterIP" {
		t.Errorf("the internal Service is a %s", kind)
	}
	java := get(geyserConfig(t, objects, 0), "java")
	if str(java, "address") != internal.name() || get(java, "port") != 25566 || str(java, "auth-type") != "floodgate" {
		t.Errorf("Geyser logs in with %v", java)
	}
	for _, f := range []flow{
		tcp(internet, loadbalancer, 19132, true, "Bedrock clients join from anywhere"),
		tcp(internet, loadbalancer, 25566, false, "only Geyser names its players' addresses"),
		tcp(proxy, loadbalancer, 25566, false, "only Geyser names its players' addresses"),
		tcp(geyser, loadbalancer, 25566, true, "Geyser logs its players in"),
		tcp(loadbalancer, geyser, 19132, true, "the load balancer passes joins on"),
		tcp(internet, geyser, 19132, false, "joins come through the load balancer's limits"),
		{internet, geyser, 19133, "UDP", true, "players play straight at Geyser"},
		tcp(geyser, internet, 443, true, "Geyser asks Xbox and GeyserMC"),
		tcp(geyser, proxy, 25565, false, "Geyser goes through the load balancer"),
		tcp(geyser, appValkey, 6379, false, "Geyser holds no infrastructure access"),
		tcp(geyser, privateHost, 443, false, "the public egress excludes private ranges"),
	} {
		if got := objects.allows(t, f.from, f.to, f.port, f.protocol); got != f.allowed {
			t.Errorf("%s -> %s :%d allowed %v, want %v: %s", describe(f.from), describe(f.to), f.port, got, f.allowed, f.why)
		}
	}
}

func TestBedrockJoinsUseThePublicIssuersCertificate(t *testing.T) {
	objects := render(t, bedrockValues)

	names, _ := get(objects.find(t, "Certificate", "ogcloud-bedrock"), "spec", "dnsNames").([]any)
	if fmt.Sprint(names) != "[play.example.com]" {
		t.Errorf("the certificate names %v", names)
	}
	volumes, _ := objects.find(t, "Deployment", "ogcloud-loadbalancer").podSpec()["volumes"].([]any)
	optional := false
	for _, volume := range volumes {
		optional = optional || str(volume, "secret", "secretName") == "ogcloud-bedrock-tls" && get(volume, "secret", "optional") == true
	}
	if !optional {
		t.Error("Java players wait for Bedrock's certificate")
	}

	plain := render(t, bedrockValues, valuesFile(t, "bedrock:\n  hostname: \"\"\n"))
	if certificate := loadBalancerEnv(t, plain)["OGCLOUD_LB_BEDROCK_CERT_FILE"]; certificate != "" {
		t.Errorf("without a hostname the load balancer serves %s", certificate)
	}
}

// Bots have no Xbox accounts, so both editions' checks go together (D-0162).
func TestOnlyPrivateTestClustersSkipTheXboxLogin(t *testing.T) {
	for online, values := range map[bool]string{true: "{}", false: "minecraft: {proxyOnlineMode: false}"} {
		config := geyserConfig(t, render(t, bedrockValues, valuesFile(t, values)), 0)
		if got := get(config, "advanced", "bedrock", "validate-bedrock-login"); got != online {
			t.Errorf("with proxyOnlineMode %v the Xbox login is checked: %v", online, got)
		}
	}
}

// Floodgate's key lets its holder log in as any Bedrock player: besides Geyser only the game namespace gets it.
func TestOnlyGeyserAndTheProxiesNamespaceGetFloodgatesKey(t *testing.T) {
	objects := render(t, bedrockValues)

	for _, sync := range objects.all("InfisicalStaticSecret") {
		targets, _ := get(sync, "spec", "targets").([]any)
		for _, target := range targets {
			holds := strings.Contains(fmt.Sprint(get(target, "template", "data")), "FLOODGATE_KEY")
			wanted := sync.name() == "ogcloud-geyser" || sync.name() == "ogcloud-floodgate" && str(target, "namespace") == "ogcloud-servers"
			if holds != wanted {
				t.Errorf("Secret %s in %s holds the key: %v", sync.name(), str(target, "namespace"), holds)
			}
		}
	}
	for _, workload := range objects.workloads() {
		mounts := strings.Contains(fmt.Sprint(workload.podSpec()["volumes"]), "secretName:ogcloud-geyser")
		if mounts != (workload.name() == "ogcloud-geyser") {
			t.Errorf("%s %s mounts Geyser's keys: %v", workload.kind(), workload.name(), mounts)
		}
	}
	reload := str(objects.find(t, "StatefulSet", "ogcloud-geyser"), "metadata", "annotations", "secrets.infisical.com/auto-reload")
	if reload != "true" {
		t.Error("Geyser keeps a rotated key's old value")
	}
}

func TestANetworksOwnBuildsReplaceThePinnedOnes(t *testing.T) {
	own := render(t, bedrockValues)
	pinned := render(t, bedrockValues, valuesFile(t, "bedrock:\n  geyser: {url: \"\", sha256: \"\"}\n  floodgate: {url: \"\", sha256: \"\"}\n"))

	for name, test := range map[string]struct {
		objects rendered
		own     bool
	}{"own": {own, true}, "pinned": {pinned, false}} {
		geyserPod := test.objects.find(t, "StatefulSet", "ogcloud-geyser").podSpec()
		if fetches := strings.Contains(fmt.Sprint(geyserPod["initContainers"]), "https://download.example.com/geyser.jar"); fetches != test.own {
			t.Errorf("%s: Geyser fetches a build: %v", name, fetches)
		}
		settings := controllerSettings(t, test.objects)
		if build := str(settings, "ogcloud", "controller", "bedrock", "floodgate", "url"); (build != "") != test.own {
			t.Errorf("%s: the controller takes Floodgate from %q", name, build)
		}
	}
}

// The game's server list takes its second line from Geyser when the network's text has only one.
func TestGeyserGoesByTheNetworksName(t *testing.T) {
	config := geyserConfig(t, render(t, bedrockValues, valuesFile(t, "bedrock: {serverName: Skyline}")), 0)
	for _, path := range [][]string{{"gameplay", "server-name"}, {"motd", "secondary-motd"}} {
		if got := get(config, path...); got != "Skyline" {
			t.Errorf("%s is %v", strings.Join(path, "."), got)
		}
	}
}

// The chart's own default is an empty list, with which every join would fail.
func TestBedrockWithoutAnAddressIsRefused(t *testing.T) {
	_, err := helmTemplate(t, []string{bedrockValues, valuesFile(t, "bedrock: {advertiseAddresses: []}")})
	if want := "advertiseAddresses is required"; err == nil || !strings.Contains(err.Error(), want) {
		t.Errorf("rendered, or failed without %q: %v", want, err)
	}
}

func TestHalfSetBedrockIsRefused(t *testing.T) {
	for name, test := range map[string]struct{ set, want string }{
		"no hash":           {"bedrock.geyser.sha256=", "bedrock.geyser needs both"},
		"no Floodgate url":  {"bedrock.floodgate.url=", "bedrock.floodgate needs both"},
		"plain HTTP":        {"bedrock.geyser.url=http://download.example.com/geyser.jar", "url"},
		"an address's port": {"bedrock.hostname=play.example.com:19132", "hostname"},
	} {
		t.Run(name, func(t *testing.T) {
			_, err := helmTemplate(t, []string{bedrockValues}, "--set", test.set)
			if err == nil || !strings.Contains(err.Error(), test.want) {
				t.Errorf("rendered, or failed without %q: %v", test.want, err)
			}
		})
	}
}

func geyserConfig(t *testing.T, objects rendered, index int) map[string]any {
	t.Helper()
	var config map[string]any
	text := str(objects.find(t, "ConfigMap", "ogcloud-geyser"), "data", fmt.Sprintf("geyser-%d.yml", index))
	if err := yaml.Unmarshal([]byte(text), &config); err != nil {
		t.Fatalf("Geyser %d's config: %v", index, err)
	}
	return config
}

func servicePorts(service object) []string {
	var names []string
	ports, _ := get(service, "spec", "ports").([]any)
	for _, port := range ports {
		names = append(names, str(port, "name"))
	}
	return names
}
