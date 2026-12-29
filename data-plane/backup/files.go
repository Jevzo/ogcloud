package backup

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/casefileobjects"
)

// backedUpMark is an empty object in the data bucket. One that lacks it while copies exist is not the bucket they came
// from: it was lost, and has other things again soon, since the controller stores the runtime anew.
const backedUpMark = "backed-up"

// backUpFiles copies new files on moderation cases and keeps those that were deleted for the retention, as template
// versions. Nothing is marked or pruned where the bucket has lost what it held, or waits to get it back.
func (c Cluster) backUpFiles(ctx context.Context, now time.Time, retention time.Duration, lost bool) (Result, error) {
	copied, copyErr := copyFiles(ctx, c.Data, c.Target)
	result := Result{Copied: copied}
	if c.RestoredAs != "" {
		if restored, err := c.Target.has(ctx, filesRestoredPrefix+c.RestoredAs); err != nil || !restored {
			return result, errors.Join(copyErr, err)
		}
	}
	source, copies, err := listBoth(ctx, c.Data, c.Target, casefileobjects.Prefix)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	known, err := c.Data.has(ctx, backedUpMark)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	if !known {
		if err := c.Data.putEmpty(ctx, []string{backedUpMark}); err != nil {
			return result, errors.Join(copyErr, err)
		}
		if !lost && len(Missing(copies, source)) > 0 {
			return result, errors.Join(ErrSourceLost, copyErr)
		}
	}
	if lost {
		return result, copyErr
	}
	marks, err := listMarks(ctx, c.Target, casefileobjects.Prefix)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	return result, errors.Join(copyErr, c.carryOut(ctx, PlanPrune(source, copies, marks, nil, now, retention), &result))
}

// bringFilesBack also brings those that were deleted since they were copied; the cleanup takes them again.
func (c Cluster) bringFilesBack(ctx context.Context) (int, error) {
	copied, err := copyFiles(ctx, c.Target, c.Data)
	if err != nil {
		return copied, err
	}
	return copied, c.Data.putEmpty(ctx, []string{backedUpMark})
}

// copyFiles copies the files that to lacks and returns how many those were. One that cannot be copied keeps no other
// back, and one that was deleted meanwhile is no failure.
func copyFiles(ctx context.Context, from, to *Bucket) (int, error) {
	files, present, err := listBoth(ctx, from, to, casefileobjects.Prefix)
	if err != nil {
		return 0, err
	}
	copied := 0
	var failures []error
	for _, key := range Missing(files, present) {
		switch err := from.copyTo(ctx, key, to); {
		case errors.Is(err, errNotStored):
		case err != nil:
			failures = append(failures, err)
		default:
			copied++
		}
	}
	if len(failures) == 0 {
		return copied, nil
	}
	reasons := errors.Join(failures[:min(len(failures), namedFailures)]...)
	return copied, fmt.Errorf("%d of %d files on cases could not be copied: %w", len(failures), len(files), reasons)
}
