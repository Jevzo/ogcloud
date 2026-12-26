// Package parallel runs the same step for many things at once.
package parallel

import (
	"context"
	"sync"
	"sync/atomic"
)

// Each runs step for 0 to count-1, at most width at a time. The first failure ends the context of the others, and no
// further step starts; it is what Each returns, once all that ran are done.
func Each(ctx context.Context, width, count int, step func(ctx context.Context, i int) error) error {
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	var next atomic.Int64
	var workers sync.WaitGroup
	for range min(width, count) {
		workers.Go(func() {
			for i := int(next.Add(1)) - 1; i < count && ctx.Err() == nil; i = int(next.Add(1)) - 1 {
				if err := step(ctx, i); err != nil {
					cancel(err)
				}
			}
		})
	}
	workers.Wait()
	return context.Cause(ctx) //nolint:wrapcheck // the step's own error, or why ctx ended.
}
