package profiles

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

const pinnedServers = `profiles:
  - id: paper-26.3
    platform: paper
    version: "26.3"
    # The jar baked into the image.
    server:
      build: 238
      url: https://fill-data.papermc.io/v1/objects/old/paper-26.3-238.jar
      sha256: ` + "1111111111111111111111111111111111111111111111111111111111111111" + `
      source: https://github.com/PaperMC/Paper/commit/old
  - id: velocity
    platform: velocity
    version: "4.4.1"
    server:
      build: 1
      url: https://fill-data.papermc.io/v1/objects/same/velocity-4.4.1-1.jar
      sha256: 2222222222222222222222222222222222222222222222222222222222222222
      source: https://github.com/PaperMC/Velocity/commit/same
`

type fakeBuilds map[string]ServerJar

func (f fakeBuilds) Latest(_ context.Context, version string) (ServerJar, error) {
	build, ok := f[version]
	if !ok {
		return ServerJar{}, errors.New("unknown version")
	}
	return build, nil
}

// fakeVersions is a build source that also names the version to move to.
type fakeVersions struct {
	fakeBuilds
	newest string
}

func (f fakeVersions) NewestVersion(context.Context, string) (string, error) {
	return f.newest, nil
}

func TestUpdateServers(t *testing.T) {
	newHash := strings.Repeat("3", 64)
	tests := []struct {
		name      string
		sources   map[string]ServerSource
		wantBumps []Bump
		wantLines []string
		wantErr   string
	}{
		{
			name: "only a profile with a newer build moves, and only its server values change",
			sources: map[string]ServerSource{
				"paper":    fakeBuilds{"26.3": {Build: 240, URL: "https://fill-data.papermc.io/v1/objects/new/paper-26.3-240.jar", SHA256: newHash, Source: "https://github.com/PaperMC/Paper/commit/new"}},
				"velocity": fakeVersions{fakeBuilds{"4.4.1": {Build: 1}}, "4.4.1"},
			},
			wantBumps: []Bump{{ID: "paper-26.3", From: "238", To: "240"}},
			wantLines: []string{"      build: 240", "      sha256: " + newHash, "      source: https://github.com/PaperMC/Paper/commit/new", "    # The jar baked into the image.", "      build: 1"},
		},
		{
			name: "a profile whose id names no version moves to the newest one, also at the same build number",
			sources: map[string]ServerSource{
				"paper": fakeBuilds{"26.3": {Build: 238}},
				"velocity": fakeVersions{
					fakeBuilds{"4.5.0": {Build: 1, URL: "https://fill-data.papermc.io/v1/objects/new/velocity-4.5.0-1.jar", SHA256: newHash, Source: "https://github.com/PaperMC/Velocity/commit/new"}},
					"4.5.0",
				},
			},
			wantBumps: []Bump{{ID: "velocity", From: "4.4.1 build 1", To: "4.5.0 build 1"}},
			wantLines: []string{"    version: \"4.5.0\"", "      build: 1", "      url: https://fill-data.papermc.io/v1/objects/new/velocity-4.5.0-1.jar", "      sha256: " + newHash},
		},
		{
			name:    "a profile whose id names no version needs a source that knows the newest",
			sources: map[string]ServerSource{"paper": fakeBuilds{"26.3": {Build: 238}}, "velocity": fakeBuilds{"4.4.1": {Build: 1}}},
			wantErr: "cannot tell the newest",
		},
		{
			name:    "a platform without a build source is an error",
			sources: map[string]ServerSource{"paper": fakeBuilds{"26.3": {Build: 238}}},
			wantErr: "no build source",
		},
		{
			name: "a build without a valid hash is refused",
			sources: map[string]ServerSource{
				"paper":    fakeBuilds{"26.3": {Build: 240, SHA256: "abc"}},
				"velocity": fakeVersions{fakeBuilds{"4.4.1": {Build: 1}}, "4.4.1"},
			},
			wantErr: "no valid sha256",
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			out, bumps, err := UpdateServers(context.Background(), []byte(pinnedServers), tt.sources)
			if tt.wantErr != "" {
				if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
					t.Fatalf("UpdateServers() error = %v, want %q", err, tt.wantErr)
				}
				return
			}
			if err != nil {
				t.Fatalf("UpdateServers: %v", err)
			}
			if len(bumps) != len(tt.wantBumps) || (len(bumps) > 0 && bumps[0] != tt.wantBumps[0]) {
				t.Errorf("bumps = %v, want %v", bumps, tt.wantBumps)
			}
			for _, line := range tt.wantLines {
				if !strings.Contains(string(out), line+"\n") {
					t.Errorf("output lacks line %q:\n%s", line, out)
				}
			}
		})
	}
}

func TestFillBuildsTakesTheNewestStableBuild(t *testing.T) {
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v3/projects/paper/versions/26.3/builds" || r.Header.Get("User-Agent") == "" {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write([]byte(`[
			{"id": 241, "channel": "BETA", "commits": [{"sha": "beta"}], "downloads": {"server:default": {"url": "https://x/241.jar", "checksums": {"sha256": "b"}}}},
			{"id": 240, "channel": "STABLE", "commits": [{"sha": "abc"}], "downloads": {"server:default": {"url": "https://x/240.jar", "checksums": {"sha256": "s"}}}}
		]`))
	}))
	defer api.Close()

	got, err := FillBuilds{Client: api.Client(), BaseURL: api.URL, Project: "paper", Repository: "PaperMC/Paper"}.Latest(context.Background(), "26.3")
	if err != nil {
		t.Fatalf("Latest: %v", err)
	}
	want := ServerJar{Build: 240, URL: "https://x/240.jar", SHA256: "s", Source: "https://github.com/PaperMC/Paper/commit/abc"}
	if got != want {
		t.Errorf("Latest() = %+v, want %+v", got, want)
	}
}

func TestFillBuildsNamesTheNewestSupportedReleaseOfTheMajor(t *testing.T) {
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v3/projects/velocity/versions" {
			http.NotFound(w, r)
			return
		}
		version := func(id, support string) string {
			return `{"version": {"id": "` + id + `", "support": {"status": "` + support + `"}}}`
		}
		_, _ = w.Write([]byte(`{"versions": [` + strings.Join([]string{
			version("5.0.0", "SUPPORTED"), version("4.10.1-SNAPSHOT", "SUPPORTED"), version("4.9.0", "SUPPORTED"),
			version("4.10.0", "SUPPORTED"), version("4.11.0", "UNSUPPORTED"), version("3.5.1", "SUPPORTED"),
		}, ",") + `]}`))
	}))
	defer api.Close()
	velocity := FillBuilds{Client: api.Client(), BaseURL: api.URL, Project: "velocity"}

	if got, err := velocity.NewestVersion(context.Background(), "4.4.1"); err != nil || got != "4.10.0" {
		t.Errorf("NewestVersion() = %q, %v; want 4.10.0", got, err)
	}
	if _, err := velocity.NewestVersion(context.Background(), "2.0.0"); err == nil || !strings.Contains(err.Error(), "no supported release") {
		t.Errorf("a major without a supported release: error = %v", err)
	}
}

func TestBibliothekBuildsTakesTheNewestDefaultBuild(t *testing.T) {
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(`{"builds": [
			{"build": 129, "channel": "experimental", "changes": [{"commit": "exp"}], "downloads": {"paperclip": {"sha256": "e"}}},
			{"build": 128, "channel": "default", "changes": [{"commit": "c75e"}], "downloads": {"paperclip": {"sha256": "d288"}}},
			{"build": 127, "channel": "default", "changes": [{"commit": "b4af"}], "downloads": {"paperclip": {"sha256": "6436"}}}
		]}`))
	}))
	defer api.Close()

	got, err := pandaSpigot(api).Latest(context.Background(), "1.8.8")
	if err != nil {
		t.Fatalf("Latest: %v", err)
	}
	want := ServerJar{
		Build:  128,
		URL:    api.URL + "/v2/projects/pandaspigot/versions/1.8.8/builds/128/downloads/paperclip",
		SHA256: "d288",
		Source: "https://github.com/hpfxd/PandaSpigot/commit/c75e",
	}
	if got != want {
		t.Errorf("Latest() = %+v, want %+v", got, want)
	}
}

func pandaSpigot(api *httptest.Server) BibliothekBuilds {
	return BibliothekBuilds{Client: api.Client(), BaseURL: api.URL, Project: "pandaspigot", Download: "paperclip", Repository: "hpfxd/PandaSpigot"}
}

func TestBuildSourcesReportMissingBuilds(t *testing.T) {
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/v3/") {
			_, _ = w.Write([]byte(`[]`))
			return
		}
		http.Error(w, "gone", http.StatusInternalServerError)
	}))
	defer api.Close()

	if _, err := (FillBuilds{Client: api.Client(), BaseURL: api.URL, Project: "folia"}).Latest(context.Background(), "26.3"); err == nil || !strings.Contains(err.Error(), "no STABLE build") {
		t.Errorf("Fill error = %v, want no STABLE build", err)
	}
	if _, err := pandaSpigot(api).Latest(context.Background(), "1.8.8"); err == nil || !strings.Contains(err.Error(), "HTTP 500") {
		t.Errorf("bibliothek error = %v, want HTTP 500", err)
	}
}

const pinnedInstaller = `profiles:
  - id: fabric-26.3
    platform: fabric
    version: "26.3"
    server:
      loader: 0.20.1
      url: https://maven.fabricmc.net/net/fabricmc/fabric-installer/1.1.2/fabric-installer-1.1.2.jar
      sha256: ` + "1111111111111111111111111111111111111111111111111111111111111111" + `
      source: https://github.com/FabricMC/fabric-loader/tree/0.20.1
`

func TestUpdateServersMovesInstallersByLoaderAndByInstaller(t *testing.T) {
	newHash := strings.Repeat("4", 64)
	sameInstaller := "https://maven.fabricmc.net/net/fabricmc/fabric-installer/1.1.2/fabric-installer-1.1.2.jar"
	newInstaller := "https://maven.fabricmc.net/net/fabricmc/fabric-installer/1.2.0/fabric-installer-1.2.0.jar"
	tests := []struct {
		name     string
		latest   ServerJar
		wantBump *Bump
		wantLine string
	}{
		{"unchanged", ServerJar{Loader: "0.20.1", URL: sameInstaller, SHA256: newHash}, nil, "      loader: 0.20.1"},
		{"a new loader", ServerJar{Loader: "0.20.2", URL: sameInstaller, SHA256: newHash, Source: "https://github.com/FabricMC/fabric-loader/tree/0.20.2"}, &Bump{ID: "fabric-26.3", From: "0.20.1", To: "0.20.2"}, "      loader: 0.20.2"},
		{"a new installer for the same loader", ServerJar{Loader: "0.20.1", URL: newInstaller, SHA256: newHash}, &Bump{ID: "fabric-26.3", From: "0.20.1", To: "0.20.1"}, "      url: " + newInstaller},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			out, bumps, err := UpdateServers(context.Background(), []byte(pinnedInstaller), map[string]ServerSource{"fabric": fakeBuilds{"26.3": tt.latest}})
			if err != nil {
				t.Fatalf("UpdateServers: %v", err)
			}
			if (tt.wantBump == nil) != (len(bumps) == 0) || (tt.wantBump != nil && bumps[0] != *tt.wantBump) {
				t.Errorf("bumps = %v, want %v", bumps, tt.wantBump)
			}
			if !strings.Contains(string(out), tt.wantLine+"\n") {
				t.Errorf("output lacks %q:\n%s", tt.wantLine, out)
			}
		})
	}
}

func TestFabricBuildsTakesTheNewestStableLoaderAndInstaller(t *testing.T) {
	installer := fabricInstallerURL + "1.1.2/fabric-installer-1.1.2.jar"
	hash := strings.Repeat("5", 64)
	tests := []struct {
		name      string
		installer string
		want      ServerJar
		wantErr   string
	}{
		{
			name:      "the stable loader and installer, with the installer's published hash",
			installer: installer,
			want:      ServerJar{Loader: "0.20.1", URL: installer, SHA256: hash, Source: "https://github.com/FabricMC/fabric-loader/tree/0.20.1"},
		},
		{name: "an installer from elsewhere is refused", installer: "https://example.com/fabric-installer.jar", wantErr: "comes from"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				switch r.URL.Path {
				case "/v2/versions/loader/26.3":
					_, _ = w.Write([]byte(`[{"loader":{"version":"0.21.0-beta","stable":false}},{"loader":{"version":"0.20.1","stable":true}}]`))
				case "/v2/versions/installer":
					_, _ = w.Write([]byte(`[{"url":"` + fabricInstallerURL + `2.0.1/fabric-installer-2.0.1.jar","version":"2.0.1","stable":false},` +
						`{"url":"` + tt.installer + `","version":"1.1.2","stable":true}]`))
				case "/net/fabricmc/fabric-installer/1.1.2/fabric-installer-1.1.2.jar.sha256":
					_, _ = w.Write([]byte(hash + "\n"))
				default:
					http.NotFound(w, r)
				}
			}))
			defer api.Close()
			// Every request, Fabric's Maven included, goes to the fake.
			client := &http.Client{Transport: toServer{api}}

			got, err := FabricBuilds{Client: client, BaseURL: api.URL}.Latest(context.Background(), "26.3")
			if tt.wantErr != "" {
				if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
					t.Fatalf("Latest() error = %v, want %q", err, tt.wantErr)
				}
				return
			}
			if err != nil || got != tt.want {
				t.Errorf("Latest() = %+v, %v; want %+v", got, err, tt.want)
			}
		})
	}
}

// toServer sends every request to one test server, whatever its host.
type toServer struct{ server *httptest.Server }

func (s toServer) RoundTrip(r *http.Request) (*http.Response, error) {
	target, err := url.Parse(s.server.URL)
	if err != nil {
		return nil, err
	}
	r = r.Clone(r.Context())
	r.URL.Scheme, r.URL.Host = target.Scheme, target.Host
	return s.server.Client().Transport.RoundTrip(r)
}

func TestNeoForgeBuildsTakesTheLinesNewestStableBuild(t *testing.T) {
	hash := strings.Repeat("6", 64)
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/releases/net/neoforged/neoforge/maven-metadata.xml":
			_, _ = w.Write([]byte(`<metadata><versioning><versions>` +
				`<version>26.3.0.9</version><version>26.3.0.119</version><version>26.3.0.20</version>` +
				`<version>26.3.1.2-beta</version><version>26.4.0.1-beta</version><version>26.30.0.1</version>` +
				`</versions></versioning></metadata>`))
		case "/releases/net/neoforged/neoforge/26.3.0.119/neoforge-26.3.0.119-installer.jar.sha256":
			_, _ = w.Write([]byte(hash))
		default:
			http.NotFound(w, r)
		}
	}))
	defer api.Close()

	got, err := NeoForgeBuilds{Client: api.Client(), BaseURL: api.URL}.Latest(context.Background(), "26.3")
	want := ServerJar{
		Loader: "26.3.0.119",
		URL:    api.URL + "/releases/net/neoforged/neoforge/26.3.0.119/neoforge-26.3.0.119-installer.jar",
		SHA256: hash,
		Source: "https://github.com/neoforged/NeoForge/tree/26.3.0.119",
	}
	if err != nil || got != want {
		t.Errorf("Latest() = %+v, %v; want %+v", got, err, want)
	}
	if _, err := (NeoForgeBuilds{Client: api.Client(), BaseURL: api.URL}).Latest(context.Background(), "26.5"); err == nil {
		t.Error("a line without builds was accepted")
	}
}
