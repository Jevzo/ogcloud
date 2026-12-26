package templateloader

import (
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path"
	"slices"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

// The file by which a running server holds a world, and the one that describes it.
const (
	lockName  = "session.lock"
	levelName = "level.dat"
)

// excluder decides what a save leaves out: the runtime bundle's files, which come from the controller, and the server's
// own churn (D-0119).
type excluder struct{ bundle, dirs []string }

func newExcluder(root *os.Root) (excluder, error) {
	bundle, err := installedBundle(root)
	return excluder{bundle: bundle, dirs: append(templateobjects.ChurnDirectories(), stateDir)}, err
}

func (e excluder) excludes(name string, dir bool) bool {
	if dir {
		return slices.Contains(e.dirs, name)
	}
	return path.Base(name) == lockName || slices.Contains(e.bundle, name)
}

// scanned is what a server's directory held at one moment.
type scanned struct {
	files []templateparts.File
	// When each file was last written to.
	modified map[string]time.Time
	// Directories without a file in them.
	empty []string
	// The directories of worlds.
	worlds []string
	// What no save can carry: links and special files, which point elsewhere, and names that are not text.
	left []string
}

// scan lists everything in root that skip does not leave out.
func scan(root *os.Root, skip excluder) (scanned, error) {
	found := scanned{modified: map[string]time.Time{}}
	var directories []string
	err := fs.WalkDir(root.FS(), ".", func(name string, entry fs.DirEntry, err error) error {
		// A running server deletes files at any time.
		if errors.Is(err, fs.ErrNotExist) && name != "." {
			return nil
		}
		if err != nil || name == "." {
			return err
		}
		if base := path.Base(name); base == lockName || base == levelName {
			found.worlds = append(found.worlds, path.Dir(name))
		}
		if skip.excludes(name, entry.IsDir()) {
			return passOver(entry)
		}
		if !utf8.ValidString(name) || !entry.IsDir() && !entry.Type().IsRegular() {
			found.left = append(found.left, name)
			return passOver(entry)
		}
		if entry.IsDir() {
			directories = append(directories, name)
			return nil
		}
		info, err := root.Lstat(name)
		if errors.Is(err, fs.ErrNotExist) {
			return nil
		}
		if err != nil {
			return fmt.Errorf("%s: %w", name, err)
		}
		found.files = append(found.files, templateparts.File{Path: name, Size: info.Size()})
		found.modified[name] = info.ModTime()
		return nil
	})
	if err != nil {
		return scanned{}, fmt.Errorf("list the server's files: %w", err)
	}
	used := map[string]bool{}
	for _, file := range found.files {
		markParents(used, file.Path)
	}
	for _, directory := range directories {
		markParents(used, directory)
	}
	for _, directory := range directories {
		if !used[directory] {
			found.empty = append(found.empty, directory)
		}
	}
	return found, nil
}

// inWorlds returns those of files that belong to a world.
func (s scanned) inWorlds(files []string) []string {
	var inside []string
	for _, file := range files {
		if slices.ContainsFunc(s.worlds, func(world string) bool { return strings.HasPrefix(file, world+"/") }) {
			inside = append(inside, file)
		}
	}
	return inside
}

// passOver goes on after entry, and does not look into it.
func passOver(entry fs.DirEntry) error {
	if entry.IsDir() {
		return fs.SkipDir
	}
	return nil
}

// markParents notes every directory name lies in.
func markParents(used map[string]bool, name string) {
	for parent := path.Dir(name); parent != "." && !used[parent]; parent = path.Dir(parent) {
		used[parent] = true
	}
}
