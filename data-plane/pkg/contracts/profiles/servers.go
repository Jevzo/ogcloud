package profiles

import (
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"

	"go.yaml.in/yaml/v3"
)

// ServerJar is the server jar a profile's image bakes in (D-0046), pinned with its hash (D-0139).
type ServerJar struct {
	// Build numbers the server jar; installer platforms pin a Loader version instead.
	Build  int    `yaml:"build,omitempty"`
	Loader string `yaml:"loader,omitempty"`
	URL    string `yaml:"url"`
	SHA256 string `yaml:"sha256"`
	// Source is where the server's exact source is, for the image's source note.
	Source string `yaml:"source"`
	// Minecraft is Mojang's server jar an installer is handed, so the build does not depend on its own download.
	Minecraft *MinecraftJar `yaml:"minecraft,omitempty"`
}

// MinecraftJar is one of Mojang's server jars, pinned by its SHA-256.
type MinecraftJar struct {
	URL    string `yaml:"url"`
	SHA256 string `yaml:"sha256"`
}

// minecraftJarPrefix is where Mojang serves its server jars.
const minecraftJarPrefix = "https://piston-data.mojang.com/"

var sha256Pattern = regexp.MustCompile(`^[0-9a-f]{64}$`)

// sourcePrefix is where every platform keeps its sources.
const sourcePrefix = "https://github.com/"

func (s ServerJar) validate(where string, info PlatformEntry) []error {
	var problems []error
	switch {
	case info.Installer && (s.Loader == "" || s.Build != 0):
		problems = append(problems, fmt.Errorf("%s: an installer pins server.loader, not server.build", where))
	case !info.Installer && (s.Build <= 0 || s.Loader != ""):
		problems = append(problems, fmt.Errorf("%s: server.build must be positive", where))
	}
	if !strings.HasPrefix(s.URL, info.Servers) {
		problems = append(problems, fmt.Errorf("%s: server.url must start with %q", where, info.Servers))
	}
	if !sha256Pattern.MatchString(s.SHA256) {
		problems = append(problems, fmt.Errorf("%s: server.sha256 must be 64 lowercase hex characters", where))
	}
	if !strings.HasPrefix(s.Source, sourcePrefix) {
		problems = append(problems, fmt.Errorf("%s: server.source must start with %q", where, sourcePrefix))
	}
	if m := s.Minecraft; m != nil && (!strings.HasPrefix(m.URL, minecraftJarPrefix) || !sha256Pattern.MatchString(m.SHA256)) {
		problems = append(problems, fmt.Errorf("%s: server.minecraft needs a %q url and a sha256", where, minecraftJarPrefix))
	}
	return problems
}

// ServerSource finds the newest stable build of a platform version (D-0139).
type ServerSource interface {
	Latest(ctx context.Context, version string) (ServerJar, error)
}

// VersionedSource also finds the version a profile whose id names none moves to (D-0338).
type VersionedSource interface {
	ServerSource
	NewestVersion(ctx context.Context, current string) (string, error)
}

// UpdateServers moves every profile's server pin to the newest stable build of its version, and a profile whose id is
// just its platform's to the newest version first. As UpdatePlugins, only the values change in place.
func UpdateServers(ctx context.Context, data []byte, sources map[string]ServerSource) ([]byte, []Bump, error) {
	return updateEntries(data, "profiles", func(entry *yaml.Node, lines []string) (*Bump, error) {
		return updateServer(ctx, entry, lines, sources)
	})
}

func updateServer(ctx context.Context, entry *yaml.Node, lines []string, sources map[string]ServerSource) (*Bump, error) {
	id := scalarValue(entry, "id")
	platform := scalarValue(entry, "platform")
	source, known := sources[platform]
	server, versionNode := mappingValue(entry, "server"), mappingValue(entry, "version")
	if !known || server == nil || versionNode == nil {
		return nil, fmt.Errorf("profile %s: no server pin, no version or no build source for its platform", id)
	}
	version := versionNode.Value
	if id == platform {
		newest, err := newestVersionOf(ctx, source, version)
		if err != nil {
			return nil, fmt.Errorf("profile %s: %w", id, err)
		}
		version = newest
	}
	latest, err := source.Latest(ctx, version)
	if err != nil {
		return nil, fmt.Errorf("profile %s: %w", id, err)
	}
	// Build-numbered servers move with their build; installers with their loader or their own new release.
	key, to := "build", strconv.Itoa(latest.Build)
	if latest.Loader != "" {
		key, to = "loader", latest.Loader
	}
	pinned := mappingValue(server, key)
	if pinned == nil {
		return nil, fmt.Errorf("profile %s: no server.%s pin", id, key)
	}
	moved := version != versionNode.Value
	unchanged := pinned.Value == to && (latest.Loader == "" || scalarValue(server, "url") == latest.URL)
	if unchanged && !moved {
		return nil, nil
	}
	if !sha256Pattern.MatchString(latest.SHA256) {
		return nil, fmt.Errorf("profile %s: %s %s has no valid sha256", id, key, to)
	}
	from := pinned.Value
	replaceOnLine(lines, pinned, to)
	if moved {
		replaceOnLine(lines, versionNode, version)
		from, to = versionNode.Value+" build "+from, version+" build "+to
	}
	for field, value := range map[string]string{"url": latest.URL, "sha256": latest.SHA256, "source": latest.Source} {
		if node := mappingValue(server, field); node != nil {
			replaceOnLine(lines, node, value)
		}
	}
	return &Bump{ID: id, From: from, To: to}, nil
}

func newestVersionOf(ctx context.Context, source ServerSource, current string) (string, error) {
	versioned, ok := source.(VersionedSource)
	if !ok {
		return "", errors.New("its id names no version, and its build source cannot tell the newest one")
	}
	return versioned.NewestVersion(ctx, current)
}

// FillBuilds reads PaperMC's Fill API (v3), which serves Paper, Velocity and Folia.
type FillBuilds struct {
	Client  *http.Client
	BaseURL string
	Project string
	// Repository is the project's GitHub repository, e.g. PaperMC/Paper.
	Repository string
}

type fillBuild struct {
	ID      int    `json:"id"`
	Channel string `json:"channel"`
	Commits []struct {
		SHA string `json:"sha"`
	} `json:"commits"`
	Downloads map[string]struct {
		URL       string            `json:"url"`
		Checksums map[string]string `json:"checksums"`
	} `json:"downloads"`
}

// fillStable is the only Fill channel OgCloud pins (AGENTS §9).
const fillStable = "STABLE"

// Latest returns the newest STABLE build; Fill lists builds newest first.
func (f FillBuilds) Latest(ctx context.Context, version string) (ServerJar, error) {
	var builds []fillBuild
	endpoint := fmt.Sprintf("%s/v3/projects/%s/versions/%s/builds", f.BaseURL, url.PathEscape(f.Project), url.PathEscape(version))
	if err := getJSON(ctx, f.Client, endpoint, &builds); err != nil {
		return ServerJar{}, err
	}
	for _, build := range builds {
		download, ok := build.Downloads["server:default"]
		if build.Channel != fillStable || !ok || len(build.Commits) == 0 {
			continue
		}
		return ServerJar{
			Build:  build.ID,
			URL:    download.URL,
			SHA256: download.Checksums["sha256"],
			Source: sourcePrefix + f.Repository + "/commit/" + build.Commits[0].SHA,
		}, nil
	}
	return ServerJar{}, fmt.Errorf("%s %s has no STABLE build", f.Project, version)
}

type fillVersions struct {
	Versions []struct {
		Version struct {
			ID      string `json:"id"`
			Support struct {
				Status string `json:"status"`
			} `json:"support"`
		} `json:"version"`
	} `json:"versions"`
}

// fillSupported marks the versions PaperMC still fixes.
const fillSupported = "SUPPORTED"

// NewestVersion returns the newest supported release of the current version's major; a new major is moved by hand.
func (f FillBuilds) NewestVersion(ctx context.Context, current string) (string, error) {
	var listing fillVersions
	endpoint := fmt.Sprintf("%s/v3/projects/%s/versions", f.BaseURL, url.PathEscape(f.Project))
	if err := getJSON(ctx, f.Client, endpoint, &listing); err != nil {
		return "", err
	}
	major, _, _ := strings.Cut(current, ".")
	var candidates []string
	for _, entry := range listing.Versions {
		if entry.Version.Support.Status == fillSupported && strings.HasPrefix(entry.Version.ID, major+".") {
			candidates = append(candidates, entry.Version.ID)
		}
	}
	newest := newestVersion(candidates)
	if newest == "" {
		return "", fmt.Errorf("%s %s has no supported release", f.Project, major)
	}
	return newest, nil
}

// BibliothekBuilds reads a downloads API of PaperMC's bibliothek (v2): hpfxd's serves PandaSpigot, GeyserMC's Geyser and
// Floodgate.
type BibliothekBuilds struct {
	Client  *http.Client
	BaseURL string
	Project string
	// Download names the jar among a build's downloads, e.g. velocity.
	Download string
	// Repository is the project's GitHub repository, e.g. hpfxd/PandaSpigot.
	Repository string
}

type bibliothekProject struct {
	Versions []string `json:"versions"`
}

type bibliothekBuilds struct {
	Builds []struct {
		Build   int    `json:"build"`
		Channel string `json:"channel"`
		Changes []struct {
			Commit string `json:"commit"`
		} `json:"changes"`
		Downloads map[string]struct {
			SHA256 string `json:"sha256"`
		} `json:"downloads"`
	} `json:"builds"`
}

// These APIs have no stable channel; "default" holds every regular build, as opposed to experimental ones.
const bibliothekDefault = "default"

// Latest returns the version's newest build of the default channel.
func (b BibliothekBuilds) Latest(ctx context.Context, version string) (ServerJar, error) {
	var listing bibliothekBuilds
	base := fmt.Sprintf("%s/versions/%s/builds", b.project(), url.PathEscape(version))
	if err := getJSON(ctx, b.Client, base, &listing); err != nil {
		return ServerJar{}, err
	}
	var newest ServerJar
	for _, build := range listing.Builds {
		download, ok := build.Downloads[b.Download]
		if build.Channel != bibliothekDefault || !ok || len(build.Changes) == 0 || build.Build <= newest.Build {
			continue
		}
		newest = ServerJar{
			Build:  build.Build,
			URL:    fmt.Sprintf("%s/%d/downloads/%s", base, build.Build, b.Download),
			SHA256: download.SHA256,
			Source: sourcePrefix + b.Repository + "/commit/" + build.Changes[0].Commit,
		}
	}
	if newest.Build == 0 {
		return ServerJar{}, fmt.Errorf("%s %s has no build", b.Project, version)
	}
	return newest, nil
}

// LatestVersion returns the project's newest version without a pre-release suffix.
func (b BibliothekBuilds) LatestVersion(ctx context.Context) (string, error) {
	var project bibliothekProject
	if err := getJSON(ctx, b.Client, b.project(), &project); err != nil {
		return "", err
	}
	version := newestVersion(project.Versions)
	if version == "" {
		return "", fmt.Errorf("%s has no stable version", b.Project)
	}
	return version, nil
}

func (b BibliothekBuilds) project() string {
	return fmt.Sprintf("%s/v2/projects/%s", b.BaseURL, url.PathEscape(b.Project))
}

func getJSON(ctx context.Context, client *http.Client, endpoint string, into any) error {
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return fmt.Errorf("build request: %w", err)
	}
	// PaperMC and Modrinth ask API clients to identify themselves.
	request.Header.Set("User-Agent", userAgent)
	response, err := client.Do(request)
	if err != nil {
		return fmt.Errorf("query %s: %w", endpoint, err)
	}
	defer func() { _ = response.Body.Close() }()
	if response.StatusCode != http.StatusOK {
		return fmt.Errorf("query %s: HTTP %d", endpoint, response.StatusCode)
	}
	if err := json.NewDecoder(response.Body).Decode(into); err != nil {
		return fmt.Errorf("decode %s: %w", endpoint, err)
	}
	return nil
}

// FabricBuilds reads Fabric's meta API (v2): the newest stable loader for a Minecraft version and the newest stable
// installer, whose jar Fabric's Maven pins with a .sha256 file.
type FabricBuilds struct {
	Client  *http.Client
	BaseURL string
}

type fabricLoader struct {
	Loader struct {
		Version string `json:"version"`
		Stable  bool   `json:"stable"`
	} `json:"loader"`
}

type fabricInstaller struct {
	URL     string `json:"url"`
	Version string `json:"version"`
	Stable  bool   `json:"stable"`
}

// fabricInstallerURL is where Fabric's installers come from; the catalog's fabric platform pins this prefix.
const fabricInstallerURL = "https://maven.fabricmc.net/net/fabricmc/fabric-installer/"

// Latest returns the newest stable loader for the version with the newest stable installer; meta lists newest first.
func (f FabricBuilds) Latest(ctx context.Context, version string) (ServerJar, error) {
	var loaders []fabricLoader
	if err := getJSON(ctx, f.Client, fmt.Sprintf("%s/v2/versions/loader/%s", f.BaseURL, url.PathEscape(version)), &loaders); err != nil {
		return ServerJar{}, err
	}
	var installers []fabricInstaller
	if err := getJSON(ctx, f.Client, f.BaseURL+"/v2/versions/installer", &installers); err != nil {
		return ServerJar{}, err
	}
	loader := ""
	for _, candidate := range loaders {
		if candidate.Loader.Stable {
			loader = candidate.Loader.Version
			break
		}
	}
	for _, installer := range installers {
		if !installer.Stable || loader == "" {
			continue
		}
		if !strings.HasPrefix(installer.URL, fabricInstallerURL) {
			return ServerJar{}, fmt.Errorf("fabric installer %s comes from %s", installer.Version, installer.URL)
		}
		sha256, err := getText(ctx, f.Client, installer.URL+".sha256")
		if err != nil {
			return ServerJar{}, err
		}
		return ServerJar{
			Loader: loader,
			URL:    installer.URL,
			SHA256: sha256,
			Source: sourcePrefix + "FabricMC/fabric-loader/tree/" + loader,
		}, nil
	}
	return ServerJar{}, fmt.Errorf("fabric %s has no stable loader and installer", version)
}

func getText(ctx context.Context, client *http.Client, endpoint string) (string, error) {
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return "", fmt.Errorf("build request: %w", err)
	}
	request.Header.Set("User-Agent", userAgent)
	response, err := client.Do(request)
	if err != nil {
		return "", fmt.Errorf("query %s: %w", endpoint, err)
	}
	defer func() { _ = response.Body.Close() }()
	if response.StatusCode != http.StatusOK {
		return "", fmt.Errorf("query %s: HTTP %d", endpoint, response.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(response.Body, maxTextBytes))
	if err != nil {
		return "", fmt.Errorf("read %s: %w", endpoint, err)
	}
	return strings.TrimSpace(string(body)), nil
}

// Enough for a checksum file or a Maven metadata listing of every build.
const maxTextBytes = 1 << 20

// NeoForgeBuilds reads NeoForged's Maven: the newest stable build of a Minecraft line, whose installer Maven pins with a
// .sha256 file. NeoForge numbers builds `<line>.<minor>.<build>` and marks pre-releases with a suffix such as -beta.
type NeoForgeBuilds struct {
	Client  *http.Client
	BaseURL string
}

const neoForgePath = "/releases/net/neoforged/neoforge/"

type mavenMetadata struct {
	Versions []string `xml:"versioning>versions>version"`
}

// Latest returns the line's newest build without a pre-release suffix.
func (n NeoForgeBuilds) Latest(ctx context.Context, version string) (ServerJar, error) {
	var metadata mavenMetadata
	if err := getXML(ctx, n.Client, n.BaseURL+neoForgePath+"maven-metadata.xml", &metadata); err != nil {
		return ServerJar{}, err
	}
	var builds []string
	for _, candidate := range metadata.Versions {
		if build, ok := strings.CutPrefix(candidate, version+"."); ok {
			builds = append(builds, build)
		}
	}
	newest := newestVersion(builds)
	if newest == "" {
		return ServerJar{}, fmt.Errorf("neoforge %s has no stable build", version)
	}
	newestName := version + "." + newest
	installer := fmt.Sprintf("%s%s%s/neoforge-%s-installer.jar", n.BaseURL, neoForgePath, newestName, newestName)
	sha256, err := getText(ctx, n.Client, installer+".sha256")
	if err != nil {
		return ServerJar{}, err
	}
	return ServerJar{
		Loader: newestName,
		URL:    installer,
		SHA256: sha256,
		Source: sourcePrefix + "neoforged/NeoForge/tree/" + newestName,
	}, nil
}

// newestVersion returns the highest of the dotted numbers in versions, or "" when there is none; names with a pre-release
// suffix are no such numbers.
func newestVersion(versions []string) string {
	var newest []int
	name := ""
	for _, candidate := range versions {
		parts, err := versionParts(candidate)
		if err != nil {
			continue
		}
		if newest == nil || slices.Compare(parts, newest) > 0 {
			newest, name = parts, candidate
		}
	}
	return name
}

func versionParts(version string) ([]int, error) {
	fields := strings.Split(version, ".")
	parts := make([]int, len(fields))
	for i, field := range fields {
		number, err := strconv.Atoi(field)
		if err != nil {
			return nil, fmt.Errorf("version part %q: %w", field, err)
		}
		parts[i] = number
	}
	return parts, nil
}

func getXML(ctx context.Context, client *http.Client, endpoint string, into any) error {
	body, err := getText(ctx, client, endpoint)
	if err != nil {
		return err
	}
	if err := xml.Unmarshal([]byte(body), into); err != nil {
		return fmt.Errorf("decode %s: %w", endpoint, err)
	}
	return nil
}
