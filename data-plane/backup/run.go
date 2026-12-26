package backup

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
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

// Templates are the template versions of a cluster and their copies.
type Templates struct {
	Data, Target *Bucket
	Logger       *slog.Logger
}

// Result counts what one run did.
type Result struct {
	Copied int
	Marked int
	Pruned int
}

// BackUp copies new template versions, marks copies whose source went, prunes those marked longer than retention ago and
// background saves that a newer one replaced, and then the parts nothing names any more. A version that cannot be copied
// fails the run at its end, and holds nothing else up.
func (t Templates) BackUp(ctx context.Context, now time.Time, retention time.Duration) (Result, error) {
	source, before, err := listBoth(ctx, t.Data, t.Target)
	if err != nil {
		return Result{}, err
	}
	var result Result
	copied, copyErr := copier{from: t.Data, to: t.Target, logger: t.Logger}.copyAll(ctx, source, before)
	result.Copied = copied
	copies, err := t.Target.List(ctx, templateobjects.Prefix)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	background, err := t.backgroundSaves(ctx, source, copies)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	if sourceLost(source, before, background) {
		return result, errors.Join(ErrSourceLost, copyErr)
	}
	marks, err := listMarks(ctx, t.Target)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	plan := PlanPrune(source, copies, marks, background, now, retention)
	return result, errors.Join(copyErr, t.prune(ctx, unfinishedGroups(source, copies), plan, &result))
}

func (t Templates) prune(ctx context.Context, unfinished map[string]bool, plan Plan, result *Result) error {
	// Their parts have to stay, and only a run that prunes a list looks for its parts.
	plan.Prune = slices.DeleteFunc(plan.Prune, func(key string) bool { return isList(key) && unfinished[groupOf(key)] })
	if err := t.Target.putEmpty(ctx, markKeys(plan.Mark)); err != nil {
		return err
	}
	result.Marked = len(plan.Mark)
	// The copy goes before its mark, so a failed run leaves the mark to prune the copy next time.
	if err := t.Target.delete(ctx, plan.Prune); err != nil {
		return err
	}
	result.Pruned = len(plan.Prune)
	if err := t.Target.delete(ctx, markKeys(slices.Concat(plan.Prune, plan.Unmark))); err != nil {
		return err
	}
	return t.pruneParts(ctx, unfinished, plan.Prune)
}

// Restore fills the bucket of the cluster restored as restoredAs, once: its values may stay in the install, and an
// upgrade must not bring back what was deleted since. The mark it leaves in the target ends AwaitRestore too.
func (t Templates) Restore(ctx context.Context, restoredAs string) (Result, error) {
	if restored, err := isRestored(ctx, t.Target, restoredAs); err != nil || restored {
		return Result{}, err
	}
	result, err := t.BringBack(ctx)
	if err != nil {
		return result, err
	}
	return result, t.Target.putEmpty(ctx, []string{restoredPrefix + restoredAs})
}

// BringBack copies back what the data bucket lacks of the copied versions. Its mark there tells the controller to look
// for versions that no backup had (D-0336).
func (t Templates) BringBack(ctx context.Context) (Result, error) {
	copies, present, err := listBoth(ctx, t.Target, t.Data)
	if err != nil {
		return Result{}, err
	}
	copied, err := copier{from: t.Target, to: t.Data, logger: t.Logger, bringsBack: true}.copyAll(ctx, copies, present)
	result := Result{Copied: copied}
	if err != nil {
		return result, err
	}
	return result, t.Data.putEmpty(ctx, []string{templateobjects.RestoredMark})
}

func isRestored(ctx context.Context, target *Bucket, restoredAs string) (bool, error) {
	key := restoredPrefix + restoredAs
	marks, err := target.List(ctx, key)
	_, restored := byKey(marks)[key]
	return restored, err
}

// AwaitRestore returns once the cluster restored as restoredAs has its templates back. A copy that ran before would take
// the bucket it is restored into for an emptied one.
func AwaitRestore(ctx context.Context, target *Bucket, restoredAs string, interval time.Duration) error {
	for {
		if restored, err := isRestored(ctx, target, restoredAs); err != nil || restored {
			return err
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
