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

// networkBits is what an IPv6 provider gives a customer at least, 2^64 addresses to come from.
const networkBits = 64

// limiter tracks clients by address over every port they reach.
type limiter struct {
	open   int
	opened *tokenbucket.Buckets[netip.Addr]
	mu     sync.Mutex
	held   map[netip.Addr]int
}

func newLimiter(limits Limits) *limiter {
	return &limiter{open: limits.Open, opened: tokenbucket.NewBuckets[netip.Addr](limits.New), held: map[netip.Addr]int{}}
}

// acquire admits a new connection from addr and returns its release, or false when over a limit.
func (l *limiter) acquire(addr netip.Addr, now time.Time) (func(), bool) {
	if addr.Is6() {
		addr = netip.PrefixFrom(addr, networkBits).Masked().Addr()
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.held[addr] >= l.open || !l.opened.Take(addr, now) {
		return nil, false
	}
	l.held[addr]++
	return sync.OnceFunc(func() { l.release(addr) }), true
}

func (l *limiter) release(addr netip.Addr) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.held[addr]--
	if l.held[addr] == 0 {
		delete(l.held, addr)
	}
}
