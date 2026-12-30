package profiles

import (
	"cmp"
	"context"
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"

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

// ServerSource finds the newest stable build of a platform version (D-0139), which may be the pinned one, or answers
// ErrTooNew.
type ServerSource interface {
	Latest(ctx context.Context, version string, pinned ServerJar) (ServerJar, error)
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
	latest, err := source.Latest(ctx, version, ServerJar{Loader: scalarValue(server, "loader"), URL: scalarValue(server, "url")})
	if errors.Is(err, ErrTooNew) {
		return nil, nil
	}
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
	Lookup
	Project string
	// Repository is the project's GitHub repository, e.g. PaperMC/Paper.
	Repository string
}

type fillBuild struct {
	ID      int       `json:"id"`
	Time    time.Time `json:"time"`
	Channel string    `json:"channel"`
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

// Latest returns the newest STABLE build.
func (f FillBuilds) Latest(ctx context.Context, version string, pinned ServerJar) (ServerJar, error) {
	var builds []fillBuild
	endpoint := fmt.Sprintf("%s/v3/projects/%s/versions/%s/builds", f.BaseURL, url.PathEscape(f.Project), url.PathEscape(version))
	if err := f.json(ctx, endpoint, &builds); err != nil {
		return ServerJar{}, err
	}
	slices.SortStableFunc(builds, func(a, b fillBuild) int { return cmp.Compare(b.ID, a.ID) })
	young := false
	for _, build := range builds {
		download, ok := build.Downloads["server:default"]
		if build.Channel != fillStable || !ok || len(build.Commits) == 0 {
			continue
		}
		if download.URL != pinned.URL && !f.oldEnough(build.Time) {
			young = true
			continue
		}
		return ServerJar{
			Build:  build.ID,
			URL:    download.URL,
			SHA256: download.Checksums["sha256"],
			Source: sourcePrefix + f.Repository + "/commit/" + build.Commits[0].SHA,
		}, nil
	}
	return ServerJar{}, noneIn(young, "%s %s has no STABLE build", f.Project, version)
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
	if err := f.json(ctx, endpoint, &listing); err != nil {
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
	Lookup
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
		Build   int       `json:"build"`
		Time    time.Time `json:"time"`
		Channel string    `json:"channel"`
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
func (b BibliothekBuilds) Latest(ctx context.Context, version string, pinned ServerJar) (ServerJar, error) {
	var listing bibliothekBuilds
	base := fmt.Sprintf("%s/versions/%s/builds", b.project(), url.PathEscape(version))
	if err := b.json(ctx, base, &listing); err != nil {
		return ServerJar{}, err
	}
	var newest ServerJar
	young := false
	for _, build := range listing.Builds {
		download, ok := build.Downloads[b.Download]
		if build.Channel != bibliothekDefault || !ok || len(build.Changes) == 0 || build.Build <= newest.Build {
			continue
		}
		jar := fmt.Sprintf("%s/%d/downloads/%s", base, build.Build, b.Download)
		if jar != pinned.URL && !b.oldEnough(build.Time) {
			young = true
			continue
		}
		newest = ServerJar{
			Build:  build.Build,
			URL:    jar,
			SHA256: download.SHA256,
			Source: sourcePrefix + b.Repository + "/commit/" + build.Changes[0].Commit,
		}
	}
	if newest.Build == 0 {
		return ServerJar{}, noneIn(young, "%s %s has no build", b.Project, version)
	}
	return newest, nil
}

// LatestVersion returns the project's newest version without a pre-release suffix, of the line if one is named.
func (b BibliothekBuilds) LatestVersion(ctx context.Context, line string) (string, error) {
	var project bibliothekProject
	if err := b.json(ctx, b.project(), &project); err != nil {
		return "", err
	}
	version := newestVersion(slices.DeleteFunc(project.Versions, func(version string) bool { return !onLine(version, line) }))
	if version == "" {
		return "", fmt.Errorf("%s has no stable version", b.Project)
	}
	return version, nil
}

func (b BibliothekBuilds) project() string {
	return fmt.Sprintf("%s/v2/projects/%s", b.BaseURL, url.PathEscape(b.Project))
}

// FabricBuilds reads Fabric's meta API (v2): the newest stable loader for a Minecraft version and the newest stable
// installer, whose jar Fabric's Maven pins with a .sha256 file.
type FabricBuilds struct {
	Lookup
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

// Where Fabric's installers and loaders come from; the catalog's fabric platform pins the first prefix.
const (
	fabricInstallerURL = "https://maven.fabricmc.net/net/fabricmc/fabric-installer/"
	fabricLoaderURL    = "https://maven.fabricmc.net/net/fabricmc/fabric-loader/"
)

// Latest returns the newest stable loader for the version with the newest stable installer.
func (f FabricBuilds) Latest(ctx context.Context, version string, pinned ServerJar) (ServerJar, error) {
	loader, err := f.loader(ctx, version, pinned.Loader)
	if err != nil {
		return ServerJar{}, err
	}
	installer, err := f.installer(ctx, pinned.URL)
	if err != nil {
		return ServerJar{}, err
	}
	sha256, err := f.text(ctx, installer+".sha256")
	if err != nil {
		return ServerJar{}, err
	}
	return ServerJar{Loader: loader, URL: installer, SHA256: sha256, Source: sourcePrefix + "FabricMC/fabric-loader/tree/" + loader}, nil
}

func (f FabricBuilds) loader(ctx context.Context, version, pinned string) (string, error) {
	var loaders []fabricLoader
	if err := f.json(ctx, fmt.Sprintf("%s/v2/versions/loader/%s", f.BaseURL, url.PathEscape(version)), &loaders); err != nil {
		return "", err
	}
	var stable []string
	for _, candidate := range loaders {
		if candidate.Loader.Stable {
			stable = append(stable, candidate.Loader.Version)
		}
	}
	return f.newestUpload(ctx, "fabric loader for "+version, stable, pinned, func(loader string) string {
		return fmt.Sprintf("%s%s/fabric-loader-%s.jar", fabricLoaderURL, loader, loader)
	})
}

func (f FabricBuilds) installer(ctx context.Context, pinned string) (string, error) {
	var installers []fabricInstaller
	if err := f.json(ctx, f.BaseURL+"/v2/versions/installer", &installers); err != nil {
		return "", err
	}
	var stable []string
	for _, candidate := range installers {
		if !candidate.Stable {
			continue
		}
		if !strings.HasPrefix(candidate.URL, fabricInstallerURL) {
			return "", fmt.Errorf("fabric installer %s comes from %s", candidate.Version, candidate.URL)
		}
		stable = append(stable, candidate.URL)
	}
	return f.newestUpload(ctx, "fabric installer", stable, pinned, func(jar string) string { return jar })
}

// newestUpload returns the first of the candidates, newest first, that is pinned or whose file is old enough.
func (l Lookup) newestUpload(ctx context.Context, what string, candidates []string, pinned string, file func(string) string) (string, error) {
	for _, candidate := range candidates {
		if candidate == pinned {
			return candidate, nil
		}
		at, err := l.uploaded(ctx, file(candidate))
		if err != nil {
			return "", err
		}
		if l.oldEnough(at) {
			return candidate, nil
		}
	}
	return "", noneIn(len(candidates) > 0, "no stable %s", what)
}

// NeoForgeBuilds reads NeoForged's Maven: the newest stable build of a Minecraft line, whose installer Maven pins with a
// .sha256 file. NeoForge numbers builds `<Minecraft>.<build>`, with a zero for a line's first release (26.3 is 26.3.0), and
// marks pre-releases with a suffix such as -beta.
type NeoForgeBuilds struct {
	Lookup
}

const neoForgePath = "/releases/net/neoforged/neoforge/"

type mavenMetadata struct {
	Versions []string `xml:"versioning>versions>version"`
}

// Latest returns the newest build for exactly that Minecraft version, without a pre-release suffix.
func (n NeoForgeBuilds) Latest(ctx context.Context, version string, pinned ServerJar) (ServerJar, error) {
	var metadata mavenMetadata
	if err := n.xml(ctx, n.BaseURL+neoForgePath+"maven-metadata.xml", &metadata); err != nil {
		return ServerJar{}, err
	}
	line := version + "."
	if strings.Count(version, ".") == 1 {
		line += "0."
	}
	var builds []string
	for _, candidate := range metadata.Versions {
		if build, ok := strings.CutPrefix(candidate, line); ok && !strings.Contains(build, ".") {
			builds = append(builds, candidate)
		}
	}
	installer := func(build string) string {
		return fmt.Sprintf("%s%s%s/neoforge-%s-installer.jar", n.BaseURL, neoForgePath, build, build)
	}
	newest, err := n.newestUpload(ctx, "neoforge for "+version, newestFirst(builds), pinned.Loader, installer)
	if err != nil {
		return ServerJar{}, err
	}
	sha256, err := n.text(ctx, installer(newest)+".sha256")
	if err != nil {
		return ServerJar{}, err
	}
	return ServerJar{
		Loader: newest,
		URL:    installer(newest),
		SHA256: sha256,
		Source: sourcePrefix + "neoforged/NeoForge/tree/" + newest,
	}, nil
}

// newestVersion returns the highest of the dotted numbers in versions, or "" when there is none.
func newestVersion(versions []string) string {
	if sorted := newestFirst(versions); len(sorted) > 0 {
		return sorted[0]
	}
	return ""
}

// newestFirst sorts the dotted numbers in versions, the highest first; names with a pre-release suffix are no such numbers.
func newestFirst(versions []string) []string {
	parts := map[string][]int{}
	var numbered []string
	for _, candidate := range versions {
		if numbers, err := versionParts(candidate); err == nil {
			parts[candidate] = numbers
			numbered = append(numbered, candidate)
		}
	}
	slices.SortFunc(numbered, func(a, b string) int { return slices.Compare(parts[b], parts[a]) })
	return numbered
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
