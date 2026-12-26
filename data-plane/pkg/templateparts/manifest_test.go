package templateparts

import (
	"bytes"
	"compress/gzip"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"google.golang.org/protobuf/encoding/protowire"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

var update = flag.Bool("update", false, "rewrite the golden manifest")

// The control plane's tests read the same file.
var golden = filepath.Join("..", "..", "..", "contracts", "testdata", "template-manifest.binpb")

func sample() Version {
	return Version{
		Files: []File{
			{Path: "eula.txt"}, {Path: "server.properties", Size: 5}, {Path: "world/level.dat", Size: 7},
			{Path: "world/region/r.0.0.mca", Size: 11},
		},
		Parts:            []Part{{SumOf([]byte("a")), 12}, {SumOf([]byte("b")), 8}, {SumOf([]byte("c")), 3}},
		EmptyDirectories: []string{"plugins/empty"},
		Background:       true,
	}
}

func TestManifestsAreWrittenAsTheControlPlaneReadsThem(t *testing.T) {
	stored, err := sample().Marshal()
	if err != nil {
		t.Fatalf("Marshal: %v", err)
	}
	// Unpacked, since another Go release may gzip the same bytes differently.
	content := unpack(t, stored)
	if *update {
		if err := os.WriteFile(golden, content, 0o600); err != nil {
			t.Fatalf("update: %v", err)
		}
	}
	want, err := os.ReadFile(golden)
	if err != nil {
		t.Fatalf("golden: %v", err)
	}
	if !bytes.Equal(content, want) {
		t.Errorf("the manifest differs from %s; rerun with -update after reviewing", golden)
	}
	read, err := Read(pack(t, want))
	if err != nil || !reflect.DeepEqual(read, sample()) {
		t.Errorf("Read: %+v, %v", read, err)
	}
	if read.Size() != 23 {
		t.Errorf("Size: %d", read.Size())
	}
	parts, background, err := PartsIn(stored)
	if err != nil || len(parts) != 3 || !parts[SumOf([]byte("b"))] || !background {
		t.Errorf("PartsIn: %v, %v, %v", parts, background, err)
	}
}

func unpack(t *testing.T, stored []byte) []byte {
	t.Helper()
	reader, err := gzip.NewReader(bytes.NewReader(stored))
	if err != nil {
		t.Fatal(err)
	}
	content, err := io.ReadAll(reader)
	if err != nil {
		t.Fatal(err)
	}
	return content
}

func pack(t *testing.T, content []byte) []byte {
	t.Helper()
	var stored bytes.Buffer
	writer := gzip.NewWriter(&stored)
	if _, err := writer.Write(content); err != nil {
		t.Fatal(err)
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	return stored.Bytes()
}

func TestUnusableManifestsAreRefused(t *testing.T) {
	for name, spoil := range map[string]func(*Version){
		"a path out of the directory":  func(v *Version) { v.Files[0].Path = "../eula.txt" },
		"an absolute path":             func(v *Version) { v.Files[0].Path = "/etc/passwd" },
		"OgCloud's own directory":      func(v *Version) { v.Files[0].Path = ".ogcloud/saved" },
		"the same file twice":          func(v *Version) { v.Files[0].Path = "world/level.dat" },
		"a file in a file":             func(v *Version) { v.Files[0].Path = "server.properties/x" },
		"a directory that is a file":   func(v *Version) { v.EmptyDirectories[0] = "eula.txt" },
		"a directory in a file":        func(v *Version) { v.EmptyDirectories[0] = "eula.txt/x" },
		"parts shorter than the files": func(v *Version) { v.Parts[2].Size = 2 },
		"parts longer than the files":  func(v *Version) { v.Parts[2].Size = 4 },
		"an empty part":                func(v *Version) { v.Parts = append(v.Parts, Part{}) },
		"an oversized part":            func(v *Version) { v.Parts[0].Size = 5 << 20; v.Files[0].Size = 5<<20 - 12 },
		"a file without an end":        func(v *Version) { v.Files[0].Size = -1 },
	} {
		t.Run(name, func(t *testing.T) {
			version := sample()
			spoil(&version)
			content, err := version.Marshal()
			if err != nil {
				t.Fatalf("Marshal: %v", err)
			}
			if _, err := Read(content); !errors.Is(err, ErrManifest) {
				t.Errorf("Read: %v", err)
			}
		})
	}
	whole, err := sample().Marshal()
	if err != nil {
		t.Fatal(err)
	}
	for name, stored := range map[string][]byte{
		"something else": []byte("not a manifest"), "half of one": whole[:len(whole)/2], "nothing": {},
		"another message": pack(t, []byte("not a manifest")), "a cut entry": pack(t, unpack(t, whole)[:20]),
		"garbage behind it": append(bytes.Clone(whole), "garbage"...), "zeros behind it": append(bytes.Clone(whole), make([]byte, 30)...),
		"another one behind it": append(bytes.Clone(whole), whole...),
	} {
		if _, err := Read(stored); !errors.Is(err, ErrManifest) {
			t.Errorf("Read of %s: %v", name, err)
		}
	}
}

// Files of one name are found wherever they stand, and names that only begin alike are none.
func TestOnlyNamesThatClashAreRefused(t *testing.T) {
	for name, tt := range map[string]struct {
		files, directories []string
		clash              bool
	}{
		"a longer name":            {[]string{"a", "a.txt", "a-b/c", "ab"}, nil, false},
		"a directory beside":       {[]string{"a.txt", "a/b"}, []string{"a-", "a/c"}, false},
		"far apart":                {[]string{"a/b/c/d", "a!", "a/b", "z"}, nil, true},
		"behind others":            {[]string{"a/!/x", "a/b", "a"}, nil, true},
		"an empty directory twice": {nil, []string{"a", "a"}, true},
		"a directory in another":   {nil, []string{"a", "a/b"}, false},
	} {
		version := Version{EmptyDirectories: tt.directories}
		for _, file := range tt.files {
			version.Files = append(version.Files, File{Path: file})
		}
		content, err := version.Marshal()
		if err != nil {
			t.Fatal(err)
		}
		if _, err := Read(content); errors.Is(err, ErrManifest) != tt.clash {
			t.Errorf("%s: %v", name, err)
		}
	}
}

// Anybody's plugin can upload a list, and whoever reads it must survive that.
func TestAListIsBoundedInEveryWay(t *testing.T) {
	entry := func(number protowire.Number, content []byte) []byte {
		return protowire.AppendBytes(protowire.AppendTag(nil, number, protowire.BytesType), content)
	}
	for name, content := range map[string][]byte{
		"files without end":   bytes.Repeat(entry(1, entry(1, []byte("a"))), templateobjects.MaxFiles+1),
		"folders without end": bytes.Repeat(entry(3, []byte("a")), templateobjects.MaxFiles+1),
		"empty parts":         bytes.Repeat(entry(2, nil), 10),
		"an endless path":     entry(3, []byte(strings.Repeat("a/", templateobjects.MaxPathBytes)+"a")),
		"an endless file":     entry(1, make([]byte, 1<<20)),
		// It says how much follows, and nobody makes room for that before it is there.
		"a length and no more": protowire.AppendVarint(protowire.AppendTag(nil, 1, protowire.BytesType), 1<<40),
		"zeros without end":    make([]byte, templateobjects.MaxUnpackedManifestBytes+1),
	} {
		if _, err := Read(pack(t, content)); !errors.Is(err, ErrManifest) {
			t.Errorf("%s: %v", name, err)
		}
		if _, _, err := PartsIn(pack(t, content)); !errors.Is(err, ErrManifest) {
			t.Errorf("parts of %s: %v", name, err)
		}
	}
	if _, err := (Version{Files: make([]File, templateobjects.MaxFiles+1)}).Marshal(); !errors.Is(err, ErrManifest) {
		t.Errorf("Marshal of too many files: %v", err)
	}
}

// Deep paths share long beginnings, which must not take a second look at every directory above them.
func TestDeepPathsTakeNoTime(t *testing.T) {
	deep := strings.Repeat("a/", templateobjects.MaxPathBytes/2-8)
	version := Version{}
	for i := range 2_000 {
		version.Files = append(version.Files, File{Path: fmt.Sprintf("%s%d", deep, i)})
	}
	stored, err := version.Marshal()
	if err != nil {
		t.Fatal(err)
	}
	began := time.Now()
	if _, err := Read(stored); err != nil {
		t.Fatal(err)
	}
	if took := time.Since(began); took > 5*time.Second {
		t.Errorf("took %v", took)
	}
}
