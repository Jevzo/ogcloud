package templateparts

import (
	"errors"
	"fmt"
	"io"
	"io/fs"
	"path"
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

// Marshal writes the manifest; the same version always gives the same bytes.
func (v Version) Marshal() ([]byte, error) {
	manifest := &internalv1.TemplateManifest{EmptyDirectories: v.EmptyDirectories, Background: v.Background}
	for _, file := range v.Files {
		manifest.Files = append(manifest.Files, &internalv1.TemplateFile{
			Path: file.Path, SizeBytes: uint64(file.Size), //nolint:gosec // G115: sizes are never negative.
		})
	}
	for _, part := range v.Parts {
		manifest.Parts = append(manifest.Parts, &internalv1.TemplatePart{
			Sha256: part.Sum[:], SizeBytes: uint32(part.Size), //nolint:gosec // G115: at most PartBytes.
		})
	}
	content, err := proto.MarshalOptions{Deterministic: true}.Marshal(manifest)
	if err != nil {
		return nil, fmt.Errorf("write manifest: %w", err)
	}
	if len(content) > templateobjects.MaxManifestBytes {
		return nil, fmt.Errorf("%w: %d bytes for %d files and %d parts, more than %d", ErrManifest, len(content),
			len(v.Files), len(v.Parts), templateobjects.MaxManifestBytes)
	}
	return content, nil
}

// Read reads a manifest and checks that a server can be built from it.
func Read(source io.Reader) (Version, error) {
	content, err := io.ReadAll(io.LimitReader(source, templateobjects.MaxManifestBytes+1))
	if err != nil {
		return Version{}, fmt.Errorf("read manifest: %w", err)
	}
	if len(content) > templateobjects.MaxManifestBytes {
		return Version{}, fmt.Errorf("%w: over %d bytes", ErrManifest, templateobjects.MaxManifestBytes)
	}
	manifest := &internalv1.TemplateManifest{}
	if err := proto.Unmarshal(content, manifest); err != nil {
		return Version{}, fmt.Errorf("%w: %w", ErrManifest, err)
	}
	version := Version{EmptyDirectories: manifest.GetEmptyDirectories(), Background: manifest.GetBackground()}
	for _, file := range manifest.GetFiles() {
		size := int64(file.GetSizeBytes()) //nolint:gosec // G115: checked for a negative result with the rest.
		version.Files = append(version.Files, File{Path: file.GetPath(), Size: size})
	}
	for _, part := range manifest.GetParts() {
		sum, err := SumFrom(part.GetSha256())
		if err != nil {
			return Version{}, fmt.Errorf("%w: %w", ErrManifest, err)
		}
		version.Parts = append(version.Parts, Part{Sum: sum, Size: int64(part.GetSizeBytes())})
	}
	return version, version.check()
}

func (v Version) check() error {
	held := int64(0)
	for _, part := range v.Parts {
		if part.Size < 1 || part.Size > templateobjects.PartBytes {
			return fmt.Errorf("%w: a part of %d bytes", ErrManifest, part.Size)
		}
		held += part.Size
	}
	files := make(map[string]bool, len(v.Files))
	for _, file := range v.Files {
		if err := checkPath(file.Path); err != nil {
			return err
		}
		if files[file.Path] {
			return fmt.Errorf("%w: %q twice", ErrManifest, file.Path)
		}
		files[file.Path] = true
		if file.Size < 0 || file.Size > held {
			return fmt.Errorf("%w: %q is larger than its parts", ErrManifest, file.Path)
		}
		held -= file.Size
	}
	if held != 0 {
		return fmt.Errorf("%w: its parts hold %d bytes more than its files", ErrManifest, held)
	}
	for _, directory := range v.EmptyDirectories {
		if err := checkPath(directory); err != nil {
			return err
		}
		if files[directory] {
			return fmt.Errorf("%w: %q is a file and a directory", ErrManifest, directory)
		}
	}
	for _, name := range v.names() {
		for parent := path.Dir(name); parent != "."; parent = path.Dir(parent) {
			if files[parent] {
				return fmt.Errorf("%w: %q lies in the file %q", ErrManifest, name, parent)
			}
		}
	}
	return nil
}

func (v Version) names() []string {
	names := make([]string, 0, len(v.Files)+len(v.EmptyDirectories))
	for _, file := range v.Files {
		names = append(names, file.Path)
	}
	return append(names, v.EmptyDirectories...)
}

// checkPath keeps to the server directory, and out of what OgCloud keeps there for itself.
func checkPath(name string) error {
	if !fs.ValidPath(name) || name == "." || strings.SplitN(name, "/", 2)[0] == templateobjects.StateDirectory {
		return fmt.Errorf("%w: path %q", ErrManifest, name)
	}
	return nil
}
