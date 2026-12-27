package deploytest

import (
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"
)

const imagesScript = "../../deploy/k3s/images.sh"

// checkout is a repository whose first commit is release 1.0.0 and whose second one no release.
func checkout(t *testing.T) (string, func(ref string)) {
	t.Helper()
	dir := t.TempDir()
	git := func(args ...string) {
		t.Helper()
		command := exec.CommandContext(t.Context(), "git", append([]string{"-C", dir, "-c", "user.name=t", "-c", "user.email=t@example.com"}, args...)...)
		if out, err := command.CombinedOutput(); err != nil {
			t.Fatalf("git %v: %v\n%s", args, err, out)
		}
	}
	git("init", "-q")
	git("commit", "-q", "--allow-empty", "-m", "a release")
	git("tag", "v1.0.0")
	git("commit", "-q", "--allow-empty", "-m", "after it")
	return dir, func(ref string) { git("checkout", "-q", ref) }
}

// imageValues runs image_values in dir as install.sh does.
func imageValues(t *testing.T, dir, version, tag string) (string, error) {
	t.Helper()
	script, err := filepath.Abs(imagesScript)
	if err != nil {
		t.Fatal(err)
	}
	command := exec.CommandContext(t.Context(), "bash", "-euo", "pipefail", "-c", `source "$0" && image_values`, script)
	command.Dir = dir
	command.Env = append(command.Environ(), "OGCLOUD_VERSION="+version, "OGCLOUD_TAG="+tag)
	out, err := command.CombinedOutput()
	return string(out), err
}

func TestAReleaseInstallTakesThePublishedImages(t *testing.T) {
	dir, checkOut := checkout(t)
	checkOut("v1.0.0")
	out, err := imageValues(t, dir, "1.0.0", "")
	if err != nil {
		t.Fatalf("refused: %v\n%s", err, out)
	}
	// The release's own chart names them, so any value here would stand in its way.
	if out != "" {
		t.Errorf("the chart gets %q, want nothing", out)
	}
}

func TestABuiltInstallTakesTheClustersOwnImages(t *testing.T) {
	out, err := imageValues(t, t.TempDir(), "", "test-abc")
	if err != nil {
		t.Fatalf("refused: %v\n%s", err, out)
	}
	var values struct{ Image map[string]string }
	if err := yaml.Unmarshal([]byte(out), &values); err != nil {
		t.Fatal(err)
	}
	want := map[string]string{"registry": "ogcloud-local", "tag": "test-abc", "pullPolicy": "Never"}
	for key, value := range want {
		if values.Image[key] != value {
			t.Errorf("image.%s is %q, want %q", key, values.Image[key], value)
		}
	}
}

// A chart fits only the images of its own release.
func TestAnInstallThatCannotFitIsRefused(t *testing.T) {
	tests := map[string]struct{ ref, version, tag, says string }{
		"neither named":          {ref: "v1.0.0", says: "OGCLOUD_VERSION"},
		"both named":             {ref: "v1.0.0", version: "1.0.0", tag: "test-abc", says: "not both"},
		"another commit":         {ref: "HEAD", version: "1.0.0", says: "git checkout v1.0.0"},
		"a release not here yet": {ref: "v1.0.0", version: "1.1.0", says: "git fetch --tags"},
		"a version with its 'v'": {ref: "v1.0.0", version: "v1.0.0", says: "without the v"},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			dir, checkOut := checkout(t)
			checkOut(test.ref)
			out, err := imageValues(t, dir, test.version, test.tag)
			if err == nil || !strings.Contains(out, test.says) {
				t.Errorf("err %v, says %q, want a refusal that names %q", err, out, test.says)
			}
		})
	}
}
