package deploytest

import (
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
)

const rootKeyScript = "../../deploy/backup/root-key.sh"

// exported renders objects as root-key.sh's go-template does.
func exported(objects ...string) string {
	var out strings.Builder
	for _, object := range objects {
		kind, name, _ := strings.Cut(object, "/")
		out.WriteString("---\napiVersion: v1\nkind: " + kind + "\nmetadata:\n  name: " + name + "\n  labels:\n" +
			"    app.kubernetes.io/managed-by: \"ogcloud-bootstrap\"\ndata:\n  \"key\": \"dmFsdWU=\"\n")
	}
	return out.String()
}

// fakes writes each tool as an executable shell script into a new directory, and the files beside them. It returns
// the directory and an environment that puts it first on PATH and names it in FAKE.
func fakes(t *testing.T, tools, files map[string]string) (string, []string) {
	t.Helper()
	dir := t.TempDir()
	for name, content := range files {
		writeFile(t, filepath.Join(dir, name), content, 0o600)
	}
	for name, script := range tools {
		writeFile(t, filepath.Join(dir, name), "#!/bin/sh\n"+script, 0o700)
	}
	return dir, append(os.Environ(), "PATH="+dir+string(os.PathListSeparator)+os.Getenv("PATH"), "FAKE="+posix(dir))
}

func writeFile(t *testing.T, path, content string, mode os.FileMode) {
	t.Helper()
	if err := os.WriteFile(path, []byte(content), mode); err != nil {
		t.Fatal(err)
	}
}

// posix writes a path as bash and its tools read it: on Windows, tar would take the C of C:\ for a host.
func posix(path string) string {
	volume := filepath.VolumeName(path)
	if volume == "" {
		return path
	}
	return "/" + strings.ToLower(strings.TrimSuffix(volume, ":")) + filepath.ToSlash(path[len(volume):])
}

// runScript runs a repository script with bash and returns what it printed.
func runScript(t *testing.T, env []string, script string, args ...string) (string, error) {
	t.Helper()
	command := exec.CommandContext(t.Context(), "bash", posix(script))
	for _, arg := range args {
		command.Args = append(command.Args, posix(arg))
	}
	command.Env = env
	out, err := command.CombinedOutput()
	return string(out), err
}

// exportRootKey runs root-key.sh export against a kubectl that prints labelled for the bootstrap selector and backup
// for the backup credentials.
func exportRootKey(t *testing.T, labelled, backup string) (string, error) {
	t.Helper()
	dir, env := fakes(t,
		map[string]string{"kubectl": "case \"$*\" in\n  *--field-selector*) cat \"$FAKE/backup\" ;;\n  *--selector*) cat \"$FAKE/labelled\" ;;\nesac\n"},
		map[string]string{"labelled": labelled, "backup": backup})
	file := filepath.Join(dir, "export", "root-key.yaml")
	if out, err := runScript(t, env, rootKeyScript, "export", file); err != nil {
		return out, err
	}
	content, readErr := os.ReadFile(file)
	if readErr != nil {
		t.Fatal(readErr)
	}
	return string(content), nil
}

var essentials = []string{"Secret/ogcloud-infisical-root", "ConfigMap/ogcloud-infisical-state", "Secret/ogcloud-infisical-break-glass"}

func TestTheRootKeyExportHoldsWhatARestoreNeeds(t *testing.T) {
	content, err := exportRootKey(t, exported(essentials...), exported("Secret/ogcloud-backup-s3"))
	if err != nil {
		t.Fatalf("the export failed: %v\n%s", err, content)
	}
	for _, name := range []string{"ogcloud-infisical-root", "ogcloud-infisical-break-glass", "ogcloud-backup-s3"} {
		if !strings.Contains(content, "  name: "+name+"\n") {
			t.Errorf("the export lacks %s", name)
		}
	}
}

// The backup credentials alone are no export: without Infisical's root key a restore cannot decrypt anything.
func TestTheRootKeyExportFailsWithoutItsEssentials(t *testing.T) {
	tests := map[string]string{
		"nothing labelled":       "",
		"no Infisical root key":  exported(essentials[1:]...),
		"no break-glass login":   exported(essentials[:2]...),
		"no bootstrap state map": exported(essentials[0], essentials[2]),
	}
	for name, labelled := range tests {
		t.Run(name, func(t *testing.T) {
			if out, err := exportRootKey(t, labelled, exported("Secret/ogcloud-backup-s3")); err == nil {
				t.Errorf("the export passed:\n%s", out)
			}
		})
	}
}

// The file an operator refreshes may be the only copy of Infisical's root key.
func TestAFailedRootKeyExportKeepsTheOldOne(t *testing.T) {
	tests := map[string]string{
		"no cluster answers": "echo 'connection refused' >&2; exit 1\n",
		"another cluster":    "true\n",
	}
	for name, kubectl := range tests {
		t.Run(name, func(t *testing.T) {
			dir, env := fakes(t, map[string]string{"kubectl": kubectl}, map[string]string{"root-key.yaml": "the good export"})
			file := filepath.Join(dir, "root-key.yaml")
			if out, err := runScript(t, env, rootKeyScript, "export", file); err == nil {
				t.Errorf("the export passed:\n%s", out)
			}
			if content, err := os.ReadFile(file); err != nil || string(content) != "the good export" {
				t.Errorf("the old export is %q now (%v)", content, err)
			}
			if left, _ := filepath.Glob(file + "?*"); len(left) > 0 {
				t.Errorf("the failed export left %v", left)
			}
		})
	}
}

func TestTheRootKeyExportIsReadableByItsOwnerOnly(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("Windows keeps no file modes")
	}
	dir, env := fakes(t, map[string]string{"kubectl": "cat \"$FAKE/labelled\"\n"}, map[string]string{"labelled": exported(essentials...)})
	file := filepath.Join(dir, "root-key.yaml")
	writeFile(t, file, "an older export", 0o644)
	if out, err := runScript(t, env, rootKeyScript, "export", file); err != nil {
		t.Fatalf("the export failed: %v\n%s", err, out)
	}
	info, err := os.Stat(file)
	if err != nil {
		t.Fatal(err)
	}
	if mode := info.Mode().Perm(); mode != 0o600 {
		t.Errorf("the export's mode is %o, want 600", mode)
	}
}
