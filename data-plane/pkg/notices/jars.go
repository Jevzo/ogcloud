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
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strings"
)

const (
	jarSuffix     = ".jar"
	mavenFolder   = "META-INF/maven/"
	pomProperties = "pom.properties"
)

var versionStart = regexp.MustCompile(`-\d`)

// GradleLibraries reads what the Gradle task writeLicenses lists, one library per line: name, version, licences, address
// and jar, with tabs between them and "|" between licences. The texts come from the jars.
func GradleLibraries(list io.Reader) ([]Component, error) {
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
		inside, err := readJarFile(fields[4], &c)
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
func JarFolder(dir string, software []Software) ([]Component, error) {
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
					inside, err := readJarFile(file, &software[i].Component)
					components = append(components, inside...)
					return err
				}
			}
		}
		c, ok := repositoryJar(below)
		if !ok {
			return fmt.Errorf("%s: whose jar is this?", below)
		}
		inside, err := readJarFile(file, &c)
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

func readJarFile(file string, c *Component) (inside []Component, err error) {
	jar, err := zip.OpenReader(file)
	if err != nil {
		return nil, fmt.Errorf("open %s: %w", file, err)
	}
	defer func() { err = errors.Join(err, jar.Close()) }()
	inside, err = readJar(&jar.Reader, c)
	if err != nil {
		return nil, fmt.Errorf("%s: %w", file, err)
	}
	return inside, nil
}

// readJar puts the jar's own texts into c and returns the software of others in it: as jars, or as libraries unpacked into
// it, by the traces Maven left of them.
func readJar(jar *zip.Reader, c *Component) ([]Component, error) {
	var inside []Component
	for _, entry := range jar.File {
		switch {
		case entry.FileInfo().IsDir():
		case strings.HasSuffix(entry.Name, jarSuffix):
			more, err := readJarInside(entry, c)
			if err != nil {
				return nil, fmt.Errorf("%s: %w", entry.Name, err)
			}
			inside = append(inside, more...)
		case strings.HasPrefix(entry.Name, mavenFolder) && path.Base(entry.Name) == pomProperties:
			library, err := unpacked(jar, path.Dir(entry.Name))
			switch {
			case err != nil:
				return nil, err
			case library.Name != c.Name:
				inside = append(inside, library)
			case len(c.Licenses) == 0:
				c.Licenses, c.Source = library.Licenses, library.Source
			}
		default:
			if err := c.addText(jar, entry.Name); err != nil {
				return nil, err
			}
		}
	}
	return inside, nil
}

func readJarInside(entry *zip.File, of *Component) ([]Component, error) {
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
		return readJar(jar, of)
	}
	c, ok := repositoryJar(entry.Name)
	if !ok {
		c = loneJar(entry.Name)
	}
	inside, err := readJar(jar, &c)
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
