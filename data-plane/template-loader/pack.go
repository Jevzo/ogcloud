package templateloader

import (
	"archive/tar"
	"compress/gzip"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path"
	"slices"
	"strings"
)

// Never pushed: the runtime bundle comes from the controller, the rest is the server's own churn (D-0119), Fabric's
// cache of the mods it prepared included.
var (
	excludedDirs = []string{
		stateDir, "logs", "crash-reports", "cache", "libraries", "versions", "plugins/.paper-remapped", ".fabric",
	}
	excludedNames = []string{"session.lock"}
)

// excluder decides what a push leaves out; bundle holds the runtime-bundle paths the loader installed.
type excluder struct{ bundle []string }

func newExcluder(root *os.Root) (excluder, error) {
	list, err := root.ReadFile(bundleList)
	if errors.Is(err, fs.ErrNotExist) {
		return excluder{}, nil
	}
	if err != nil {
		return excluder{}, fmt.Errorf("read bundle list: %w", err)
	}
	return excluder{bundle: strings.Fields(string(list))}, nil
}

func (e excluder) excludes(name string, dir bool) bool {
	if dir {
		return slices.Contains(excludedDirs, name)
	}
	return slices.Contains(excludedNames, path.Base(name)) || slices.Contains(e.bundle, name)
}

// leftOut names what a push does not carry as it was: links and special files, and files a running server deleted or cut
// while they were packed.
type leftOut struct{ links, changed []string }

// pack writes everything in root that is not excluded as a tar.gz archive to out. Links are skipped: a push
// carries files, not pointers to elsewhere.
func pack(root *os.Root, out io.Writer, skip excluder) (leftOut, error) {
	zipped := gzip.NewWriter(out)
	archive := tar.NewWriter(zipped)
	var left leftOut
	err := fs.WalkDir(root.FS(), ".", func(name string, entry fs.DirEntry, err error) error {
		if name == "." {
			return err
		}
		if err == nil {
			if skip.excludes(name, entry.IsDir()) {
				if entry.IsDir() {
					return fs.SkipDir
				}
				return nil
			}
			if !entry.IsDir() && !entry.Type().IsRegular() {
				left.links = append(left.links, name)
				return nil
			}
			err = addEntry(root, archive, name, entry.IsDir())
		}
		if errors.Is(err, fs.ErrNotExist) || errors.Is(err, errCut) {
			left.changed = append(left.changed, name)
			if entry.IsDir() {
				return fs.SkipDir
			}
			return nil
		}
		return err
	})
	if err != nil {
		return leftOut{}, fmt.Errorf("pack: %w", err)
	}
	if err := errors.Join(archive.Close(), zipped.Close()); err != nil {
		return leftOut{}, fmt.Errorf("pack: %w", err)
	}
	return left, nil
}

var errCut = errors.New("cut while it was read")

// addEntry writes name as it is once opened. A file the server grows meanwhile ends at the size its header names; one it
// cuts is filled up to that size and reported as errCut.
func addEntry(root *os.Root, archive *tar.Writer, name string, dir bool) error {
	file, err := root.Open(name)
	if err != nil {
		return fmt.Errorf("%s: %w", name, err)
	}
	defer func() { _ = file.Close() }()
	info, err := file.Stat()
	if err != nil {
		return fmt.Errorf("%s: %w", name, err)
	}
	header, err := tar.FileInfoHeader(info, "")
	if err != nil {
		return fmt.Errorf("%s: %w", name, err)
	}
	header.Name = name
	if dir {
		header.Name += "/"
	}
	if err := archive.WriteHeader(header); err != nil {
		return fmt.Errorf("%s: %w", name, err)
	}
	if dir {
		return nil
	}
	written, err := io.CopyN(archive, file, header.Size)
	cut := errors.Is(err, io.EOF)
	if cut {
		_, err = io.CopyN(archive, zeros{}, header.Size-written)
	}
	if err != nil {
		return fmt.Errorf("%s: %w", name, err)
	}
	if cut {
		return errCut
	}
	return nil
}

type zeros struct{}

func (zeros) Read(p []byte) (int, error) {
	clear(p)
	return len(p), nil
}
