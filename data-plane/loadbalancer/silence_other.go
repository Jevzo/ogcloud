//go:build !linux

package loadbalancer

import (
	"net"
	"time"
)

// dropWhenSilent does nothing here: only Linux can do this, and the load balancer only ever runs there.
func dropWhenSilent(net.Conn, time.Duration) error { return nil }
