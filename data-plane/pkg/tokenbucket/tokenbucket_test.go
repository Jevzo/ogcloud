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

	if bucket.Idle(limits, start.Add(time.Second)) {
		t.Error("idle before it was full")
	}
	if !bucket.Idle(limits, start.Add(2*time.Second)) {
		t.Error("not idle after the time it takes to fill")
	}
}

func TestReservingPastTheBurstWaitsForTheRate(t *testing.T) {
	limits := Limits{Burst: 2, PerSecond: 0.5}
	start := time.Date(2026, 12, 24, 12, 0, 0, 0, time.UTC)
	var bucket Bucket

	for _, step := range []struct{ after, want time.Duration }{
		{0, 0}, {0, 0}, {0, 2 * time.Second}, {0, 4 * time.Second},
		{4 * time.Second, 2 * time.Second},
	} {
		if got := bucket.Reserve(limits, start.Add(step.after)); got != step.want {
			t.Errorf("Reserve after %s = %s, want %s", step.after, got, step.want)
		}
	}
	// Three tokens are owed and two fill it up.
	if bucket.Idle(limits, start.Add(9*time.Second)) || !bucket.Idle(limits, start.Add(10*time.Second)) {
		t.Error("what is owed does not count when it fills up")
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
