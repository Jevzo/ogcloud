package notices

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)

type goModule struct {
	Path    string
	Version string
	Dir     string
	Main    bool
	Error   string
}

func (m goModule) component() Component {
	return Component{Name: m.Path, Version: m.Version, Source: "https://pkg.go.dev/" + m.Path + "@" + m.Version}
}

type goPackage struct {
	Dir    string
	Module *goModule
}

// GoRoot is Go itself, whose own packages every binary holds.
func GoRoot(dir string) (Component, error) {
	files := os.DirFS(dir)
	version, err := readText(files, "VERSION")
	if err != nil {
		return Component{}, err
	}
	version, _, _ = strings.Cut(strings.TrimPrefix(version, "go"), "\n")
	c := Component{Name: "Go", Version: version, Source: "https://go.dev/dl/"}
	return c, c.addTexts(files)
}

// GoPackages reads `go list -deps -json`: each module once, with the texts of every folder between its root and the
// packages in use.
func GoPackages(list io.Reader) ([]Component, error) {
	modules := map[string]*Component{}
	var order []string
	seen := map[string]bool{}
	err := eachJSON(list, func(p goPackage) error {
		if p.Module == nil || p.Module.Main {
			return nil
		}
		c := modules[p.Module.Path]
		if c == nil {
			module := p.Module.component()
			c = &module
			modules[p.Module.Path] = c
			order = append(order, p.Module.Path)
		}
		for dir := p.Dir; !seen[dir]; dir = filepath.Dir(dir) {
			seen[dir] = true
			if err := c.addTexts(os.DirFS(dir)); err != nil {
				return fmt.Errorf("%s: %w", c.Name, err)
			}
			if dir == p.Module.Dir {
				break
			}
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	components := make([]Component, 0, len(order))
	for _, name := range order {
		components = append(components, *modules[name])
	}
	return components, nil
}

// GoModules reads `go mod download -json` for modules of a binary that others built.
func GoModules(list io.Reader) ([]Component, error) {
	var components []Component
	err := eachJSON(list, func(m goModule) error {
		if m.Error != "" {
			return fmt.Errorf("%s: %s", m.Path, m.Error)
		}
		c := m.component()
		if err := c.addTexts(os.DirFS(m.Dir)); err != nil {
			return fmt.Errorf("%s: %w", m.Path, err)
		}
		components = append(components, c)
		return nil
	})
	return components, err
}

// eachJSON reads one JSON value after the other, as Go's tools write them.
func eachJSON[T any](in io.Reader, use func(T) error) error {
	decoder := json.NewDecoder(in)
	for {
		var value T
		if err := decoder.Decode(&value); errors.Is(err, io.EOF) {
			return nil
		} else if err != nil {
			return fmt.Errorf("read the list: %w", err)
		}
		if err := use(value); err != nil {
			return err
		}
	}
}
