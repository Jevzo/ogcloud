package notices

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path"
)

type npmPackage struct {
	Name    string `json:"name"`
	Version string `json:"version"`
	// Identifier and Text are Vite's words, License is package.json's.
	Identifier string `json:"identifier"`
	Text       string `json:"text"`
	License    string `json:"license"`
}

func (p npmPackage) component() Component {
	c := Component{
		Name: p.Name, Version: p.Version, Source: "https://www.npmjs.com/package/" + path.Join(p.Name, "v", p.Version),
	}
	if license := p.License + p.Identifier; license != "" {
		c.Licenses = []string{license}
	}
	return c
}

// ViteLicenses reads what Vite's build.license writes about the packages whose code it bundled.
func ViteLicenses(list io.Reader) ([]Component, error) {
	var packages []npmPackage
	if err := json.NewDecoder(list).Decode(&packages); err != nil {
		return nil, fmt.Errorf("read Vite's licences: %w", err)
	}
	components := make([]Component, 0, len(packages))
	for _, p := range packages {
		c := p.component()
		if p.Text != "" {
			c.Texts = []string{p.Text}
		}
		components = append(components, c)
	}
	return components, nil
}

// NpmPackage reads an installed package that comes along without code Vite knows of, such as a typeface.
func NpmPackage(dir string) (Component, error) {
	files := os.DirFS(dir)
	manifest, err := readText(files, "package.json")
	if err != nil {
		return Component{}, err
	}
	var p npmPackage
	if err := json.Unmarshal([]byte(manifest), &p); err != nil {
		return Component{}, fmt.Errorf("read %s/package.json: %w", dir, err)
	}
	c := p.component()
	return c, c.addTexts(files)
}
