// Package templateloader fills a game pod's data directory before the server starts (load) and pushes the
// server's files back as a new template version (agent). Every operation on the data directory goes through
// an os.Root, so nothing an archive or the server wrote can reach outside it.
package templateloader

import (
	"archive/tar"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"io"
	"io/fs"
	"os"
	"path"

	"github.com/jevzo/ogcloud/data-plane/pkg/parallel"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

const (
	dirMode  = 0o755
	fileMode = 0o644
	// Everything OgCloud keeps in the data directory for itself lives here.
	stateDir = templateobjects.StateDirectory
)

var (
	// ErrUnsafe marks archives and paths that would leave the data directory or hold links.
	ErrUnsafe = errors.New("unsafe archive entry")
	// ErrPermanent marks failures a retry cannot fix, e.g. a refused token or a tampered download.
	ErrPermanent = errors.New("permanent failure")
	// errUnreadable marks archives that stopped making sense: damaged ones, or a download that broke off.
	errUnreadable = errors.New("unreadable archive")
)

// archiveContent marks what goes wrong while reading an archive, to tell it from what goes wrong while writing its files.
type archiveContent struct{ io.Reader }

func (a archiveContent) Read(p []byte) (int, error) {
	n, err := a.Reader.Read(p)
	if err != nil && !errors.Is(err, io.EOF) {
		err = fmt.Errorf("%w: %w", errUnreadable, err)
	}
	return n, err
}

// extract unpacks a tar.gz archive into root. Links and device files are refused, and at most maxBytes
// of file content are written.
func extract(root *os.Root, archive io.Reader, maxBytes int64) error {
	unzipped, err := gzip.NewReader(archive)
	if err != nil {
		return fmt.Errorf("%w: open gzip: %w", errUnreadable, err)
	}
	defer func() { _ = unzipped.Close() }()
	entries := tar.NewReader(unzipped)
	written := int64(0)
	for {
		header, err := entries.Next()
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			return fmt.Errorf("%w: %w", errUnreadable, err)
		}
		if header.Typeflag == tar.TypeXGlobalHeader {
			// No file: git archive writes the commit here, and GitHub's downloads with it.
			continue
		}
		name := path.Clean(header.Name)
		if !fs.ValidPath(name) || name == "." && header.Typeflag != tar.TypeDir {
			return fmt.Errorf("%w: %q", ErrUnsafe, header.Name)
		}
		switch header.Typeflag {
		case tar.TypeDir:
			if err := root.MkdirAll(name, dirMode); err != nil {
				return fmt.Errorf("create %s: %w", name, err)
			}
		case tar.TypeReg:
			written += header.Size
			if written > maxBytes {
				return fmt.Errorf("%w: more than %d bytes", ErrUnsafe, maxBytes)
			}
			if err := writeFile(root, name, archiveContent{entries}); err != nil {
				return err
			}
		default:
			return fmt.Errorf("%w: %q is not a file or directory", ErrUnsafe, header.Name)
		}
	}
}

// writeFile replaces name with content, creating its directory.
func writeFile(root *os.Root, name string, content io.Reader) error {
	if dir := path.Dir(name); dir != "." {
		if err := root.MkdirAll(dir, dirMode); err != nil {
			return fmt.Errorf("create %s: %w", dir, err)
		}
	}
	file, err := root.OpenFile(name, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, fileMode)
	if err != nil {
		return fmt.Errorf("create %s: %w", name, err)
	}
	if _, err := io.Copy(file, content); err != nil {
		_ = file.Close()
		return fmt.Errorf("write %s: %w", name, err)
	}
	if err := file.Close(); err != nil {
		return fmt.Errorf("write %s: %w", name, err)
	}
	return nil
}

// replaceFile writes name through a temporary file and a rename, so a crash never leaves it half written.
func replaceFile(root *os.Root, name string, content io.Reader) error {
	partial := name + ".ogcloud-partial"
	if err := writeFile(root, partial, content); err != nil {
		return err
	}
	if err := root.Rename(partial, name); err != nil {
		return fmt.Errorf("replace %s: %w", name, err)
	}
	return nil
}

// syncFiles returns once every file in root is on the disk.
func syncFiles(ctx context.Context, root *os.Root) error {
	var files []string
	err := fs.WalkDir(root.FS(), ".", func(name string, entry fs.DirEntry, err error) error {
		if err == nil && entry.Type().IsRegular() {
			files = append(files, name)
		}
		return err
	})
	if err != nil {
		return fmt.Errorf("list data: %w", err)
	}
	return parallel.Each(ctx, transfers, len(files), func(_ context.Context, i int) error {
		file, err := root.Open(files[i])
		if err != nil {
			return fmt.Errorf("sync %s: %w", files[i], err)
		}
		if err := errors.Join(file.Sync(), file.Close()); err != nil {
			return fmt.Errorf("sync %s: %w", files[i], err)
		}
		return nil
	})
}

// wipe removes everything in root, OgCloud's own state first: what an interrupted wipe leaves is nobody's data.
func wipe(root *os.Root) error {
	if err := removeAll(root, stateDir); err != nil {
		return err
	}
	entries, err := fs.ReadDir(root.FS(), ".")
	if err != nil {
		return fmt.Errorf("list data: %w", err)
	}
	for _, entry := range entries {
		if err := removeAll(root, entry.Name()); err != nil {
			return err
		}
	}
	return nil
}

// removeAll removes name with everything in it, also in directories that a plugin closed.
func removeAll(root *os.Root, name string) error {
	err := root.RemoveAll(name)
	if errors.Is(err, fs.ErrPermission) {
		err = fs.WalkDir(root.FS(), name, func(name string, entry fs.DirEntry, err error) error {
			if err != nil || !entry.IsDir() {
				return err
			}
			return root.Chmod(name, dirMode) //nolint:wrapcheck // named below.
		})
		if err == nil {
			err = root.RemoveAll(name)
		}
	}
	if err != nil {
		return fmt.Errorf("remove %s: %w", name, err)
	}
	return nil
}

// digest counts and hashes what passes through it.
type digest struct {
	hash hash.Hash
	size int64
}

func newDigest() *digest { return &digest{hash: sha256.New()} }

func (d *digest) Write(p []byte) (int, error) {
	d.size += int64(len(p))
	return d.hash.Write(p) //nolint:wrapcheck // hashes never fail.
}

func (d *digest) sum() string { return hex.EncodeToString(d.hash.Sum(nil)) }

// check compares what passed through with what was announced; a complete download that differs was tampered
// with, which no retry fixes. A pinned build announces no size, so 0 leaves it to the hash.
func (d *digest) check(sha256 string, size uint64) error {
	if d.sum() != sha256 || size != 0 && uint64(d.size) != size { //nolint:gosec // G115: sizes are never negative.
		return fmt.Errorf("%w: checksum mismatch: got %s (%d bytes), want %s (%d bytes)", ErrPermanent, d.sum(), d.size, sha256, size)
	}
	return nil
}
