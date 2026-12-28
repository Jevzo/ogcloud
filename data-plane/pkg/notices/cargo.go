package notices

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
)

type cargoMetadata struct {
	Packages []cargoPackage `json:"packages"`
	Resolve  struct {
		Root  string      `json:"root"`
		Nodes []cargoNode `json:"nodes"`
	} `json:"resolve"`
}

type cargoPackage struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	Version     string `json:"version"`
	License     string `json:"license"`
	LicenseFile string `json:"license_file"`
	Manifest    string `json:"manifest_path"`
	Targets     []struct {
		Kind []string `json:"kind"`
	} `json:"targets"`
}

type cargoNode struct {
	ID   string `json:"id"`
	Deps []struct {
		Package string `json:"pkg"`
		Kinds   []struct {
			// Kind is empty for what ends up in the program, "build" or "dev" otherwise.
			Kind string `json:"kind"`
		} `json:"dep_kinds"`
	} `json:"deps"`
}

// CargoCrates reads `cargo metadata`: what the program's binary carries on any system, so neither tests, build scripts nor
// macros.
func CargoCrates(metadata io.Reader) ([]Component, error) {
	var cargo cargoMetadata
	if err := json.NewDecoder(metadata).Decode(&cargo); err != nil {
		return nil, fmt.Errorf("read cargo metadata: %w", err)
	}
	packages := map[string]cargoPackage{}
	for _, p := range cargo.Packages {
		packages[p.ID] = p
	}
	nodes := map[string]cargoNode{}
	for _, node := range cargo.Resolve.Nodes {
		nodes[node.ID] = node
	}
	var components []Component
	seen := map[string]bool{cargo.Resolve.Root: true}
	for queue := []string{cargo.Resolve.Root}; len(queue) > 0; queue = queue[1:] {
		for _, dep := range nodes[queue[0]].Deps {
			p := packages[dep.Package]
			inBinary := false
			for _, kind := range dep.Kinds {
				inBinary = inBinary || kind.Kind == ""
			}
			if seen[p.ID] || !inBinary || p.isMacro() {
				continue
			}
			seen[p.ID] = true
			queue = append(queue, p.ID)
			c, err := p.component()
			if err != nil {
				return nil, fmt.Errorf("%s: %w", p.Name, err)
			}
			components = append(components, c)
		}
	}
	return components, nil
}

func (p cargoPackage) isMacro() bool {
	for _, target := range p.Targets {
		if slices.Contains(target.Kind, "proc-macro") {
			return true
		}
	}
	return false
}

func (p cargoPackage) component() (Component, error) {
	c := Component{Name: p.Name, Version: p.Version, Source: "https://crates.io/crates/" + p.Name + "/" + p.Version}
	if p.License != "" {
		c.Licenses = []string{p.License}
	}
	files := os.DirFS(filepath.Dir(p.Manifest))
	if err := c.addTexts(files); err != nil {
		return c, err
	}
	if len(c.Texts) == 0 && p.LicenseFile != "" {
		text, err := readText(files, filepath.ToSlash(p.LicenseFile))
		if err != nil {
			return c, err
		}
		c.Texts = append(c.Texts, text)
	}
	return c, nil
}
