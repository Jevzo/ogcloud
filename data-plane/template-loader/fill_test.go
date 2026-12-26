package templateloader

import (
	"archive/tar"
	"context"
	"errors"
	"fmt"
	"io/fs"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

// startLoader returns a loader with an empty volume of its own, and that volume's directory.
func startLoader(t *testing.T, assets AssetSource) (*Loader, string) {
	t.Helper()
	root, dir := dataRoot(t)
	return &Loader{
		Assets: assets, HTTP: http.DefaultClient, Data: root, Profile: paper(t), MaxExtractBytes: 1 << 20, Logger: quiet(), Pause: noPause,
	}, dir
}

func load(t *testing.T, loader *Loader) {
	t.Helper()
	if err := loader.load(context.Background()); err != nil {
		t.Fatalf("load: %v", err)
	}
}

func assertFiles(t *testing.T, root *os.Root, want map[string]string) {
	t.Helper()
	for name, content := range want {
		if got, err := root.ReadFile(name); err != nil || string(got) != content {
			t.Errorf("%s: %d bytes, %v; want %d bytes", name, len(got), err, len(content))
		}
	}
}

// What a save stores is what the next volume starts from.
func TestASavedServerLoadsIntoAnEmptyVolumeAsItWas(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, true)
	world := map[string]string{"world/region/r.0.0.mca": region(2) + "end", "world/empty.dat": "", "world/level.dat": "level", "plugins/Essentials.jar": "group"}
	for name, content := range world {
		write(t, agent.Data, name, content)
	}
	if err := agent.Data.MkdirAll("world/datapacks/none", 0o755); err != nil {
		t.Fatal(err)
	}
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	gateway.activate(gateway.lastSave(t))
	loader, dir := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.

	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}

	assertFiles(t, loader.Data, world)
	if info, err := os.Stat(filepath.Join(dir, "world", "datapacks", "none")); err != nil || !info.IsDir() {
		t.Errorf("the empty directory did not come back: %v", err)
	}
	if properties, _ := loader.Data.ReadFile("server.properties"); !strings.Contains(string(properties), "online-mode=false") {
		t.Errorf("the overlays are missing: %q", properties)
	}
	// A restart finds it in place.
	gateway.store.downloaded("/")
	if err := loader.Run(context.Background()); err != nil {
		t.Fatal(err)
	}
	if fetched := gateway.store.downloaded("/"); len(fetched) != 0 {
		t.Errorf("a restart fetched %v", fetched)
	}
}

func TestAnotherVersionFetchesOnlyWhatDiffers(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, true)
	first := region(3)
	write(t, agent.Data, "world/r.0.0.mca", first)
	write(t, agent.Data, "world/old.dat", "old")
	push(t, agent)
	second := first[:templateobjects.PartBytes] + strings.Repeat("x", 4096) + first[templateobjects.PartBytes+4096:] + "more"
	write(t, agent.Data, "world/r.0.0.mca", second)
	write(t, agent.Data, "world/r.1.0.mca", "new")
	if err := agent.Data.Remove("world/old.dat"); err != nil {
		t.Fatal(err)
	}
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	loader, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.
	loader.Data = agent.Data

	gateway.activate("s-1")
	load(t, loader)

	// The changed piece and the small files that lie in one part with one that came or went.
	if fetched := gateway.store.downloaded(partsPath); len(fetched) == 0 || len(fetched) > 3 {
		t.Errorf("a rollback fetched %d parts", len(fetched))
	}
	assertFiles(t, loader.Data, map[string]string{"world/r.0.0.mca": first, "world/old.dat": "old", "world/level.dat": "level"})
	for _, gone := range []string{"world/r.1.0.mca", "secret.txt", "world/outside", "cache/mojang.jar", "plugins/ogcloud.jar"} {
		if _, err := os.Lstat(filepath.Join(dir, gone)); !errors.Is(err, fs.ErrNotExist) {
			t.Errorf("%s is not part of the version and still there: %v", gone, err)
		}
	}
	// Nothing says that a server ran on it since, and nothing is left of the version before.
	if marker, _ := loader.Data.ReadFile(templateMarker); strings.TrimSpace(string(marker)) != gateway.assets.GetTemplate().GetSha256() {
		t.Errorf("marker = %q", marker)
	}
}

// Files are changed in place, which must not reach past them.
func TestFilesThatCannotBeChangedInPlaceAreReplaced(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, true)
	write(t, agent.Data, "world/a.dat", "saved a")
	write(t, agent.Data, "world/b.dat", "saved b")
	write(t, agent.Data, "world/locked.dat", "saved c")
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	gateway.activate(gateway.lastSave(t))
	inside := func(name string) string { return filepath.Join(dir, "world", name) }
	if err := errors.Join(
		os.Remove(inside("b.dat")), os.WriteFile(inside("a.dat"), []byte("played!"), 0o600), os.Link(inside("a.dat"), inside("b.dat")),
		os.WriteFile(inside("locked.dat"), []byte("played!"), 0o600), os.Chmod(inside("locked.dat"), 0o400),
		os.Remove(filepath.Join(dir, templateMarker)),
	); err != nil {
		t.Fatal(err)
	}
	loader, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.
	loader.Data = agent.Data

	load(t, loader)

	assertFiles(t, loader.Data, map[string]string{"world/a.dat": "saved a", "world/b.dat": "saved b", "world/locked.dat": "saved c"})
}

// D-0320, for versions in parts.
func TestAVolumeWithUnsavedPlayStaysWhateverVersionIsActive(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, true)
	push(t, agent)
	write(t, agent.Data, "world/level.dat", "day 40")
	push(t, agent)
	write(t, agent.Data, "world/level.dat", "day 41")
	loader, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.
	loader.Data = agent.Data

	gateway.activate("s-1")
	load(t, loader)

	assertFiles(t, loader.Data, map[string]string{"world/level.dat": "day 41"})
}

// A plugin may hide or close whatever it likes, and a rollback must still take all of it away.
func TestAnotherVersionLeavesNothingAPluginHid(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, true)
	write(t, agent.Data, "world/shut/a.dat", "a")
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	gateway.activate(gateway.lastSave(t))
	for _, name := range []string{"plugins/evil.jar", "world/evil.dat", "hidden/deep/evil.dat"} {
		write(t, agent.Data, name, "evil")
	}
	inside := func(name string) string { return filepath.Join(dir, filepath.FromSlash(name)) }
	if err := errors.Join(
		os.Remove(filepath.Join(dir, templateMarker)), os.Rename(inside(".ogcloud"), inside(".x")), os.Symlink(".x", inside(".ogcloud")),
		os.Chmod(inside("hidden/deep"), 0), os.Chmod(inside("world/shut"), 0), os.Chmod(inside("world/level.dat"), 0o200),
	); err != nil {
		t.Fatal(err)
	}
	loader, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.
	loader.Data = agent.Data

	load(t, loader)

	assertFiles(t, loader.Data, map[string]string{"world/shut/a.dat": "a", "world/level.dat": "level"})
	for _, gone := range []string{"plugins/evil.jar", "world/evil.dat", "hidden", ".x"} {
		if _, err := os.Lstat(inside(gone)); !errors.Is(err, fs.ErrNotExist) {
			t.Errorf("%s is still there: %v", gone, err)
		}
	}
	if info, err := os.Lstat(inside(".ogcloud")); err != nil || !info.IsDir() {
		t.Errorf(".ogcloud is no directory: %v", err)
	}
}

func TestALoadThatBrokeOffGoesOnWhereItStopped(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, true)
	// Each makes a part of its own, and together they need a second batch.
	for i := range downloadBatch {
		write(t, agent.Data, fmt.Sprintf("world/r.%02d.mca", i), string(rune('A'+i))+strings.Repeat("x", 1<<20))
	}
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	gateway.activate(gateway.lastSave(t))
	parts := gateway.store.version(t, gateway.lastSave(t)).Parts
	last := partsPath + parts[len(parts)-1].Sum.String()
	content := gateway.store.objects[last]
	gateway.store.remove(last)
	loader, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.
	gateway.addressesAway = 2
	if err := loader.load(context.Background()); err == nil {
		t.Fatal("a part that is not there did not end the load")
	}
	if known := len(readIndex(loader.Data).parts); known < downloadBatch {
		t.Errorf("another try reads all but %d of %d parts again", known, len(parts))
	}
	gateway.store.objects[last] = content
	gateway.store.downloaded(partsPath)

	load(t, loader)

	if fetched := gateway.store.downloaded(partsPath); !slices.Contains(fetched, last) || len(fetched) > len(parts)-downloadBatch {
		t.Errorf("fetched %d parts again", len(fetched))
	}
}

func TestAnInterruptedLoadIsNotTakenForPlay(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, true)
	write(t, agent.Data, "world/r.0.0.mca", region(2))
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	gateway.activate(gateway.lastSave(t))
	missing := gateway.store.version(t, gateway.lastSave(t)).Parts
	name := partsPath + missing[len(missing)-1].Sum.String()
	content := gateway.store.objects[name]
	gateway.store.remove(name)
	loader, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.

	if err := loader.load(context.Background()); err == nil || permanent(err) {
		t.Fatalf("load = %v; a part that storage does not have right now may come back", err)
	}
	if unsaved, err := holdsUnsavedPlay(loader.Data); unsaved || err != nil {
		t.Errorf("a half-done load counts as play: %t, %v", unsaved, err)
	}

	gateway.store.objects[name] = content
	load(t, loader)
	assertFiles(t, loader.Data, map[string]string{"world/r.0.0.mca": region(2), "world/level.dat": "level"})

	// An archive an admin uploads replaces it like any other.
	markSaved(t, loader.Data)
	template := archive(t, entry{name: "world/level.dat", typeflag: tar.TypeReg, content: "uploaded"})
	server := storage(t, map[string][]byte{"/t": template})
	loader.Assets = &fakeAssets{response: &nodev1.GetPodAssetsResponse{Template: download(server, "/t", template)}}
	load(t, loader)
	if _, err := loader.Data.Stat("world/r.0.0.mca"); !errors.Is(err, fs.ErrNotExist) {
		t.Errorf("the version from before is still there: %v", err)
	}
}

func TestDamagedPartsEndTheStartAndBrokenDownloadsDoNot(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, true)
	if err := shutDown(t, agent); err != nil {
		t.Fatal(err)
	}
	gateway.activate(gateway.lastSave(t))
	loader, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.
	loader.HTTP = &http.Client{Transport: &brokenOnce{RoundTripper: http.DefaultTransport}}
	if err := loader.Run(context.Background()); err != nil {
		t.Fatalf("Run: %v", err)
	}
	assertFiles(t, loader.Data, map[string]string{"world/level.dat": "level"})

	name := partsPath + gateway.store.partNames()[0]
	gateway.store.objects[name] = gzipped(t, []byte("something else"))
	fresh, _ := startLoader(t, agent.Saves.(AssetSource)) //nolint:forcetypeassert // the same client serves both.
	if err := fresh.Run(context.Background()); !permanent(err) {
		t.Errorf("Run = %v; no try repairs a part that is stored wrong", err)
	}
}
