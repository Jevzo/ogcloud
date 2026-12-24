package tokenbucket

import (
	"testing"
	"time"
)

func TestABucketAllowsItsBurstThenItsRate(t *testing.T) {
	limits := Limits{Burst: 2, PerSecond: 0.5}
	start := time.Date(2026, 12, 24, 12, 0, 0, 0, time.UTC)
	var bucket Bucket

	for _, step := range []struct {
		after time.Duration
		want  bool
	}{
		{0, true}, {0, true}, {0, false},
		{time.Second, false},
		{2 * time.Second, true}, {2 * time.Second, false},
		{time.Hour, true}, {time.Hour, true}, {time.Hour, false},
	} {
		if got := bucket.Take(limits, start.Add(step.after)); got != step.want {
			t.Errorf("Take after %s = %v, want %v", step.after, got, step.want)
		}
	}
}

func TestABucketIsIdleOnceFullAgain(t *testing.T) {
	limits := Limits{Burst: 2, PerSecond: 0.5}
	start := time.Date(2026, 12, 24, 12, 0, 0, 0, time.UTC)
	var bucket Bucket
	bucket.Take(limits, start)

	if bucket.Idle(limits, start.Add(3*time.Second)) {
		t.Error("idle before it could be full")
	}
	if !bucket.Idle(limits, start.Add(4*time.Second)) {
		t.Error("not idle after the time it takes to fill")
	}
}

func TestBucketsLimitEachKeyAndForgetTheFullOnes(t *testing.T) {
	buckets := NewBuckets[string](Limits{Burst: 2, PerSecond: 0.1})
	start := time.Date(2026, 12, 24, 12, 0, 0, 0, time.UTC)

	for _, step := range []struct {
		key  string
		want bool
	}{{"a", true}, {"a", true}, {"a", false}, {"b", true}} {
		if got := buckets.Take(step.key, start); got != step.want {
			t.Errorf("Take(%s) = %v, want %v", step.key, got, step.want)
		}
	}
	// By then a and b have filled up again.
	buckets.Take("c", start.Add(20*time.Second))
	if len(buckets.byKey) != 1 {
		t.Errorf("tracks %d keys, want only c", len(buckets.byKey))
	}
}
