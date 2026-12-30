package constants

import (
	"flag"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

var update = flag.Bool("update", false, "rewrite golden files")

func TestRenderersMatchGoldenFiles(t *testing.T) {
	catalog := &Catalog{
		Object: "PodLabels",
		Doc:    "Labels on game server pods.",
		Constants: []Constant{
			{Name: "serverId", Value: "cloud.ogwars.io/server-id"},
			{Name: "role", Value: "cloud.ogwars.io/role", Doc: "backend or proxy."},
			{Name: "maxPods", Type: "int", Value: "64"},
			{Name: "price", Value: "$pod"},
			{Name: "roles", Values: []string{"backend", "$proxy"}, Doc: "every role a pod can have."},
		},
	}
	goSource, err := RenderGo("podlabels", "contracts/pod-labels.yaml", catalog)
	if err != nil {
		t.Fatalf("RenderGo: %v", err)
	}
	for golden, got := range map[string][]byte{
		"labels.go.golden":    goSource,
		"PodLabels.kt.golden": RenderKotlin("io.ogwars.cloud.controller.kube", "contracts/pod-labels.yaml", catalog),
	} {
		compareGolden(t, golden, got)
	}
}

func compareGolden(t *testing.T, golden string, got []byte) {
	t.Helper()
	path := filepath.Join("testdata", golden)
	if *update {
		if err := os.WriteFile(path, got, 0o600); err != nil {
			t.Fatalf("write golden: %v", err)
		}
	}
	want, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read golden: %v", err)
	}
	if string(got) != string(want) {
		t.Errorf("%s differs; rerun with -update after reviewing\n%s", golden, got)
	}
}

func TestRenderTypeScriptListsWhatPeopleRead(t *testing.T) {
	catalog := &Catalog{
		Object: "PermissionNodes",
		Doc:    "What ranks can grant.",
		Constants: []Constant{
			{Name: "server", Value: "ogcloud.admin.server", Doc: `"/ogcloud server" & <all> of it.`},
			{Name: "everything", Value: "${node}.*", Doc: "All below it."},
		},
	}

	got, err := RenderTypeScript("contracts/permission-nodes.yaml", catalog)
	if err != nil {
		t.Fatalf("RenderTypeScript: %v", err)
	}

	compareGolden(t, "permission-nodes.ts.golden", got)
}

func TestRenderTypeScriptRefusesWhatPeopleCannotRead(t *testing.T) {
	for want, constant := range map[string]Constant{
		"silent needs a doc":          {Name: "silent", Value: "x"},
		"most is not a single string": {Name: "most", Type: "int", Value: "64", Doc: "How many."},
		"all is not a single string":  {Name: "all", Values: []string{"x", "y"}, Doc: "Every one."},
	} {
		catalog := &Catalog{Object: "PermissionNodes", Constants: []Constant{constant}}

		if _, err := RenderTypeScript("contracts/permission-nodes.yaml", catalog); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("got %v, want %q", err, want)
		}
	}
}

func TestValidateRejectsBadNamesAndEmptyValues(t *testing.T) {
	catalog := Catalog{Object: "podLabels", Constants: []Constant{
		{Name: "a", Value: "x"}, {Name: "a", Value: "y"}, {Name: "b"}, {Name: "e", Value: "x", Values: []string{"y"}}, {Name: "f", Values: []string{""}},
		{Name: "c", Type: "int", Value: "lots"}, {Name: "d", Type: "float", Value: "1.5"},
	}}

	err := catalog.Validate()

	for _, want := range []string{"PascalCase", "unique lowerCamelCase", "b needs a value", "e needs a value", "f needs a value", "not an int", "unknown type"} {
		if err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("missing %q in %v", want, err)
		}
	}
}
