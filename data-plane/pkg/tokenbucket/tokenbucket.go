// Package tokenbucket limits how often something may happen.
package tokenbucket

import "time"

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
