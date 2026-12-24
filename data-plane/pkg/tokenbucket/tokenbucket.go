// Package tokenbucket limits how often something may happen.
package tokenbucket

import (
	"sync"
	"time"
)

// Limits are a bucket's size and how fast it refills.
type Limits struct {
	Burst     float64
	PerSecond float64
}

// Bucket holds the tokens left; the zero Bucket is full. Its owner guards it against concurrent use.
type Bucket struct {
	tokens   float64
	refilled time.Time
}

// Take refills the bucket and spends a token; false when none is left.
func (b *Bucket) Take(limits Limits, now time.Time) bool {
	if b.refilled.IsZero() {
		b.tokens = limits.Burst
	} else {
		b.tokens = min(limits.Burst, b.tokens+now.Sub(b.refilled).Seconds()*limits.PerSecond)
	}
	b.refilled = now
	if b.tokens < 1 {
		return false
	}
	b.tokens--
	return true
}

// Idle is true once the bucket has had the time to fill up since the last Take, so forgetting it changes nothing.
func (b *Bucket) Idle(limits Limits, now time.Time) bool {
	return now.Sub(b.refilled).Seconds()*limits.PerSecond >= limits.Burst
}

const sweepInterval = 10 * time.Second

// Buckets keeps a bucket per key and forgets those that have filled up again. Safe for concurrent use.
type Buckets[K comparable] struct {
	limits Limits
	mu     sync.Mutex
	byKey  map[K]*Bucket
	swept  time.Time
}

// NewBuckets returns buckets that all have the same limits.
func NewBuckets[K comparable](limits Limits) *Buckets[K] {
	return &Buckets[K]{limits: limits, byKey: map[K]*Bucket{}}
}

// Take spends a token of key's bucket; false when none is left.
func (b *Buckets[K]) Take(key K, now time.Time) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	if now.Sub(b.swept) >= sweepInterval {
		b.sweep(now)
	}
	bucket, ok := b.byKey[key]
	if !ok {
		bucket = &Bucket{}
		b.byKey[key] = bucket
	}
	return bucket.Take(b.limits, now)
}

func (b *Buckets[K]) sweep(now time.Time) {
	b.swept = now
	for key, bucket := range b.byKey {
		if bucket.Idle(b.limits, now) {
			delete(b.byKey, key)
		}
	}
}
