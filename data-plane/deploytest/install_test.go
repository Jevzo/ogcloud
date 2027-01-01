package deploytest

import (
	"path/filepath"
	"testing"
)

const convergedScript = "../../deploy/k3s/converged.sh"

// converged sources converged.sh in dir, where the fakes are, and calls one of its functions.
func converged(t *testing.T, dir string, env []string, call string) (string, error) {
	t.Helper()
	script, err := filepath.Abs(convergedScript)
	if err != nil {
		t.Fatal(err)
	}
	driver := filepath.Join(dir, "driver.sh")
	writeFile(t, driver, "set -euo pipefail\nwork=$FAKE\nsource "+posix(script)+"\n"+call+"\n", 0o600)
	return runScript(t, env, driver)
}

// installed runs converged.sh's installed for the chart ogcloud against a kubectl that answers with job (the
// chart's job uid and successes), releases (the release's revisions and states, one per line) and the changed charts
// and earlier jobs install.sh recorded.
func installed(t *testing.T, job, releases, changed, jobsBefore string) bool {
	t.Helper()
	dir, env := fakes(t,
		map[string]string{"kubectl": `case "$*" in
  *"get job helm-install-"*) cat "$FAKE/job" ;;
  *"get helmchart"*) echo ogcloud ;;
  *"get secrets"*) cat "$FAKE/releases" ;;
  *) echo "unexpected kubectl $*" >&2; exit 1 ;;
esac
`},
		map[string]string{"job": job, "releases": releases, "changed.txt": changed, "jobs-before.txt": jobsBefore})
	out, err := converged(t, dir, env, "installed ogcloud")
	if err != nil && out != "" {
		t.Logf("installed printed: %s", out)
	}
	return err == nil
}

// k3s may replace a chart's job after one succeeded, as when it retries a failed release as an upgrade; the new job
// then still runs the release's hooks (the template restore among them) while the old one's success would pass.
func TestAChartIsInstalledOnlyOnceItsNewestReleaseIsDeployed(t *testing.T) {
	for _, tc := range []struct {
		name, job, releases, changed, jobsBefore string
		want                                     bool
	}{
		{name: "deployed", job: "uid-1 1", releases: "1 deployed\n", want: true},
		{name: "retried as an upgrade", job: "uid-1 1", releases: "1 failed\n2 pending-upgrade\n"},
		{name: "revisions sort as numbers", job: "uid-1 1", releases: "9 superseded\n10 deployed\n", want: true},
		{name: "job still running", job: "uid-1 ", releases: "1 deployed\n"},
		{name: "changed chart's old job", job: "uid-1 1", releases: "2 deployed\n", changed: "ogcloud\n", jobsBefore: "helm-install-ogcloud uid-1\n"},
		{name: "changed chart's new job", job: "uid-2 1", releases: "2 deployed\n", changed: "ogcloud\n", jobsBefore: "helm-install-ogcloud uid-1\n", want: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if got := installed(t, tc.job, tc.releases, tc.changed, tc.jobsBefore); got != tc.want {
				t.Errorf("installed = %v, want %v", got, tc.want)
			}
		})
	}
}

// unreadyPods runs converged.sh's unready_pods against a kubectl that lists the pods of OgCloud's namespace and of the
// edge's as name, deletion time and Ready status, tab-separated, one per line, as its jsonpath prints them.
func unreadyPods(t *testing.T, pods, edge string) string {
	t.Helper()
	dir, env := fakes(t,
		map[string]string{"kubectl": `case "$*" in
  "-n ogcloud get pods --field-selector=status.phase!=Succeeded,status.phase!=Failed "*) cat "$FAKE/pods" ;;
  "-n ogcloud-edge get pods --field-selector=status.phase!=Succeeded,status.phase!=Failed "*) cat "$FAKE/edge" ;;
  *) echo "unexpected kubectl $*" >&2; exit 1 ;;
esac
`},
		map[string]string{"pods": pods, "edge": edge})
	out, err := converged(t, dir, env, "unready_pods")
	if err != nil {
		t.Fatalf("unready_pods failed: %v: %s", err, out)
	}
	return out
}

// install.sh's last wait: kubectl wait followed a replaced revision's pod that was shutting down, unready, until it
// was deleted, and then until the timeout.
func TestPodsBeingDeletedAreNotWaitedFor(t *testing.T) {
	for _, tc := range []struct{ name, pods, edge, want string }{
		{name: "ready", pods: "api-new\t\tTrue\n", edge: "web-new\t\tTrue\n"},
		{name: "starting", pods: "api-new\t\tFalse\n", want: "api-new\n"},
		{name: "no conditions yet", pods: "api-new\t\t\n", want: "api-new\n"},
		{name: "shutting down", pods: "api-old\t2026-11-16T00:00:00Z\tFalse\napi-new\t\tTrue\n"},
		{name: "some not ready", pods: "a\t\tTrue\nb\t\tFalse\nc\t\tFalse\n", want: "b\nc\n"},
		{name: "the dashboard's server starting", pods: "api-new\t\tTrue\n", edge: "web-new\t\tFalse\n", want: "web-new\n"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if got := unreadyPods(t, tc.pods, tc.edge); got != tc.want {
				t.Errorf("unready_pods printed %q, want %q", got, tc.want)
			}
		})
	}
}

// The policies let OgCloud's pods reach the API server, not every address on its ports (D-0154).
func TestTheInstallerNamesTheApiServersAddresses(t *testing.T) {
	dir, env := fakes(t, map[string]string{"kubectl": `case "$*" in
  *"get service kubernetes"*) printf '10.43.0.1\n2001:cafe:43::1\n' ;;
  *"get endpointslices -l kubernetes.io/service-name=kubernetes"*) printf '203.0.113.7\n' ;;
  *) echo "unexpected kubectl $*" >&2; exit 1 ;;
esac
`}, nil)
	out, err := converged(t, dir, env, "api_server_cidrs")
	if want := "10.43.0.1/32\n2001:cafe:43::1/128\n203.0.113.7/32\n"; err != nil || out != want {
		t.Errorf("api_server_cidrs printed %q (%v), want %q", out, err, want)
	}
}

// Prometheus reads every node, and only the first may run the API server.
func TestTheInstallerNamesTheNodesAddresses(t *testing.T) {
	dir, env := fakes(t, map[string]string{"kubectl": `case "$*" in
  "get nodes "*InternalIP*) printf '203.0.113.7\n203.0.113.8\n2001:db8::8\n' ;;
  *) echo "unexpected kubectl $*" >&2; exit 1 ;;
esac
`}, nil)
	out, err := converged(t, dir, env, "node_cidrs")
	if want := "203.0.113.7/32\n203.0.113.8/32\n2001:db8::8/128\n"; err != nil || out != want {
		t.Errorf("node_cidrs printed %q (%v), want %q", out, err, want)
	}
}
