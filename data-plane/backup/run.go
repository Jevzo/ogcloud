package backup

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strings"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

// markPrefix holds, in the target, one empty object per copy whose source is gone; its time starts the copy's
// retention (D-0186).
const markPrefix = "templates-gone/"

// restoredPrefix holds, in the target, one empty object per restored cluster, named like its PostgreSQL's archive.
const restoredPrefix = "templates-restored/"

// Result counts what one run did.
type Result struct {
	Copied int
	Marked int
	Pruned int
}

// BackUp copies new template versions from data into target, marks copies whose source went, prunes those marked longer
// than retention ago and background saves that a newer one replaced, and then the parts nothing names any more.
func BackUp(ctx context.Context, data, target *Bucket, now time.Time, retention time.Duration) (Result, error) {
	source, before, err := listBoth(ctx, data, target)
	if err != nil {
		return Result{}, err
	}
	var result Result
	result.Copied, err = copyAll(ctx, Missing(source, before), data, target)
	copies, listErr := target.List(ctx, templateobjects.Prefix)
	if listErr != nil {
		return result, errors.Join(err, listErr)
	}
	background, readErr := backgroundSaves(ctx, target, source, copies)
	if readErr != nil {
		return result, errors.Join(err, readErr)
	}
	if sourceLost(source, before, background) {
		err = errors.Join(ErrSourceLost, err)
	}
	if err != nil {
		return result, err
	}
	marks, err := listMarks(ctx, target)
	if err != nil {
		return result, err
	}
	plan := PlanPrune(source, copies, marks, background, now, retention)
	if err := target.putEmpty(ctx, markKeys(plan.Mark)); err != nil {
		return result, err
	}
	result.Marked = len(plan.Mark)
	// The copy goes before its mark, so a failed run leaves the mark to prune the copy next time.
	if err := target.delete(ctx, plan.Prune); err != nil {
		return result, err
	}
	result.Pruned = len(plan.Prune)
	if err := target.delete(ctx, markKeys(slices.Concat(plan.Prune, plan.Unmark))); err != nil {
		return result, err
	}
	return result, pruneParts(ctx, target, plan.Prune)
}

// Restore copies the versions data lacks back from target. Its mark in data tells the controller to look for versions
// that no backup had (D-0336), the one in target ends AwaitRestore for the cluster restored as restoredAs.
func Restore(ctx context.Context, target, data *Bucket, restoredAs string) (Result, error) {
	copies, present, err := listBoth(ctx, target, data)
	if err != nil {
		return Result{}, err
	}
	copied, err := copyAll(ctx, Missing(copies, present), target, data)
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
