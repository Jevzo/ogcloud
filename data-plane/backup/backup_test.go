package backup

import (
	"bytes"
	"context"
	"crypto/rand"
	"errors"
	"fmt"
	"slices"
	"strings"
	"testing"
	"time"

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
		"a copy waits until its cluster is restored":                      copyWaitsForTheRestore,
		"an archive that cannot be copied keeps no other back":            failureKeepsNoOtherBack,
		"templates are copied, pruned long after they went, and restored": templatesComeAndGo,
		"parts stay as long as a version names them":                      partsStayWhileNamed,
		"a version whose parts cannot be copied is not there":             noListWithoutItsParts,
		"a background save replaced meanwhile is no failure":              replacedMeanwhile,
		"a restore brings versions back with their parts":                 restoreBringsParts,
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
	if _, err := Restore(t.Context(), target, data, "ogcloud-22"); err != nil {
		t.Fatal(err)
	}
	if err := AwaitRestore(soon, target, "ogcloud-2", 10*time.Millisecond); !errors.Is(err, context.DeadlineExceeded) {
		t.Errorf("before its restore: %v, want it to wait", err)
	}
	if _, err := Restore(t.Context(), target, data, "ogcloud-2"); err != nil {
		t.Fatal(err)
	}
	if err := AwaitRestore(t.Context(), target, "ogcloud-2", time.Hour); err != nil {
		t.Error(err)
	}
}

func failureKeepsNoOtherBack(t *testing.T, data, target *Bucket) {
	put(t, data, "templates/lobby/b.tar.gz", []byte("readable"))

	copied, err := copyAll(t.Context(), []string{"templates/lobby/a.tar.gz", "templates/lobby/b.tar.gz"}, data, target)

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

	result, err := BackUp(ctx, data, target, now, 14*24*time.Hour)
	if err != nil || result.Copied != 2 {
		t.Fatalf("first run: %+v, %v", result, err)
	}
	if !bytes.Equal(read(t, target, "templates/lobby/large.tar.gz"), large) {
		t.Error("the archive copied in parts differs from its source")
	}
	if listed, _ := target.List(ctx, "runtime/"); len(listed) != 0 {
		t.Errorf("non-template objects were copied: %v", listed)
	}
	if again, err := BackUp(ctx, data, target, now, 14*24*time.Hour); err != nil || again.Copied != 0 {
		t.Errorf("a second run copied %+v, %v", again, err)
	}

	if err := data.delete(ctx, []string{"templates/lobby/small.tar.gz"}); err != nil {
		t.Fatal(err)
	}
	// The copies are new here, but what counts is how long ago their source went (D-0186).
	later := now.Add(30 * 24 * time.Hour)
	if marked, err := BackUp(ctx, data, target, later, 14*24*time.Hour); err != nil || marked.Marked != 1 || marked.Pruned != 0 {
		t.Errorf("the copy of a template deleted just now: %+v, %v; want it marked and kept", marked, err)
	}
	if pruned, err := BackUp(ctx, data, target, later.Add(15*24*time.Hour), 14*24*time.Hour); err != nil || pruned.Pruned != 1 {
		t.Errorf("a copy whose source went over 14 days ago was kept: %+v, %v", pruned, err)
	}
	if marks, _ := target.List(ctx, markPrefix); len(marks) != 0 {
		t.Errorf("the pruned copy's mark stayed: %v", marks)
	}

	if err := data.delete(ctx, []string{"templates/lobby/large.tar.gz"}); err != nil {
		t.Fatal(err)
	}
	if lost, err := BackUp(ctx, data, target, later.Add(60*24*time.Hour), 14*24*time.Hour); !errors.Is(err, ErrSourceLost) {
		t.Errorf("a data bucket without any copied archive: %+v, %v; want ErrSourceLost", lost, err)
	}
	replacement := []byte("a template that came in since the last run")
	put(t, data, "templates/lobby/new.tar.gz", replacement)
	replaced, err := BackUp(ctx, data, target, later.Add(60*24*time.Hour), 14*24*time.Hour)
	if !errors.Is(err, ErrSourceLost) || replaced != (Result{Copied: 1}) {
		t.Errorf("a data bucket of new archives only: %+v, %v; want one copied and ErrSourceLost", replaced, err)
	}
	if !bytes.Equal(read(t, target, "templates/lobby/new.tar.gz"), replacement) {
		t.Error("the new archive was not backed up")
	}
	restored, err := Restore(ctx, target, data, "ogcloud-2")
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
		if got, err := BackUp(ctx, data, target, now, 14*24*time.Hour); err != nil || got != want {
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

	if _, err := BackUp(ctx, data, target, time.Now(), time.Hour); err == nil || !strings.Contains(err.Error(), lost) {
		t.Errorf("error = %v, want it to name the part that is missing", err)
	}
	if _, err := target.read(ctx, key, 1<<20); !errors.Is(err, errNotStored) {
		t.Errorf("the list was copied without its parts: %v", err)
	}

	storePart(t, data, "smp", "players")
	if result, err := BackUp(ctx, data, target, time.Now(), time.Hour); err != nil || result.Copied != 1 {
		t.Errorf("the next run: %+v, %v", result, err)
	}
}

func replacedMeanwhile(t *testing.T, data, target *Bucket) {
	there := save(t, data, "smp", 2, true, "world")
	gone := templateparts.ManifestKey("smp", versionID(1))

	if copied, err := copyAll(t.Context(), []string{gone, there}, data, target); err != nil || copied != 1 {
		t.Errorf("copyAll = %d, %v; want the one that is there", copied, err)
	}
}

func restoreBringsParts(t *testing.T, data, target *Bucket) {
	ctx := t.Context()
	key := save(t, data, "smp", 1, true, "world", "players")
	if _, err := BackUp(ctx, data, target, time.Now(), time.Hour); err != nil {
		t.Fatal(err)
	}
	world := templateparts.Key("smp", templateparts.SumOf([]byte("world")))
	stored := read(t, data, world)
	if err := data.delete(ctx, []string{key, world}); err != nil {
		t.Fatal(err)
	}

	if restored, err := Restore(ctx, target, data, "ogcloud-2"); err != nil || restored.Copied != 1 {
		t.Fatalf("restore: %+v, %v", restored, err)
	}
	if !bytes.Equal(read(t, data, world), stored) {
		t.Error("the restored part differs from the one that was saved")
	}
	if _, err := data.read(ctx, key, 1<<20); err != nil {
		t.Error(err)
	}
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
