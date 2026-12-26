package parallel

import (
	"context"
	"errors"
	"sync/atomic"
	"testing"
)

func TestEveryStepRunsOnceAndOnlySoManyAtATime(t *testing.T) {
	const width, count = 4, 200
	places := make(chan struct{}, width)
	ran := make([]atomic.Int64, count)
	err := Each(context.Background(), width, count, func(_ context.Context, i int) error {
		select {
		case places <- struct{}{}:
			defer func() { <-places }()
		default:
			t.Errorf("more than %d steps at once", width)
		}
		ran[i].Add(1)
		return nil
	})
	if err != nil {
		t.Fatalf("Each: %v", err)
	}
	for i := range ran {
		if ran[i].Load() != 1 {
			t.Errorf("step %d ran %d times", i, ran[i].Load())
		}
	}
}

func TestTheFirstFailureEndsTheOthers(t *testing.T) {
	failure := errors.New("no")
	var started atomic.Int64
	err := Each(context.Background(), 2, 1_000, func(ctx context.Context, i int) error {
		started.Add(1)
		if i == 0 {
			return failure
		}
		<-ctx.Done()
		return ctx.Err()
	})
	if !errors.Is(err, failure) || started.Load() > 3 {
		t.Errorf("Each = %v after %d steps", err, started.Load())
	}
}

func TestNothingStartsOnceTheTimeIsOver(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := Each(ctx, 2, 5, func(context.Context, int) error { t.Error("a step ran"); return nil }); !errors.Is(err, context.Canceled) {
		t.Errorf("Each = %v", err)
	}
	if err := Each(context.Background(), 2, 0, nil); err != nil {
		t.Errorf("nothing to do: %v", err)
	}
}
