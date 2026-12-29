package backup

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/casefileobjects"
)

// backUpFiles copies new files on moderation cases and keeps those that were deleted for the retention, as template
// versions. Nothing is marked or pruned where the bucket has lost what it held.
func (c Cluster) backUpFiles(ctx context.Context, now time.Time, retention time.Duration, lost bool) (Result, error) {
	copied, copyErr := copyFiles(ctx, c.Data, c.Target)
	result := Result{Copied: copied}
	if lost {
		return result, copyErr
	}
	source, copies, err := listBoth(ctx, c.Data, c.Target, casefileobjects.Prefix)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	if len(source) == 0 && len(copies) > 0 {
		// Every file may have been deleted, but a bucket without anything at all is not the one they were in.
		empty, err := c.Data.empty(ctx)
		if err != nil {
			return result, errors.Join(copyErr, err)
		}
		if empty {
			return result, ErrSourceLost
		}
	}
	marks, err := listMarks(ctx, c.Target, casefileobjects.Prefix)
	if err != nil {
		return result, errors.Join(copyErr, err)
	}
	return result, errors.Join(copyErr, c.carryOut(ctx, PlanPrune(source, copies, marks, nil, now, retention), &result))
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
