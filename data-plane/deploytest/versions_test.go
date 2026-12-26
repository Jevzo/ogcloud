package deploytest

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"

	"github.com/jevzo/ogcloud/data-plane/internal/testimages"
	"github.com/jevzo/ogcloud/data-plane/pkg/contracts/profiles"
)

// The integration tests speak for production only while both run the same versions (D-0113). Renovate raises the two
// pins of some of them apart, and Kafka's in the chart not at all.
func TestTheTestsRunTheVersionsTheChartRuns(t *testing.T) {
	content, err := os.ReadFile(filepath.Join(chartDir, "values.yaml"))
	if err != nil {
		t.Fatal(err)
	}
	var values struct {
		Postgres, Valkey, Infisical struct{ Image string }
		Kafka                       struct{ Version string }
	}
	if err := yaml.Unmarshal(content, &values); err != nil {
		t.Fatal(err)
	}
	for name, chart := range map[string]string{
		"kafka":     values.Kafka.Version,
		"postgres":  tag(values.Postgres.Image),
		"valkey":    tag(values.Valkey.Image),
		"infisical": tag(values.Infisical.Image),
	} {
		image, err := testimages.Image(name)
		if err != nil {
			t.Fatal(err)
		}
		// CloudNativePG's tags go on with the flavour and Debian's release.
		if version, _, _ := strings.Cut(chart, "-"); version != tag(image) {
			t.Errorf("the chart runs %s %s, the tests %s", name, version, tag(image))
		}
	}
}

// minikube and the chart's validation follow the Kubernetes minor of the k3s the tests run (D-0070).
func TestMiseNamesTheKubernetesMinorTheTestsRun(t *testing.T) {
	image, err := testimages.Image("k3s")
	if err != nil {
		t.Fatal(err)
	}
	content, err := os.ReadFile("../../mise.toml")
	if err != nil {
		t.Fatal(err)
	}
	named := regexp.MustCompile(`(?m)^kubernetes = "(\d+\.\d+)\.\d+"$`).FindSubmatch(content)
	if named == nil || !strings.HasPrefix(tag(image), "v"+string(named[1])+".") {
		t.Errorf("mise.toml names Kubernetes %s, the tests run %s", named, tag(image))
	}
}

// The controller's image carries the jar of every integration the catalog names; `images:stage` puts them there.
func TestEveryIntegrationsJarIsStaged(t *testing.T) {
	content, err := os.ReadFile("../../contracts/runtime-profiles.yaml")
	if err != nil {
		t.Fatal(err)
	}
	catalog, err := profiles.Parse(content)
	if err != nil {
		t.Fatal(err)
	}
	tasks, err := os.ReadFile("../../mise.toml")
	if err != nil {
		t.Fatal(err)
	}
	for _, platform := range catalog.Platforms {
		if jar := "ogcloud-" + platform.Integration + ".jar"; !strings.Contains(string(tasks), "/plugins/"+jar) {
			t.Errorf("mise.toml's images:stage does not stage %s, which %s needs", jar, platform.Name)
		}
	}
}

// tag returns the tag of an image reference, without its digest.
func tag(image string) string {
	image, _, _ = strings.Cut(image, "@")
	return image[strings.LastIndex(image, ":")+1:]
}
