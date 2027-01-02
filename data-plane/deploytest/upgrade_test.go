package deploytest

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

// baseRefEnv names the release the chart must upgrade from; by default the newest one before this commit (D-0247).
const baseRefEnv = "OGCLOUD_CHART_BASE"

// Kubernetes refuses to change these on an existing object, so a chart that changes them cannot upgrade a release
// without deleting what holds them, Valkey's data among them.
var immutable = map[string][][]string{
	"Deployment":  {{"spec", "selector"}},
	"StatefulSet": {{"spec", "selector"}, {"spec", "serviceName"}, {"spec", "volumeClaimTemplates"}, {"spec", "podManagementPolicy"}},
	"DaemonSet":   {{"spec", "selector"}},
}

// What the heavy upgrade test finds only after a push (D-0247), checked on every change: no immutable field
// differs from the base release's rendering.
func TestTheChartChangesNoFieldAnUpgradeCannotChange(t *testing.T) {
	ref, base := baseRelease(t)
	files, err := filepath.Glob(filepath.Join(chartDir, "ci", "*.yaml"))
	if err != nil || len(files) == 0 {
		t.Fatalf("the chart's value sets: %v, %v", files, err)
	}
	for _, file := range files {
		values := filepath.Base(file)
		t.Run(values, func(t *testing.T) {
			if _, err := os.Stat(filepath.Join(base, "ci", values)); err != nil {
				t.Skipf("%s has no %s", ref, values)
			}
			before := renderChart(t, base, filepath.Join(base, "ci", values))
			after := renderChart(t, chartDir, filepath.Join(chartDir, "ci", values))
			for key, previous := range before {
				current, ok := after[key]
				if !ok {
					continue
				}
				for _, path := range immutable[previous.kind()] {
					if was, now := get(map[string]any(previous), path...), get(map[string]any(current), path...); !reflect.DeepEqual(was, now) {
						t.Errorf("%s %s changes %s, which an upgrade from %s cannot:\n%v\n->\n%v",
							previous.kind(), previous.name(), strings.Join(path, "."), ref, was, now)
					}
				}
			}
		})
	}
}

// The upgrade test installs the release before with this checkout's values for its cluster, and a chart refuses values it
// does not know.
func TestTheReleaseBeforeTakesTheUpgradeTestsValues(t *testing.T) {
	_, base := baseRelease(t)
	renderChart(t, base, filepath.Join(base, "ci", "minikube.yaml"), "../../deploy/k3s/k3d.yaml")
}

// baseRelease is the release to upgrade from and its chart; the test is skipped where this clone has none.
func baseRelease(t *testing.T) (ref, chart string) {
	t.Helper()
	ref = os.Getenv(baseRefEnv)
	if ref == "" {
		tag, err := exec.CommandContext(t.Context(), "git", "describe", "--tags", "--abbrev=0", "--match", "v2.*", "HEAD^").Output()
		if err != nil {
			t.Skipf("no release tag in this clone; set %s to the release to upgrade from", baseRefEnv)
		}
		ref = strings.TrimSpace(string(tag))
	}
	if err := exec.CommandContext(t.Context(), "git", "rev-parse", "--verify", "-q", ref+"^{commit}").Run(); err != nil {
		t.Skipf("%s is not in this clone; set %s to the release to upgrade from", ref, baseRefEnv)
	}
	return ref, baseChart(t, ref)
}

// baseChart extracts the chart as ref has it.
func baseChart(t *testing.T, ref string) string {
	t.Helper()
	dir := t.TempDir()
	archive := exec.CommandContext(t.Context(), "git", "archive", ref, "deploy/helm/ogcloud")
	archive.Dir = filepath.Join("..", "..")
	var tarball bytes.Buffer
	archive.Stdout = &tarball
	if err := archive.Run(); err != nil {
		t.Fatalf("git archive %s: %v", ref, err)
	}
	extract := exec.CommandContext(context.Background(), "tar", "-x")
	extract.Dir = dir
	extract.Stdin = &tarball
	if output, err := extract.CombinedOutput(); err != nil {
		t.Fatalf("extract the chart of %s: %v\n%s", ref, err, output)
	}
	return filepath.Join(dir, "deploy", "helm", "ogcloud")
}

// renderChart renders chart with the values files, by kind and name.
func renderChart(t *testing.T, chart string, values ...string) map[string]object {
	t.Helper()
	args := []string{"template", "ogcloud", chart, "--namespace", namespace}
	for _, file := range values {
		args = append(args, "-f", file)
	}
	output, err := exec.CommandContext(t.Context(), "helm", args...).Output()
	if err != nil {
		var failed *exec.ExitError
		if errors.As(err, &failed) {
			t.Fatalf("render %s: %v\n%s", chart, err, failed.Stderr)
		}
		t.Fatalf("render %s: %v", chart, err)
	}
	objects := map[string]object{}
	for _, o := range decodeRendered(t, output) {
		objects[fmt.Sprintf("%s/%s", o.kind(), o.name())] = o
	}
	return objects
}
