package profiles

import (
	"context"
	"errors"
	"fmt"
	"strconv"
	"strings"

	"go.yaml.in/yaml/v3"
)

// Ids of the bedrock pins, which are also GeyserMC's names for the projects.
const (
	geyserID    = "geyser"
	floodgateID = "floodgate"
)

// What the Geyser image says about it.
const (
	geyserName    = "Geyser"
	geyserLicense = "MIT"
)

// bedrockURLPrefix is where GeyserMC serves its numbered builds.
const bedrockURLPrefix = "https://download.geysermc.org/v2/projects/"

// BedrockEntry is one of GeyserMC's jars that let Bedrock players in, pinned by its build (D-0284).
type BedrockEntry struct {
	ID string `yaml:"id"`
	// Line keeps the pin on one version line, such as 2.12, while a newer one does not fit OgCloud.
	Line    string `yaml:"line,omitempty"`
	Version string `yaml:"version"`
	Build   int    `yaml:"build"`
	URL     string `yaml:"url"`
	SHA256  string `yaml:"sha256"`
	// Source is where the build's exact source is.
	Source string `yaml:"source"`
}

// bedrock finds a bedrock pin by id.
func (c Catalog) bedrock(id string) (BedrockEntry, bool) {
	for _, entry := range c.Bedrock {
		if entry.ID == id {
			return entry, true
		}
	}
	return BedrockEntry{}, false
}

func (c Catalog) validateBedrock() []error {
	var problems []error
	_, geyser := c.bedrock(geyserID)
	_, floodgate := c.bedrock(floodgateID)
	if !geyser || !floodgate || len(c.Bedrock) != 2 {
		problems = append(problems, fmt.Errorf("bedrock must pin %s and %s, once each", geyserID, floodgateID))
	}
	for i, entry := range c.Bedrock {
		where := fmt.Sprintf("bedrock[%d] (%s)", i, entry.ID)
		if entry.Version == "" || entry.Build <= 0 {
			problems = append(problems, fmt.Errorf("%s: version and a positive build are required", where))
		}
		if !onLine(entry.Version, entry.Line) {
			problems = append(problems, fmt.Errorf("%s: version %s is not of the line %s", where, entry.Version, entry.Line))
		}
		if !strings.HasPrefix(entry.URL, bedrockURLPrefix) {
			problems = append(problems, fmt.Errorf("%s: url must start with %q", where, bedrockURLPrefix))
		}
		if !sha256Pattern.MatchString(entry.SHA256) {
			problems = append(problems, fmt.Errorf("%s: sha256 must be 64 lowercase hex characters", where))
		}
		if !strings.HasPrefix(entry.Source, sourcePrefix) {
			problems = append(problems, fmt.Errorf("%s: source must start with %q", where, sourcePrefix))
		}
	}
	return problems
}

// onLine reports whether a version belongs to a line such as 2.12; without a line every version does.
func onLine(version, line string) bool {
	return line == "" || strings.HasPrefix(version, line+".")
}

// BedrockSource finds a GeyserMC project's newest version, of one line if one is named, and that version's newest build.
type BedrockSource interface {
	ServerSource
	LatestVersion(ctx context.Context, line string) (string, error)
}

// UpdateBedrock moves the bedrock pins to the newest build of the newest version. As UpdatePlugins, only the values
// change in place.
func UpdateBedrock(ctx context.Context, data []byte, sources map[string]BedrockSource) ([]byte, []Bump, error) {
	return updateEntries(data, "bedrock", func(entry *yaml.Node, lines []string) (*Bump, error) {
		id := scalarValue(entry, "id")
		source, known := sources[id]
		if !known {
			return nil, fmt.Errorf("bedrock %s: no build source", id)
		}
		bump, err := updateBedrock(ctx, entry, lines, source)
		if err != nil {
			return nil, fmt.Errorf("bedrock %s: %w", id, err)
		}
		return bump, nil
	})
}

func updateBedrock(ctx context.Context, entry *yaml.Node, lines []string, source BedrockSource) (*Bump, error) {
	version, err := source.LatestVersion(ctx, scalarValue(entry, "line"))
	if err != nil {
		return nil, fmt.Errorf("newest version: %w", err)
	}
	latest, err := source.Latest(ctx, version, ServerJar{URL: scalarValue(entry, "url")})
	if errors.Is(err, ErrTooNew) {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("newest build: %w", err)
	}
	build := strconv.Itoa(latest.Build)
	fromVersion, fromBuild := scalarValue(entry, "version"), scalarValue(entry, "build")
	if fromVersion == version && fromBuild == build {
		return nil, nil
	}
	for field, value := range map[string]string{
		"version": version, "build": build, "url": latest.URL, "sha256": latest.SHA256, "source": latest.Source,
	} {
		node := mappingValue(entry, field)
		if node == nil {
			return nil, errors.New("no " + field + " pin")
		}
		replaceOnLine(lines, node, value)
	}
	return &Bump{ID: scalarValue(entry, "id"), From: fromVersion + " build " + fromBuild, To: version + " build " + build}, nil
}
