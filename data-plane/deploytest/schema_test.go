package deploytest

import (
	"encoding/json"
	"os"
	"slices"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"
)

// values.schema.json refuses what would otherwise install silently wrong.
func TestTheSchemaRefusesValuesOperatorsGotWrong(t *testing.T) {
	for name, test := range map[string]struct {
		args []string
		want string
	}{
		// The owner must choose (D-0046); the chart has no default.
		"no EULA choice": {[]string{"--set", "publicOrigin=https://cloud.example.com"}, "eulaAccepted"},
		"a mistyped key": {[]string{"--set", "monitring.enabled=true"}, "monitring"},
		"an origin with a path": {
			[]string{"--set", "publicOrigin=https://cloud.example.com/app", "--set", "minecraft.eulaAccepted=true"}, "publicOrigin",
		},
		// Kafka could never create the topics.
		"more copies than brokers": {
			[]string{
				"--set", "publicOrigin=https://cloud.example.com", "--set", "minecraft.eulaAccepted=true",
				"--set", "edge.tls.issuer.name=ogcloud-internal", "--set", "kafka.nodes.replicas=1",
			}, "kafka.replicationFactor",
		},
		"no key in use": {
			[]string{
				"--set", "publicOrigin=https://cloud.example.com", "--set", "minecraft.eulaAccepted=true",
				"--set-json", "api.keys.totp=[]",
			}, "totp",
		},
	} {
		t.Run(name, func(t *testing.T) {
			_, err := helmTemplate(t, nil, test.args...)
			if err == nil || !strings.Contains(err.Error(), test.want) {
				t.Errorf("rendered, or failed without naming %s: %v", test.want, err)
			}
		})
	}
}

func TestTheSchemaRefusesMistypedValues(t *testing.T) {
	for _, values := range []string{
		// Spring reads a number without a unit as milliseconds, so the cleanup would delete everything.
		"retention.auditLog=90", "retention.deletedGroupGrace=7", "retention.auditLog=0d", "retention.backups=336h",
		"api.replica=3", "kafka.replicas=5", "valkey.sentinal=true", "loadbalancer.trustedProxy={10.0.0.0/8}",
		"edge.tls.letsEncrypt.enable=true", "networkPolicies.mojng=false", "postgres.resources.limit=1Gi",
		"controller.resources.limits.memory=2GiB",
		// PostgreSQL, Kafka and Valkey only run in the cluster (D-0334).
		"postgres.inCluster=false", "kafka.bootstrapServers=kafka.example.com:9093", "valkey.addresses={valkey.example.com:6379}",
	} {
		key, _, _ := strings.Cut(values, "=")
		t.Run(values, func(t *testing.T) {
			_, err := helmTemplate(t, []string{hetznerValues}, "--set", values)
			if err == nil {
				t.Fatal("rendered")
			}
			for _, name := range strings.Split(key, ".") {
				if !strings.Contains(err.Error(), name) {
					t.Errorf("the refusal does not name %s: %v", name, err)
				}
			}
		})
	}
}

// The values whose keys are not the chart's own: subcharts', Spring's and Kubernetes'.
var openValues = []string{"global", "seaweedfs", "api.config", "controller.config", "loadbalancer.service.annotations", "servers.quota"}

// Whatever the chart takes is in the schema, so that nothing it does not take passes.
func TestTheSchemaKnowsEveryValue(t *testing.T) {
	var schema, defaults map[string]any
	source, err := os.ReadFile(chartDir + "/values.schema.json")
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(source, &schema); err != nil {
		t.Fatal(err)
	}
	source, err = os.ReadFile(chartDir + "/values.yaml")
	if err != nil {
		t.Fatal(err)
	}
	if err := yaml.Unmarshal(source, &defaults); err != nil {
		t.Fatal(err)
	}
	var check func(path string, node any, value map[string]any)
	check = func(path string, node any, value map[string]any) {
		if slices.Contains(openValues, path) {
			return
		}
		if name, ok := strings.CutPrefix(str(node, "$ref"), "#/definitions/"); ok {
			node = get(schema, "definitions", name)
		}
		if get(node, "additionalProperties") != false {
			t.Errorf("%q takes keys the chart does not have", path)
		}
		for key, inner := range value {
			known := get(node, "properties", key)
			if known == nil {
				t.Errorf("%s of %q is not in the schema", key, path)
			}
			if nested, ok := inner.(map[string]any); ok {
				check(strings.TrimPrefix(path+"."+key, "."), known, nested)
			}
		}
	}
	check("", schema, defaults)
}
