package templateparts

import (
	"bytes"
	"errors"
	"flag"
	"os"
	"path/filepath"
	"reflect"
	"testing"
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
	content, err := sample().Marshal()
	if err != nil {
		t.Fatalf("Marshal: %v", err)
	}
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
	read, err := Read(bytes.NewReader(want))
	if err != nil || !reflect.DeepEqual(read, sample()) {
		t.Errorf("Read: %+v, %v", read, err)
	}
	if read.Size() != 23 {
		t.Errorf("Size: %d", read.Size())
	}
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
			if _, err := Read(bytes.NewReader(content)); !errors.Is(err, ErrManifest) {
				t.Errorf("Read: %v", err)
			}
		})
	}
	if _, err := Read(bytes.NewReader([]byte("not a manifest"))); !errors.Is(err, ErrManifest) {
		t.Errorf("Read of something else: %v", err)
	}
}
