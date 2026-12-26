package connlimit

import (
	"net"
	"net/netip"
	"testing"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

func TestAddressesAreLimitedOnTheirOwn(t *testing.T) {
	now := time.Date(2026, 11, 2, 12, 0, 0, 0, time.UTC)
	limiter := New(Limits{Open: 2, New: tokenbucket.Limits{Burst: 3, PerSecond: 1}})
	addr, other := netip.MustParseAddr("203.0.113.7"), netip.MustParseAddr("203.0.113.8")

	release, ok := limiter.Acquire(addr, now)
	_, second := limiter.Acquire(addr, now)
	_, third := limiter.Acquire(addr, now)
	if !ok || !second || third {
		t.Fatalf("open limit: %v %v %v", ok, second, third)
	}
	release()
	release()
	if _, ok := limiter.Acquire(addr, now); !ok {
		t.Fatal("a released connection still counts")
	}
	if _, ok := limiter.Acquire(addr, now); ok {
		t.Fatal("the burst of 3 was exceeded")
	}
	if _, ok := limiter.Acquire(other, now); !ok {
		t.Fatal("another address was limited")
	}
}

func TestReleasedAddressesAreForgotten(t *testing.T) {
	limiter := New(Limits{Open: 2, New: tokenbucket.Limits{Burst: 3, PerSecond: 1}})
	release, _ := limiter.Acquire(netip.MustParseAddr("203.0.113.7"), time.Unix(0, 0))

	release()

	if len(limiter.held) != 0 {
		t.Errorf("still tracks %v", limiter.held)
	}
}

func TestAddrOf(t *testing.T) {
	if got := AddrOf(&net.TCPAddr{IP: net.ParseIP("::ffff:203.0.113.7"), Port: 1}); got != netip.MustParseAddr("203.0.113.7") {
		t.Errorf("an IPv4 address written as IPv6 = %v", got)
	}
	if got := AddrOf(&net.UnixAddr{}); got.IsValid() {
		t.Errorf("a socket file = %v", got)
	}
}
