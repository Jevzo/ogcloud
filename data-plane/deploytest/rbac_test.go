package deploytest

import (
	"cmp"
	"context"
	"encoding/json"
	"os"
	"slices"
	"testing"

	authorizationv1 "k8s.io/api/authorization/v1"
	corev1 "k8s.io/api/core/v1"
	rbacv1 "k8s.io/api/rbac/v1"
	metav1 "k8s.io/apimachinery/pkg/apis/meta/v1"
	"k8s.io/client-go/kubernetes"

	"github.com/jevzo/ogcloud/data-plane/internal/testk3s"
)

const (
	serversNamespace = "ogcloud-servers"
	edgeNamespace    = "ogcloud-edge"
)

// access is one request a service account makes, or must not be able to make.
type access struct {
	account, verb, group, resource, namespace, name string
	allowed                                         bool
	why                                             string
	// The account's own namespace, OgCloud's unless named.
	from string
}

// The rendered RBAC, applied to a real API server, which decides each request as it would in a cluster: exactly what
// the controller, the gateway and bootstrap touch, and no more (D-0013, D-0154).
func TestEachServiceAccountMayDoWhatItsServiceDoesAndNoMore(t *testing.T) {
	cluster := testk3s.Start(t)
	createNamespaces(t, cluster.Client, namespace, serversNamespace)
	applyRBAC(t, cluster.Client, render(t, hetznerValues))
	for _, a := range []access{
		{"ogcloud-controller", "create", "", "pods", serversNamespace, "", true, "the provisioner creates game pods (D-0075)", ""},
		{"ogcloud-controller", "patch", "", "pods", serversNamespace, "", true, "the safe-to-evict annotation (D-0047)", ""},
		{"ogcloud-controller", "delete", "", "persistentvolumeclaims", serversNamespace, "", true, "purged STATIC volumes (D-0043)", ""},
		{"ogcloud-controller", "get", "", "secrets", serversNamespace, "ogcloud-forwarding", true, "the rotation waits for the synced tokens (D-0078)", ""},
		{"ogcloud-controller", "get", "", "secrets", serversNamespace, "another", false, "no other Secret of the game pods", ""},
		{"ogcloud-controller", "list", "", "secrets", serversNamespace, "", false, "listing would show every Secret", ""},
		{"ogcloud-controller", "create", "", "pods", namespace, "", false, "game pods run only in their namespace (D-0056)", ""},
		{"ogcloud-controller", "get", "", "secrets", namespace, "ogcloud-api-secrets", false, "the platform's Secrets are not the controller's", ""},
		{"ogcloud-controller", "patch", "coordination.k8s.io", "leases", namespace, "", true, "leader election (D-0007)", ""},
		{"ogcloud-controller", "get", "postgresql.cnpg.io", "clusters", namespace, "ogcloud-postgres", true, "whether PostgreSQL archives its log (D-0336)", ""},
		{"ogcloud-controller", "list", "postgresql.cnpg.io", "backups", namespace, "", true, "the last base backup", ""},
		{"ogcloud-controller", "get", "batch", "cronjobs", namespace, "ogcloud-backup-templates", true, "the last template copy", ""},
		{"ogcloud-controller", "list", "batch", "jobs", namespace, "", true, "copies that failed", ""},
		{"ogcloud-controller", "delete", "batch", "jobs", namespace, "", false, "it only watches the backups", ""},
		{"ogcloud-controller", "patch", "postgresql.cnpg.io", "clusters", namespace, "ogcloud-postgres", false, "PostgreSQL is the operator's", ""},
		{"ogcloud-controller", "list", "", "nodes", "", "", true, "cordoned nodes drain their servers", ""},
		{"ogcloud-controller", "create", "authentication.k8s.io", "tokenreviews", "", "", true, "internal gRPC callers (D-0013)", ""},
		{"ogcloud-controller", "delete", "", "nodes", "", "", false, "nodes are read only", ""},
		{"ogcloud-gateway", "create", "authentication.k8s.io", "tokenreviews", "", "", true, "nodes' tokens (D-0013)", ""},
		{"ogcloud-gateway", "watch", "", "pods", serversNamespace, "", true, "the pod informer binds sessions to pods", ""},
		{"ogcloud-gateway", "create", "", "pods", serversNamespace, "", false, "the gateway starts nothing", ""},
		{"ogcloud-gateway", "get", "", "secrets", serversNamespace, "ogcloud-forwarding", false, "the gateway holds no forwarding token", ""},
		{"ogcloud-bootstrap", "create", "", "secrets", namespace, "", true, "the root Secrets (D-0044)", ""},
		{"ogcloud-bootstrap", "update", "", "secrets", namespace, "ogcloud-infisical-root", true, "missing root keys are added", ""},
		{"ogcloud-bootstrap", "delete", "", "secrets", namespace, "ogcloud-seed", true, "the seed goes after the import (D-0114)", ""},
		{"ogcloud-bootstrap", "delete", "", "secrets", namespace, "ogcloud-infisical-root", false, "root Secrets are never deleted", ""},
		{"ogcloud-bootstrap", "get", "", "secrets", namespace, "ogcloud-api-secrets", false, "the services' synced Secrets are not bootstrap's", ""},
		{"ogcloud-bootstrap", "update", "", "configmaps", namespace, "ogcloud-infisical-state", true, "bootstrap's state", ""},
		{"ogcloud-bootstrap", "get", "", "configmaps", namespace, "ogcloud-api", false, "no other ConfigMap", ""},
	} {
		if got := allowed(t, cluster.Client, a); got != a.allowed {
			t.Errorf("%s may %s %s/%s %q in %q: %v, want %v: %s", a.account, a.verb, a.group, a.resource, a.name,
				a.namespace, got, a.allowed, a.why)
		}
	}
}

// Traefik's Gateway provider loads all Secrets of each namespace it may watch, so it may watch only the one that holds
// its routes and certificates (D-0376); its own chart would let it read every Secret of the cluster.
func TestTraefikReadsNoSecretsButTheEdges(t *testing.T) {
	if os.Getenv(renderPlatformChartsEnv) != "true" {
		t.Skipf("set %s=true; it downloads Traefik's chart", renderPlatformChartsEnv)
	}
	const routing = "gateway.networking.k8s.io"
	deps := loadPlatformDeps(t)
	chart := deps.Charts[slices.IndexFunc(deps.Charts, func(c platformChart) bool { return c.Name == "traefik" })]
	archive := chart.pull(t)
	cluster := testk3s.Start(t)
	createNamespaces(t, cluster.Client, namespace, serversNamespace, edgeNamespace, chart.Namespace)
	for _, target := range []string{"k3s", "hetzner"} {
		objects := decodeRendered(t, chart.template(t, archive, target))
		applyRBAC(t, cluster.Client, objects)
		account := objects.all("Deployment")[0].podSpec()["serviceAccountName"].(string)
		traefik := func(verb, group, resource, namespace string, allowed bool, why string) access {
			return access{account, verb, group, resource, namespace, "", allowed, why, chart.Namespace}
		}
		accesses := []access{
			traefik("list", "", "secrets", namespace, false, "OgCloud's Secrets"),
			traefik("get", "", "secrets", namespace, false, "OgCloud's Secrets"),
			traefik("list", "", "secrets", serversNamespace, false, "the game pods' Secrets"),
			traefik("list", "", "secrets", "", false, "every Secret of the cluster"),
			traefik("list", "", "services", namespace, false, "nothing else of OgCloud's either"),
			traefik("create", "", "secrets", edgeNamespace, false, "it writes none"),
			traefik("update", routing, "gateways", edgeNamespace, false, "routes are OgCloud's chart's"),
			traefik("watch", routing, "gatewayclasses", "", true, "whether a Gateway is its own"),
			traefik("update", routing, "gatewayclasses/status", "", true, "it accepts its class"),
			traefik("watch", "", "namespaces", "", true, "which namespaces a listener admits routes from"),
			traefik("update", routing, "gateways/status", edgeNamespace, true, "it says what it serves"),
			traefik("update", routing, "httproutes/status", edgeNamespace, true, "it says what it serves"),
		}
		// What the provider loads before it serves anything (Traefik 3.8's client.go); without one of these it never starts.
		for _, loaded := range []struct{ group, resource string }{
			{"", "services"}, {"", "configmaps"}, {"", "secrets"}, {"discovery.k8s.io", "endpointslices"},
			{routing, "gateways"}, {routing, "httproutes"}, {routing, "grpcroutes"}, {routing, "tcproutes"},
			{routing, "tlsroutes"}, {routing, "referencegrants"}, {routing, "backendtlspolicies"}, {routing, "listenersets"},
		} {
			for _, verb := range []string{"list", "watch"} {
				accesses = append(accesses, traefik(verb, loaded.group, loaded.resource, edgeNamespace, true, "the provider loads it"))
			}
		}
		for _, a := range accesses {
			if got := allowed(t, cluster.Client, a); got != a.allowed {
				t.Errorf("%s: %s may %s %s/%s in %q: %v, want %v: %s", target, a.account, a.verb, a.group, a.resource, a.namespace, got, a.allowed, a.why)
			}
		}
	}
}

func createNamespaces(t *testing.T, client kubernetes.Interface, names ...string) {
	t.Helper()
	for _, name := range names {
		if _, err := client.CoreV1().Namespaces().Create(t.Context(), &corev1.Namespace{ObjectMeta: metav1.ObjectMeta{Name: name}}, metav1.CreateOptions{}); err != nil {
			t.Fatalf("namespace %s: %v", name, err)
		}
	}
}

// applyRBAC creates every ServiceAccount, Role, ClusterRole and binding the chart renders.
func applyRBAC(t *testing.T, client kubernetes.Interface, objects rendered) {
	t.Helper()
	ctx := context.Background()
	for _, o := range objects {
		var err error
		switch o.kind() {
		case "ServiceAccount":
			account := typed[corev1.ServiceAccount](t, o)
			_, err = client.CoreV1().ServiceAccounts(account.Namespace).Create(ctx, account, metav1.CreateOptions{})
		case "Role":
			role := typed[rbacv1.Role](t, o)
			_, err = client.RbacV1().Roles(role.Namespace).Create(ctx, role, metav1.CreateOptions{})
		case "RoleBinding":
			binding := typed[rbacv1.RoleBinding](t, o)
			_, err = client.RbacV1().RoleBindings(binding.Namespace).Create(ctx, binding, metav1.CreateOptions{})
		case "ClusterRole":
			_, err = client.RbacV1().ClusterRoles().Create(ctx, typed[rbacv1.ClusterRole](t, o), metav1.CreateOptions{})
		case "ClusterRoleBinding":
			_, err = client.RbacV1().ClusterRoleBindings().Create(ctx, typed[rbacv1.ClusterRoleBinding](t, o), metav1.CreateOptions{})
		}
		if err != nil {
			t.Fatalf("%s %s: %v", o.kind(), o.name(), err)
		}
	}
}

func typed[T any](t *testing.T, o object) *T {
	t.Helper()
	data, err := json.Marshal(map[string]any(o))
	if err != nil {
		t.Fatal(err)
	}
	var value T
	if err := json.Unmarshal(data, &value); err != nil {
		t.Fatalf("%s %s: %v", o.kind(), o.name(), err)
	}
	return &value
}

func allowed(t *testing.T, client kubernetes.Interface, a access) bool {
	t.Helper()
	from := cmp.Or(a.from, namespace)
	review := &authorizationv1.SubjectAccessReview{Spec: authorizationv1.SubjectAccessReviewSpec{
		User:   "system:serviceaccount:" + from + ":" + a.account,
		Groups: []string{"system:serviceaccounts", "system:serviceaccounts:" + from, "system:authenticated"},
		ResourceAttributes: &authorizationv1.ResourceAttributes{
			Verb: a.verb, Group: a.group, Resource: a.resource, Namespace: a.namespace, Name: a.name,
		},
	}}
	answer, err := client.AuthorizationV1().SubjectAccessReviews().Create(context.Background(), review, metav1.CreateOptions{})
	if err != nil {
		t.Fatalf("review %+v: %v", a, err)
	}
	return answer.Status.Allowed
}
