package backup

import (
	"bytes"
	"context"
	"crypto/rand"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/http/httputil"
	"net/url"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/service/s3"

	"github.com/jevzo/ogcloud/data-plane/internal/tests3"
	"github.com/jevzo/ogcloud/data-plane/pkg/objects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

// One SeaweedFS stands in for both the data bucket and the backup target, and serves every test with buckets of its own.
func TestBackups(t *testing.T) {
	endpoint := tests3.Start(t)
	for name, test := range map[string]func(t *testing.T, data, target *Bucket){
		"a copy waits until its cluster is restored":                       copyWaitsForTheRestore,
		"an archive that cannot be copied keeps no other back":             failureKeepsNoOtherBack,
		"templates are copied, pruned long after they went, and restored":  templatesComeAndGo,
		"parts stay as long as a version names them":                       partsStayWhileNamed,
		"a version whose parts cannot be copied is not there":              noListWithoutItsParts,
		"a background save replaced meanwhile is no failure":               replacedMeanwhile,
		"a restore brings versions back with their parts":                  restoreBringsParts,
		"a restore does not come again with every upgrade":                 restoredOnce,
		"a copy that lacks a part keeps no restore from its end":           restoresBesideBrokenCopy,
		"a version that lost parts gets them back":                         lostPartsComeBack,
		"a part taken away while its version is copied comes again":        partTakenMeanwhile,
		"what cannot be copied or read keeps nothing from being pruned":    pruningGoesOn,
		"a group's parts go once all it has is copied":                     partsGoOnceAllIsCopied,
		"files on cases are copied, pruned long after they went, and back": filesComeAndGo,
		"files outlive a bucket that lost everything":                      filesOutliveTheirBucket,
		"files that are not restored yet keep no template back":            templatesComeBackFirst,
	} {
		t.Run(name, func(t *testing.T) {
			data, target := buckets(t, endpoint)
			test(t, data, target)
		})
	}
}

func buckets(t *testing.T, endpoint string) (data, target *Bucket) {
	t.Helper()
	bucket := func() *Bucket {
		name := "backup-" + strings.ToLower(rand.Text())
		if _, err := tests3.Client(endpoint).CreateBucket(t.Context(), &s3.CreateBucketInput{Bucket: &name}); err != nil {
			t.Fatalf("create a bucket: %v", err)
		}
		return NewBucket(objects.Settings{
			Endpoint: endpoint, Region: tests3.Region, Bucket: name,
			AccessKey: tests3.AccessKey, SecretKey: tests3.SecretKey, PathStyle: true,
		})
	}
	return bucket(), bucket()
}

func cluster(data, target *Bucket) Cluster {
	return Cluster{Data: data, Target: target, Logger: slog.New(slog.DiscardHandler)}
}

func restored(data, target *Bucket, name string) Cluster {
	restored := cluster(data, target)
	restored.RestoredAs = name
	return restored
}

func copierOf(from, to *Bucket) copier {
	return copier{from: from, to: to, logger: slog.New(slog.DiscardHandler)}
}

func put(t *testing.T, bucket *Bucket, key string, content []byte) {
	t.Helper()
	if err := bucket.put(t.Context(), key, content); err != nil {
		t.Fatal(err)
	}
}

func read(t *testing.T, bucket *Bucket, key string) []byte {
	t.Helper()
	content, err := bucket.read(t.Context(), key, 1<<30)
	if err != nil {
		t.Fatal(err)
	}
	return content
}

// Its bucket is still empty then, which looks like one that lost everything (D-0298).
func copyWaitsForTheRestore(t *testing.T, data, target *Bucket) {
	soon, cancel := context.WithTimeout(t.Context(), 200*time.Millisecond)
	defer cancel()
	// Another cluster's restore, whose name only begins the same.
	if _, err := restored(data, target, "ogcloud-22").Restore(t.Context()); err != nil {
		t.Fatal(err)
	}
	if err := restored(data, target, "ogcloud-2").AwaitRestore(soon, 10*time.Millisecond); !errors.Is(err, context.DeadlineExceeded) {
		t.Errorf("before its restore: %v, want it to wait", err)
	}
	if _, err := restored(data, target, "ogcloud-2").Restore(t.Context()); err != nil {
		t.Fatal(err)
	}
	if err := restored(data, target, "ogcloud-2").AwaitRestore(t.Context(), time.Hour); err != nil {
		t.Error(err)
	}
}

func failureKeepsNoOtherBack(t *testing.T, data, target *Bucket) {
	put(t, data, "templates/lobby/b.tar.gz", []byte("readable"))

	copied, err := copierOf(data, target).copyAll(t.Context(), []Object{{Key: "templates/lobby/a.tar.gz"}, {Key: "templates/lobby/b.tar.gz"}}, nil)

	if err == nil || !strings.Contains(err.Error(), "a.tar.gz") || !strings.Contains(err.Error(), "1 of 2") {
		t.Errorf("error = %v, want it to name the archive that failed", err)
	}
	if copied != 1 || string(read(t, target, "templates/lobby/b.tar.gz")) != "readable" {
		t.Errorf("%d archives copied, want the readable one", copied)
	}
}

func templatesComeAndGo(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	small := []byte("small archive")
	large := make([]byte, partSize+partSize/2)
	if _, err := rand.Read(large); err != nil {
		t.Fatal(err)
	}
	put(t, data, "templates/lobby/small.tar.gz", small)
	put(t, data, "templates/lobby/large.tar.gz", large)
	put(t, data, "runtime/velocity/ViaVersion.jar", []byte("not a template"))
	now := time.Now()

	result, err := cluster(data, target).BackUp(ctx, now, 14*24*time.Hour)
	if err != nil || result.Copied != 2 {
		t.Fatalf("first run: %+v, %v", result, err)
	}
	if !bytes.Equal(read(t, target, "templates/lobby/large.tar.gz"), large) {
		t.Error("the archive copied in parts differs from its source")
	}
	if listed, _ := target.List(ctx, "runtime/"); len(listed) != 0 {
		t.Errorf("non-template objects were copied: %v", listed)
	}
	if again, err := cluster(data, target).BackUp(ctx, now, 14*24*time.Hour); err != nil || again.Copied != 0 {
		t.Errorf("a second run copied %+v, %v", again, err)
	}

	if err := data.delete(ctx, []string{"templates/lobby/small.tar.gz"}); err != nil {
		t.Fatal(err)
	}
	// The copies are new here, but what counts is how long ago their source went (D-0186).
	later := now.Add(30 * 24 * time.Hour)
	if marked, err := cluster(data, target).BackUp(ctx, later, 14*24*time.Hour); err != nil || marked.Marked != 1 || marked.Pruned != 0 {
		t.Errorf("the copy of a template deleted just now: %+v, %v; want it marked and kept", marked, err)
	}
	if pruned, err := cluster(data, target).BackUp(ctx, later.Add(15*24*time.Hour), 14*24*time.Hour); err != nil || pruned.Pruned != 1 {
		t.Errorf("a copy whose source went over 14 days ago was kept: %+v, %v", pruned, err)
	}
	if marks, _ := target.List(ctx, markPrefix); len(marks) != 0 {
		t.Errorf("the pruned copy's mark stayed: %v", marks)
	}

	if err := data.delete(ctx, []string{"templates/lobby/large.tar.gz"}); err != nil {
		t.Fatal(err)
	}
	if lost, err := cluster(data, target).BackUp(ctx, later.Add(60*24*time.Hour), 14*24*time.Hour); !errors.Is(err, ErrSourceLost) {
		t.Errorf("a data bucket without any copied archive: %+v, %v; want ErrSourceLost", lost, err)
	}
	replacement := []byte("a template that came in since the last run")
	put(t, data, "templates/lobby/new.tar.gz", replacement)
	replaced, err := cluster(data, target).BackUp(ctx, later.Add(60*24*time.Hour), 14*24*time.Hour)
	if !errors.Is(err, ErrSourceLost) || replaced != (Result{Copied: 1}) {
		t.Errorf("a data bucket of new archives only: %+v, %v; want one copied and ErrSourceLost", replaced, err)
	}
	if !bytes.Equal(read(t, target, "templates/lobby/new.tar.gz"), replacement) {
		t.Error("the new archive was not backed up")
	}
	restored, err := restored(data, target, "ogcloud-2").Restore(ctx)
	if err != nil || restored.Copied != 1 {
		t.Fatalf("restore: %+v, %v", restored, err)
	}
	if !bytes.Equal(read(t, data, "templates/lobby/large.tar.gz"), large) {
		t.Error("the restored archive differs from the backup")
	}
	if marks, _ := data.List(ctx, templateobjects.RestoredMark); len(marks) != 1 {
		t.Errorf("the restore left %v for the controller, want its mark", marks)
	}
}

func partsStayWhileNamed(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	now := time.Now()
	run := func(want Result) {
		t.Helper()
		if got, err := cluster(data, target).BackUp(ctx, now, 14*24*time.Hour); err != nil || got != want {
			t.Fatalf("BackUp = %+v, %v; want %+v", got, err, want)
		}
	}
	names := func(prefix string) []string {
		t.Helper()
		var found []string
		if err := target.names(ctx, prefix, func(name string) { found = append(found, name) }); err != nil {
			t.Fatal(err)
		}
		slices.Sort(found)
		return found
	}
	parts := func(contents ...string) []string {
		var sums []string
		for _, content := range contents {
			sums = append(sums, templateparts.SumOf([]byte(content)).String())
		}
		slices.Sort(sums)
		return sums
	}

	stop := save(t, data, "smp", 1, false, "world", "players")
	first := save(t, data, "smp", 2, true, "world", "players at noon")
	run(Result{Copied: 2})
	if got := names("template-parts/smp/"); !slices.Equal(got, parts("world", "players", "players at noon")) {
		t.Errorf("parts after the first run: %v", got)
	}

	// The next background save replaces the one before, whose own parts go with its copy.
	second := save(t, data, "smp", 3, true, "world", "players at one")
	if err := data.delete(ctx, []string{first}); err != nil {
		t.Fatal(err)
	}
	run(Result{Copied: 1, Pruned: 1})
	if got := names("template-parts/smp/"); !slices.Equal(got, parts("world", "players", "players at one")) {
		t.Errorf("parts after the next save: %v", got)
	}

	// A group nobody has any more keeps its last versions for the retention, then nothing.
	other := save(t, data, "lobby", 1, false, "lobby")
	run(Result{Copied: 1})
	if err := data.delete(ctx, []string{stop, second}); err != nil {
		t.Fatal(err)
	}
	run(Result{Marked: 2})
	now = now.Add(15 * 24 * time.Hour)
	run(Result{Pruned: 2})
	if got := names("template-parts/"); !slices.Equal(got, []string{"lobby/" + parts("lobby")[0]}) {
		t.Errorf("parts of a group that is gone: %v", got)
	}
	if got := names("templates/"); !slices.Equal(got, []string{strings.TrimPrefix(other, "templates/")}) {
		t.Errorf("versions left: %v", got)
	}
}

// A list that is there is taken for complete, so it comes last, and what a failed run copied is not sent again.
func noListWithoutItsParts(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	key := save(t, data, "smp", 1, false, "world", "players")
	lost := templateparts.Key("smp", templateparts.SumOf([]byte("players")))
	if err := data.delete(ctx, []string{lost}); err != nil {
		t.Fatal(err)
	}
	// An earlier run got this far.
	storePart(t, target, "smp", "world")

	if _, err := cluster(data, target).BackUp(ctx, time.Now(), time.Hour); err == nil || !strings.Contains(err.Error(), lost) {
		t.Errorf("error = %v, want it to name the part that is missing", err)
	}
	if _, err := target.read(ctx, key, 1<<20); !errors.Is(err, errNotStored) {
		t.Errorf("the list was copied without its parts: %v", err)
	}
	// A world of many parts would never get its first copy if every run that fails threw away what is copied.
	if copied, err := partsOf(ctx, target, "smp"); err != nil || !copied[templateparts.SumOf([]byte("world"))] {
		t.Errorf("the target holds %v, %v; want the part copied before", copied, err)
	}

	storePart(t, data, "smp", "players")
	if result, err := cluster(data, target).BackUp(ctx, time.Now(), time.Hour); err != nil || result.Copied != 1 {
		t.Errorf("the next run: %+v, %v", result, err)
	}
}

func replacedMeanwhile(t *testing.T, data, target *Bucket) {
	there := save(t, data, "smp", 2, true, "world")
	gone := templateparts.ManifestKey("smp", versionID(1))

	if copied, err := copierOf(data, target).copyAll(t.Context(), []Object{{Key: gone}, {Key: there}}, nil); err != nil || copied != 1 {
		t.Errorf("copyAll = %d, %v; want the one that is there", copied, err)
	}
}

func restoreBringsParts(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	key := save(t, data, "smp", 1, true, "world", "players")
	if _, err := cluster(data, target).BackUp(ctx, time.Now(), time.Hour); err != nil {
		t.Fatal(err)
	}
	world := templateparts.Key("smp", templateparts.SumOf([]byte("world")))
	stored := read(t, data, world)
	if err := data.delete(ctx, []string{key, world}); err != nil {
		t.Fatal(err)
	}

	if restored, err := restored(data, target, "ogcloud-2").Restore(ctx); err != nil || restored.Copied != 1 {
		t.Fatalf("restore: %+v, %v", restored, err)
	}
	if !bytes.Equal(read(t, data, world), stored) {
		t.Error("the restored part differs from the one that was saved")
	}
	if _, err := data.read(ctx, key, 1<<20); err != nil {
		t.Error(err)
	}
}

// Nobody has the part any more, so waiting for it would hold up every other group for good.
func restoresBesideBrokenCopy(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	broken := save(t, data, "smp", 1, false, "world")
	whole := save(t, data, "bedwars", 2, false, "arena")
	if _, err := cluster(data, target).BackUp(ctx, time.Now(), time.Hour); err != nil {
		t.Fatal(err)
	}
	world, arena := templateparts.Key("smp", templateparts.SumOf([]byte("world"))), templateparts.Key("bedwars", templateparts.SumOf([]byte("arena")))
	if err := errors.Join(data.delete(ctx, []string{broken, whole, world, arena}), target.delete(ctx, []string{world})); err != nil {
		t.Fatal(err)
	}

	if restored, err := restored(data, target, "ogcloud-2").Restore(ctx); err != nil || restored.Copied != 1 {
		t.Fatalf("restore: %+v, %v; want the whole version back and no failure", restored, err)
	}
	if _, err := data.read(ctx, broken, 1<<20); !errors.Is(err, errNotStored) {
		t.Errorf("the version that lacks a part came back: %v", err)
	}
	read(t, data, whole)
	read(t, data, templateobjects.RestoredMark)
	if err := restored(data, target, "ogcloud-2").AwaitRestore(ctx, time.Hour); err != nil {
		t.Error(err)
	}
}

func restoredOnce(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	key := save(t, data, "smp", 1, false, "world")
	if _, err := cluster(data, target).BackUp(ctx, time.Now(), time.Hour); err != nil {
		t.Fatal(err)
	}
	if _, err := restored(data, target, "ogcloud-2").Restore(ctx); err != nil {
		t.Fatal(err)
	}
	// Somebody deletes the version, and the controller has compared what came back.
	if err := data.delete(ctx, []string{key, templateobjects.RestoredMark}); err != nil {
		t.Fatal(err)
	}

	if again, err := restored(data, target, "ogcloud-2").Restore(ctx); err != nil || again != (Result{}) {
		t.Errorf("the next upgrade: %+v, %v", again, err)
	}
	if _, err := data.read(ctx, templateobjects.RestoredMark, 1<<20); !errors.Is(err, errNotStored) {
		t.Errorf("the next upgrade left its mark: %v", err)
	}
	if back, err := cluster(data, target).BringBack(ctx); err != nil || back.Copied != 1 {
		t.Errorf("BringBack: %+v, %v", back, err)
	}
}

// A list in place only tells what its version is made of.
func lostPartsComeBack(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	save(t, data, "smp", 1, false, "world", "players")
	if _, err := cluster(data, target).BackUp(ctx, time.Now(), time.Hour); err != nil {
		t.Fatal(err)
	}
	world := templateparts.Key("smp", templateparts.SumOf([]byte("world")))
	for name, test := range map[string]struct {
		from *Bucket
		run  func() (Result, error)
	}{
		"the backup":  {target, func() (Result, error) { return cluster(data, target).BackUp(ctx, time.Now(), time.Hour) }},
		"the restore": {data, func() (Result, error) { return cluster(data, target).BringBack(ctx) }},
	} {
		if err := test.from.delete(ctx, []string{world}); err != nil {
			t.Fatal(err)
		}
		if result, err := test.run(); err != nil || result != (Result{}) {
			t.Errorf("%s: %+v, %v", name, result, err)
		}
		if _, err := test.from.read(ctx, world, 1<<20); err != nil {
			t.Errorf("%s did not bring the part back: %v", name, err)
		}
	}
}

// behindProxy is the same bucket, reached through a proxy that calls seen before it passes a request on.
func behindProxy(t *testing.T, bucket *Bucket, seen func(r *http.Request)) *Bucket {
	t.Helper()
	storage, err := url.Parse(aws.ToString(bucket.client.Options().BaseEndpoint))
	if err != nil {
		t.Fatal(err)
	}
	// Requests are signed for the host they are sent to, so that stays.
	proxy := httptest.NewServer(&httputil.ReverseProxy{Rewrite: func(r *httputil.ProxyRequest) {
		seen(r.In)
		r.SetURL(storage)
		r.Out.Host = r.In.Host
	}})
	t.Cleanup(proxy.Close)
	return NewBucket(objects.Settings{
		Endpoint: proxy.URL, Region: tests3.Region, Bucket: bucket.name,
		AccessKey: tests3.AccessKey, SecretKey: tests3.SecretKey, PathStyle: true,
	})
}

// The cleanup takes parts that no version names, and a restore names them only once its list is there.
func partTakenMeanwhile(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	first := save(t, data, "smp", 1, false, "world")
	second := save(t, data, "smp", 2, false, "world", "players")
	players := templateparts.Key("smp", templateparts.SumOf([]byte("players")))
	// Nothing names it there yet, and it goes once the first version is in place.
	storePart(t, target, "smp", "players")
	watched := behindProxy(t, target, func(r *http.Request) {
		if r.Method == http.MethodPut && strings.HasSuffix(r.URL.Path, first) {
			if err := target.delete(ctx, []string{players}); err != nil {
				t.Error(err)
			}
		}
	})

	if copied, err := copierOf(data, watched).copyAll(ctx, []Object{{Key: first}, {Key: second}}, nil); err != nil || copied != 2 {
		t.Errorf("copyAll = %d, %v", copied, err)
	}

	if _, err := target.read(ctx, players, 1<<20); err != nil {
		t.Errorf("the copied version lacks a part: %v", err)
	}
}

// Anything in a server's pod may store a list, so one that is no good must not stop what everybody needs.
func pruningGoesOn(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	now := time.Now()
	save(t, data, "smp", 1, false, "world")
	old := save(t, data, "smp", 2, false, "old world")
	if _, err := cluster(data, target).BackUp(ctx, now, time.Hour); err != nil {
		t.Fatal(err)
	}
	if err := data.delete(ctx, []string{old}); err != nil {
		t.Fatal(err)
	}
	garbage := templateparts.ManifestKey("rogue", versionID(9))
	put(t, data, garbage, []byte("no list"))
	if result, err := cluster(data, target).BackUp(ctx, now, time.Hour); err != nil || result != (Result{Marked: 1}) {
		t.Fatalf("beside an unreadable list: %+v, %v", result, err)
	}
	if _, err := target.read(ctx, garbage, 1<<20); !errors.Is(err, errNotStored) {
		t.Errorf("the unreadable list was copied: %v", err)
	}
	save(t, data, "rogue", 8, false, "never stored")
	if err := data.delete(ctx, []string{templateparts.Key("rogue", templateparts.SumOf([]byte("never stored")))}); err != nil {
		t.Fatal(err)
	}

	result, err := cluster(data, target).BackUp(ctx, now.Add(2*time.Hour), time.Hour)

	if err == nil || result.Pruned != 1 {
		t.Errorf("beside a version without its parts: %+v, %v; want the old copy pruned and a failure", result, err)
	}
	if _, err := target.read(ctx, templateparts.Key("smp", templateparts.SumOf([]byte("old world"))), 1<<20); !errors.Is(err, errNotStored) {
		t.Errorf("the pruned version's part stayed: %v", err)
	}
}

// While a save is not copied yet its parts are named by nothing, so the group's stay, and what they belong to with them.
func partsGoOnceAllIsCopied(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	now := time.Now()
	old := save(t, data, "smp", 1, true, "old world")
	if _, err := cluster(data, target).BackUp(ctx, now, time.Hour); err != nil {
		t.Fatal(err)
	}
	stop := save(t, data, "smp", 2, false, "lost part")
	save(t, data, "smp", 3, true, "new world")
	lost := templateparts.Key("smp", templateparts.SumOf([]byte("lost part")))
	if err := data.delete(ctx, []string{old, lost}); err != nil {
		t.Fatal(err)
	}
	if _, err := cluster(data, target).BackUp(ctx, now, time.Hour); err == nil {
		t.Fatal("a save that lacks a part was copied")
	}
	if err := data.delete(ctx, []string{stop}); err != nil {
		t.Fatal(err)
	}

	if _, err := cluster(data, target).BackUp(ctx, now, time.Hour); err != nil {
		t.Fatal(err)
	}

	parts, err := partsOf(ctx, target, "smp")
	if err != nil {
		t.Fatal(err)
	}
	if len(parts) != 1 || !parts[templateparts.SumOf([]byte("new world"))] {
		t.Errorf("%d parts are left, want the new world's alone", len(parts))
	}
}

func filesComeAndGo(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	const deleted, kept = "case-files/c1/deleted", "case-files/c1/kept"
	put(t, data, deleted, []byte("a picture"))
	put(t, data, kept, bytes.Repeat([]byte("video"), partSize/4))
	put(t, data, "runtime/velocity/ViaVersion.jar", []byte("not a file on a case"))
	now := time.Now()

	result, err := cluster(data, target).BackUp(ctx, now, time.Hour)
	if err != nil || result != (Result{Copied: 2}) {
		t.Fatalf("first run: %+v, %v", result, err)
	}
	if err := data.delete(ctx, []string{deleted, kept}); err != nil {
		t.Fatal(err)
	}
	// Even the last one may go: the bucket still has other things.
	if result, err = cluster(data, target).BackUp(ctx, now, time.Hour); err != nil || result != (Result{Marked: 2}) {
		t.Fatalf("after both were deleted: %+v, %v", result, err)
	}
	if result, err = cluster(data, target).BringBack(ctx); err != nil || result.Copied != 2 {
		t.Fatalf("brought back: %+v, %v", result, err)
	}
	if string(read(t, data, deleted)) != "a picture" || len(read(t, data, kept)) != partSize/4*5 {
		t.Error("the files came back changed")
	}
	if err := data.delete(ctx, []string{deleted}); err != nil {
		t.Fatal(err)
	}
	if result, err = cluster(data, target).BackUp(ctx, now.Add(2*time.Hour), time.Hour); err != nil || result != (Result{Pruned: 1}) {
		t.Fatalf("past the retention: %+v, %v", result, err)
	}
	left, err := target.List(ctx, "case-files/")
	if err != nil || len(left) != 1 || left[0].Key != kept {
		t.Errorf("copies left: %v, %v, want the kept one's", left, err)
	}
}

func filesOutliveTheirBucket(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	const file, template = "case-files/c1/f1", "templates/lobby/1.tar.gz"
	backUp := func() (Result, error) { return cluster(data, target).BackUp(ctx, time.Now(), time.Hour) }
	put(t, data, file, []byte("a picture"))
	if _, err := backUp(); err != nil {
		t.Fatal(err)
	}
	if err := data.delete(ctx, []string{file, backedUpMark}); err != nil {
		t.Fatal(err)
	}
	// The controller stores the runtime again within the hour.
	put(t, data, "runtime/velocity/ViaVersion.jar", []byte("not a file on a case"))
	if result, err := backUp(); !errors.Is(err, ErrSourceLost) || result != (Result{}) {
		t.Errorf("another bucket: %+v, %v, want nothing marked", result, err)
	}
	if result, err := backUp(); err != nil || result != (Result{Marked: 1}) {
		t.Errorf("one failed run later: %+v, %v, want the copy to count as deleted", result, err)
	}

	put(t, data, file, []byte("a picture"))
	put(t, data, template, []byte("an archive"))
	if _, err := backUp(); err != nil {
		t.Fatal(err)
	}
	if err := data.delete(ctx, []string{file, template}); err != nil {
		t.Fatal(err)
	}
	put(t, data, "case-files/c2/f2", []byte("another"))
	if result, err := backUp(); !errors.Is(err, ErrSourceLost) || result != (Result{Copied: 1}) {
		t.Errorf("without its templates: %+v, %v, want the new file copied and nothing marked", result, err)
	}
}

// A network's videos take far longer than its templates, without which no server starts.
func templatesComeBackFirst(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	const file, template = "case-files/c1/f1", "templates/lobby/1.tar.gz"
	put(t, data, file, []byte("a picture"))
	put(t, data, template, []byte("an archive"))
	if _, err := cluster(data, target).BackUp(ctx, time.Now(), time.Hour); err != nil {
		t.Fatal(err)
	}
	if err := data.delete(ctx, []string{file, template, backedUpMark}); err != nil {
		t.Fatal(err)
	}
	whole := restored(data, target, "ogcloud-2")
	cut, timeIsUp := context.WithCancel(ctx)
	interrupted := whole
	interrupted.Target = behindProxy(t, target, func(r *http.Request) {
		if strings.HasSuffix(r.URL.Path, file) {
			timeIsUp()
		}
	})

	if _, err := interrupted.Restore(cut); err == nil {
		t.Error("a restore without its files counts as done")
	}
	read(t, data, template)
	if err := whole.AwaitRestore(ctx, time.Hour); err != nil {
		t.Error(err)
	}
	if result, err := whole.BackUp(ctx, time.Now(), time.Hour); err != nil || result != (Result{}) {
		t.Errorf("a copy meanwhile: %+v, %v, want nothing marked", result, err)
	}
	if result, err := whole.Restore(ctx); err != nil || result != (Result{Copied: 1}) {
		t.Errorf("the second try: %+v, %v", result, err)
	}
	read(t, data, file)
}

// save stores a version of group in the data bucket, a file and a part for each content; later ones have higher numbers.
func save(t *testing.T, data *Bucket, group string, number int, background bool, contents ...string) string {
	t.Helper()
	version := templateparts.Version{Background: background}
	for i, content := range contents {
		storePart(t, data, group, content)
		size := int64(len(content))
		version.Files = append(version.Files, templateparts.File{Path: fmt.Sprintf("file-%d", i), Size: size})
		version.Parts = append(version.Parts, templateparts.Part{Sum: templateparts.SumOf([]byte(content)), Size: size})
	}
	list, err := version.Marshal()
	if err != nil {
		t.Fatal(err)
	}
	key := templateparts.ManifestKey(group, versionID(number))
	put(t, data, key, list)
	return key
}

func storePart(t *testing.T, data *Bucket, group, content string) {
	t.Helper()
	var packed bytes.Buffer
	if err := templateparts.Pack([]byte(content), &packed); err != nil {
		t.Fatal(err)
	}
	put(t, data, templateparts.Key(group, templateparts.SumOf([]byte(content))), packed.Bytes())
}

func versionID(number int) string { return fmt.Sprintf("019e0000-0000-7000-8000-%012d", number) }
