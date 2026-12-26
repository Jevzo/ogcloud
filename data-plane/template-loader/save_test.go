package templateloader

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"maps"
	"math/rand/v2"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/savehold"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

// region returns a world file of as many parts, which nothing compresses.
func region(parts int) string {
	source := rand.NewChaCha8([32]byte{byte(parts)})
	content := make([]byte, parts*templateobjects.PartBytes)
	_, _ = source.Read(content)
	return string(content)
}

func push(t *testing.T, agent *Agent) string {
	t.Helper()
	id, err := agent.Push(context.Background())
	if err != nil {
		t.Fatalf("Push: %v", err)
	}
	return id
}

func TestASaveSendsOnlyWhatChanged(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, false)
	world := region(3)
	write(t, agent.Data, "world/region/r.0.0.mca", world)
	push(t, agent)
	if sent := gateway.store.uploaded(partsPath); len(sent) != len(gateway.store.version(t, "s-1").Parts) || len(sent) < 4 {
		t.Errorf("the first save sent %d parts", len(sent))
	}

	// One block of the region changes, as when a chunk is saved.
	changed := world[:templateobjects.PartBytes+4096] + strings.Repeat("x", 4096) + world[templateobjects.PartBytes+8192:]
	write(t, agent.Data, "world/region/r.0.0.mca", changed)
	age(t, agent.Data, "world/region/r.0.0.mca", time.Now().Add(-time.Minute))
	push(t, agent)

	if sent := gateway.store.uploaded(partsPath); len(sent) != 1 {
		t.Errorf("a changed block sent %d parts", len(sent))
	}
	want := maps.Clone(savedFiles)
	want["world/region/r.0.0.mca"] = changed
	if got := gateway.store.contents(t, "s-2"); !maps.Equal(got, want) {
		t.Error("the second save does not hold the server's files")
	}

	if unknown := partsToRead(t, agent); unknown != 0 {
		t.Errorf("the next save reads %d parts of files nobody wrote to", unknown)
	}

	// Programs that unpack or copy files give them whatever time they like.
	info, err := os.Stat(filepath.Join(dir, "world", "level.dat"))
	if err != nil {
		t.Fatal(err)
	}
	write(t, agent.Data, "world/level.dat", "LEVEL")
	age(t, agent.Data, "world/level.dat", info.ModTime())
	push(t, agent)
	if got := gateway.store.contents(t, "s-3"); got["world/level.dat"] != "LEVEL" {
		t.Error("a file replaced by one of the same size and time was taken for the one before")
	}
}

// partsToRead counts the parts whose content the index does not tell.
func partsToRead(t *testing.T, agent *Agent) int {
	t.Helper()
	skip, err := newExcluder(agent.Data)
	if err != nil {
		t.Fatal(err)
	}
	found, err := scan(agent.Data, skip)
	if err != nil {
		t.Fatal(err)
	}
	index := readIndex(agent.Data)
	files, sizes := templateparts.Cut(found.files)
	unknown := 0
	for _, segments := range templateparts.Segments(files, sizes) {
		if _, known := index.find(compose(files, segments)); !known {
			unknown++
		}
	}
	return unknown
}

// File systems count time in steps, so a write right after a save may leave a file's stamp as it was.
func TestAFileWrittenJustBeforeASaveIsReadAgainInTheNext(t *testing.T) {
	agent, _, _ := startAgent(t, true, false)
	agent.Now = time.Now

	push(t, agent)

	if partsToRead(t, agent) == 0 {
		t.Error("files that were just written count as known")
	}
}

// One file must not keep the others from being saved.
func TestWhatNobodyMayReadIsLeftOut(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, false)
	write(t, agent.Data, "plugins/locked.db", "locked")
	write(t, agent.Data, "plugins/closed/x.dat", "closed")
	closed := filepath.Join(dir, "plugins", "closed")
	if err := errors.Join(os.Chmod(filepath.Join(dir, "plugins", "locked.db"), 0o200), os.Chmod(closed, 0)); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(closed, 0o700) }) //nolint:gosec // G302: so that the directory can be removed.

	push(t, agent)

	if got := gateway.store.contents(t, "s-1"); !maps.Equal(got, savedFiles) {
		t.Errorf("saved %v", got)
	}
}

// A world has hundreds of pages of parts, and the gateway limits how fast they are asked for.
func TestARefusedPageDoesNotStartTheListingOver(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, false)
	for i := range 7 {
		gateway.store.objects[partsPath+templateparts.SumOf([]byte{byte(i)}).String()] = nil
	}
	gateway.pagesRefused = 3

	push(t, agent)

	// Four pages of two, and one more for each refusal.
	if gateway.pagesAsked != 4+3 {
		t.Errorf("asked for %d pages", gateway.pagesAsked)
	}
}

// Another server of the group may store a part after this one was told that it is missing.
func TestAPartStoredMeanwhileIsNoFailure(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, false)
	content := []byte("already there")
	gateway.store.onUpload = func() { t.Error("replaced what was stored") }
	saving := &save{Agent: agent}
	gateway.store.objects[partsPath+"x"] = content

	if err := saving.put(context.Background(), gateway.store.address+partsPath+"x", []byte("another")); err != nil {
		t.Errorf("put: %v", err)
	}
	if !bytes.Equal(gateway.store.objects[partsPath+"x"], content) {
		t.Error("the stored part changed")
	}
}

// The index only saves work: what it says about a part that is gone, or a damaged index, costs time and nothing else.
func TestPartsThatWentMissingAreSentAgain(t *testing.T) {
	for name, tt := range map[string]struct {
		lose  func(agent *Agent, gateway *fakeGateway)
		sends int
	}{
		"before the save":        {func(_ *Agent, g *fakeGateway) { g.store.remove(partsPath + g.store.partNames()[0]) }, 1},
		"while it is registered": {func(_ *Agent, g *fakeGateway) { g.vanishing = g.store.partNames()[0] }, 1},
		"with the index damaged": {func(a *Agent, _ *fakeGateway) {
			if err := writeFile(a.Data, indexFile, strings.NewReader(indexMark+"nonsense")); err != nil {
				panic(err)
			}
		}, 0},
	} {
		t.Run(name, func(t *testing.T) {
			agent, gateway, _ := startAgent(t, true, false)
			push(t, agent)
			gateway.store.uploaded(partsPath)
			tt.lose(agent, gateway)

			id := push(t, agent)

			if sent := gateway.store.uploaded(partsPath); len(sent) != tt.sends {
				t.Errorf("sent %d parts again, want %d", len(sent), tt.sends)
			}
			if got := gateway.store.contents(t, id); !maps.Equal(got, savedFiles) {
				t.Errorf("saved %v", got)
			}
		})
	}
}

// The server may delete, shorten or rewrite any file between listing and reading it; none of that may fail a save.
func TestASaveTakesARunningServerAsItIs(t *testing.T) {
	big := region(2)
	for name, tt := range map[string]struct {
		meddle func(dir string) error
		path   string
		want   string
		gone   bool
	}{
		"a small file is deleted": {func(dir string) error { return os.Remove(filepath.Join(dir, "world", "level.dat")) }, "world/level.dat", "", true},
		"a small file is cut":     {func(dir string) error { return os.Truncate(filepath.Join(dir, "world", "level.dat"), 2) }, "world/level.dat", "le", false},
		"a world file is deleted": {func(dir string) error { return os.Remove(filepath.Join(dir, "world", "r.0.0.mca")) }, "world/r.0.0.mca", "", true},
		"a world file is cut": {func(dir string) error {
			return os.Truncate(filepath.Join(dir, "world", "r.0.0.mca"), templateobjects.PartBytes+10)
		}, "world/r.0.0.mca", big[:templateobjects.PartBytes+10], false},
	} {
		t.Run(name, func(t *testing.T) {
			agent, gateway, dir := startAgent(t, true, false)
			write(t, agent.Data, "world/r.0.0.mca", big)
			skip, err := newExcluder(agent.Data)
			if err != nil {
				t.Fatal(err)
			}
			found, err := scan(agent.Data, skip)
			if err != nil {
				t.Fatal(err)
			}
			if err := tt.meddle(dir); err != nil {
				t.Fatal(err)
			}

			saving := &save{Agent: agent, index: newPartIndex()}
			version, changed, err := saving.sendParts(context.Background(), found, &partSet{names: map[templateparts.Sum]struct{}{}}, &sent{})
			if err != nil {
				t.Fatalf("sendParts: %v", err)
			}
			if !slices.Equal(changed, []string{tt.path}) {
				t.Errorf("changed while it was read: %v", changed)
			}

			list, err := version.Marshal()
			if err != nil {
				t.Fatal(err)
			}
			gateway.store.objects[listsPath+"meddled"] = list
			got := gateway.store.contents(t, "meddled")
			if content, there := got[tt.path]; there == tt.gone || content != tt.want {
				t.Errorf("%s: there %t with %d bytes, want %d", tt.path, there, len(content), len(tt.want))
			}
			if got["server.properties"] != "motd=hi" || len(got) != len(savedFiles)+1-map[bool]int{true: 1}[tt.gone] {
				t.Errorf("the other files are %v", slices.Sorted(maps.Keys(got)))
			}
			if again := saving.index; len(again.parts) == 0 {
				t.Error("the parts nobody touched are not remembered")
			}
		})
	}
}

// restless has files of directory written anew during each of the first passes, so that each of those reads some of them
// too late. It returns what they hold by now.
func restless(t *testing.T, agent *Agent, gateway *fakeGateway, directory string, passes int) map[string]string {
	t.Helper()
	files := map[string]string{}
	source := rand.NewChaCha8([32]byte{})
	rewrite := func() {
		// More parts than are read at once, so that some are read after the first upload.
		for i := range 2 * transfers {
			content := make([]byte, 900<<10)
			_, _ = source.Read(content)
			name := fmt.Sprintf("%s/%02d.dat", directory, i)
			files[name] = string(content)
			write(t, agent.Data, name, files[name])
		}
	}
	rewrite()
	left := passes
	pass := func() {
		if left == 0 {
			gateway.store.onUpload = nil
			return
		}
		left--
		gateway.store.onUpload = func() { gateway.store.onUpload = nil; rewrite() }
	}
	pass()
	agent.Pause = func(ctx context.Context, _ time.Duration) error { pass(); return ctx.Err() }
	return files
}

func TestFilesThatChangeWhileTheyAreReadAreReadAgain(t *testing.T) {
	for name, tt := range map[string]struct {
		directory  string
		passes     int
		background bool
		registers  bool
		whole      bool
	}{
		"until they hold still": {"world/playerdata", passes - 1, true, true, true},
		// It would take the place of the last good one.
		"no regular save has half a world": {"world/playerdata", passes, true, false, false},
		// A log that is written to all the time must not keep the world from being saved.
		"what is no world may go on": {"plugins/Log", passes, true, true, false},
		"a push leaves the others":   {"world/playerdata", passes, false, true, false},
	} {
		t.Run(name, func(t *testing.T) {
			agent, gateway, _ := startAgent(t, true, false)
			files := restless(t, agent, gateway, tt.directory, tt.passes)

			id, err := agent.save(context.Background(), &save{Agent: agent, running: true, background: tt.background}, 1)

			if registered := len(gateway.registrations) == 1; registered != tt.registers || (err == nil) != tt.registers {
				t.Fatalf("registered %v, %v", gateway.registrations, err)
			}
			if !tt.whole {
				return
			}
			got := gateway.store.contents(t, id)
			for file, content := range files {
				if got[file] != content {
					t.Errorf("%s is not as it was at the end", file)
				}
			}
		})
	}
}

func TestARunningServerIsSavedRegularlyAsLongAsItChanges(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, false)
	agent.SaveInterval = 30 * time.Minute
	rounds := 0
	agent.Pause = func(_ context.Context, wait time.Duration) error {
		if wait != agent.SaveInterval {
			t.Errorf("paused %v", wait)
		}
		rounds++
		switch rounds {
		case 4:
			write(t, agent.Data, "world/level.dat", "later")
		case 5:
			return context.Canceled
		}
		return nil
	}

	agent.saveRegularly(context.Background())

	if len(gateway.registrations) != 2 {
		t.Errorf("4 rounds registered %v; the server changed once after the first", gateway.registrations)
	}
	if version := gateway.store.version(t, gateway.lastSave(t)); !version.Background {
		t.Error("nothing says that nobody asked for it")
	}
	if got := gateway.store.contents(t, gateway.lastSave(t)); got["world/level.dat"] != "later" {
		t.Errorf("saved %v", got)
	}
	if saved(dir) {
		t.Error("the volume of a running server counts as saved")
	}
}

func TestAFailedRegularSaveWaitsForTheNextOne(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, false)
	agent.SaveInterval = time.Hour
	gateway.registersAway = runningTries
	rounds := 0
	agent.Pause = func(_ context.Context, wait time.Duration) error {
		if wait != agent.SaveInterval {
			return nil
		}
		if rounds++; rounds == 3 {
			return context.Canceled
		}
		return nil
	}

	agent.saveRegularly(context.Background())

	if len(gateway.registrations) != 1 {
		t.Errorf("registered %v; the first round fails and the second one saves", gateway.registrations)
	}
}

func TestTheServerHoldsItsSavingBackWhileItIsRead(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, true)
	agent.HoldServer = true
	request := filepath.Join(dir, filepath.FromSlash(savehold.RequestFile))
	asked := func() bool { _, err := os.Stat(request); return err == nil }
	// The server beside it writes its world out once it is asked to, and answers.
	var once sync.Once
	agent.Pause = func(ctx context.Context, wait time.Duration) error {
		once.Do(func() {
			asks, err := os.ReadFile(request) //nolint:gosec // G304: the test's own directory.
			if err != nil || wait > time.Second {
				t.Errorf("the server was not asked: %v", err)
			}
			id, first, _ := strings.Cut(strings.TrimSpace(string(asks)), " ")
			if first != savehold.WriteFirst {
				t.Errorf("asked with %q; a push has what was just built", asks)
			}
			write(t, agent.Data, "world/level.dat", "written out")
			write(t, agent.Data, savehold.AnswerFile, id)
		})
		return ctx.Err()
	}
	// The first pass sends most while the server goes on; it is held only for what changed since.
	free, held := 0, 0
	gateway.store.onUpload = func() {
		if asked() {
			held++
		} else {
			free++
		}
	}

	id := push(t, agent)

	if got := gateway.store.contents(t, id); got["world/level.dat"] != "written out" {
		t.Errorf("saved %v", got)
	}
	// The rewritten level.dat's part, then the list, which needs no hold any more.
	if free < 2 || held != 1 {
		t.Errorf("%d uploads while the server went on and %d while it was held", free, held)
	}
	if asked() {
		t.Error("the server is held back after the save")
	}

	agent.Pause = func(ctx context.Context, _ time.Duration) error {
		asks, err := os.ReadFile(request) //nolint:gosec // G304: the test's own directory.
		if err != nil || strings.Contains(string(asks), " ") {
			t.Errorf("a regular save asks with %q, %v; it takes what the server saved last", asks, err)
		}
		write(t, agent.Data, savehold.AnswerFile, string(asks))
		return ctx.Err()
	}
	if _, err := agent.save(context.Background(), &save{Agent: agent, running: true, background: true}, 1); err != nil {
		t.Fatal(err)
	}

	// Nobody is left to answer once it has stopped.
	agent.Pause = func(context.Context, time.Duration) error { t.Error("waited for a stopped server"); return nil }
	if err := agent.saveStopped(context.Background()); err != nil {
		t.Fatal(err)
	}
}

func TestAServerThatDoesNotAnswerIsSavedAsItIs(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, false)
	agent.HoldServer = true
	// The answer to an earlier request counts for nothing.
	write(t, agent.Data, savehold.AnswerFile, "earlier")
	waited := time.Duration(0)
	agent.Pause = func(ctx context.Context, wait time.Duration) error { waited += wait; return ctx.Err() }

	id := push(t, agent)

	if waited != savehold.AnswerSeconds*time.Second {
		t.Errorf("waited %v for the server", waited)
	}
	if got := gateway.store.contents(t, id); !maps.Equal(got, savedFiles) {
		t.Errorf("saved %v", got)
	}
	if _, err := os.Stat(filepath.Join(dir, filepath.FromSlash(savehold.RequestFile))); err == nil {
		t.Error("the request is still there")
	}
}
