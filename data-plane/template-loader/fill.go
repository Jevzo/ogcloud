package templateloader

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path"
	"slices"
	"syscall"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/parallel"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

// downloadBatch is how many parts' addresses are asked for at once: few enough that none runs out before its turn.
const downloadBatch = 64

// rememberedAfter is how many batches of parts, some 4 GiB, a load that breaks off may have to read again.
const rememberedAfter = 16

// What the owner, as whom the server and the loader run, may do with a file or in a directory.
const (
	ownerReads  = 0o400
	ownerWrites = 0o200
	ownerEnters = 0o100
	ownerAll    = ownerReads | ownerWrites | ownerEnters
)

// fillWithParts makes the data directory hold a version saved in parts (D-0323), and fetches only what differs. Files
// are changed in place, so a world needs no second volume; until the load is done nothing says that a server started
// from them, so one that breaks off starts over instead of being taken for play (D-0320).
func (l *Loader) fillWithParts(ctx context.Context, template *nodev1.Download) error {
	version, err := l.manifest(ctx, template)
	if err != nil {
		return err
	}
	if err := forget(l.Data); err != nil {
		return err
	}
	if err := removeOthers(l.Data, version); err != nil {
		return err
	}
	had, err := makeRoom(l.Data, version)
	if err != nil {
		return err
	}
	segments := version.Segments()
	inPlace, err := l.partsInPlace(ctx, version, segments, had)
	if err != nil {
		return err
	}
	var missing []int
	for i, there := range inPlace {
		if !there {
			missing = append(missing, i)
		}
	}
	batches := 0
	for batch := range slices.Chunk(missing, downloadBatch) {
		if err := l.fetchParts(ctx, version, segments, batch, inPlace); err != nil {
			return errors.Join(err, remember(l.Data, version, segments, inPlace))
		}
		if batches++; batches%rememberedAfter == 0 {
			if err := remember(l.Data, version, segments, inPlace); err != nil {
				return err
			}
		}
	}
	l.Logger.Info("template in place", "sha256", template.GetSha256(), "files", len(version.Files), "bytes", version.Size(),
		"parts", len(version.Parts), "fetched", len(missing))
	return remember(l.Data, version, segments, inPlace)
}

func (l *Loader) manifest(ctx context.Context, template *nodev1.Download) (templateparts.Version, error) {
	var content bytes.Buffer
	err := fetch(ctx, l.HTTP, template, func(body io.Reader) error {
		if _, err := io.Copy(&content, io.LimitReader(body, templateobjects.MaxManifestBytes)); err != nil {
			return fmt.Errorf("download: %w", err)
		}
		return nil
	})
	if err != nil {
		return templateparts.Version{}, fmt.Errorf("template: %w", err)
	}
	version, err := templateparts.Read(content.Bytes())
	if err != nil {
		return templateparts.Version{}, fmt.Errorf("%w: template: %w", ErrPermanent, err)
	}
	return version, nil
}

// forget removes what OgCloud knows about the data directory but for the index, which holds for whatever files are
// there. The bundle list goes first: without it no server started from them.
func forget(root *os.Root) error {
	// A link in its place would lead the rest of this elsewhere, and keep it from the version.
	if info, err := root.Lstat(stateDir); err == nil && !info.IsDir() {
		if err := root.Remove(stateDir); err != nil {
			return fmt.Errorf("remove %s: %w", stateDir, err)
		}
	}
	entries, err := fs.ReadDir(root.FS(), stateDir)
	if err != nil && !errors.Is(err, fs.ErrNotExist) {
		return fmt.Errorf("list %s: %w", stateDir, err)
	}
	names := []string{bundleList}
	for _, entry := range entries {
		if name := path.Join(stateDir, entry.Name()); name != indexFile && name != bundleList {
			names = append(names, name)
		}
	}
	for _, name := range names {
		if err := removeAll(root, name); err != nil {
			return err
		}
	}
	return nil
}

// removeOthers deletes whatever is not part of the version, links included.
func removeOthers(root *os.Root, version templateparts.Version) error {
	files, directories := map[string]bool{}, map[string]bool{stateDir: true}
	for _, file := range version.Files {
		files[file.Path] = true
		markParents(directories, file.Path)
	}
	for _, directory := range version.EmptyDirectories {
		directories[directory] = true
		markParents(directories, directory)
	}
	err := fs.WalkDir(root.FS(), ".", func(name string, entry fs.DirEntry, err error) error {
		switch {
		case err != nil:
			return err
		case name == stateDir && entry.IsDir():
			return fs.SkipDir
		case entry.IsDir() && (name == "." || directories[name]):
			return reopen(root, name)
		case entry.Type().IsRegular() && files[name]:
			return nil
		}
		if err := removeAll(root, name); err != nil {
			return err
		}
		if entry.IsDir() {
			return fs.SkipDir
		}
		return nil
	})
	if err != nil {
		return fmt.Errorf("clear the data directory: %w", err)
	}
	return nil
}

// reopen makes a directory that a plugin closed usable again.
func reopen(root *os.Root, name string) error {
	info, err := root.Lstat(name)
	if err == nil && info.Mode().Perm()&ownerAll != ownerAll {
		err = root.Chmod(name, dirMode)
	}
	return err //nolint:wrapcheck // names the directory already.
}

// makeRoom gives every file of the version its size, and returns how much of each was there before.
func makeRoom(root *os.Root, version templateparts.Version) ([]int64, error) {
	for _, directory := range version.EmptyDirectories {
		if err := root.MkdirAll(directory, dirMode); err != nil {
			return nil, fmt.Errorf("create %s: %w", directory, err)
		}
	}
	had := make([]int64, len(version.Files))
	for i, file := range version.Files {
		info, err := root.Lstat(file.Path)
		if err != nil && !errors.Is(err, fs.ErrNotExist) {
			return nil, fmt.Errorf("look at %s: %w", file.Path, err)
		}
		if err == nil && !changesAlone(info) {
			if err := root.Remove(file.Path); err != nil {
				return nil, fmt.Errorf("replace %s: %w", file.Path, err)
			}
		} else if err == nil {
			had[i] = info.Size()
			if had[i] == file.Size {
				continue
			}
		}
		if err := resize(root, file); err != nil {
			return nil, fmt.Errorf("create %s: %w", file.Path, err)
		}
	}
	return had, nil
}

// changesAlone reports whether a file can be changed in place: one that may not be read or written cannot, and one with a
// second name, a hard link, would take the file of that name along.
func changesAlone(info fs.FileInfo) bool {
	inode, known := info.Sys().(*syscall.Stat_t)
	const both = ownerReads | ownerWrites
	return info.Mode().Perm()&both == both && known && inode.Nlink == 1
}

func resize(root *os.Root, file templateparts.File) error {
	if err := root.MkdirAll(path.Dir(file.Path), dirMode); err != nil {
		return err //nolint:wrapcheck // the caller names the file.
	}
	opened, err := root.OpenFile(file.Path, os.O_CREATE|os.O_WRONLY, fileMode)
	if err != nil {
		return err //nolint:wrapcheck // as above.
	}
	return errors.Join(opened.Truncate(file.Size), opened.Close())
}

// partsInPlace reports for each part whether the files hold it already.
func (l *Loader) partsInPlace(ctx context.Context, version templateparts.Version, segments [][]templateparts.Segment, had []int64,
) ([]bool, error) {
	files, err := stamped(l.Data, version.Files)
	if err != nil {
		return nil, err
	}
	index := readIndex(l.Data)
	inPlace := make([]bool, len(version.Parts))
	err = parallel.Each(ctx, transfers, len(version.Parts), func(_ context.Context, i int) error {
		var err error
		inPlace[i], err = l.holds(files, version.Parts[i], segments[i], had, index)
		return err
	})
	return inPlace, err //nolint:wrapcheck // names its file already.
}

func (l *Loader) holds(files []templateparts.File, part templateparts.Part, segments []templateparts.Segment, had []int64, index *partIndex,
) (bool, error) {
	for _, segment := range segments {
		if had[segment.File] < segment.Offset+segment.Size {
			return false, nil
		}
	}
	if known, ok := index.find(compose(files, segments)); ok {
		return known == part.Sum, nil
	}
	buffer, _ := partBuffers.Get().(*[]byte)
	defer partBuffers.Put(buffer)
	content, _, err := readSegments(l.Data, files, segments, *buffer)
	return err == nil && templateparts.SumOf(content) == part.Sum, err
}

// fetchParts downloads some parts, writes them where they belong and notes that in inPlace.
func (l *Loader) fetchParts(ctx context.Context, version templateparts.Version, segments [][]templateparts.Segment, batch []int, inPlace []bool,
) error {
	request := &nodev1.GetTemplatePartDownloadsRequest{}
	for _, i := range batch {
		request.Sha256 = append(request.Sha256, version.Parts[i].Sum[:])
	}
	var addresses *nodev1.GetTemplatePartDownloadsResponse
	err := retry(ctx, l.Logger, l.Pause, callTries, func(ctx context.Context) error {
		var err error
		addresses, err = l.Assets.GetTemplatePartDownloads(ctx, request)
		return err //nolint:wrapcheck // named below.
	})
	if err != nil {
		return fmt.Errorf("template parts: %w", err)
	}
	if len(addresses.GetUrls()) != len(batch) {
		return fmt.Errorf("template parts: %d addresses for %d parts", len(addresses.GetUrls()), len(batch))
	}
	return parallel.Each(ctx, transfers, len(batch), func(ctx context.Context, i int) error {
		part := batch[i]
		err := retry(ctx, l.Logger, l.Pause, partTries, func(ctx context.Context) error {
			return l.fetchPart(ctx, addresses.GetUrls()[i], version.Files, version.Parts[part], segments[part])
		})
		inPlace[part] = err == nil
		return err
	})
}

func (l *Loader) fetchPart(ctx context.Context, address string, files []templateparts.File, part templateparts.Part, segments []templateparts.Segment) error {
	ctx, cancel := context.WithTimeout(ctx, partTimeout)
	defer cancel()
	buffer, _ := partBuffers.Get().(*[]byte)
	defer partBuffers.Put(buffer)
	var content []byte
	err := get(ctx, l.HTTP, address, func(body io.Reader) error {
		var err error
		content, err = templateparts.Unpack(body, part, *buffer)
		return err //nolint:wrapcheck // names its part already.
	})
	if errors.Is(err, templateparts.ErrContent) {
		return fmt.Errorf("%w: %w", ErrPermanent, err)
	}
	if err != nil {
		return err
	}
	for _, segment := range segments {
		if err := writeAt(l.Data, files[segment.File].Path, segment.Offset, content[:segment.Size]); err != nil {
			return err
		}
		content = content[segment.Size:]
	}
	return nil
}

func writeAt(root *os.Root, name string, offset int64, content []byte) error {
	file, err := root.OpenFile(name, os.O_WRONLY, fileMode)
	if err != nil {
		return fmt.Errorf("write %s: %w", name, err)
	}
	_, err = file.WriteAt(content, offset)
	if err := errors.Join(err, file.Close()); err != nil {
		return fmt.Errorf("write %s: %w", name, err)
	}
	return nil
}

// remember writes the index of the parts in place, so that neither the first save nor another try reads them again. The
// loader has the volume to itself, so its files are as it left them.
func remember(root *os.Root, version templateparts.Version, segments [][]templateparts.Segment, inPlace []bool) error {
	files, err := stamped(root, version.Files)
	if err != nil {
		return err
	}
	index := newPartIndex()
	compositions := make([]composition, 0, len(version.Parts))
	for i, part := range version.Parts {
		if inPlace[i] {
			made := compose(files, segments[i])
			index.add(made, part.Sum)
			compositions = append(compositions, made)
		}
	}
	return index.write(root, compositions)
}

// stamped returns files with the stamps of those in root.
func stamped(root *os.Root, files []templateparts.File) ([]templateparts.File, error) {
	there := slices.Clone(files)
	for i, file := range there {
		info, err := root.Lstat(file.Path)
		if err != nil {
			return nil, fmt.Errorf("look at %s: %w", file.Path, err)
		}
		there[i].Stamp = stampOf(info)
	}
	return there, nil
}
