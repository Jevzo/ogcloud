package loadbalancer

import (
	"fmt"
	"net"
	"runtime"
	"syscall"
	"time"
)

// tcpUserTimeout is Linux's TCP_USER_TIMEOUT, which package syscall does not name.
const tcpUserTimeout = 18

// dropWhenSilent has the kernel end conn once the other side has taken nothing of what was sent for timeout. By itself
// it keeps trying for about 15 minutes, in which a player who is gone holds their place. Only Linux can do this.
func dropWhenSilent(conn net.Conn, timeout time.Duration) error {
	socket, ok := conn.(syscall.Conn)
	if !ok || runtime.GOOS != "linux" {
		return nil
	}
	raw, err := socket.SyscallConn()
	if err != nil {
		return fmt.Errorf("reach the socket: %w", err)
	}
	var failed error
	err = raw.Control(func(fd uintptr) {
		failed = syscall.SetsockoptInt(int(fd), syscall.IPPROTO_TCP, tcpUserTimeout, int(timeout.Milliseconds()))
	})
	if err == nil {
		err = failed
	}
	if err != nil {
		return fmt.Errorf("set TCP_USER_TIMEOUT: %w", err)
	}
	return nil
}
