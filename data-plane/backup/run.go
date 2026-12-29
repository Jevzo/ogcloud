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
// retention (D-0186). Templates were all there was to copy when it got its name.
const markPrefix = "templates-gone/"

// These hold, in the target, one empty object per restored cluster, named like its PostgreSQL's archive.
const (
	restoredPrefix      = "templates-restored/"
	filesRestoredPrefix = "case-files-restored/"
)

// Cluster is what a cluster stores that nothing else has, its template versions and the files on moderation cases, and
// the copies of both.
type Cluster struct {
	Data, Target *Bucket
	// RestoredAs names a cluster that came out of a backup, and is empty for others.
	RestoredAs string
	Logger     *slog.Logger
}

// Result counts what one run did.
type Result struct {
	Copied int
	Marked int
	Pruned int
}

func (r *Result) add(other Result) {
	r.Copied += other.Copied
	r.Marked += other.Marked
	r.Pruned += other.Pruned
}

// BackUp copies what is new, marks copies whose source went and prunes those marked longer than retention ago. Trouble
// with the templates holds no file up, but a bucket that lost them says nothing about which files were deleted.
func (c Cluster) BackUp(ctx context.Context, now time.Time, retention time.Duration) (Result, error) {
	result, err := c.backUpTemplates(ctx, now, retention)
	files, filesErr := c.backUpFiles(ctx, now, retention, errors.Is(err, ErrSourceLost))
	result.add(files)
	return result, errors.Join(err, filesErr)
}

// backUpTemplates also prunes background saves that a newer one replaced, and then the parts nothing names any more. A
// version that cannot be copied fails the run at its end, and holds nothing else up.
func (c Cluster) backUpTemplates(ctx context.Context, now time.Time, retention time.Duration) (Result, error) {
	source, before, err := listBoth(ctx, c.Data, c.Target, templateobjects.Prefix)
	if err != nil {
		return Result{}, err
	}
	var result Result
	copied, copyErr := copier{from: c.Data, to: c.Target, logger: c.Logger}.copyAll(ctx, source, before)
	result.Copied = copied
	copies, err := c.Target.List(ctx, templateobjects.Prefix)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	background, err := c.backgroundSaves(ctx, source, copies)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	if sourceLost(source, before, background) {
		return result, errors.Join(ErrSourceLost, copyErr)
	}
	marks, err := listMarks(ctx, c.Target, templateobjects.Prefix)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	plan := PlanPrune(source, copies, marks, background, now, retention)
	return result, errors.Join(copyErr, c.prune(ctx, unfinishedGroups(source, copies), plan, &result))
}

func (c Cluster) prune(ctx context.Context, unfinished map[string]bool, plan Plan, result *Result) error {
	// Their parts have to stay, and only a run that prunes a list looks for its parts.
	plan.Prune = slices.DeleteFunc(plan.Prune, func(key string) bool { return isList(key) && unfinished[groupOf(key)] })
	if err := c.carryOut(ctx, plan, result); err != nil {
		return err
	}
	return c.pruneParts(ctx, unfinished, plan.Prune)
}

func (c Cluster) carryOut(ctx context.Context, plan Plan, result *Result) error {
	if err := c.Target.putEmpty(ctx, markKeys(plan.Mark)); err != nil {
		return err
	}
	result.Marked = len(plan.Mark)
	// The copy goes before its mark, so a failed run leaves the mark to prune the copy next time.
	if err := c.Target.delete(ctx, plan.Prune); err != nil {
		return err
	}
	result.Pruned = len(plan.Prune)
	return c.Target.delete(ctx, markKeys(slices.Concat(plan.Prune, plan.Unmark)))
}

// Restore fills the bucket of a restored cluster, once: its values may stay in the install, and an upgrade must not
// bring back what was deleted since. The templates' mark in the target ends AwaitRestore too.
func (c Cluster) Restore(ctx context.Context) (Result, error) {
	templates, err := c.bringBackOnce(ctx, restoredPrefix, c.bringTemplatesBack)
	files, filesErr := c.bringBackOnce(ctx, filesRestoredPrefix, c.bringFilesBack)
	return Result{Copied: templates + files}, errors.Join(err, filesErr)
}

func (c Cluster) bringBackOnce(ctx context.Context, marks string, bringBack func(context.Context) (int, error)) (int, error) {
	mark := marks + c.RestoredAs
	if restored, err := c.Target.has(ctx, mark); err != nil || restored {
		return 0, err
	}
	copied, err := bringBack(ctx)
	if err != nil {
		return copied, err
	}
	return copied, c.Target.putEmpty(ctx, []string{mark})
}

// BringBack copies back what the data bucket lacks of the copies, templates first, since no server starts without them.
func (c Cluster) BringBack(ctx context.Context) (Result, error) {
	templates, err := c.bringTemplatesBack(ctx)
	files, filesErr := c.bringFilesBack(ctx)
	return Result{Copied: templates + files}, errors.Join(err, filesErr)
}

// bringTemplatesBack leaves a mark that tells the controller to look for versions that no backup had (D-0336).
func (c Cluster) bringTemplatesBack(ctx context.Context) (int, error) {
	copies, present, err := listBoth(ctx, c.Target, c.Data, templateobjects.Prefix)
	if err != nil {
		return 0, err
	}
	copied, err := copier{from: c.Target, to: c.Data, logger: c.Logger, bringsBack: true}.copyAll(ctx, copies, present)
	if err != nil {
		return copied, err
	}
	return copied, c.Data.putEmpty(ctx, []string{templateobjects.RestoredMark})
}

// AwaitRestore returns once a restored cluster has its templates back. A copy that ran before would take the bucket it is
// restored into for an emptied one.
func (c Cluster) AwaitRestore(ctx context.Context, interval time.Duration) error {
	for {
		if restored, err := c.Target.has(ctx, restoredPrefix+c.RestoredAs); err != nil || restored {
			return err
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("the templates of %s are not restored yet: %w", c.RestoredAs, ctx.Err())
		case <-time.After(interval):
		}
	}
}

func listBoth(ctx context.Context, from, to *Bucket, prefix string) ([]Object, []Object, error) {
	source, err := from.List(ctx, prefix)
	if err != nil {
		return nil, nil, err
	}
	target, err := to.List(ctx, prefix)
	if err != nil {
		return nil, nil, err
	}
	return source, target, nil
}

// listMarks returns the marks of the copies under prefix, keyed by the copy they mark.
func listMarks(ctx context.Context, target *Bucket, prefix string) ([]Object, error) {
	marks, err := target.List(ctx, markPrefix+prefix)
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
