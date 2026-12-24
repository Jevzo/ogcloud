// Package sessionkeepalive holds the keepalive timing of node sessions, generated, and what Go clients do with it.
package sessionkeepalive

import (
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/keepalive"
)

// Pinging keeps a client's connection under watch. A machine that loses its power closes nothing, and without pings the
// client goes on using the connection until TCP gives up, a quarter of an hour later.
func Pinging() grpc.DialOption {
	return grpc.WithKeepaliveParams(keepalive.ClientParameters{
		Time:                PingSeconds * time.Second,
		Timeout:             PongTimeoutSeconds * time.Second,
		PermitWithoutStream: true,
	})
}
