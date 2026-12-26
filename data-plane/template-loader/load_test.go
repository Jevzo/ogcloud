package templateloader

import (
	"archive/tar"
	"context"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/runtimeprofiles"
)

type fakeAssets struct{ response *nodev1.GetPodAssetsResponse }

func (f *fakeAssets) GetPodAssets(context.Context, *nodev1.GetPodAssetsRequest, ...grpc.CallOption) (*nodev1.GetPodAssetsResponse, error) {
	return f.response, nil
}

// storage serves objects by path, like presigned URLs.
func storage(t *testing.T, objects map[string][]byte) *httptest.Server {
	t.Helper()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		content, ok := objects[r.URL.Path]
		if !ok {
			http.NotFound(w, r)
			return
		}
		_, _ = w.Write(content)
	}))
	t.Cleanup(server.Close)
	return server
}

func download(server *httptest.Server, objectPath string, content []byte) *nodev1.Download {
	return &nodev1.Download{Url: server.URL + objectPath, Sha256: sum(content), SizeBytes: uint64(len(content))}
}

func paper(t *testing.T) runtimeprofiles.Profile {
	t.Helper()
	profile, ok := runtimeprofiles.Find("paper-26.3")
	if !ok {
		t.Fatal("paper-26.3 missing from the catalog")
	}
	return profile
}

func quiet() *slog.Logger { return slog.New(slog.NewTextHandler(io.Discard, nil)) }

func TestLoadingExtractsInstallsAndPatches(t *testing.T) {
	template := archive(t, entry{name: "server.properties", typeflag: tar.TypeReg, content: "motd=hi\nonline-mode=true\n"},
		entry{name: "plugins/Essentials.jar", typeflag: tar.TypeReg, content: "group plugin"})
	jar := []byte("ogcloud plugin")
	server := storage(t, map[string][]byte{"/template": template, "/jar": jar})
	root, dir := dataRoot(t)
	loader := &Loader{
		Assets: &fakeAssets{&nodev1.GetPodAssetsResponse{
			Template:  download(server, "/template", template),
			Artifacts: []*nodev1.BundleArtifact{{Path: "plugins/ogcloud.jar", Download: download(server, "/jar", jar)}},
		}},
		HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause,
	}

	if err := loader.Run(context.Background()); err != nil {
		t.Fatalf("Run: %v", err)
	}

	read := func(name string) string {
		content, _ := os.ReadFile(filepath.Join(dir, name))
		return string(content)
	}
	if !strings.Contains(read("server.properties"), "online-mode=false") || read("plugins/Essentials.jar") != "group plugin" ||
		read("plugins/ogcloud.jar") != "ogcloud plugin" || !strings.Contains(read("spigot.yml"), "bungeecord: true") {
		t.Errorf("data directory: %v", read("server.properties"))
	}
	if read(".ogcloud/template.sha256") != sum(template)+"\n" || read(".ogcloud/bundle.txt") != "plugins/ogcloud.jar\n" {
		t.Errorf("state: %q %q", read(".ogcloud/template.sha256"), read(".ogcloud/bundle.txt"))
	}
}

func TestAVolumeHoldingTheTemplateIsKeptAndAnotherTemplateReplacesIt(t *testing.T) {
	first := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "v1"})
	second := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "v2"})
	server := storage(t, map[string][]byte{"/first": first, "/second": second})
	root, dir := dataRoot(t)
	assets := &fakeAssets{&nodev1.GetPodAssetsResponse{Template: download(server, "/first", first)}}
	loader := &Loader{Assets: assets, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}
	level := filepath.Join(dir, "world", "level.dat")

	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}
	// The server played on; the volume is newer than the template it came from.
	if err := os.WriteFile(level, []byte("played"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "stray.txt"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}
	if content, _ := os.ReadFile(level); string(content) != "played" {
		t.Errorf("a restart replaced the volume: %q", content)
	}

	markSaved(t, root)
	assets.response = &nodev1.GetPodAssetsResponse{Template: download(server, "/second", second)}
	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}
	if content, _ := os.ReadFile(level); string(content) != "v2" {
		t.Errorf("a promoted template was not extracted: %q", content)
	}
	if _, err := os.Stat(filepath.Join(dir, "stray.txt")); !errors.Is(err, os.ErrNotExist) {
		t.Error("files from before the new template survived")
	}
}

// markSaved leaves the volume as the agent does after a stop push that came through.
func markSaved(t *testing.T, root *os.Root) {
	t.Helper()
	if err := writeState(root, savedMarker, "v-1"); err != nil {
		t.Fatal(err)
	}
}

// D-0320: whatever template is active meanwhile, play that no push saved stays.
func TestAVolumeWithUnsavedPlayIsNeverWiped(t *testing.T) {
	first := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "v1"})
	admins := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "an admin's upload"})
	server := storage(t, map[string][]byte{"/first": first, "/admins": admins})
	for name, tt := range map[string]struct{ initial *nodev1.Download }{
		"started from a template":  {download(server, "/first", first)},
		"started without template": {nil},
	} {
		t.Run(name, func(t *testing.T) {
			root, dir := dataRoot(t)
			assets := &fakeAssets{&nodev1.GetPodAssetsResponse{Template: tt.initial}}
			loader := &Loader{Assets: assets, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}
			level := filepath.Join(dir, "world", "level.dat")
			if err := loader.Run(context.Background()); err != nil {
				t.Fatal(err)
			}
			if err := writeFile(root, "world/level.dat", strings.NewReader("day 40")); err != nil {
				t.Fatal(err)
			}

			assets.response = &nodev1.GetPodAssetsResponse{Template: download(server, "/admins", admins)}
			for range 2 {
				if err := loader.Run(context.Background()); err != nil {
					t.Fatal(err)
				}
				if content, _ := os.ReadFile(level); string(content) != "day 40" { //nolint:gosec // G304: the test's own directory.
					t.Fatalf("the unsaved world became %q", content)
				}
			}

			markSaved(t, root)
			if err := loader.Run(context.Background()); err != nil {
				t.Fatal(err)
			}
			if content, _ := os.ReadFile(level); string(content) != "an admin's upload" { //nolint:gosec // G304: as above.
				t.Errorf("after a save the active template must come in, got %q", content)
			}
			if saved(dir) {
				t.Error("the volume still counts as saved although its server starts now")
			}
		})
	}
}

// A pod can go away while the loader works; what it leaves is neither a world nor the template it was unpacking.
func TestAHalfReplacedVolumeIsFilledAgain(t *testing.T) {
	first := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "v1"})
	second := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "v2"})
	server := storage(t, map[string][]byte{"/first": first})
	root, dir := dataRoot(t)
	assets := &fakeAssets{&nodev1.GetPodAssetsResponse{Template: download(server, "/first", first)}}
	loader := &Loader{Assets: assets, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}
	if err := loader.load(context.Background()); err != nil {
		t.Fatal(err)
	}
	markSaved(t, root)

	assets.response = &nodev1.GetPodAssetsResponse{Template: download(server, "/second", second)}
	if err := loader.load(context.Background()); err == nil {
		t.Fatal("a template that storage does not have was loaded")
	}
	assets.response = &nodev1.GetPodAssetsResponse{Template: download(server, "/first", first)}
	if err := loader.load(context.Background()); err != nil {
		t.Fatal(err)
	}

	if content, _ := os.ReadFile(filepath.Join(dir, "world", "level.dat")); string(content) != "v1" {
		t.Errorf("level.dat = %q", content)
	}
}

// What a push stores is what the next volume starts from.
func TestAPushedServerLoadsIntoAnEmptyVolumeAsItWas(t *testing.T) {
	agent, _, received, _ := startAgent(t, true, true)
	region := strings.Repeat("0123456789abcdef", 1<<16)
	for name, content := range map[string]string{"world/region/r.0.0.mca": region, "world/empty.dat": ""} {
		if err := writeFile(agent.Data, name, strings.NewReader(content)); err != nil {
			t.Fatal(err)
		}
	}
	if err := agent.Data.MkdirAll("world/datapacks", 0o755); err != nil {
		t.Fatal(err)
	}
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	server := storage(t, map[string][]byte{"/pushed": received.last()})
	root, dir := dataRoot(t)
	loader := &Loader{Assets: &fakeAssets{&nodev1.GetPodAssetsResponse{Template: download(server, "/pushed", received.last())}},
		HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 30, Logger: quiet(), Pause: noPause}

	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}

	for name, want := range map[string]string{"world/region/r.0.0.mca": region, "world/empty.dat": "", "world/level.dat": "level", "plugins/Essentials.jar": "group"} {
		if got, err := root.ReadFile(name); err != nil || string(got) != want {
			t.Errorf("%s: %d bytes, %v; want %d bytes", name, len(got), err, len(want))
		}
	}
	if info, err := os.Stat(filepath.Join(dir, "world", "datapacks")); err != nil || !info.IsDir() {
		t.Errorf("the empty directory did not come back: %v", err)
	}
}

func TestATamperedTemplateLeavesNothingBehind(t *testing.T) {
	template := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "v1"})
	server := storage(t, map[string][]byte{"/t": template})
	root, dir := dataRoot(t)
	tampered := download(server, "/t", template)
	tampered.Sha256 = sum([]byte("something else"))
	loader := &Loader{Assets: &fakeAssets{&nodev1.GetPodAssetsResponse{Template: tampered}}, HTTP: server.Client(), Data: root,
		Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}
	// One attempt; Run would retry until its context ends.
	err := loader.load(context.Background())

	if err == nil || !strings.Contains(err.Error(), "checksum") {
		t.Errorf("load = %v", err)
	}
	if entries, _ := os.ReadDir(dir); len(entries) != 0 {
		t.Errorf("left %d entries in the data directory", len(entries))
	}
}

func TestBundlePathsMustStayInsideAndOutOfTheLoadersOwnDirectory(t *testing.T) {
	jar := []byte("jar")
	server := storage(t, map[string][]byte{"/jar": jar})
	for bundlePath, want := range map[string]error{
		"../escape.jar":        ErrUnsafe,
		".ogcloud/saved":       ErrUnsafe,
		".ogcloud":             ErrUnsafe,
		".ogcloud-notes/a.txt": nil,
	} {
		root, _ := dataRoot(t)
		artifact := &nodev1.BundleArtifact{Path: bundlePath, Download: download(server, "/jar", jar)}
		loader := &Loader{Assets: &fakeAssets{&nodev1.GetPodAssetsResponse{Artifacts: []*nodev1.BundleArtifact{artifact}}},
			HTTP: server.Client(), Data: root, Profile: paper(t), Logger: quiet(), Pause: noPause}

		if err := loader.Run(context.Background()); !errors.Is(err, want) {
			t.Errorf("%s: Run = %v, want %v", bundlePath, err, want)
		}
	}
}

type refusingAssets struct{ calls int }

func (r *refusingAssets) GetPodAssets(context.Context, *nodev1.GetPodAssetsRequest, ...grpc.CallOption) (*nodev1.GetPodAssetsResponse, error) {
	r.calls++
	return nil, status.Error(codes.PermissionDenied, "not a game pod")
}

func TestPermanentFailuresAreNotRetried(t *testing.T) {
	template := archive(t, entry{name: "level.dat", typeflag: tar.TypeReg, content: "v1"})
	server := storage(t, map[string][]byte{"/t": template})
	tampered := download(server, "/t", template)
	tampered.Sha256 = sum([]byte("other"))
	refusing := &refusingAssets{}
	// A stored template that nothing can unpack stays that way: the hash proves it arrived as it was uploaded.
	notGzip, notTar, cut := []byte("no archive at all"), gzipped(t, []byte("no tar")), template[:len(template)/2]
	broken := storage(t, map[string][]byte{"/not-gzip": notGzip, "/not-tar": notTar, "/cut": cut})
	unpackable := func(objectPath string, content []byte) AssetSource {
		return &fakeAssets{&nodev1.GetPodAssetsResponse{Template: download(broken, objectPath, content)}}
	}
	for name, assets := range map[string]AssetSource{
		"refused token":     refusing,
		"tampered template": &fakeAssets{&nodev1.GetPodAssetsResponse{Template: tampered}},
		"not gzipped":       unpackable("/not-gzip", notGzip),
		"no tar inside":     unpackable("/not-tar", notTar),
		"uploaded cut off":  unpackable("/cut", cut),
	} {
		t.Run(name, func(t *testing.T) {
			root, _ := dataRoot(t)
			loader := &Loader{Assets: assets, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}
			ctx, cancel := context.WithTimeout(context.Background(), patience)
			defer cancel()

			err := loader.Run(ctx)

			if !permanent(err) || ctx.Err() != nil {
				t.Errorf("Run = %v after the deadline %v; a permanent failure must end at once", err, ctx.Err())
			}
		})
	}
	if refusing.calls != 1 {
		t.Errorf("a refused token was asked again %d times", refusing.calls-1)
	}
}

// flakyAssets is away for a while, as a gateway that restarts or a read model that is missing (D-0122).
type flakyAssets struct {
	fakeAssets
	away int
}

func (f *flakyAssets) GetPodAssets(ctx context.Context, in *nodev1.GetPodAssetsRequest, opts ...grpc.CallOption) (*nodev1.GetPodAssetsResponse, error) {
	if f.away > 0 {
		f.away--
		return nil, status.Error(codes.Unavailable, "template of smp: not there yet")
	}
	return f.fakeAssets.GetPodAssets(ctx, in, opts...)
}

// brokenOnce cuts the first download off in the middle.
type brokenOnce struct {
	http.RoundTripper
	cut bool
}

func (b *brokenOnce) RoundTrip(request *http.Request) (*http.Response, error) {
	response, err := b.RoundTripper.RoundTrip(request)
	if err == nil && !b.cut {
		b.cut = true
		response.Body = io.NopCloser(io.MultiReader(io.LimitReader(response.Body, 20), failingReader{}))
	}
	return response, err
}

type failingReader struct{}

func (failingReader) Read([]byte) (int, error) { return 0, io.ErrUnexpectedEOF }

func TestOutagesAreWaitedOut(t *testing.T) {
	template := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "v1"})
	server := storage(t, map[string][]byte{"/t": template})
	root, dir := dataRoot(t)
	assets := &flakyAssets{fakeAssets{&nodev1.GetPodAssetsResponse{Template: download(server, "/t", template)}}, 2}
	var pauses []time.Duration
	loader := &Loader{
		Assets: assets, HTTP: &http.Client{Transport: &brokenOnce{RoundTripper: http.DefaultTransport}}, Data: root,
		Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(),
		Pause: func(_ context.Context, d time.Duration) error {
			pauses = append(pauses, d)
			return nil
		},
	}

	if err := loader.Run(context.Background()); err != nil {
		t.Fatalf("Run: %v", err)
	}

	if content, _ := os.ReadFile(filepath.Join(dir, "world", "level.dat")); string(content) != "v1" {
		t.Errorf("level.dat = %q", content)
	}
	if want := []time.Duration{time.Second, 2 * time.Second, 4 * time.Second}; !slices.Equal(pauses, want) {
		t.Errorf("paused %v, want %v", pauses, want)
	}
}

// Whoever reads the logs could otherwise use the address until it expires.
func TestAFailedTransferDoesNotNameItsPresignedAddress(t *testing.T) {
	server := httptest.NewServer(http.NotFoundHandler())
	server.Close()
	root, _ := dataRoot(t)
	address := server.URL + "/templates/lobby/t.tar.gz?X-Amz-Signature=secret"
	archive, err := os.CreateTemp(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = archive.Close() }()

	for transfer, err := range map[string]error{
		"download": install(context.Background(), http.DefaultClient, root, "x", &nodev1.Download{Url: address}),
		"upload":   (&Agent{HTTP: http.DefaultClient}).put(context.Background(), address, archive, 0),
	} {
		if err == nil || strings.Contains(err.Error(), "secret") {
			t.Errorf("%s: %v, want an error without the signature", transfer, err)
		}
	}
}

func TestLoadingEndsWithItsTime(t *testing.T) {
	root, _ := dataRoot(t)
	loader := &Loader{Assets: &flakyAssets{away: 100}, Data: root, Profile: paper(t), Logger: quiet(),
		Pause: func(context.Context, time.Duration) error { return context.DeadlineExceeded }}

	err := loader.Run(context.Background())

	if !errors.Is(err, context.DeadlineExceeded) || !strings.Contains(err.Error(), "not there yet") {
		t.Errorf("Run = %v; it must say what it waited for", err)
	}
}

// Without its overlays a backend would run without online-mode=false and the forwarding check.
func TestATemplateThatCannotBePatchedFailsTheStartUntilAnotherOneComes(t *testing.T) {
	unreadable := archive(t, entry{name: "spigot.yml", typeflag: tar.TypeReg, content: "settings: [not, a, mapping]\n"})
	repaired := archive(t, entry{name: "spigot.yml", typeflag: tar.TypeReg, content: "settings:\n  bungeecord: false\n"})
	server := storage(t, map[string][]byte{"/t": unreadable, "/repaired": repaired})
	root, _ := dataRoot(t)
	assets := &fakeAssets{&nodev1.GetPodAssetsResponse{Template: download(server, "/t", unreadable)}}
	loader := &Loader{Assets: assets, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}

	for range 2 {
		if err := loader.Run(context.Background()); !errors.Is(err, ErrPermanent) {
			t.Errorf("Run = %v", err)
		}
	}

	assets.response = &nodev1.GetPodAssetsResponse{Template: download(server, "/repaired", repaired)}
	if err := loader.Run(context.Background()); err != nil {
		t.Errorf("no server ever ran, yet the repaired template did not come in: %v", err)
	}
}

// No template may replace unsaved play (D-0320), so one broken file must not keep it from ever starting again.
func TestASettingsFileAServerLeftBrokenIsSetAside(t *testing.T) {
	root, _ := dataRoot(t)
	loader := &Loader{Assets: &fakeAssets{&nodev1.GetPodAssetsResponse{}}, Data: root, Profile: paper(t), Logger: quiet(), Pause: noPause}
	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}
	const broken = "settings:\n\tcut off"
	if err := writeFile(root, "spigot.yml", strings.NewReader(broken)); err != nil {
		t.Fatal(err)
	}

	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}

	if patched, err := root.ReadFile("spigot.yml"); err != nil || !strings.Contains(string(patched), "bungeecord: true") {
		t.Errorf("spigot.yml = %q, %v", patched, err)
	}
	if kept, err := root.ReadFile("spigot.yml.broken"); err != nil || string(kept) != broken {
		t.Errorf("the broken file was not kept: %q, %v", kept, err)
	}
}

func TestAPinnedBuildIsFetchedByItsHashAlone(t *testing.T) {
	jar := []byte("geyser")
	server := storage(t, map[string][]byte{"/geyser.jar": jar})
	tests := map[string]struct {
		sha256, installed string
		wantErr           error
	}{
		"the named build": {sum(jar), "geyser", nil},
		"another build":   {sum([]byte("other")), "", ErrPermanent},
	}
	for name, tt := range tests {
		t.Run(name, func(t *testing.T) {
			root, dir := dataRoot(t)

			err := Fetch(context.Background(), server.Client(), root, "server.jar", server.URL+"/geyser.jar", tt.sha256, quiet())

			if !errors.Is(err, tt.wantErr) {
				t.Fatalf("Fetch() error = %v, want %v", err, tt.wantErr)
			}
			installed, _ := os.ReadFile(filepath.Join(dir, "server.jar")) //nolint:gosec // G304: the test's own directory.
			if string(installed) != tt.installed {
				t.Errorf("installed %q, want %q", installed, tt.installed)
			}
		})
	}
}

func TestBundleFilesTheCatalogDroppedAreRemoved(t *testing.T) {
	jar := []byte("via")
	server := storage(t, map[string][]byte{"/jar": jar})
	root, dir := dataRoot(t)
	assets := &fakeAssets{&nodev1.GetPodAssetsResponse{Artifacts: []*nodev1.BundleArtifact{
		{Path: "plugins/ViaVersion.jar", Download: download(server, "/jar", jar)},
		{Path: "plugins/Old Plugin.jar", Download: download(server, "/jar", jar)},
	}}}
	loader := &Loader{Assets: assets, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}
	if err := loader.load(context.Background()); err != nil {
		t.Fatal(err)
	}
	if skip, err := newExcluder(root); err != nil || !skip.excludes("plugins/Old Plugin.jar", false) {
		t.Errorf("a push would carry a bundle file (%v)", err)
	}

	assets.response.Artifacts = assets.response.Artifacts[:1]
	if err := loader.load(context.Background()); err != nil {
		t.Fatal(err)
	}

	if _, err := os.Stat(filepath.Join(dir, "plugins", "Old Plugin.jar")); !errors.Is(err, os.ErrNotExist) {
		t.Error("a file the bundle dropped stayed and would be pushed into the template")
	}
	if _, err := os.Stat(filepath.Join(dir, "plugins", "ViaVersion.jar")); err != nil {
		t.Error("a current bundle file was removed")
	}
}

// A plugin that left OgCloud's bundle may come back as one the owner chose.
func TestAFileTheNewTemplateBringsIsNotTakenForAnOldBundleFile(t *testing.T) {
	jar := []byte("via")
	template := archive(t, entry{name: "plugins/ViaVersion.jar", typeflag: tar.TypeReg, content: "the owner's"})
	server := storage(t, map[string][]byte{"/jar": jar, "/t": template})
	root, dir := dataRoot(t)
	assets := &fakeAssets{&nodev1.GetPodAssetsResponse{Artifacts: []*nodev1.BundleArtifact{
		{Path: "plugins/ViaVersion.jar", Download: download(server, "/jar", jar)},
	}}}
	loader := &Loader{Assets: assets, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}
	if err := loader.load(context.Background()); err != nil {
		t.Fatal(err)
	}
	markSaved(t, root)

	assets.response = &nodev1.GetPodAssetsResponse{Template: download(server, "/t", template)}
	if err := loader.load(context.Background()); err != nil {
		t.Fatal(err)
	}

	if content, _ := os.ReadFile(filepath.Join(dir, "plugins", "ViaVersion.jar")); string(content) != "the owner's" {
		t.Errorf("the template's plugin became %q", content)
	}
}

func TestLinksOnAVolumeCannotRedirectWrites(t *testing.T) {
	jar := []byte("ogcloud")
	server := storage(t, map[string][]byte{"/jar": jar})
	root, dir := dataRoot(t)
	outside := t.TempDir()
	if err := os.Symlink(outside, filepath.Join(dir, "plugins")); err != nil {
		t.Fatal(err)
	}
	loader := &Loader{Assets: &fakeAssets{&nodev1.GetPodAssetsResponse{Artifacts: []*nodev1.BundleArtifact{
		{Path: "plugins/ogcloud.jar", Download: download(server, "/jar", jar)},
	}}}, HTTP: server.Client(), Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause}

	if err := loader.load(context.Background()); err == nil {
		t.Error("a link out of the volume was followed")
	}
	if entries, _ := os.ReadDir(outside); len(entries) != 0 {
		t.Errorf("wrote %d files outside the data directory", len(entries))
	}
}
