package templateparts

import (
	"bytes"
	"compress/gzip"
	"errors"
	"fmt"
	"io/fs"
	"slices"
	"strings"

	"google.golang.org/protobuf/proto"

	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

// ErrManifest marks lists no server can be built from.
var ErrManifest = errors.New("unusable template manifest")

// Part is one part of a version: its name and how much content it holds.
type Part struct {
	Sum  Sum
	Size int64
}

// Version is what a manifest holds: the files one after the other are the parts one after the other.
type Version struct {
	Files []File
	Parts []Part
	// Directories without a file in them.
	EmptyDirectories []string
	// Saved while the server ran.
	Background bool
}

// Size is that of all files together.
func (v Version) Size() int64 {
	total := int64(0)
	for _, part := range v.Parts {
		total += part.Size
	}
	return total
}

// Segments returns which pieces of files each part holds.
func (v Version) Segments() [][]Segment {
	sizes := make([]int64, len(v.Parts))
	for i, part := range v.Parts {
		sizes[i] = part.Size
	}
	return Segments(v.Files, sizes)
}

// writtenAtOnce is how many entries become messages at once.
const writtenAtOnce = 1000

// Marshal writes the manifest as it is stored, gzipped; the same version always gives the same bytes.
func (v Version) Marshal() ([]byte, error) {
	if files := len(v.Files) + len(v.EmptyDirectories); files > templateobjects.MaxFiles || len(v.Parts) > templateobjects.MaxParts {
		return nil, fmt.Errorf("%w: %d files and empty directories in %d parts, where %d and %d are the most", ErrManifest,
			files, len(v.Parts), templateobjects.MaxFiles, templateobjects.MaxParts)
	}
	var stored bytes.Buffer
	packed := gzip.NewWriter(&stored)
	// Messages one after the other read as one that holds what they all hold.
	write := func(piece *internalv1.TemplateManifest) error {
		content, err := proto.MarshalOptions{Deterministic: true}.Marshal(piece)
		if err == nil {
			_, err = packed.Write(content)
		}
		if err != nil {
			return fmt.Errorf("write manifest: %w", err)
		}
		return nil
	}
	for chunk := range slices.Chunk(v.Files, writtenAtOnce) {
		files := make([]*internalv1.TemplateFile, len(chunk))
		for i, file := range chunk {
			files[i] = &internalv1.TemplateFile{Path: file.Path, SizeBytes: uint64(file.Size)} //nolint:gosec // G115: never negative.
		}
		if err := write(&internalv1.TemplateManifest{Files: files}); err != nil {
			return nil, err
		}
	}
	for chunk := range slices.Chunk(v.Parts, writtenAtOnce) {
		parts := make([]*internalv1.TemplatePart, len(chunk))
		for i, part := range chunk {
			parts[i] = &internalv1.TemplatePart{Sha256: part.Sum[:], SizeBytes: uint32(part.Size)} //nolint:gosec // G115: at most PartBytes.
		}
		if err := write(&internalv1.TemplateManifest{Parts: parts}); err != nil {
			return nil, err
		}
	}
	if err := write(&internalv1.TemplateManifest{EmptyDirectories: v.EmptyDirectories, Background: v.Background}); err != nil {
		return nil, err
	}
	if err := packed.Close(); err != nil {
		return nil, fmt.Errorf("write manifest: %w", err)
	}
	if stored.Len() > templateobjects.MaxManifestBytes {
		return nil, fmt.Errorf("%w: it takes %d bytes, where %d are the most", ErrManifest, stored.Len(), templateobjects.MaxManifestBytes)
	}
	return stored.Bytes(), nil
}

// Read reads a stored manifest and checks that a server can be built from it.
func Read(stored []byte) (Version, error) {
	var version Version
	background, err := readEntries(stored, entries{
		file:      func(file File) { version.Files = append(version.Files, file) },
		part:      func(part Part) { version.Parts = append(version.Parts, part) },
		directory: func(path string) { version.EmptyDirectories = append(version.EmptyDirectories, path) },
	})
	if err != nil {
		return Version{}, err
	}
	version.Background = background
	if err := version.checkNames(); err != nil {
		return Version{}, err
	}
	return version, nil
}

// PartsIn returns the parts a stored manifest names and whether it is a background save's. It keeps nothing else, so
// that it fits where a large world's list does not.
func PartsIn(stored []byte) (map[Sum]bool, bool, error) {
	named := map[Sum]bool{}
	background, err := readEntries(stored, entries{part: func(part Part) { named[part.Sum] = true }})
	return named, background, err
}

// checkNames checks that no two files share a name and that none lies in another. With '/' before everything else,
// what lies in a file comes right after it.
func (v Version) checkNames() error {
	names := make([]string, 0, len(v.Files)+len(v.EmptyDirectories))
	for _, file := range v.Files {
		names = append(names, file.Path)
	}
	// A directory is told from a file of its name by the slash, which also puts it after the file.
	for _, directory := range v.EmptyDirectories {
		names = append(names, directory+"/")
	}
	slices.SortFunc(names, comparePaths)
	for i := 1; i < len(names); i++ {
		before, name := names[i-1], names[i]
		if name == before || !strings.HasSuffix(before, "/") && strings.HasPrefix(name, before+"/") {
			return fmt.Errorf("%w: %q beside %q", ErrManifest, name, before)
		}
	}
	return nil
}

func comparePaths(a, b string) int {
	for i := range min(len(a), len(b)) {
		switch {
		case a[i] == b[i]:
		case a[i] == '/':
			return -1
		case b[i] == '/':
			return 1
		default:
			return int(a[i]) - int(b[i])
		}
	}
	return len(a) - len(b)
}

// checkPath keeps to the server directory, and out of what OgCloud keeps there for itself.
func checkPath(name string) error {
	if len(name) > templateobjects.MaxPathBytes {
		return fmt.Errorf("%w: a path of %d bytes", ErrManifest, len(name))
	}
	if first, _, _ := strings.Cut(name, "/"); !fs.ValidPath(name) || name == "." || first == templateobjects.StateDirectory {
		return fmt.Errorf("%w: path %q", ErrManifest, name)
	}
	return nil
}
