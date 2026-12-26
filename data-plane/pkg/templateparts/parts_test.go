package templateparts

import (
	"fmt"
	"math/rand/v2"
	"slices"
	"testing"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

// compositions names what each part is made of, so two cuts can be compared without content.
func compositions(files []File) map[string]bool {
	ordered, parts := Cut(files)
	made := map[string]bool{}
	for _, segments := range Segments(ordered, parts) {
		name := ""
		for _, segment := range segments {
			name += fmt.Sprintf("%s:%d+%d;", ordered[segment.File].Path, segment.Offset, segment.Size)
		}
		made[name] = true
	}
	return made
}

// fresh counts the parts of after that before did not have: what a save would send again.
func fresh(before, after []File) int {
	known, count := compositions(before), 0
	for part := range compositions(after) {
		if !known[part] {
			count++
		}
	}
	return count
}

func players(count int) []File {
	random := rand.New(rand.NewPCG(1, 2)) //nolint:gosec // G404: the same files in every run.
	files := make([]File, 0, count)
	for i := range count {
		files = append(files, File{Path: fmt.Sprintf("world/playerdata/%08x-%d.dat", random.Uint32(), i), Size: 4_000 + random.Int64N(20_000)})
	}
	return files
}

func TestManySmallFilesShareParts(t *testing.T) {
	files := players(10_000)
	if parts := len(compositions(files)); parts < 300 || parts > 1_200 {
		t.Errorf("10,000 small files make %d parts", parts)
	}
}

func TestAChangeMovesNothingElse(t *testing.T) {
	files := append(players(2_000), File{Path: "world/region/r.0.0.mca", Size: 3*templateobjects.PartBytes + 4_096})
	tests := map[string]struct {
		change func([]File) []File
		most   int
	}{
		"a small file grows":    {func(f []File) []File { f[1_000].Size += 500; return f }, 2},
		"a small file comes":    {func(f []File) []File { return append(f, File{Path: "world/playerdata/7fffffff.dat", Size: 9_000}) }, 3},
		"a small file goes":     {func(f []File) []File { return slices.Delete(f, 700, 701) }, 3},
		"a world file grows":    {func(f []File) []File { f[2_000].Size += 4_096; return f }, 1},
		"an empty file appears": {func(f []File) []File { return append(f, File{Path: "world/data/new"}) }, 2},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			if sent := fresh(files, test.change(slices.Clone(files))); sent > test.most {
				t.Errorf("%d parts change, want at most %d", sent, test.most)
			}
		})
	}
}

func TestTheOrderOfTheFilesDoesNotMatter(t *testing.T) {
	files := append(players(200), File{Path: "world/level.dat", Size: 5 << 20})
	reversed := slices.Clone(files)
	slices.Reverse(reversed)
	if sent := fresh(files, reversed); sent != 0 {
		t.Errorf("%d parts differ", sent)
	}
}

// Whatever the files are, the parts hold all of them, each byte once and in order, and no small file is torn apart.
func FuzzCut(f *testing.F) {
	f.Add(uint64(1), 5)
	f.Add(uint64(2), 0)
	f.Add(uint64(3), 200)
	f.Fuzz(func(t *testing.T, seed uint64, count int) {
		if count < 0 || count > 2_000 {
			t.Skip()
		}
		random := rand.New(rand.NewPCG(seed, 0)) //nolint:gosec // G404: repeatable.
		sizes := []int64{0, 1, smallFile - 1, smallFile, templateobjects.PartBytes, templateobjects.PartBytes + 1, 50 << 20}
		files := make([]File, 0, count)
		for i := range count {
			size := sizes[random.IntN(len(sizes))]
			if random.IntN(2) == 0 {
				size = random.Int64N(smallFile * 2)
			}
			files = append(files, File{Path: fmt.Sprintf("%d/%d", random.IntN(9), i), Size: size})
		}
		ordered, parts := Cut(files)
		if len(ordered) != len(files) {
			t.Fatalf("%d files of %d", len(ordered), len(files))
		}
		seen := make([]int64, len(ordered))
		last := 0
		for part, segments := range Segments(ordered, parts) {
			held := int64(0)
			for _, segment := range segments {
				if segment.File < last || segment.Offset != seen[segment.File] || segment.Size < 1 {
					t.Fatalf("part %d holds %+v after %d bytes of file %d", part, segment, seen[segment.File], last)
				}
				if small := isSmall(ordered[segment.File]); small && segment.Size != ordered[segment.File].Size {
					t.Fatalf("a file of %d bytes is torn apart", ordered[segment.File].Size)
				}
				last = segment.File
				seen[segment.File] += segment.Size
				held += segment.Size
			}
			if held != parts[part] || held < 1 || held > templateobjects.PartBytes {
				t.Fatalf("part %d holds %d bytes, announced as %d", part, held, parts[part])
			}
		}
		for i, file := range ordered {
			if seen[i] != file.Size {
				t.Fatalf("%d bytes of a file of %d", seen[i], file.Size)
			}
		}
	})
}
