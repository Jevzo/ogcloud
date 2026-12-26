package templateloader

import (
	"bytes"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"slices"
	"strings"

	"go.yaml.in/yaml/v3"

	"github.com/jevzo/ogcloud/data-plane/pkg/runtimeprofiles"
)

const yamlIndent = 2

// brokenSuffix marks a settings file that was set aside because nobody could read it.
const brokenSuffix = ".broken"

// applyOverlays writes a platform's settings into the server files on every start (D-0119); a missing file is created
// with just those settings. One that cannot be read is an error, or set aside and named in the result.
func applyOverlays(root *os.Root, overlays []runtimeprofiles.Overlay, setAside bool) ([]string, error) {
	byFile := map[string][]runtimeprofiles.Overlay{}
	var files []string
	for _, overlay := range overlays {
		if _, seen := byFile[overlay.File]; !seen {
			files = append(files, overlay.File)
		}
		byFile[overlay.File] = append(byFile[overlay.File], overlay)
	}
	var broken []string
	for _, file := range files {
		content, err := root.ReadFile(file)
		if err != nil && !errors.Is(err, fs.ErrNotExist) {
			return nil, fmt.Errorf("read %s: %w", file, err)
		}
		var patched []byte
		switch byFile[file][0].Format {
		case runtimeprofiles.OverlayProperties:
			patched = setProperties(content, byFile[file])
		case runtimeprofiles.OverlayTOML:
			patched = setTOML(content, byFile[file])
		case runtimeprofiles.OverlayYAML:
			patched, err = setYAML(content, byFile[file])
			if err != nil && setAside {
				if err := root.Rename(file, file+brokenSuffix); err != nil {
					return nil, fmt.Errorf("set %s aside: %w", file, err)
				}
				broken = append(broken, file)
				patched, err = setYAML(nil, byFile[file])
			}
			if err != nil {
				return nil, fmt.Errorf("%s: %w", file, err)
			}
		default:
			return nil, fmt.Errorf("%s: unknown overlay format %q", file, byFile[file][0].Format)
		}
		if err := replaceFile(root, file, bytes.NewReader(patched)); err != nil {
			return nil, err
		}
	}
	return broken, nil
}

// setProperties replaces each key's line in place, keeping comments, order and the file's line endings;
// keys the file lacks are appended.
func setProperties(content []byte, overlays []runtimeprofiles.Overlay) []byte {
	lines, newline := splitLines(content)
	for _, overlay := range overlays {
		line := overlay.Key + "=" + overlay.Value
		found := false
		for i, existing := range lines {
			if propertyKey(existing) == overlay.Key {
				lines[i], found = line, true
			}
		}
		if !found {
			lines = append(lines, line)
		}
	}
	return []byte(strings.Join(lines, newline) + newline)
}

// setTOML replaces each top-level key's line in place; a missing key goes before the first table, so it stays
// top-level. Values are TOML as the catalog writes them.
func setTOML(content []byte, overlays []runtimeprofiles.Overlay) []byte {
	lines, newline := splitLines(content)
	for _, overlay := range overlays {
		line := overlay.Key + " = " + overlay.Value
		firstTable, found := len(lines), false
		for i, existing := range lines {
			if strings.HasPrefix(strings.TrimSpace(existing), "[") {
				firstTable = i
				break
			}
			if tomlKey(existing) == overlay.Key {
				lines[i], found = line, true
			}
		}
		if !found {
			// Blank lines before the first table stay with it.
			at := firstTable
			for at > 0 && strings.TrimSpace(lines[at-1]) == "" {
				at--
			}
			lines = slices.Insert(lines, at, line)
		}
	}
	return []byte(strings.Join(lines, newline) + newline)
}

// tomlKey returns the key of a key = value line, or "" for comments, blank lines and tables.
func tomlKey(line string) string {
	trimmed := strings.TrimSpace(line)
	if trimmed == "" || strings.HasPrefix(trimmed, "#") {
		return ""
	}
	key, _, found := strings.Cut(trimmed, "=")
	if !found {
		return ""
	}
	return strings.TrimSpace(key)
}

// splitLines returns a file's lines without their endings, and the ending it uses.
func splitLines(content []byte) ([]string, string) {
	newline := "\n"
	if bytes.Contains(content, []byte("\r\n")) {
		newline = "\r\n"
	}
	text := strings.TrimSuffix(strings.ReplaceAll(string(content), "\r\n", "\n"), "\n")
	if text == "" {
		return nil, newline
	}
	return strings.Split(text, "\n"), newline
}

// propertyKey returns the key of a key=value or key:value line, or "" for comments and blank lines.
func propertyKey(line string) string {
	trimmed := strings.TrimSpace(line)
	if trimmed == "" || strings.HasPrefix(trimmed, "#") || strings.HasPrefix(trimmed, "!") {
		return ""
	}
	if end := strings.IndexAny(trimmed, "=:"); end >= 0 {
		return strings.TrimSpace(trimmed[:end])
	}
	return trimmed
}

// setYAML sets each dotted key, creating the mappings on the way, and keeps the rest of the document.
func setYAML(content []byte, overlays []runtimeprofiles.Overlay) ([]byte, error) {
	var document yaml.Node
	if err := yaml.Unmarshal(content, &document); err != nil {
		return nil, fmt.Errorf("parse YAML: %w", err)
	}
	if document.Kind == 0 {
		document = yaml.Node{Kind: yaml.DocumentNode, Content: []*yaml.Node{{Kind: yaml.MappingNode}}}
	}
	if document.Content[0].Kind != yaml.MappingNode {
		return nil, errors.New("the document is not a mapping")
	}
	for _, overlay := range overlays {
		if err := setPath(document.Content[0], strings.Split(overlay.Key, "."), overlay.Value); err != nil {
			return nil, fmt.Errorf("%s: %w", overlay.Key, err)
		}
	}
	var out bytes.Buffer
	encoder := yaml.NewEncoder(&out)
	encoder.SetIndent(yamlIndent)
	if err := encoder.Encode(&document); err != nil {
		return nil, fmt.Errorf("write YAML: %w", err)
	}
	if err := encoder.Close(); err != nil {
		return nil, fmt.Errorf("write YAML: %w", err)
	}
	return out.Bytes(), nil
}

// setPath sets keys under mapping. Every duplicate of a key is set, since YAML readers differ in which one
// they keep.
func setPath(mapping *yaml.Node, keys []string, value string) error {
	found := false
	for i := 0; i < len(mapping.Content); i += 2 {
		if mapping.Content[i].Value != keys[0] {
			continue
		}
		found = true
		child := mapping.Content[i+1]
		if len(keys) == 1 {
			mapping.Content[i+1] = scalar(value)
			continue
		}
		if child.Kind != yaml.MappingNode {
			return fmt.Errorf("%s is not a mapping", keys[0])
		}
		if err := setPath(child, keys[1:], value); err != nil {
			return err
		}
	}
	if found {
		return nil
	}
	if len(keys) == 1 {
		mapping.Content = append(mapping.Content, scalar(keys[0]), scalar(value))
		return nil
	}
	child := &yaml.Node{Kind: yaml.MappingNode}
	mapping.Content = append(mapping.Content, scalar(keys[0]), child)
	return setPath(child, keys[1:], value)
}

// scalar leaves the tag to YAML, so "true" is a boolean and "25565" a number.
func scalar(value string) *yaml.Node { return &yaml.Node{Kind: yaml.ScalarNode, Value: value} }
