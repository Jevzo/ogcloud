package backup

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

// markPrefix holds, in the target, one empty object per copy whose source is gone; its time starts the copy's
// retention (D-0186).
const markPrefix = "templates-gone/"

// namedFailures is how many archives that could not be copied an error names.
const namedFailures = 5

// restoredPrefix holds, in the target, one empty object per restored cluster, named like its PostgreSQL's archive.
const restoredPrefix = "templates-restored/"

// Result counts what one run did.
type Result struct {
	Copied int
	Marked int
	Pruned int
}

// BackUp copies new template archives from data into target, marks copies whose source went and prunes those
// marked longer than retention ago.
func BackUp(ctx context.Context, data, target *Bucket, now time.Time, retention time.Duration) (Result, error) {
	source, copies, err := listBoth(ctx, data, target)
	if err != nil {
		return Result{}, err
	}
	marks, err := listMarks(ctx, target)
	if err != nil {
		return Result{}, err
	}
	plan, lost := PlanBackup(source, copies, marks, now, retention)
	var result Result
	result.Copied, err = copyAll(ctx, plan.Copy, data, target)
	if err := errors.Join(lost, err); err != nil {
		return result, err
	}
	if err := target.putEmpty(ctx, markKeys(plan.Mark)); err != nil {
		return result, err
	}
	result.Marked = len(plan.Mark)
	// The copy goes before its mark, so a failed run leaves the mark to prune the copy next time.
	if err := target.delete(ctx, plan.Prune); err != nil {
		return result, err
	}
	result.Pruned = len(plan.Prune)
	return result, target.delete(ctx, markKeys(append(plan.Prune, plan.Unmark...)))
}

// Restore copies the archives data lacks back from target. Its mark in data tells the controller to look for versions
// whose archive no backup had (D-0336), the one in target ends AwaitRestore for the cluster restored as restoredAs.
func Restore(ctx context.Context, target, data *Bucket, restoredAs string) (Result, error) {
	copies, present, err := listBoth(ctx, target, data)
	if err != nil {
		return Result{}, err
	}
	plan := PlanRestore(copies, present)
	copied, err := copyAll(ctx, plan.Copy, target, data)
	result := Result{Copied: copied}
	if err != nil {
		return result, err
	}
	if err := data.putEmpty(ctx, []string{templateobjects.RestoredMark}); err != nil || restoredAs == "" {
		return result, err
	}
	return result, target.putEmpty(ctx, []string{restoredPrefix + restoredAs})
}

// AwaitRestore returns once the cluster restored as restoredAs has its templates back. A copy that ran before would take
// the bucket it is restored into for an emptied one.
func AwaitRestore(ctx context.Context, target *Bucket, restoredAs string, interval time.Duration) error {
	key := restoredPrefix + restoredAs
	for {
		marks, err := target.List(ctx, key)
		if err != nil {
			return err
		}
		if _, restored := byKey(marks)[key]; restored {
			return nil
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("the templates of %s are not restored yet: %w", restoredAs, ctx.Err())
		case <-time.After(interval):
		}
	}
}

func listBoth(ctx context.Context, from, to *Bucket) ([]Object, []Object, error) {
	source, err := from.List(ctx, templateobjects.Prefix)
	if err != nil {
		return nil, nil, err
	}
	target, err := to.List(ctx, templateobjects.Prefix)
	if err != nil {
		return nil, nil, err
	}
	return source, target, nil
}

// listMarks returns the marks keyed by the copy they mark.
func listMarks(ctx context.Context, target *Bucket) ([]Object, error) {
	marks, err := target.List(ctx, markPrefix+templateobjects.Prefix)
	if err != nil {
		return nil, err
	}
	for index := range marks {
		marks[index].Key = strings.TrimPrefix(marks[index].Key, markPrefix)
	}
	return marks, nil
}

func markKeys(keys []string) []string {
	marks := make([]string, 0, len(keys))
	for _, key := range keys {
		marks = append(marks, markPrefix+key)
	}
	return marks
}

// copyAll returns how many archives it copied. It goes on past one that cannot be copied, so that one never keeps the
// others from being backed up.
func copyAll(ctx context.Context, keys []string, from, to *Bucket) (int, error) {
	copied := 0
	var failures []error
	for _, key := range keys {
		if ctx.Err() != nil {
			failures = append(failures, ctx.Err())
			break
		}
		if err := from.copyTo(ctx, key, to); err != nil {
			failures = append(failures, err)
			continue
		}
		copied++
	}
	if len(failures) == 0 {
		return copied, nil
	}
	reasons := errors.Join(failures[:min(len(failures), namedFailures)]...)
	return copied, fmt.Errorf("%d of %d archives copied: %w", copied, len(keys), reasons)
}
