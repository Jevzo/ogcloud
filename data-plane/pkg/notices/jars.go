package notices

import (
	"archive/zip"
	"bufio"
	"bytes"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"maps"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

const (
	jarSuffix     = ".jar"
	mavenFolder   = "META-INF/maven/"
	pomProperties = "pom.properties"
)

var (
	versionStart = regexp.MustCompile(`-\d`)
	codeInJar    = regexp.MustCompile(`\.(class|so|dll|dylib|jnilib|a)$`)
	// Classes for newer Javas lie in a folder of their own.
	versionInJar = regexp.MustCompile(`^META-INF/versions/\d+/`)
)

// GradleLibraries reads what the Gradle task writeLicenses lists, one library per line: name, version, licences, address
// and jar, with tabs between them and "|" between licences. The texts come from the jars.
func (k Known) GradleLibraries(list io.Reader) ([]Component, error) {
	var components []Component
	lines := bufio.NewScanner(list)
	for lines.Scan() {
		fields := strings.Split(lines.Text(), "\t")
		if len(fields) != 5 {
			return nil, fmt.Errorf("not a line of writeLicenses: %q", lines.Text())
		}
		c := Component{Name: fields[0], Version: fields[1], Source: fields[3]}
		if fields[2] != "" {
			c.Licenses = strings.Split(fields[2], "|")
		}
		inside, err := k.readJarFile(fields[4], &c, false)
		if err != nil {
			return nil, err
		}
		components = append(append(components, c), inside...)
	}
	if err := lines.Err(); err != nil {
		return nil, fmt.Errorf("read the libraries: %w", err)
	}
	return components, nil
}

// Software is a server or a program that its maker hands out as jars.
type Software struct {
	Component
	// Jars are its own, relative to the folder; "*" stands for any part of a name.
	Jars []string
}

// JarFolder reads every jar below dir. Those that are not of the software itself name themselves by a Maven repository's
// folders, as servers keep their libraries.
func (k Known) JarFolder(dir string, software []Software) ([]Component, error) {
	var components []Component
	found := map[string]bool{}
	err := filepath.WalkDir(dir, func(file string, entry fs.DirEntry, err error) error {
		if err != nil || entry.IsDir() || !strings.HasSuffix(file, jarSuffix) {
			return err
		}
		below, err := filepath.Rel(dir, file)
		if err != nil {
			return fmt.Errorf("name %s: %w", file, err)
		}
		below = filepath.ToSlash(below)
		for i, s := range software {
			for _, pattern := range s.Jars {
				if ok, err := path.Match(pattern, below); err != nil {
					return fmt.Errorf("read %s: %w", pattern, err)
				} else if ok {
					found[pattern] = true
					inside, err := k.readJarFile(file, &software[i].Component, true)
					components = append(components, inside...)
					return err
				}
			}
		}
		c, ok := repositoryJar(below)
		if !ok {
			return fmt.Errorf("%s: whose jar is this?", below)
		}
		inside, err := k.readJarFile(file, &c, false)
		components = append(append(components, c), inside...)
		return err
	})
	if err != nil {
		return nil, fmt.Errorf("read the jars: %w", err)
	}
	for _, s := range software {
		for _, pattern := range s.Jars {
			if !found[pattern] {
				return nil, fmt.Errorf("no %s in %s", pattern, dir)
			}
		}
		components = append(components, s.Component)
	}
	return components, nil
}

// repositoryJar names a jar by its path, <group's folders>/<artifact>/<version>/<file>, below "libraries".
func repositoryJar(file string) (Component, bool) {
	_, below, ok := strings.Cut("/"+file, "/libraries/")
	parts := strings.Split(below, "/")
	n := len(parts)
	if !ok || n < 4 {
		return Component{}, false
	}
	return Component{Name: strings.Join(parts[:n-3], ".") + ":" + parts[n-3], Version: parts[n-2]}, true
}

// loneJar names a jar by its file's name, <artifact>-<version>.jar.
func loneJar(file string) Component {
	name := strings.TrimSuffix(path.Base(file), jarSuffix)
	if at := versionStart.FindStringIndex(name); at != nil {
		return Component{Name: name[:at[0]], Version: name[at[0]+1:]}
	}
	return Component{Name: name}
}

func (k Known) readJarFile(file string, c *Component, whole bool) (inside []Component, err error) {
	jar, err := zip.OpenReader(file)
	if err != nil {
		return nil, fmt.Errorf("open %s: %w", file, err)
	}
	defer func() { err = errors.Join(err, jar.Close()) }()
	inside, err = k.readJar(&jar.Reader, c, whole)
	if err != nil {
		return nil, fmt.Errorf("%s: %w", file, err)
	}
	return inside, nil
}

// readJar puts the jar's own texts into c and returns the software of others in it: as jars, or unpacked into it, by the
// traces Maven left or by the packages known.yaml names. A whole program has to answer for each of its packages.
func (k Known) readJar(jar *zip.Reader, c *Component, whole bool) ([]Component, error) {
	var inside, traced []Component
	var code []string
	for _, entry := range jar.File {
		switch {
		case entry.FileInfo().IsDir():
		case strings.HasSuffix(entry.Name, jarSuffix):
			more, err := k.readJarInside(entry, c, whole)
			if err != nil {
				return nil, fmt.Errorf("%s: %w", entry.Name, err)
			}
			inside = append(inside, more...)
		case path.Base(entry.Name) == "module-info.class":
		case codeInJar.MatchString(entry.Name):
			code = append(code, versionInJar.ReplaceAllString(entry.Name, ""))
		case strings.HasPrefix(entry.Name, mavenFolder) && path.Base(entry.Name) == pomProperties:
			library, err := unpacked(jar, path.Dir(entry.Name))
			switch {
			case err != nil:
				return nil, err
			case library.Name != c.Name:
				traced = append(traced, library)
			case len(c.Licenses) == 0:
				c.Licenses, c.Source = library.Licenses, library.Source
			}
		default:
			if err := c.addText(jar, entry.Name); err != nil {
				return nil, err
			}
		}
	}
	untraced, err := k.untraced(code, *c, traced, whole)
	return slices.Concat(inside, traced, untraced), err
}

// untraced names whose classes and native files lie in the jar of c without a trace. A library's jar is its maker's as a
// whole, unless known.yaml knows a part of it as somebody else's.
func (k Known) untraced(code []string, c Component, traced []Component, whole bool) ([]Component, error) {
	owners := map[string]bool{}
	unnamed := map[string]bool{}
	for _, file := range code {
		if owner, ok := k.ownerOf(file); ok {
			owners[owner] = true
		} else {
			unnamed[path.Dir(file)] = true
		}
	}
	if !whole && len(owners)+min(len(unnamed), 1) <= 1 {
		return nil, nil
	}
	var others []Component
	for _, owner := range slices.Sorted(maps.Keys(owners)) {
		if owner != "" && !matches(owner, c.Name) &&
			!slices.ContainsFunc(traced, func(library Component) bool { return matches(owner, library.Name) }) {
			others = append(others, Component{Name: owner, Version: "inside " + c.String()})
		}
	}
	if len(unnamed) > 0 && (whole || len(others) > 0) {
		return nil, fmt.Errorf("whose are %s? Name them in known.yaml", strings.Join(topmost(slices.Sorted(maps.Keys(unnamed))), ", "))
	}
	return others, nil
}

// topmost leaves out the folders that lie in others of the sorted ones.
func topmost(folders []string) []string {
	var top []string
	for _, folder := range folders {
		if len(top) == 0 || !strings.HasPrefix(folder, top[len(top)-1]+"/") {
			top = append(top, folder)
		}
	}
	return top
}

// ownerOf is what known.yaml says about the longest path that leads to the file.
func (k Known) ownerOf(file string) (string, bool) {
	var best KnownPackage
	for _, known := range k.Packages {
		if below, ok := strings.CutPrefix(file, known.Path); ok && (below == "" || below[0] == '/') && len(known.Path) > len(best.Path) {
			best = known
		}
	}
	return best.Of, best.Path != ""
}

func (k Known) readJarInside(entry *zip.File, of *Component, whole bool) ([]Component, error) {
	content, err := readEntry(entry)
	if err != nil {
		return nil, err
	}
	jar, err := zip.NewReader(bytes.NewReader(content), int64(len(content)))
	if err != nil {
		return nil, fmt.Errorf("open it: %w", err)
	}
	// Mojang's bundler, which Paper took over, keeps the server itself there.
	if strings.HasPrefix(entry.Name, "META-INF/versions/") {
		return k.readJar(jar, of, whole)
	}
	c, ok := repositoryJar(entry.Name)
	if !ok {
		c = loneJar(entry.Name)
	}
	inside, err := k.readJar(jar, &c, false)
	return append(inside, c), err
}

func readEntry(entry *zip.File) (content []byte, err error) {
	in, err := entry.Open()
	if err != nil {
		return nil, fmt.Errorf("open it: %w", err)
	}
	defer func() { err = errors.Join(err, in.Close()) }()
	content, err = io.ReadAll(in)
	if err != nil {
		return nil, fmt.Errorf("read it: %w", err)
	}
	return content, nil
}

func unpacked(jar *zip.Reader, dir string) (Component, error) {
	properties, err := readText(jar, path.Join(dir, pomProperties))
	if err != nil {
		return Component{}, err
	}
	values := map[string]string{}
	for line := range strings.Lines(properties) {
		if key, value, ok := strings.Cut(strings.TrimSpace(line), "="); ok {
			values[key] = value
		}
	}
	// Not every one of them names the library, but the folders do.
	c := Component{Name: strings.ReplaceAll(strings.TrimPrefix(dir, mavenFolder), "/", ":"), Version: values["version"]}
	pom, err := readText(jar, path.Join(dir, "pom.xml"))
	if errors.Is(err, os.ErrNotExist) {
		return c, nil
	}
	if err != nil {
		return c, err
	}
	var project struct {
		URL      string   `xml:"url"`
		Licenses []string `xml:"licenses>license>name"`
	}
	if err := xml.Unmarshal([]byte(pom), &project); err != nil {
		return c, fmt.Errorf("read the POM of %s: %w", c.Name, err)
	}
	if !strings.Contains(project.URL, "${") {
		c.Source = strings.TrimSpace(project.URL)
	}
	// By Maven's rules, whoever uses the library may choose among them.
	for _, name := range project.Licenses {
		c.Licenses = append(c.Licenses, strings.Join(strings.Fields(name), " "))
	}
	return c, nil
}
