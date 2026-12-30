package profiles

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

const pinnedBedrock = `bedrock:
  # Geyser has an image of its own.
  - id: geyser
    version: "2.12.2"
    build: 1351
    url: https://download.geysermc.org/v2/projects/geyser/versions/2.12.2/builds/1351/downloads/standalone
    sha256: ` + "1111111111111111111111111111111111111111111111111111111111111111" + `
    source: https://github.com/GeyserMC/Geyser/commit/old
`

type fakeBedrock struct {
	fakeBuilds
	newest string
}

func (f fakeBedrock) LatestVersion(_ context.Context, line string) (string, error) {
	if f.newest == "" {
		return "", errors.New("no versions")
	}
	if line != "" {
		return line + ".2", nil
	}
	return f.newest, nil
}

func TestUpdateBedrock(t *testing.T) {
	newHash := strings.Repeat("3", 64)
	newURL := "https://download.geysermc.org/v2/projects/geyser/versions/2.13.0/builds/7/downloads/standalone"
	tests := []struct {
		name     string
		source   BedrockSource
		wantBump *Bump
		wantLine string
		wantErr  string
	}{
		{name: "the newest build already", source: fakeBedrock{fakeBuilds{"2.12.2": {Build: 1351}}, "2.12.2"}, wantLine: "    build: 1351"},
		{
			name:     "a newer build of the same version",
			source:   fakeBedrock{fakeBuilds{"2.12.2": {Build: 1352, URL: "u", SHA256: newHash, Source: "s"}}, "2.12.2"},
			wantBump: &Bump{ID: "geyser", From: "2.12.2 build 1351", To: "2.12.2 build 1352"},
			wantLine: "    build: 1352",
		},
		{
			name:     "a newer version, whose builds may count from one again",
			source:   fakeBedrock{fakeBuilds{"2.13.0": {Build: 7, URL: newURL, SHA256: newHash, Source: "s"}}, "2.13.0"},
			wantBump: &Bump{ID: "geyser", From: "2.12.2 build 1351", To: "2.13.0 build 7"},
			wantLine: "    url: " + newURL,
		},
		{name: "a newer version whose builds are all too young", source: fakeBedrock{fakeBuilds{"2.13.0": {}}, "2.13.0"}, wantLine: "    build: 1351"},
		{name: "no version", source: fakeBedrock{fakeBuilds{}, ""}, wantErr: "newest version"},
		{name: "no build", source: fakeBedrock{fakeBuilds{}, "2.13.0"}, wantErr: "newest build"},
		{name: "no source", wantErr: "no build source"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			sources := map[string]BedrockSource{}
			if tt.source != nil {
				sources["geyser"] = tt.source
			}
			out, bumps, err := UpdateBedrock(context.Background(), []byte(pinnedBedrock), sources)
			if tt.wantErr != "" {
				if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
					t.Fatalf("UpdateBedrock() error = %v, want %q", err, tt.wantErr)
				}
				return
			}
			if err != nil {
				t.Fatalf("UpdateBedrock: %v", err)
			}
			if (tt.wantBump == nil) != (len(bumps) == 0) || (tt.wantBump != nil && bumps[0] != *tt.wantBump) {
				t.Errorf("bumps = %v, want %v", bumps, tt.wantBump)
			}
			for _, line := range []string{tt.wantLine, "  # Geyser has an image of its own."} {
				if !strings.Contains(string(out), line+"\n") {
					t.Errorf("output lacks line %q:\n%s", line, out)
				}
			}
		})
	}
}

func TestUpdateBedrockStaysOnThePinsLine(t *testing.T) {
	held := strings.Replace(pinnedBedrock, "    version:", "    line: \"2.12\"\n    version:", 1)
	source := fakeBedrock{fakeBuilds{"2.12.2": {Build: 1352, URL: "u", SHA256: strings.Repeat("3", 64), Source: "s"}, "2.13.0": {Build: 7}}, "2.13.0"}

	out, bumps, err := UpdateBedrock(context.Background(), []byte(held), map[string]BedrockSource{"geyser": source})

	want := Bump{ID: "geyser", From: "2.12.2 build 1351", To: "2.12.2 build 1352"}
	if err != nil || len(bumps) != 1 || bumps[0] != want {
		t.Fatalf("UpdateBedrock() = %v, %v, want %v", bumps, err, want)
	}
	if !strings.Contains(string(out), "    line: \"2.12\"\n") {
		t.Errorf("the line is gone:\n%s", out)
	}
}

func TestBibliothekLatestVersionComparesNumbersAndSkipsPreReleases(t *testing.T) {
	versions := `["2.9.6", "2.12.2", "2.12.0", "2.13.0-SNAPSHOT", "2.1.9"]`
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v2/projects/geyser" {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write([]byte(`{"versions": ` + versions + `}`))
	}))
	defer api.Close()
	geyser := BibliothekBuilds{Lookup: lookupUntil(t, api, "2026-12-18"), Project: "geyser"}

	for line, want := range map[string]string{"": "2.12.2", "2.9": "2.9.6", "2.1": "2.1.9"} {
		if got, err := geyser.LatestVersion(context.Background(), line); err != nil || got != want {
			t.Errorf("LatestVersion(%q) = %q, %v, want %s", line, got, err, want)
		}
	}
	versions = `["2.13.0-SNAPSHOT"]`
	if _, err := geyser.LatestVersion(context.Background(), ""); err == nil || !strings.Contains(err.Error(), "no stable version") {
		t.Errorf("LatestVersion() error = %v, want no stable version", err)
	}
}

func TestValidateRejectsInvalidBedrockPins(t *testing.T) {
	tests := []struct {
		name    string
		change  func(*Catalog)
		wantErr string
	}{
		{"no pins", func(c *Catalog) { c.Bedrock = nil }, "must pin geyser and floodgate"},
		{"one pin twice", func(c *Catalog) { c.Bedrock[1] = c.Bedrock[0] }, "must pin geyser and floodgate"},
		{"no build", func(c *Catalog) { c.Bedrock[0].Build = 0 }, "positive build"},
		{"another line than its version's", func(c *Catalog) { c.Bedrock[0].Line = "2.1" }, "is not of the line 2.1"},
		{"jar from elsewhere", func(c *Catalog) { c.Bedrock[0].URL = "https://example.com/geyser.jar" }, "url must start with"},
		{"bad hash", func(c *Catalog) { c.Bedrock[1].SHA256 = "abc" }, "sha256 must be"},
		{"source from elsewhere", func(c *Catalog) { c.Bedrock[1].Source = "https://example.com" }, "source must start with"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			catalog := parseFixture(t)
			tt.change(&catalog)
			if err := catalog.Validate(); err == nil || !strings.Contains(err.Error(), tt.wantErr) {
				t.Errorf("Validate() = %v, want error containing %q", err, tt.wantErr)
			}
		})
	}
}
