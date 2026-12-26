package profiles

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"time"

	"go.yaml.in/yaml/v3"
)

// Release is a plugin's newest stable release (D-0082).
type Release struct {
	Version string
	URL     string
	SHA512  string
}

// ReleaseSource finds the newest stable release of a Modrinth project for the given loaders, which may be the pinned one,
// or answers ErrTooNew.
type ReleaseSource interface {
	Latest(ctx context.Context, projectID string, loaders, gameVersions []string, pinnedURL string) (Release, error)
}

// Bump is one plugin whose pin moved.
type Bump struct {
	ID   string
	From string
	To   string
}

var modrinthProject = regexp.MustCompile(`^https://cdn\.modrinth\.com/data/([A-Za-z0-9]+)/`)

// loaders maps catalog platforms to the Modrinth loader a plugin release must support.
var loaders = map[string]string{
	"velocity":    "velocity",
	"paper":       "paper",
	"pandaspigot": "spigot",
	"folia":       "folia",
	"fabric":      "fabric",
	"neoforge":    "neoforge",
}

// UpdatePlugins moves every plugin pin in runtime-profiles.yaml to its newest stable release. Only the version,
// url and sha512 values change in place, so comments and layout stay as they are.
func UpdatePlugins(ctx context.Context, data []byte, source ReleaseSource) ([]byte, []Bump, error) {
	return updateEntries(data, "plugins", func(entry *yaml.Node, lines []string) (*Bump, error) {
		return updateEntry(ctx, entry, lines, source)
	})
}

// updateEntries runs update on every entry of the catalog's top-level list key, rewriting values on their lines.
func updateEntries(data []byte, key string, update func(entry *yaml.Node, lines []string) (*Bump, error)) ([]byte, []Bump, error) {
	var doc yaml.Node
	if err := yaml.Unmarshal(data, &doc); err != nil {
		return nil, nil, fmt.Errorf("parse runtime profiles: %w", err)
	}
	if len(doc.Content) == 0 {
		return nil, nil, errors.New("runtime profiles: the file is empty")
	}
	entries := mappingValue(doc.Content[0], key)
	if entries == nil {
		return data, nil, nil
	}
	lines := strings.Split(string(data), "\n")
	var bumps []Bump
	for _, entry := range entries.Content {
		bump, err := update(entry, lines)
		if err != nil {
			return nil, nil, err
		}
		if bump != nil {
			bumps = append(bumps, *bump)
		}
	}
	return []byte(strings.Join(lines, "\n")), bumps, nil
}

func updateEntry(ctx context.Context, entry *yaml.Node, lines []string, source ReleaseSource) (*Bump, error) {
	id := scalarValue(entry, "id")
	urlNode := mappingValue(entry, "url")
	if urlNode == nil {
		return nil, fmt.Errorf("plugin %s has no url", id)
	}
	match := modrinthProject.FindStringSubmatch(urlNode.Value)
	if match == nil {
		return nil, fmt.Errorf("plugin %s: url %s is not a Modrinth CDN url", id, urlNode.Value)
	}
	var wanted []string
	if platforms := mappingValue(entry, "platforms"); platforms != nil {
		for _, platform := range platforms.Content {
			loader, known := loaders[platform.Value]
			if !known {
				return nil, fmt.Errorf("plugin %s: no Modrinth loader is known for platform %s", id, platform.Value)
			}
			wanted = append(wanted, loader)
		}
	}
	var gameVersions []string
	if line := scalarValue(entry, "minecraft"); line != "" {
		gameVersions = []string{line}
	}
	release, err := source.Latest(ctx, match[1], wanted, gameVersions, urlNode.Value)
	if errors.Is(err, ErrTooNew) {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("plugin %s: %w", id, err)
	}
	if release.URL == urlNode.Value {
		return nil, nil
	}
	if !strings.HasPrefix(release.URL, pluginURLPrefix) || !sha512Pattern.MatchString(release.SHA512) {
		return nil, fmt.Errorf("plugin %s: Modrinth returned an unexpected url or hash for %s", id, release.Version)
	}
	versionNode := mappingValue(entry, "version")
	from := ""
	if versionNode != nil {
		from = versionNode.Value
		replaceOnLine(lines, versionNode, release.Version)
	}
	replaceOnLine(lines, urlNode, release.URL)
	if hash := mappingValue(entry, "sha512"); hash != nil {
		replaceOnLine(lines, hash, release.SHA512)
	}
	return &Bump{ID: id, From: from, To: release.Version}, nil
}

// replaceOnLine swaps a scalar's value on its own line; the values are unique there, so layout and quoting stay.
func replaceOnLine(lines []string, node *yaml.Node, value string) {
	line := node.Line - 1
	lines[line] = strings.Replace(lines[line], node.Value, value, 1)
}

func mappingValue(mapping *yaml.Node, key string) *yaml.Node {
	if mapping.Kind != yaml.MappingNode {
		return nil
	}
	for i := 0; i+1 < len(mapping.Content); i += 2 {
		if mapping.Content[i].Value == key {
			return mapping.Content[i+1]
		}
	}
	return nil
}

func scalarValue(mapping *yaml.Node, key string) string {
	if node := mappingValue(mapping, key); node != nil {
		return node.Value
	}
	return ""
}

// ModrinthReleases reads releases from the Modrinth API (v2).
type ModrinthReleases struct {
	Lookup
}

type modrinthVersion struct {
	VersionNumber string    `json:"version_number"`
	VersionType   string    `json:"version_type"`
	Loaders       []string  `json:"loaders"`
	Published     time.Time `json:"date_published"`
	Files         []struct {
		URL     string            `json:"url"`
		Primary bool              `json:"primary"`
		Hashes  map[string]string `json:"hashes"`
	} `json:"files"`
}

// supports is stricter than Modrinth's filter, whose documentation leaves open whether one loader of the list is enough.
func (v modrinthVersion) supports(loaders []string) bool {
	return !slices.ContainsFunc(loaders, func(loader string) bool { return !slices.Contains(v.Loaders, loader) })
}

// Latest returns the newest release-channel version that supports every one of the loaders.
func (m ModrinthReleases) Latest(ctx context.Context, projectID string, loaders, gameVersions []string, pinnedURL string) (Release, error) {
	encoded, err := json.Marshal(loaders)
	if err != nil {
		return Release{}, fmt.Errorf("encode loaders: %w", err)
	}
	endpoint := fmt.Sprintf("%s/v2/project/%s/version?loaders=%s", m.BaseURL, url.PathEscape(projectID), url.QueryEscape(string(encoded)))
	if len(gameVersions) > 0 {
		lines, err := json.Marshal(gameVersions)
		if err != nil {
			return Release{}, fmt.Errorf("encode game versions: %w", err)
		}
		endpoint += "&game_versions=" + url.QueryEscape(string(lines))
	}
	var versions []modrinthVersion
	if err := m.json(ctx, endpoint, &versions); err != nil {
		return Release{}, fmt.Errorf("query Modrinth project %s: %w", projectID, err)
	}
	// Modrinth promises no order.
	slices.SortStableFunc(versions, func(a, b modrinthVersion) int { return b.Published.Compare(a.Published) })
	young := false
	for _, version := range versions {
		if version.VersionType != "release" || !version.supports(loaders) {
			continue
		}
		for _, file := range version.Files {
			if !file.Primary {
				continue
			}
			if file.URL == pinnedURL || m.oldEnough(version.Published) {
				return Release{Version: version.VersionNumber, URL: file.URL, SHA512: file.Hashes["sha512"]}, nil
			}
			young = true
		}
	}
	return Release{}, noneIn(young, "no stable release with a primary file")
}
