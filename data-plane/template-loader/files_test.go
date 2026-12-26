package templateloader

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"maps"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
)

type entry struct {
	name     string
	typeflag byte
	content  string
	link     string
}

func archive(t *testing.T, entries ...entry) []byte {
	t.Helper()
	var buffer bytes.Buffer
	zipped := gzip.NewWriter(&buffer)
	writer := tar.NewWriter(zipped)
	for _, e := range entries {
		header := &tar.Header{Name: e.name, Typeflag: e.typeflag, Mode: 0o644, Size: int64(len(e.content)), Linkname: e.link}
		if e.typeflag != tar.TypeReg {
			header.Size = 0
		}
		if err := writer.WriteHeader(header); err != nil {
			t.Fatal(err)
		}
		if _, err := writer.Write([]byte(e.content)); e.typeflag == tar.TypeReg && err != nil {
			t.Fatal(err)
		}
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	if err := zipped.Close(); err != nil {
		t.Fatal(err)
	}
	return buffer.Bytes()
}

func gzipped(t *testing.T, content []byte) []byte {
	t.Helper()
	var buffer bytes.Buffer
	zipped := gzip.NewWriter(&buffer)
	if _, err := zipped.Write(content); err != nil {
		t.Fatal(err)
	}
	if err := zipped.Close(); err != nil {
		t.Fatal(err)
	}
	return buffer.Bytes()
}

func dataRoot(t *testing.T) (*os.Root, string) {
	t.Helper()
	dir := t.TempDir()
	root, err := os.OpenRoot(dir)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = root.Close() })
	return root, dir
}

func sum(content []byte) string {
	digest := sha256.Sum256(content)
	return hex.EncodeToString(digest[:])
}

func TestArchivesAreExtractedIntoTheDataDirectory(t *testing.T) {
	root, dir := dataRoot(t)

	err := extract(root, bytes.NewReader(archive(t,
		entry{name: "world/", typeflag: tar.TypeDir},
		entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "level"},
		entry{name: "./server.properties", typeflag: tar.TypeReg, content: "motd=hi"},
	)), 1<<20)

	if err != nil {
		t.Fatalf("extract: %v", err)
	}
	if content, _ := os.ReadFile(filepath.Join(dir, "world", "level.dat")); string(content) != "level" {
		t.Errorf("level.dat = %q", content)
	}
}

// git archive, and so GitHub's downloads, start with the commit in a header of its own.
func TestArchivesMadeByGitAreExtracted(t *testing.T) {
	root, dir := dataRoot(t)
	var buffer bytes.Buffer
	zipped := gzip.NewWriter(&buffer)
	writer := tar.NewWriter(zipped)
	commit := &tar.Header{Typeflag: tar.TypeXGlobalHeader, Name: "pax_global_header", PAXRecords: map[string]string{"comment": "0a1b2c"}}
	file := &tar.Header{Typeflag: tar.TypeReg, Name: "server.properties", Mode: 0o644, Size: 2}
	if err := errors.Join(writer.WriteHeader(commit), writer.WriteHeader(file)); err != nil {
		t.Fatal(err)
	}
	if _, err := writer.Write([]byte("hi")); err != nil {
		t.Fatal(err)
	}
	if err := errors.Join(writer.Close(), zipped.Close()); err != nil {
		t.Fatal(err)
	}

	if err := extract(root, &buffer, 1<<20); err != nil {
		t.Fatalf("extract: %v", err)
	}

	if got, _ := os.ReadFile(filepath.Join(dir, "server.properties")); string(got) != "hi" {
		t.Errorf("server.properties = %q", got)
	}
}

func TestUnsafeArchivesAreRefused(t *testing.T) {
	tests := map[string][]entry{
		"parent":   {{name: "../escape", typeflag: tar.TypeReg, content: "x"}},
		"absolute": {{name: "/etc/passwd", typeflag: tar.TypeReg, content: "x"}},
		"nested":   {{name: "world/../../escape", typeflag: tar.TypeReg, content: "x"}},
		"symlink":  {{name: "plugins", typeflag: tar.TypeSymlink, link: "/etc"}},
		"hardlink": {{name: "passwd", typeflag: tar.TypeLink, link: "/etc/passwd"}},
		"too big":  {{name: "big", typeflag: tar.TypeReg, content: "0123456789"}},
	}
	for name, entries := range tests {
		t.Run(name, func(t *testing.T) {
			root, dir := dataRoot(t)

			err := extract(root, bytes.NewReader(archive(t, entries...)), 8)

			if !errors.Is(err, ErrUnsafe) {
				t.Errorf("extract = %v", err)
			}
			if _, statErr := os.Stat(filepath.Join(filepath.Dir(dir), "escape")); statErr == nil {
				t.Error("a file escaped the data directory")
			}
		})
	}
}

func TestDownloadsMustMatchTheirChecksum(t *testing.T) {
	content := []byte("plugin bytes")
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write(content) }))
	defer server.Close()
	root, dir := dataRoot(t)
	good := &nodev1.Download{Url: server.URL, Sha256: sum(content), SizeBytes: uint64(len(content))}
	bad := &nodev1.Download{Url: server.URL, Sha256: sum([]byte("other")), SizeBytes: uint64(len(content))}

	if err := install(context.Background(), server.Client(), root, "plugins/ogcloud.jar", good); err != nil {
		t.Fatalf("install: %v", err)
	}
	err := install(context.Background(), server.Client(), root, "plugins/tampered.jar", bad)

	if installed, _ := os.ReadFile(filepath.Join(dir, "plugins", "ogcloud.jar")); string(installed) != string(content) {
		t.Errorf("installed %q", installed)
	}
	if err == nil {
		t.Error("a tampered download was accepted")
	}
	if leftovers, _ := os.ReadDir(filepath.Join(dir, "plugins")); len(leftovers) != 1 {
		t.Errorf("plugins holds %d files; the tampered one must not stay", len(leftovers))
	}
}

// meddling changes the data directory once the archive has reached a size, as a server that plays on does.
type meddling struct {
	bytes.Buffer
	after  int
	meddle func()
}

func (m *meddling) Write(p []byte) (int, error) {
	if m.meddle != nil && m.Len() >= m.after {
		m.meddle()
		m.meddle = nil
	}
	return m.Buffer.Write(p) //nolint:wrapcheck // never fails.
}

// The server may rename, delete or rewrite any file while it is packed; one of them must not fail the whole push.
func TestAPushTakesARunningServerAsItIs(t *testing.T) {
	// Random bytes, so the archive grows with every file.
	noise := func(size int) []byte {
		content := make([]byte, size)
		_, _ = rand.Read(content)
		return content
	}
	before := map[string]string{
		"a.dat": string(noise(1 << 20)), "b.dat": "before", "m/c.dat": "beside", "z.dat": "last",
	}
	without := func(name string) map[string]string {
		rest := maps.Clone(before)
		delete(rest, name)
		return rest
	}
	shrunk := maps.Clone(before)
	shrunk["b.dat"] = "ab"
	for name, tt := range map[string]struct {
		meddle  func(dir string) error
		want    map[string]string
		changed []string
	}{
		"a file is deleted":      {func(dir string) error { return os.Remove(filepath.Join(dir, "b.dat")) }, without("b.dat"), []string{"b.dat"}},
		"a directory is deleted": {func(dir string) error { return os.RemoveAll(filepath.Join(dir, "m")) }, without("m/c.dat"), []string{"m"}},
		"a file is rewritten":    {func(dir string) error { return os.WriteFile(filepath.Join(dir, "b.dat"), []byte("ab"), 0o600) }, shrunk, nil},
	} {
		t.Run(name, func(t *testing.T) {
			root, dir := dataRoot(t)
			for file, content := range before {
				if err := writeFile(root, file, strings.NewReader(content)); err != nil {
					t.Fatal(err)
				}
			}
			// The first file is being packed, and the ones beside it are listed already.
			out := &meddling{after: 1 << 10}
			out.meddle = func() {
				if err := tt.meddle(dir); err != nil {
					t.Error(err)
				}
			}

			left, err := pack(root, out, excluder{})
			if err != nil {
				t.Fatalf("pack: %v", err)
			}
			if !slices.Equal(left.changed, tt.changed) {
				t.Errorf("reported %v as changed, want %v", left.changed, tt.changed)
			}

			got := contents(t, out.Bytes())
			for file := range before {
				if got[file] != tt.want[file] {
					t.Errorf("%s has %d bytes, want %d", file, len(got[file]), len(tt.want[file]))
				}
			}
			if len(got) != len(tt.want) {
				t.Errorf("the archive holds %d files, want %d", len(got), len(tt.want))
			}
		})
	}
}

// A file cut while it is read keeps the size its header already names.
func TestAFileThatShrinksWhileItIsReadIsFilledUp(t *testing.T) {
	root, dir := dataRoot(t)
	content := make([]byte, 4<<20)
	_, _ = rand.Read(content)
	if err := writeFile(root, "r.0.0.mca", bytes.NewReader(content)); err != nil {
		t.Fatal(err)
	}
	if err := writeFile(root, "z.dat", strings.NewReader("after")); err != nil {
		t.Fatal(err)
	}
	out := &meddling{after: 1 << 10}
	out.meddle = func() {
		if err := os.Truncate(filepath.Join(dir, "r.0.0.mca"), 2<<20); err != nil {
			t.Error(err)
		}
	}

	left, err := pack(root, out, excluder{})
	if err != nil {
		t.Fatalf("pack: %v", err)
	}
	if !slices.Equal(left.changed, []string{"r.0.0.mca"}) {
		t.Errorf("reported %v as changed", left.changed)
	}

	got := contents(t, out.Bytes())
	if len(got["r.0.0.mca"]) != len(content) || got["z.dat"] != "after" {
		t.Errorf("r.0.0.mca has %d bytes, z.dat is %q", len(got["r.0.0.mca"]), got["z.dat"])
	}
}
