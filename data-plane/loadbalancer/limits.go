package loadbalancer

import (
	"net/netip"
	"sync"
	"time"
)

// Limits bound what one client may hold and open (D-0118): an IPv4 address, or an IPv6 network.
type Limits struct {
	// Open connections per address.
	Open int
	// New connections per second per address, from a bucket of Burst tokens.
	Rate  float64
	Burst float64
}

type client struct {
	open     int
	tokens   float64
	refilled time.Time
}

const (
	sweepInterval = 10 * time.Second
	// networkBits is what an IPv6 provider gives a customer at least, 2^64 addresses to come from.
	networkBits = 64
)

// limiter tracks clients by address over every port they reach; idle ones are forgotten by sweep.
type limiter struct {
	limits Limits
	mu     sync.Mutex
	byAddr map[netip.Addr]*client
	swept  time.Time
}

func newLimiter(limits Limits) *limiter {
	return &limiter{limits: limits, byAddr: map[netip.Addr]*client{}}
}

// acquire admits a new connection from addr and returns its release, or false when over a limit.
func (l *limiter) acquire(addr netip.Addr, now time.Time) (func(), bool) {
	if addr.Is6() {
		addr = netip.PrefixFrom(addr, networkBits).Masked().Addr()
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if now.Sub(l.swept) >= sweepInterval {
		l.sweep(now)
	}
	c, ok := l.byAddr[addr]
	if !ok {
		c = &client{tokens: l.limits.Burst, refilled: now}
		l.byAddr[addr] = c
	}
	c.tokens = min(l.limits.Burst, c.tokens+now.Sub(c.refilled).Seconds()*l.limits.Rate)
	c.refilled = now
	if c.open >= l.limits.Open || c.tokens < 1 {
		return nil, false
	}
	c.tokens--
	c.open++
	var once sync.Once
	return func() {
		once.Do(func() {
			l.mu.Lock()
			defer l.mu.Unlock()
			c.open--
		})
	}, true
}

// sweep forgets clients without connections whose budget has refilled. The caller holds the lock.
func (l *limiter) sweep(now time.Time) {
	l.swept = now
	refill := time.Duration(l.limits.Burst / l.limits.Rate * float64(time.Second))
	for addr, c := range l.byAddr {
		if c.open == 0 && now.Sub(c.refilled) >= refill {
			delete(l.byAddr, addr)
		}
	}
}
