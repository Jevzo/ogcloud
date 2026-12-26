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
	b.refill(limits, now)
	if b.tokens < 1 {
		return false
	}
	b.tokens--
	return true
}

// Reserve spends a token whether or not one is left, and returns how long the caller has to wait for it.
func (b *Bucket) Reserve(limits Limits, now time.Time) time.Duration {
	b.refill(limits, now)
	b.tokens--
	return time.Duration(max(0, -b.tokens) / limits.PerSecond * float64(time.Second))
}

func (b *Bucket) refill(limits Limits, now time.Time) {
	if b.refilled.IsZero() {
		b.tokens = limits.Burst
	} else {
		b.tokens = b.at(limits, now)
	}
	b.refilled = now
}

func (b *Bucket) at(limits Limits, now time.Time) float64 {
	return min(limits.Burst, b.tokens+now.Sub(b.refilled).Seconds()*limits.PerSecond)
}

// Idle is true once the bucket has filled up again, so forgetting it changes nothing.
func (b *Bucket) Idle(limits Limits, now time.Time) bool {
	return b.at(limits, now) >= limits.Burst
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
	return b.of(key, now).Take(b.limits, now)
}

// Reserve spends a token of key's bucket and returns how long the caller has to wait for it.
func (b *Buckets[K]) Reserve(key K, now time.Time) time.Duration {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.of(key, now).Reserve(b.limits, now)
}

func (b *Buckets[K]) of(key K, now time.Time) *Bucket {
	if now.Sub(b.swept) >= sweepInterval {
		b.sweep(now)
	}
	bucket, ok := b.byKey[key]
	if !ok {
		bucket = &Bucket{}
		b.byKey[key] = bucket
	}
	return bucket
}

func (b *Buckets[K]) sweep(now time.Time) {
	b.swept = now
	for key, bucket := range b.byKey {
		if bucket.Idle(b.limits, now) {
			delete(b.byKey, key)
		}
	}
}
