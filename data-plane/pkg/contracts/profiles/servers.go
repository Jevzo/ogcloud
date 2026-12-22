package profiles

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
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
}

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
	return problems
}

// ServerSource finds the newest stable build of a platform version (D-0139).
type ServerSource interface {
	Latest(ctx context.Context, version string) (ServerJar, error)
}

// UpdateServers moves every profile's server pin to the newest stable build of its version. As UpdatePlugins,
// only the values change in place.
func UpdateServers(ctx context.Context, data []byte, sources map[string]ServerSource) ([]byte, []Bump, error) {
	return updateEntries(data, "profiles", func(entry *yaml.Node, lines []string) (*Bump, error) {
		return updateServer(ctx, entry, lines, sources)
	})
}

func updateServer(ctx context.Context, entry *yaml.Node, lines []string, sources map[string]ServerSource) (*Bump, error) {
	id := scalarValue(entry, "id")
	source, known := sources[scalarValue(entry, "platform")]
	server := mappingValue(entry, "server")
	if !known || server == nil {
		return nil, fmt.Errorf("profile %s: no server pin or no build source for its platform", id)
	}
	latest, err := source.Latest(ctx, scalarValue(entry, "version"))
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
	unchanged := pinned.Value == to && (latest.Loader == "" || scalarValue(server, "url") == latest.URL)
	if unchanged {
		return nil, nil
	}
	if !sha256Pattern.MatchString(latest.SHA256) {
		return nil, fmt.Errorf("profile %s: %s %s has no valid sha256", id, key, to)
	}
	from := pinned.Value
	replaceOnLine(lines, pinned, to)
	for field, value := range map[string]string{"url": latest.URL, "sha256": latest.SHA256, "source": latest.Source} {
		if node := mappingValue(server, field); node != nil {
			replaceOnLine(lines, node, value)
		}
	}
	return &Bump{ID: id, From: from, To: to}, nil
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

// HpfxdBuilds reads hpfxd's downloads API (v2), which serves PandaSpigot.
type HpfxdBuilds struct {
	Client  *http.Client
	BaseURL string
}

type hpfxdBuilds struct {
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

const (
	pandaSpigotProject = "pandaspigot"
	// hpfxd has no stable channel; "default" holds every regular build, as opposed to experimental ones.
	hpfxdDefault  = "default"
	hpfxdDownload = "paperclip"
)

// Latest returns the newest build of the default channel.
func (h HpfxdBuilds) Latest(ctx context.Context, version string) (ServerJar, error) {
	var listing hpfxdBuilds
	base := fmt.Sprintf("%s/v2/projects/%s/versions/%s/builds", h.BaseURL, pandaSpigotProject, url.PathEscape(version))
	if err := getJSON(ctx, h.Client, base, &listing); err != nil {
		return ServerJar{}, err
	}
	var newest ServerJar
	for _, build := range listing.Builds {
		download, ok := build.Downloads[hpfxdDownload]
		if build.Channel != hpfxdDefault || !ok || len(build.Changes) == 0 || build.Build <= newest.Build {
			continue
		}
		newest = ServerJar{
			Build:  build.Build,
			URL:    fmt.Sprintf("%s/%d/downloads/%s", base, build.Build, hpfxdDownload),
			SHA256: download.SHA256,
			Source: sourcePrefix + "hpfxd/PandaSpigot/commit/" + build.Changes[0].Commit,
		}
	}
	if newest.Build == 0 {
		return ServerJar{}, fmt.Errorf("%s %s has no build", pandaSpigotProject, version)
	}
	return newest, nil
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

// A checksum file holds one hash.
const maxTextBytes = 1024
