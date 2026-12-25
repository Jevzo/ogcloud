package loadbalancer

import "net/netip"

// networkBits is what an IPv6 provider gives a customer at least, 2^64 addresses to come from.
const networkBits = 64

// clientOf is what the limits count (D-0118): an IPv4 address, or an IPv6 network.
func clientOf(addr netip.Addr) netip.Addr {
	if addr.Is6() {
		return netip.PrefixFrom(addr, networkBits).Masked().Addr()
	}
	return addr
}
