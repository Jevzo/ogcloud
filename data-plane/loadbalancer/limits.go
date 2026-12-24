package loadbalancer

import (
	"net/netip"
	"sync"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

// Limits bound what one client may hold and open (D-0118): an IPv4 address, or an IPv6 network.
type Limits struct {
	// Open connections per address.
	Open int
	// New connections per address.
	New tokenbucket.Limits
}

type client struct {
	open   int
	opened tokenbucket.Bucket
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
		c = &client{}
		l.byAddr[addr] = c
	}
	if c.open >= l.limits.Open || !c.opened.Take(l.limits.New, now) {
		return nil, false
	}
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
	for addr, c := range l.byAddr {
		if c.open == 0 && c.opened.Idle(l.limits.New, now) {
			delete(l.byAddr, addr)
		}
	}
}
