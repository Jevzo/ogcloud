// Package connlimit limits how many connections one address holds and opens.
package connlimit

import (
	"net"
	"net/netip"
	"sync"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

// Limits bound what one address may hold and open.
type Limits struct {
	// Open connections per address.
	Open int
	// New connections per address.
	New tokenbucket.Limits
}

// Limiter tracks connections by address, over every port it is asked for. Safe for concurrent use.
type Limiter struct {
	open   int
	opened *tokenbucket.Buckets[netip.Addr]
	mu     sync.Mutex
	held   map[netip.Addr]int
}

// New returns a limiter that has seen nobody yet.
func New(limits Limits) *Limiter {
	return &Limiter{open: limits.Open, opened: tokenbucket.NewBuckets[netip.Addr](limits.New), held: map[netip.Addr]int{}}
}

// Acquire admits a new connection from addr and returns its release, or false when over a limit.
func (l *Limiter) Acquire(addr netip.Addr, now time.Time) (func(), bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.held[addr] >= l.open || !l.opened.Take(addr, now) {
		return nil, false
	}
	l.held[addr]++
	return sync.OnceFunc(func() { l.release(addr) }), true
}

func (l *Limiter) release(addr netip.Addr) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.held[addr]--
	if l.held[addr] == 0 {
		delete(l.held, addr)
	}
}

// AddrOf returns a TCP connection's address, or the zero Addr for any other kind.
func AddrOf(addr net.Addr) netip.Addr {
	if tcp, ok := addr.(*net.TCPAddr); ok {
		return tcp.AddrPort().Addr().Unmap()
	}
	return netip.Addr{}
}
