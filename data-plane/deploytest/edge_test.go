package deploytest

import (
	"fmt"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// Admin surfaces are never public (D-0045): the public Gateway leads to the dashboard alone, and what passes Infisical
// and Grafana on attaches to the internal Gateway; no value set publishes Grafana (D-0236 is opt-in).
func TestAdminSurfacesNeverAttachToThePublicGateway(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			admin := 0
			for _, route := range render(t, values).all("HTTPRoute") {
				parents := gatewaysOf(route)
				for _, backend := range backendsOf(route) {
					if slices.Contains(parents, "ogcloud-public") && backend != "ogcloud-web" {
						t.Errorf("HTTPRoute %s puts %s on the public Gateway", route.name(), backend)
					}
				}
				if slices.Contains(parents, "ogcloud-admin") {
					admin++
					if len(parents) != 1 {
						t.Errorf("admin HTTPRoute %s also attaches to %v", route.name(), parents)
					}
				}
			}
			if values == hetznerValues && admin != 2 {
				t.Errorf("the internal Gateway has %d routes, want Infisical's and Grafana's", admin)
			}
		})
	}
}

// Traefik loads every Secret of the namespaces it routes in, so all it reads stands in one that holds nothing else of
// OgCloud's (D-0376): no route or Gateway outside it, and none that needs a grant to lead elsewhere.
func TestWhatTraefikReadsStandsInTheEdgeNamespace(t *testing.T) {
	routing := []string{"Gateway", "HTTPRoute", "TLSRoute", "TCPRoute", "GRPCRoute", "BackendTLSPolicy", "ListenerSet"}
	publicGrafana := valuesFile(t, "monitoring: {enabled: true}\nadmin: {gateway: {enabled: false}, grafana: {publicHost: g.example.com}}\n")
	installs := map[string][]string{"public Grafana": {hetznerValues, publicGrafana}}
	for _, values := range valueSets(t) {
		installs[filepath.Base(values)] = []string{values}
	}
	for name, values := range installs {
		t.Run(name, func(t *testing.T) {
			objects := render(t, values...)
			for _, o := range objects {
				if slices.Contains(routing, o.kind()) && str(o, "metadata", "namespace") != edgeNamespace {
					t.Errorf("%s %s is in %q, out of Traefik's reach", o.kind(), o.name(), str(o, "metadata", "namespace"))
				}
				if o.kind() == "ReferenceGrant" {
					t.Errorf("ReferenceGrant %s lets a route lead out of the edge namespace", o.name())
				}
			}
			for _, route := range objects.all("HTTPRoute") {
				for _, backend := range backendsOf(route) {
					if ns := str(objects.find(t, "Service", backend), "metadata", "namespace"); ns != edgeNamespace {
						t.Errorf("HTTPRoute %s leads to %s in %q, where Traefik sees nothing", route.name(), backend, ns)
					}
				}
			}
			for _, secret := range secretsIn(objects, edgeNamespace) {
				if secret != "ogcloud-public-tls" && secret != "ogcloud-admin-tls" {
					t.Errorf("Secret %s stands where Traefik reads it", secret)
				}
			}
		})
	}
}

// secretsIn names the Secrets of a namespace, whoever makes them: the chart, the Secrets Operator or cert-manager.
func secretsIn(objects rendered, namespace string) []string {
	var secrets []string
	for _, o := range objects {
		switch o.kind() {
		case "Secret":
			if str(o, "metadata", "namespace") == namespace {
				secrets = append(secrets, o.name())
			}
		case "Certificate":
			if str(o, "metadata", "namespace") == namespace {
				secrets = append(secrets, str(o, "spec", "secretName"))
			}
		case "InfisicalStaticSecret":
			targets, _ := get(o, "spec", "targets").([]any)
			for _, target := range targets {
				if str(target, "namespace") == namespace {
					secrets = append(secrets, str(target, "name"))
				}
			}
		}
	}
	return secrets
}

// One host serves everything (D-0098): Traefik hands it all to the dashboard's server, which passes the API's paths on
// to the API (WebImageTest).
func TestThePublicOriginGoesToTheDashboardsServerAndOnToTheAPI(t *testing.T) {
	objects := render(t, hetznerValues)
	var paths []string
	for _, route := range objects.all("HTTPRoute") {
		if !slices.Contains(backendsOf(route), "ogcloud-web") {
			continue
		}
		rules, _ := get(route, "spec", "rules").([]any)
		for _, rule := range rules {
			matches, _ := get(rule, "matches").([]any)
			for _, match := range matches {
				paths = append(paths, str(match, "path", "type")+" "+str(match, "path", "value"))
			}
		}
	}
	if !slices.Equal(paths, []string{"PathPrefix /"}) {
		t.Errorf("the dashboard's server gets %v, want everything", paths)
	}
	environment := podEnv(t, firstContainer(t, objects.find(t, "Deployment", "ogcloud-web")), nil)
	if got, want := environment["OGCLOUD_API_ADDRESS"], "ogcloud-api."+namespace+".svc:8080"; got != want {
		t.Errorf("the dashboard's server passes the API's paths to %q, want %q", got, want)
	}
	if str(objects.find(t, "Service", "ogcloud-api"), "metadata", "namespace") != namespace {
		t.Error("the API left OgCloud's namespace")
	}
}

// What the kernel holds of a connection, up to 32 MB on current Linux, counts towards the container's memory, so a few dozen
// large uploads at once filled it (D-0387).
func TestTheWebServersConnectionsHoldLittleMemory(t *testing.T) {
	objects := render(t, hetznerValues)
	for _, name := range []string{"ogcloud-web", "ogcloud-admin-proxy"} {
		wantSmallBuffers(t, name, objects.find(t, "Deployment", name).podSpec()["securityContext"])
	}
}

// wantSmallBuffers fails unless a pod's security context ends what the kernel holds of a connection at 1 MB each way.
func wantSmallBuffers(t *testing.T, name string, podSecurity any) {
	t.Helper()
	const most = 1 << 20
	held := map[string]string{}
	sysctls, _ := get(podSecurity, "sysctls").([]any)
	for _, sysctl := range sysctls {
		held[str(sysctl, "name")] = str(sysctl, "value")
	}
	for _, buffer := range []string{"net.ipv4.tcp_rmem", "net.ipv4.tcp_wmem"} {
		var least, usual, largest int
		if _, err := fmt.Sscan(held[buffer], &least, &usual, &largest); err != nil || largest > most {
			t.Errorf("%s: %s is %q, want at most %d bytes", name, buffer, held[buffer], most)
		}
	}
}

func gatewaysOf(route object) []string {
	var names []string
	refs, _ := get(route, "spec", "parentRefs").([]any)
	for _, ref := range refs {
		names = append(names, str(ref, "name"))
	}
	return names
}

func backendsOf(route object) []string {
	var names []string
	rules, _ := get(route, "spec", "rules").([]any)
	for _, rule := range rules {
		refs, _ := get(rule, "backendRefs").([]any)
		for _, ref := range refs {
			names = append(names, str(ref, "name"))
		}
	}
	return names
}

// The public Gateway answers for publicOrigin's host, also when the origin names a port, as minikube's does.
func TestThePublicGatewayServesThePublicOriginsHost(t *testing.T) {
	for host, values := range map[string][]string{
		"cloud.example.com": {hetznerValues},
		"ogcloud.localhost": {minikubeValues, "../../deploy/dev/values.yaml"},
	} {
		listeners, _ := get(render(t, values...).find(t, "Gateway", "ogcloud-public"), "spec", "listeners").([]any)
		for _, listener := range listeners {
			if got := str(listener, "hostname"); got != host {
				t.Errorf("%v: listener %s answers for %q, want %q", values, str(listener, "name"), got, host)
			}
		}
	}
}

// Let's Encrypt solves DNS-01 with the Cloudflare token the operator seeds, synced into the namespace a ClusterIssuer
// reads its Secrets from; both Gateways' certificates come from it (D-0160).
func TestLetsEncryptSolvesDNS01WithTheSeededToken(t *testing.T) {
	objects := render(t, hetznerValues)
	solvers, _ := get(objects.find(t, "ClusterIssuer", "ogcloud-letsencrypt"), "spec", "acme", "solvers").([]any)
	if len(solvers) != 1 {
		t.Fatalf("Let's Encrypt has %d solvers, want 1", len(solvers))
	}
	ref := get(solvers[0], "dns01", "cloudflare", "apiTokenSecretRef")
	targets, _ := get(objects.find(t, "InfisicalStaticSecret", str(ref, "name")), "spec", "targets").([]any)
	if len(targets) != 1 {
		t.Fatalf("the Cloudflare token goes to %d Secrets, want 1", len(targets))
	}
	if got := str(targets[0], "namespace"); got != "cert-manager" {
		t.Errorf("the Cloudflare token lands in %q, want cert-manager's namespace", got)
	}
	if got := str(targets[0], "template", "data", str(ref, "key")); got != syncedFrom("CLOUDFLARE_API_TOKEN") {
		t.Errorf("the solver's key holds %q, want the seeded CLOUDFLARE_API_TOKEN", got)
	}
	for _, certificate := range []string{"ogcloud-public", "ogcloud-admin"} {
		if got := str(objects.find(t, "Certificate", certificate), "spec", "issuerRef", "name"); got != "ogcloud-letsencrypt" {
			t.Errorf("Certificate %s is issued by %q, want ogcloud-letsencrypt", certificate, got)
		}
	}
}

func TestLetsEncryptStaysOffUnlessEnabled(t *testing.T) {
	for _, issuer := range render(t, minikubeValues).all("ClusterIssuer") {
		if issuer.name() == "ogcloud-letsencrypt" {
			t.Error("minikube got the Let's Encrypt issuer")
		}
	}
}

// On a private test cluster Grafana may be public at a host of its own, behind OgCloud's sign-in only (D-0236): its
// own listener and certificate name, its route, and Grafana's settings follow that host.
func TestGrafanaCanBePublicAtAHostOfItsOwn(t *testing.T) {
	const host = "monitoring.example.com"
	output, err := helmTemplate(t, []string{minikubeValues},
		"--set", "monitoring.enabled=true", "--set", "admin.grafana.publicHost="+host)
	if err != nil {
		t.Fatalf("helm template: %v", err)
	}
	objects := decodeRendered(t, output)
	listeners, _ := get(objects.find(t, "Gateway", "ogcloud-public"), "spec", "listeners").([]any)
	served := map[string]string{}
	for _, listener := range listeners {
		served[str(listener, "name")] = str(listener, "hostname")
	}
	if served["grafana"] != host || served["grafana-http"] != host {
		t.Errorf("the public Gateway's listeners are %v, want grafana and grafana-http at %s", served, host)
	}
	names, _ := get(objects.find(t, "Certificate", "ogcloud-public"), "spec", "dnsNames").([]any)
	if !slices.Contains(names, any(host)) {
		t.Errorf("the public certificate names %v, not %s", names, host)
	}
	route := objects.find(t, "HTTPRoute", "ogcloud-grafana")
	refs, _ := get(route, "spec", "parentRefs").([]any)
	if len(refs) != 1 || str(refs[0], "name") != "ogcloud-public" || str(refs[0], "sectionName") != "grafana" {
		t.Errorf("Grafana's route attaches to %v, want the public Gateway's grafana listener only", refs)
	}
	targets, _ := get(objects.find(t, "InfisicalStaticSecret", "ogcloud-grafana-oauth"), "spec", "targets").([]any)
	if len(targets) != 1 {
		t.Fatalf("Grafana's OAuth settings sync to %d targets, want 1", len(targets))
	}
	data, _ := get(targets[0], "template", "data").(map[string]any)
	if got := data["GF_SERVER_ROOT_URL"]; got != "https://"+host {
		t.Errorf("Grafana's root URL = %v, want https://%s", got, host)
	}
	if got := data["GF_AUTH_LOGIN_MAXIMUM_LIFETIME_DURATION"]; got != "1h" {
		t.Errorf("Grafana keeps a session for %q, want an hour (D-0308)", got)
	}
	if got := data["GF_AUTH_DISABLE_LOGIN_FORM"]; got != "true" {
		t.Errorf("public Grafana keeps its password form: %v", got)
	}
}

// A public Grafana needs the monitoring stack, and never sits on both Gateways (D-0045, D-0236).
func TestAPublicGrafanaNeedsMonitoringAndNoInternalGateway(t *testing.T) {
	refused := func(values, want string, args ...string) {
		t.Helper()
		if _, err := helmTemplate(t, []string{values}, args...); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("%v rendered with %v, want %q", args, err, want)
		}
	}
	refused(minikubeValues, "needs monitoring.enabled", "--set", "admin.grafana.publicHost=monitoring.example.com")
	refused(hetznerValues, "cannot be used with the internal Gateway",
		"--set", "admin.grafana.publicHost=monitoring.example.com")
}
