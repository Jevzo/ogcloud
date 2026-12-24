package deploytest

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"

	"github.com/jevzo/ogcloud/data-plane/internal/testimages"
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

// tag returns the tag of an image reference, without its digest.
func tag(image string) string {
	image, _, _ = strings.Cut(image, "@")
	return image[strings.LastIndex(image, ":")+1:]
}
