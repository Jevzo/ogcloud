package deploytest

import (
	"fmt"
	"net/netip"
	"testing"
)

// The rendered NetworkPolicies, evaluated as Kubernetes does, against the flows D-0154 allows and denies. Strimzi
// writes the Kafka listener's own policy, so Kafka is checked through its networkPolicyPeers instead.

// endpoint is a pod (namespace set) or an address outside the cluster.
type endpoint struct {
	namespace string
	labels    map[string]string
	ip        string
}

func component(name string) endpoint {
	return componentIn(namespace, name)
}

func componentIn(ns, name string) endpoint {
	return endpoint{namespace: ns, labels: map[string]string{
		"app.kubernetes.io/name": "ogcloud", "app.kubernetes.io/instance": "ogcloud", "app.kubernetes.io/component": name,
	}}
}

func pod(ns string, labels ...string) endpoint {
	e := endpoint{namespace: ns, labels: map[string]string{}}
	for i := 0; i+1 < len(labels); i += 2 {
		e.labels[labels[i]] = labels[i+1]
	}
	return e
}

var (
	api             = component("api")
	web             = componentIn(edgeNamespace, "web")
	adminProxy      = componentIn(edgeNamespace, "admin-proxy")
	backupJob       = component("backup")
	bootstrapJob    = component("bootstrap")
	controller      = component("controller")
	gateway         = component("gateway")
	loadbalancer    = component("loadbalancer")
	geyser          = component("geyser")
	infisicalPod    = component("infisical")
	infisicalValkey = component("infisical-valkey")
	appValkey       = component("valkey")
	seaweed         = pod(namespace, "app.kubernetes.io/name", "seaweedfs")
	postgresPod     = pod(namespace, "cnpg.io/cluster", "ogcloud-postgres")
	backend         = pod("ogcloud-servers", "cloud.ogwars.io/role", "backend")
	proxy           = pod("ogcloud-servers", "cloud.ogwars.io/role", "proxy")
	traefik         = pod("traefik", "app.kubernetes.io/name", "traefik")
	prometheus      = pod("monitoring", "app.kubernetes.io/name", "prometheus")
	tempo           = pod("monitoring", "app.kubernetes.io/name", "tempo")
	secretsOperator = pod("infisical-operator", "control-plane", "controller-manager")
	coreDNS         = pod("kube-system", "k8s-app", "kube-dns")
	intruder        = pod("default", "app", "anything")
	internet        = endpoint{ip: "142.250.74.14"}
	privateHost     = endpoint{ip: "10.20.30.40"}
	// Hetzner Object Storage's data and backup endpoints (D-0166), public addresses without a CIDR list (D-0254).
	objectStorage = endpoint{ip: "203.0.113.10"}
	backupStorage = endpoint{ip: "198.51.100.10"}
)

type flow struct {
	from, to endpoint
	port     int
	protocol string
	allowed  bool
	why      string
}

func tcp(from, to endpoint, port int, allowed bool, why string) flow {
	return flow{from, to, port, "TCP", allowed, why}
}

func TestNetworkPoliciesAllowOnlyWhatEachWorkloadUses(t *testing.T) {
	flows := []flow{
		tcp(traefik, web, 8080, true, "Traefik serves the dashboard (D-0214)"),
		tcp(intruder, web, 8080, false, "nothing else reaches the dashboard, which believes what Traefik says of visitors"),
		tcp(web, api, 8080, true, "the dashboard's server passes the API's paths on (D-0376)"),
		tcp(web, api, 8081, false, "the API's own port for probes and metrics is not for browsers (D-0190)"),
		tcp(traefik, api, 8080, false, "Traefik reaches nothing in OgCloud's namespace (D-0376)"),
		tcp(intruder, api, 8080, false, "nothing else reaches the API (D-0108)"),
		tcp(web, postgresPod, 5432, false, "the dashboard's server reaches the API alone"),
		tcp(web, internet, 443, false, "the dashboard's server calls nothing outside"),
		tcp(backend, api, 8080, false, "game pods never reach the API"),
		tcp(proxy, backend, 25565, true, "proxies forward players to backends"),
		tcp(backend, backend, 25565, false, "backends never reach each other: the forwarding token is in the handshake (D-0065)"),
		tcp(intruder, backend, 25565, false, "only proxies reach backends"),
		tcp(loadbalancer, proxy, 25565, true, "the load balancer forwards players"),
		tcp(internet, loadbalancer, 25565, true, "players connect from anywhere"),
		tcp(backend, gateway, 9443, true, "game pods hold sessions with the gateway"),
		tcp(proxy, gateway, 9443, true, "game pods hold sessions with the gateway"),
		tcp(backend, internet, 443, true, "backends look up Mojang's services (D-0240)"),
		tcp(backend, internet, 80, false, "backends run third-party plugins and get nothing else outside"),
		tcp(backend, privateHost, 443, false, "the public egress excludes private ranges"),
		tcp(proxy, internet, 443, true, "online mode asks Mojang's session servers"),
		tcp(proxy, privateHost, 443, false, "the public egress excludes private ranges"),
		tcp(backend, seaweed, 8333, true, "presigned template downloads"),
		tcp(backend, appValkey, 6379, false, "game pods hold no infrastructure access (D-0008)"),
		tcp(backend, postgresPod, 5432, false, "game pods hold no infrastructure access (D-0008)"),
		{backend, coreDNS, 53, "UDP", true, "every pod resolves names"},
		tcp(api, internet, 443, false, "the API calls nothing outside"),
		tcp(controller, internet, 443, true, "the controller downloads bundle plugins from Modrinth (D-0079)"),
		tcp(controller, infisicalPod, 8443, true, "the controller rotates the forwarding tokens (D-0152)"),
		tcp(api, infisicalPod, 8443, false, "the API reads its secrets from files, not Infisical"),
		tcp(secretsOperator, infisicalPod, 8443, true, "the Secrets Operator syncs from Infisical"),
		tcp(gateway, controller, 9090, true, "the gateway resolves logins at the controller"),
		tcp(api, controller, 9090, false, "only the gateway calls the controller"),
		tcp(api, postgresPod, 5432, true, "the API owns the schema"),
		tcp(gateway, postgresPod, 5432, false, "the gateway reads Valkey only"),
		tcp(infisicalPod, infisicalValkey, 6379, true, "Infisical's own Valkey (D-0151)"),
		tcp(api, infisicalValkey, 6379, false, "only Infisical uses its Valkey"),
		tcp(infisicalPod, appValkey, 6379, false, "Infisical has left the app Valkey (D-0151)"),
		tcp(gateway, appValkey, 26379, true, "Sentinel discovery"),
		tcp(intruder, appValkey, 6379, false, "nothing else reaches Valkey"),
		tcp(gateway, privateHost, 443, true, "the gateway reviews tokens at the API server"),
		tcp(api, privateHost, 443, false, "the API never talks to Kubernetes"),
		tcp(prometheus, api, 8081, false, "no scraping without monitoring"),
		tcp(api, tempo, 4318, false, "no traces without monitoring"),
		// The platform's own paths (D-0154): each workload reaches its dependencies and nothing else does.
		tcp(controller, postgresPod, 5432, true, "the controller reads and writes control-plane state"),
		tcp(infisicalPod, postgresPod, 5432, true, "Infisical's database is in the shared cluster"),
		tcp(loadbalancer, postgresPod, 5432, false, "the load balancer holds no database access"),
		tcp(backupJob, postgresPod, 5432, false, "the template copy needs no database"),
		tcp(api, appValkey, 6379, true, "the API's sessions, rate limits and read models"),
		tcp(controller, appValkey, 6379, true, "the controller writes the read models"),
		tcp(api, seaweed, 8333, true, "template uploads stream into S3 (D-0087)"),
		tcp(controller, seaweed, 8333, true, "the controller stores the runtime bundles"),
		tcp(gateway, seaweed, 8333, true, "the gateway tells agents which parts are stored (D-0323)"),
		tcp(intruder, seaweed, 8333, false, "nothing else reaches S3"),
		tcp(backend, seaweed, 9333, false, "SeaweedFS's master port has no authentication"),
		tcp(controller, privateHost, 443, true, "the controller manages pods through the API server"),
		tcp(bootstrapJob, infisicalPod, 8443, true, "bootstrap sets up Infisical"),
		tcp(bootstrapJob, privateHost, 443, true, "bootstrap writes the root Secrets"),
		tcp(intruder, infisicalPod, 8443, false, "Infisical is no one else's"),
		tcp(adminProxy, infisicalPod, 8443, false, "without the internal Gateway nothing routes to Infisical"),
		tcp(intruder, controller, 9090, false, "only the gateway calls the controller"),
		tcp(intruder, gateway, 9443, false, "only game pods hold gateway sessions"),
		// Port 443 to anywhere stays open to the API server where its address is not known, as on minikube.
		tcp(gateway, internet, 80, false, "the gateway calls nothing outside"),
		tcp(loadbalancer, internet, 443, false, "the load balancer calls nothing outside"),
	}
	objects := render(t, minikubeValues)
	for _, f := range flows {
		if got := objects.allows(t, f.from, f.to, f.port, f.protocol); got != f.allowed {
			t.Errorf("%s -> %s :%d allowed %v, want %v: %s", describe(f.from), describe(f.to), f.port, got, f.allowed, f.why)
		}
	}

	monitored := render(t, hetznerValues)
	for _, f := range []flow{
		tcp(prometheus, api, 8081, true, "Prometheus scrapes the API's management port (D-0190)"),
		tcp(prometheus, api, 8080, false, "Prometheus never reaches the API's own port, where X-Forwarded-For counts (D-0190)"),
		tcp(prometheus, controller, 8081, true, "Prometheus scrapes the controller"),
		tcp(prometheus, gateway, 8081, true, "Prometheus scrapes the gateway"),
		tcp(api, tempo, 4318, true, "traces go to Tempo"),
		tcp(gateway, tempo, 4318, true, "traces go to Tempo (D-0335)"),
		tcp(loadbalancer, tempo, 4318, false, "the load balancer sends no traces"),
		tcp(backend, objectStorage, 443, true, "backends download templates from Hetzner Object Storage"),
		tcp(postgresPod, backupStorage, 443, true, "PostgreSQL archives into the backup target (D-0166)"),
		tcp(api, objectStorage, 443, true, "template uploads stream into Object Storage (D-0087)"),
		tcp(controller, objectStorage, 443, true, "the controller stores the runtime bundles"),
		tcp(gateway, objectStorage, 443, true, "the gateway tells agents which parts are stored (D-0323)"),
		tcp(backupJob, objectStorage, 443, true, "the template copy reads the data bucket"),
		tcp(backupJob, backupStorage, 443, true, "the template copy writes the backup target"),
		tcp(api, privateHost, 443, false, "S3's public egress excludes private ranges (D-0254)"),
		tcp(backupJob, privateHost, 443, false, "S3's public egress excludes private ranges (D-0254)"),
		tcp(api, internet, 80, false, "S3 is reached on 443 only"),
		tcp(loadbalancer, internet, 443, false, "the load balancer never uses S3"),
	} {
		if got := monitored.allows(t, f.from, f.to, f.port, f.protocol); got != f.allowed {
			t.Errorf("hetzner: %s -> %s :%d allowed %v, want %v: %s", describe(f.from), describe(f.to), f.port, got, f.allowed, f.why)
		}
	}
}

// What OgCloud runs on is closed too (D-0337): a pod there reaches its own namespace, the API server and what its job
// needs, and nothing else.
func TestThePlatformsOwnNamespacesDenyByDefault(t *testing.T) {
	var (
		certManager  = pod("cert-manager", "app.kubernetes.io/name", "cert-manager")
		trustManager = pod("cert-manager", "app.kubernetes.io/name", "trust-manager")
		strimzi      = pod("strimzi", "name", "strimzi-cluster-operator")
		cloudNative  = pod("cnpg-system", "app.kubernetes.io/name", "cloudnative-pg")
		barman       = pod("cnpg-system", "app.kubernetes.io/name", "plugin-barman-cloud")
		grafana      = pod("monitoring", "app.kubernetes.io/name", "grafana")
		loki         = pod("monitoring", "app.kubernetes.io/name", "loki")
		alloy        = pod("monitoring", "app.kubernetes.io/name", "alloy")
		kafka        = pod(namespace, "strimzi.io/cluster", "ogcloud")
		// A control plane in Hetzner's private network, which runs the API server and a kubelet.
		controlPlane = endpoint{ip: "10.80.0.2"}
		metadata     = endpoint{ip: "169.254.169.254"}
	)
	objects := render(t, hetznerValues)
	for _, f := range []flow{
		tcp(controlPlane, certManager, 10250, true, "the API server calls the webhook"),
		tcp(certManager, controlPlane, 6443, true, "cert-manager writes certificates' Secrets"),
		tcp(certManager, internet, 443, true, "Let's Encrypt and Cloudflare"),
		{certManager, internet, 53, "UDP", true, "the DNS-01 record is looked up at the zone's own name servers"},
		tcp(certManager, postgresPod, 5432, false, "cert-manager needs none of OgCloud's stores"),
		tcp(trustManager, seaweed, 8333, false, "trust-manager only copies a ConfigMap"),
		tcp(strimzi, postgresPod, 5432, false, "Strimzi has nothing to do with PostgreSQL"),
		tcp(strimzi, internet, 443, false, "Strimzi calls nothing outside"),
		tcp(cloudNative, postgresPod, 8000, true, "CloudNativePG asks the instances for their state"),
		tcp(cloudNative, barman, 9090, true, "CloudNativePG calls its backup plugin"),
		tcp(cloudNative, internet, 443, false, "CloudNativePG calls nothing outside"),
		tcp(secretsOperator, infisicalPod, 8443, true, "the Secrets Operator syncs from Infisical"),
		tcp(secretsOperator, api, 8080, false, "the Secrets Operator talks to Infisical alone"),
		tcp(internet, traefik, 8443, true, "browsers reach the dashboard"),
		tcp(internet, traefik, 8080, false, "Traefik's own API is nobody's"),
		tcp(traefik, web, 8080, true, "Traefik serves the dashboard and what it passes on"),
		tcp(traefik, api, 8080, false, "Traefik reaches nothing in OgCloud's namespace (D-0376)"),
		tcp(traefik, adminProxy, 8080, true, "the internal Gateway leads to the admin UIs' proxy"),
		tcp(intruder, adminProxy, 8080, false, "nothing else reaches the admin UIs' proxy"),
		tcp(adminProxy, infisicalPod, 8443, true, "which passes Infisical on"),
		tcp(adminProxy, grafana, 3000, true, "and Grafana"),
		tcp(adminProxy, api, 8080, false, "but nothing of the API's"),
		tcp(web, infisicalPod, 8443, false, "the public site has no way to Infisical"),
		tcp(web, grafana, 3000, false, "nor to Grafana"),
		tcp(traefik, infisicalPod, 8443, false, "Traefik itself reaches neither"),
		tcp(traefik, grafana, 3000, false, "Traefik itself reaches neither"),
		tcp(traefik, loki, 3100, false, "Loki takes any request, so only monitoring reaches it"),
		tcp(traefik, internet, 443, false, "Traefik calls nothing outside"),
		tcp(alloy, loki, 3100, true, "Alloy ships the logs"),
		tcp(intruder, loki, 3100, false, "Loki takes any request, so only monitoring reaches it"),
		tcp(api, loki, 3100, false, "the services send traces, and Alloy fetches their logs"),
		tcp(prometheus, controlPlane, 10250, true, "Prometheus scrapes the kubelets"),
		tcp(prometheus, controlPlane, 9100, true, "Prometheus scrapes the nodes"),
		tcp(prometheus, coreDNS, 9153, true, "Prometheus scrapes CoreDNS"),
		tcp(prometheus, postgresPod, 9187, true, "Prometheus scrapes PostgreSQL"),
		tcp(prometheus, internet, 443, false, "Prometheus calls nothing outside"),
		tcp(grafana, internet, 443, true, "Grafana signs people in at the public origin"),
		tcp(grafana, traefik, 8443, true, "which may lead straight to Traefik"),
		tcp(grafana, metadata, 80, false, "the metadata service holds the nodes' secrets"),
		tcp(grafana, controlPlane, 10250, false, "only Prometheus reads the kubelets"),
		tcp(grafana, api, 8081, false, "Grafana reads metrics from Prometheus"),
	} {
		if got := objects.allows(t, f.from, f.to, f.port, f.protocol); got != f.allowed {
			t.Errorf("%s -> %s :%d allowed %v, want %v: %s", describe(f.from), describe(f.to), f.port, got, f.allowed, f.why)
		}
	}

	// Strimzi lets itself in to Kafka with a policy of its own.
	if !objects.direction(t, strimzi, "Egress", "egress", "to", kafka, 9091, "TCP") {
		t.Error("Strimzi cannot administer the brokers")
	}
	if render(t, minikubeValues).allows(t, certManager, internet, 53, "UDP") {
		t.Error("with certificates of OgCloud's own, cert-manager asks nobody outside")
	}
	shared := render(t, hetznerValues, valuesFile(t, "networkPolicies: {platformNamespaces: false}\n"))
	for _, policy := range shared.all("NetworkPolicy") {
		if ns := str(policy, "metadata", "namespace"); ns != namespace && ns != serversNamespace && ns != edgeNamespace {
			t.Errorf("a policy closes %s, which others use too", ns)
		}
	}
}

// Without Mojang's egress, for offline development, game pods reach S3's addresses and nothing else outside.
func TestOfflineGamePodsReachNothingOutside(t *testing.T) {
	offline := valuesFile(t, "networkPolicies:\n  mojang: false\n  externalS3Cidrs: [203.0.113.10/32]\n"+
		"backup:\n  s3:\n    cidrs: [198.51.100.10/32]\n")
	objects := render(t, hetznerValues, offline)
	for _, f := range []flow{
		tcp(backend, objectStorage, 443, true, "backends download templates from Hetzner Object Storage"),
		tcp(backend, internet, 443, false, "S3's addresses, not the internet (D-0154)"),
		tcp(proxy, internet, 443, false, "offline proxies ask no one outside"),
		tcp(backend, backupStorage, 443, false, "game pods never reach the backups; with Mojang's egress only their credentials do (D-0240)"),
	} {
		if got := objects.allows(t, f.from, f.to, f.port, f.protocol); got != f.allowed {
			t.Errorf("offline: %s -> %s :%d allowed %v, want %v: %s", describe(f.from), describe(f.to), f.port, got, f.allowed, f.why)
		}
	}
}

// An S3 in a private network answers where its endpoint says, seldom on 443.
func TestPodsReachAnExternalS3OnItsOwnPort(t *testing.T) {
	objects := render(t, chartDir+"/ci/external-s3.yaml",
		valuesFile(t, "s3: {endpoint: \"http://10.9.0.5:9000\"}\nnetworkPolicies: {externalS3Cidrs: [10.9.0.5/32]}\n"))
	minio := endpoint{ip: "10.9.0.5"}
	for _, from := range []endpoint{api, controller, gateway, backend, proxy} {
		if !objects.allows(t, from, minio, 9000, "TCP") {
			t.Errorf("%s cannot reach the S3 endpoint's port", describe(from))
		}
	}
}

func TestOnlyOgCloudsServicesReachKafkasListener(t *testing.T) {
	kafka := render(t, minikubeValues).find(t, "Kafka", "ogcloud")
	listeners, _ := get(kafka, "spec", "kafka", "listeners").([]any)
	if len(listeners) != 1 {
		t.Fatalf("Kafka has %d listeners, want 1", len(listeners))
	}
	peers, _ := get(listeners[0], "networkPolicyPeers").([]any)
	allowed := func(e endpoint) bool {
		for _, peer := range peers {
			if peerMatches(t, peer, namespace, e) {
				return true
			}
		}
		return false
	}
	for _, client := range []endpoint{api, controller, gateway, loadbalancer} {
		if !allowed(client) {
			t.Errorf("%s cannot reach Kafka", describe(client))
		}
	}
	for _, other := range []endpoint{infisicalPod, backend, proxy, intruder} {
		if allowed(other) {
			t.Errorf("%s reaches Kafka", describe(other))
		}
	}
	if len(peers) == 0 {
		t.Error("without networkPolicyPeers Strimzi opens the listener to every pod")
	}
}

// allows decides one connection as Kubernetes does: the source's egress policies and the destination's ingress
// policies must each allow it, where a pod no policy selects for a direction is open in that direction.
func (r rendered) allows(t *testing.T, from, to endpoint, port int, protocol string) bool {
	t.Helper()
	return r.direction(t, from, "Egress", "egress", "to", to, port, protocol) &&
		r.direction(t, to, "Ingress", "ingress", "from", from, port, protocol)
}

func (r rendered) direction(t *testing.T, subject endpoint, policyType, rulesKey, peersKey string, other endpoint, port int, protocol string) bool {
	t.Helper()
	if subject.namespace == "" {
		return true
	}
	selected := false
	for _, policy := range r.all("NetworkPolicy") {
		ns := str(policy, "metadata", "namespace")
		if ns != subject.namespace || !selects(t, get(policy, "spec", "podSelector"), subject.labels) {
			continue
		}
		types, _ := get(policy, "spec", "policyTypes").([]any)
		if !contains(types, policyType) {
			continue
		}
		selected = true
		rules, _ := get(policy, "spec", rulesKey).([]any)
		for _, rule := range rules {
			if ruleMatches(t, rule, peersKey, ns, other, port, protocol) {
				return true
			}
		}
	}
	return !selected
}

func ruleMatches(t *testing.T, rule any, peersKey, policyNamespace string, other endpoint, port int, protocol string) bool {
	t.Helper()
	ports, _ := get(rule, "ports").([]any)
	portMatches := len(ports) == 0
	for _, p := range ports {
		want := str(p, "protocol")
		if want == "" {
			want = "TCP"
		}
		number, _ := get(p, "port").(int)
		portMatches = portMatches || (want == protocol && number == port)
	}
	if !portMatches {
		return false
	}
	peers, present := get(rule, peersKey).([]any)
	if !present || len(peers) == 0 {
		return true
	}
	for _, peer := range peers {
		if peerMatches(t, peer, policyNamespace, other) {
			return true
		}
	}
	return false
}

// peerMatches matches pods by namespace and pod selectors, and addresses outside the cluster by ipBlock.
func peerMatches(t *testing.T, peer any, policyNamespace string, e endpoint) bool {
	t.Helper()
	if block := get(peer, "ipBlock"); block != nil {
		if e.namespace != "" {
			return false
		}
		address := netip.MustParseAddr(e.ip)
		if !netip.MustParsePrefix(str(block, "cidr")).Contains(address) {
			return false
		}
		excepts, _ := get(block, "except").([]any)
		for _, except := range excepts {
			if netip.MustParsePrefix(except.(string)).Contains(address) {
				return false
			}
		}
		return true
	}
	if e.namespace == "" {
		return false
	}
	namespaceSelector, podSelector := get(peer, "namespaceSelector"), get(peer, "podSelector")
	if namespaceSelector == nil && e.namespace != policyNamespace {
		return false
	}
	if namespaceSelector != nil {
		if !selects(t, namespaceSelector, map[string]string{"kubernetes.io/metadata.name": e.namespace}) {
			return false
		}
	}
	return podSelector == nil || selects(t, podSelector, e.labels)
}

// selects matches a label selector by its matchLabels. It knows no matchExpressions, which nothing in the chart uses, and
// ignoring them would count as matching every pod.
func selects(t *testing.T, selector any, labels map[string]string) bool {
	t.Helper()
	if expressions := get(selector, "matchExpressions"); expressions != nil {
		t.Fatalf("the test cannot evaluate matchExpressions %v", expressions)
	}
	return labelsMatch(get(selector, "matchLabels"), labels)
}

func labelsMatch(wanted any, labels map[string]string) bool {
	want, _ := wanted.(map[string]any)
	for key, value := range want {
		if labels[key] != value {
			return false
		}
	}
	return true
}

func contains(values []any, want string) bool {
	for _, value := range values {
		if value == want {
			return true
		}
	}
	return false
}

func describe(e endpoint) string {
	if e.namespace == "" {
		return e.ip
	}
	return fmt.Sprintf("%s%v", e.namespace, e.labels)
}

// An external S3 with addresses of its own, say in a private network, is reached there and nowhere else (D-0254).
func TestAnExternalS3WithCidrsIsReachedOnlyThere(t *testing.T) {
	objects := render(t, chartDir+"/ci/external-s3.yaml")
	s3 := endpoint{ip: "198.51.100.20"}
	for _, f := range []flow{
		tcp(api, s3, 443, true, "the API reaches the S3 its CIDRs name"),
		tcp(controller, s3, 443, true, "the controller reaches the S3 its CIDRs name"),
		tcp(gateway, s3, 443, true, "the gateway reaches the S3 its CIDRs name"),
		tcp(api, internet, 443, false, "with CIDRs named, no other public address"),
	} {
		if got := objects.allows(t, f.from, f.to, f.port, f.protocol); got != f.allowed {
			t.Errorf("external: %s -> %s :%d allowed %v, want %v: %s", describe(f.from), describe(f.to), f.port, got, f.allowed, f.why)
		}
	}
}
