package notices

import (
	"archive/zip"
	"bytes"
	"fmt"
	"maps"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"testing"
)

func write(t *testing.T, dir string, contents map[string]string) string {
	t.Helper()
	for name, content := range contents {
		file := filepath.Join(dir, filepath.FromSlash(name))
		if err := os.MkdirAll(filepath.Dir(file), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(file, []byte(content), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func writeJar(t *testing.T, file string, contents map[string]string) {
	t.Helper()
	write(t, filepath.Dir(file), map[string]string{filepath.Base(file): jarOf(t, contents)})
}

func jarOf(t *testing.T, contents map[string]string) string {
	t.Helper()
	var out bytes.Buffer
	jar := zip.NewWriter(&out)
	for _, name := range slices.Sorted(maps.Keys(contents)) {
		entry, err := jar.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := entry.Write([]byte(contents[name])); err != nil {
			t.Fatal(err)
		}
	}
	if err := jar.Close(); err != nil {
		t.Fatal(err)
	}
	return out.String()
}

func expect(t *testing.T, got []Component, err error, want ...Component) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got  %+v\nwant %+v", got, want)
	}
}

func TestGoPackagesTakeTheTextsOnTheirWay(t *testing.T) {
	dir := write(t, t.TempDir(), map[string]string{
		"LICENSE": "module", "NOTICE": "note", "license.go": "package a", "used/COPYING": "used", "used/deep/a.go": "",
		"unused/LICENSE": "unused",
	})
	module := fmt.Sprintf(`{"Path": "example.com/a", "Version": "v1.2.3", "Dir": %q}`, dir)
	list := fmt.Sprintf(`{"Dir": "/go/src/fmt"}
{"Dir": %q, "Module": %s}
{"Dir": %q, "Module": %s}
{"Dir": "/ours", "Module": {"Path": "ours", "Main": true}}`, filepath.Join(dir, "used", "deep"), module, dir, module)

	got, err := GoPackages(strings.NewReader(list))

	expect(t, got, err, Component{
		Name: "example.com/a", Version: "v1.2.3", Source: "https://pkg.go.dev/example.com/a@v1.2.3",
		Texts: []string{"used", "module"}, Notices: []string{"note"},
	})
}

func TestGoRoot(t *testing.T) {
	dir := write(t, t.TempDir(), map[string]string{"VERSION": "go1.27.4\ntime 2026-12-01\n", "LICENSE": "go"})
	got, err := GoRoot(dir)
	expect(t, []Component{got}, err, Component{Name: "Go", Version: "1.27.4", Source: "https://go.dev/dl/", Texts: []string{"go"}})
}

func TestNpm(t *testing.T) {
	got, err := ViteLicenses(strings.NewReader(`[{"name": "@a/b", "version": "1.0.0", "identifier": "MIT", "text": "mit"},
		{"name": "c", "version": "2.0.0"}]`))
	expect(t, got, err,
		Component{
			Name: "@a/b", Version: "1.0.0", Licenses: []string{"MIT"}, Source: "https://www.npmjs.com/package/@a/b/v/1.0.0",
			Texts: []string{"mit"},
		},
		Component{Name: "c", Version: "2.0.0", Source: "https://www.npmjs.com/package/c/v/2.0.0"})

	dir := write(t, t.TempDir(), map[string]string{
		"package.json": `{"name": "font", "version": "5.0.0", "license": "OFL-1.1"}`, "LICENSE": "ofl",
	})
	font, err := NpmPackage(dir)
	expect(t, []Component{font}, err, Component{
		Name: "font", Version: "5.0.0", Licenses: []string{"OFL-1.1"}, Source: "https://www.npmjs.com/package/font/v/5.0.0",
		Texts: []string{"ofl"},
	})
}

func TestCargoCratesAreThoseInTheBinary(t *testing.T) {
	dir := write(t, t.TempDir(), map[string]string{
		"used/LICENSE-MIT": "mit", "used/Cargo.toml": "", "deep/Cargo.toml": "", "deep/docs/terms": "terms",
	})
	crate := func(name, more string) string {
		return fmt.Sprintf(`{"id": %q, "name": %q, "version": "1.0.0", "license": "MIT", "manifest_path": %q, "targets": [{"kind": ["lib"]}]%s}`,
			name, name, filepath.Join(dir, name, "Cargo.toml"), more)
	}
	metadata := fmt.Sprintf(`{"packages": [%s, %s, %s, %s, %s,
		{"id": "macro", "name": "macro", "targets": [{"kind": ["proc-macro"]}]}],
	"resolve": {"root": "app", "nodes": [
		{"id": "app", "deps": [
			{"pkg": "used", "dep_kinds": [{"kind": "build"}, {"kind": null}]},
			{"pkg": "macro", "dep_kinds": [{"kind": null}]},
			{"pkg": "builds", "dep_kinds": [{"kind": "build"}]},
			{"pkg": "tests", "dep_kinds": [{"kind": "dev"}]}]},
		{"id": "used", "deps": [{"pkg": "deep", "dep_kinds": [{"kind": null}]}, {"pkg": "used", "dep_kinds": [{"kind": null}]}]},
		{"id": "macro", "deps": [{"pkg": "builds", "dep_kinds": [{"kind": null}]}]}]}}`,
		crate("app", ""), crate("used", ""), crate("deep", `, "license_file": "docs/terms"`), crate("builds", ""), crate("tests", ""))

	got, err := CargoCrates(strings.NewReader(metadata))

	expect(t, got, err,
		Component{
			Name: "used", Version: "1.0.0", Licenses: []string{"MIT"}, Source: "https://crates.io/crates/used/1.0.0", Texts: []string{"mit"},
		},
		Component{
			Name: "deep", Version: "1.0.0", Licenses: []string{"MIT"}, Source: "https://crates.io/crates/deep/1.0.0", Texts: []string{"terms"},
		})
}

const pom = `<project xmlns="http://maven.apache.org/POM/4.0.0"><url>https://example.com/b</url>
<licenses><license><name>Apache
  License</name></license><license><name>MIT</name></license></licenses></project>`

func TestGradleLibrariesHoldOthersUnpacked(t *testing.T) {
	jar := filepath.Join(t.TempDir(), "a-1.jar")
	writeJar(t, jar, map[string]string{
		"META-INF/LICENSE.txt": "text", "META-INF/NOTICE": "note", "a/License.class": "no text",
		"META-INF/maven/g/a/pom.properties": "version=1", "META-INF/maven/g/a/pom.xml": pom,
		"META-INF/maven/g/b/pom.properties": "#made by Maven\nversion=2\n", "META-INF/maven/g/b/pom.xml": pom,
	})

	got, err := known(t, false).GradleLibraries(strings.NewReader("g:a\t1\tEPL-2.0|LGPL-2.1\thttps://example.com/a\t" + jar + "\n"))

	expect(t, got, err,
		Component{
			Name: "g:a", Version: "1", Licenses: []string{"EPL-2.0", "LGPL-2.1"}, Source: "https://example.com/a",
			Texts: []string{"text"}, Notices: []string{"note"},
		},
		Component{Name: "g:b", Version: "2", Licenses: []string{"Apache License", "MIT"}, Source: "https://example.com/b"})

	if _, err := known(t, false).GradleLibraries(strings.NewReader("g:a\t1\n")); err == nil {
		t.Error("a broken line has to fail")
	}
}

func TestJarFolder(t *testing.T) {
	dir := t.TempDir()
	writeJar(t, filepath.Join(dir, "server.jar"), map[string]string{
		"LICENSE.txt": "server", "META-INF/maven/g/inside/pom.properties": "version=3",
		"META-INF/libraries/org/example/deep/2.0/deep-2.0.jar": jarOf(t, map[string]string{"LICENSE": "deep"}),
		"META-INF/jars/lone-mod-0.5.jar":                       jarOf(t, map[string]string{"NOTICE": "mod"}),
		"META-INF/versions/26.3/server-26.3.jar":               jarOf(t, map[string]string{"COPYING": "patched"}),
	})
	writeJar(t, filepath.Join(dir, "libraries", "org", "example", "lib", "1.5", "lib-1.5-linux.jar"), map[string]string{
		"META-INF/maven/org.example/lib/pom.properties": "version=1.5", "META-INF/maven/org.example/lib/pom.xml": pom,
	})
	server := Software{
		Component: Component{Name: "Server", Version: "26.3", Licenses: []string{"GPL-3.0"}, Source: "https://example.com/server"},
		Jars:      []string{"server*.jar"},
	}

	got, err := known(t, true).JarFolder(dir, []Software{server})

	expect(t, got, err,
		Component{Name: "org.example:lib", Version: "1.5", Licenses: []string{"Apache License", "MIT"}, Source: "https://example.com/b"},
		Component{Name: "lone-mod", Version: "0.5", Notices: []string{"mod"}},
		Component{Name: "org.example:deep", Version: "2.0", Texts: []string{"deep"}},
		Component{Name: "g:inside", Version: "3"},
		Component{
			Name: "Server", Version: "26.3", Licenses: []string{"GPL-3.0"}, Source: "https://example.com/server",
			Texts: []string{"server", "patched"},
		})

	if _, err := known(t, true).JarFolder(dir, nil); err == nil || !strings.Contains(err.Error(), "server.jar: whose jar is this?") {
		t.Errorf("a jar nobody names has to fail: %v", err)
	}
	server.Jars = append(server.Jars, "gone/*.jar")
	if _, err := known(t, true).JarFolder(dir, []Software{server}); err == nil || !strings.Contains(err.Error(), "no gone/*.jar") {
		t.Errorf("named jars that are not there have to fail: %v", err)
	}
}

func TestJarsNameWhoseCodeLiesInThem(t *testing.T) {
	inJar := func(whole bool, c Component, files ...string) ([]Component, error) {
		contents := map[string]string{}
		for _, file := range files {
			contents[file] = ""
		}
		file := filepath.Join(t.TempDir(), "a.jar")
		writeJar(t, file, contents)
		return known(t, true).readJarFile(file, &c, whole)
	}
	server, library := Component{Name: "Server", Version: "2"}, Component{Name: "g:a", Version: "1"}

	got, err := inJar(true, server, "server/A.class", "org/asm/ours/B.class", "META-INF/versions/9/org/asm/C.class", "native/zip.so", "module-info.class")
	expect(t, got, err, Component{Name: "org.asm:asm", Version: "inside Server 2"}, Component{Name: "zip", Version: "inside Server 2"})
	got, err = inJar(true, server, "io/netty/A.class", "META-INF/maven/io.netty/netty-buffer/pom.properties")
	expect(t, got, err, Component{Name: "io.netty:netty-buffer"})
	if _, err := inJar(true, server, "server/A.class", "who/B.class"); err == nil || !strings.Contains(err.Error(), "whose are who?") {
		t.Errorf("a program has to answer for all it holds: %v", err)
	}

	for name, files := range map[string][]string{
		"its own packages nobody named": {"a/A.class", "a/b/B.class"}, "one that others hold too": {"org/asm/A.class", "org/asm/b/B.class"},
	} {
		if got, err := inJar(false, library, files...); err != nil || got != nil {
			t.Errorf("%s: got %v, %v", name, got, err)
		}
	}
	if _, err := inJar(false, library, "a/A.class", "org/asm/B.class"); err == nil || !strings.Contains(err.Error(), "whose are a?") {
		t.Errorf("a library with another one in it has to be named as a whole: %v", err)
	}
	got, err = inJar(false, Component{Name: "io.netty:netty-codec"}, "io/netty/A.class", "org/asm/B.class")
	expect(t, got, err, Component{Name: "org.asm:asm", Version: "inside io.netty:netty-codec"})
}

func TestFileNames(t *testing.T) {
	for name, want := range map[string]bool{
		"LICENSE": true, "License.txt": true, "LICENCE.md": true, "LICENSE-APACHE": true, "UNLICENSE": true, "COPYING.LESSER": true,
		"licenses.json": false, "license.go": false, "LicenseChecker.class": false, "NOTICE": true, "ThirdPartyNotices.txt": true,
		"notice.html": false, "noticeboard.txt": false, "README.md": false,
	} {
		if got := !codeName.MatchString(name) && (textName.MatchString(name) || noticeName.MatchString(name)); got != want {
			t.Errorf("%s: got %v", name, got)
		}
	}
}
