package loadbalancer

import (
	"bufio"
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/netip"
	"time"

	"github.com/pires/go-proxyproto"
)

const (
	// Accept errors such as running out of file descriptors are retried after a pause.
	acceptBackoff = 50 * time.Millisecond
	proxyHeaderV2 = 2
	// The PROXY protocol's signatures, version 1 and version 2.
	proxyV1Signature = "PROXY "
	proxyV2Signature = "\r\n\r\n\x00\r\nQUIT\n"
)

// Options tune connections (D-0118).
type Options struct {
	HandshakeTimeout time.Duration
	MaxPacketBytes   int
	DialTimeout      time.Duration
	Limits           Limits
}

// Server accepts Minecraft clients.
type Server struct {
	pool    *Pool
	limiter *limiter
	options Options
	metrics *Metrics
	logger  *slog.Logger
	now     func() time.Time
	dialer  net.Dialer
}

// NewServer routes logins to proxies in pool.
func NewServer(pool *Pool, options Options, metrics *Metrics, logger *slog.Logger, now func() time.Time) (*Server, error) {
	limits := options.Limits
	if options.HandshakeTimeout <= 0 || options.DialTimeout <= 0 || options.MaxPacketBytes <= 0 ||
		limits.Open < 1 || limits.New.PerSecond <= 0 || limits.New.Burst < 1 {
		return nil, fmt.Errorf("load balancer options must be positive, with a burst of at least 1: %+v", options)
	}
	return &Server{pool: pool, limiter: newLimiter(limits), options: options, metrics: metrics, logger: logger, now: now}, nil
}

// ProxyPolicy requires a PROXY header from trusted networks, the cloud load balancer (D-0118). Other
// connections are taken as they are: no header is looked for, so their address is known at once for the
// per-IP limits, and a header they send fails the handshake like any other garbage.
func ProxyPolicy(trusted []netip.Prefix) proxyproto.ConnPolicyFunc {
	return func(options proxyproto.ConnPolicyOptions) (proxyproto.Policy, error) {
		addr := addrOf(options.Upstream)
		for _, prefix := range trusted {
			if prefix.Contains(addr) {
				return proxyproto.REQUIRE, nil
			}
		}
		return proxyproto.SKIP, nil
	}
}

// RequireProxyHeader is the policy of the port only Geyser pods reach: they name the player's address (D-0286).
func RequireProxyHeader(proxyproto.ConnPolicyOptions) (proxyproto.Policy, error) {
	return proxyproto.REQUIRE, nil
}

// Serve accepts Java clients until ctx ends.
func (s *Server) Serve(ctx context.Context, listener net.Listener) error {
	return s.accept(ctx, listener, s.handle)
}

// accept hands each connection to handle, which closes it, until ctx ends.
func (s *Server) accept(ctx context.Context, listener net.Listener, handle func(context.Context, net.Conn)) error {
	go func() {
		<-ctx.Done()
		_ = listener.Close()
	}()
	for {
		conn, err := listener.Accept()
		if ctx.Err() != nil {
			return nil
		}
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return fmt.Errorf("accept: %w", err)
			}
			s.logger.Warn("accept failed", "error", err)
			time.Sleep(acceptBackoff)
			continue
		}
		go handle(ctx, conn)
	}
}

// admit waits for a connection's first byte and checks its client's limits and PROXY header. It returns the reader
// that holds what already arrived and the release of the client's slot; the handshake's deadline stays set.
func (s *Server) admit(conn net.Conn) (*bufio.Reader, func(), bool) {
	if err := conn.SetDeadline(s.now().Add(s.options.HandshakeTimeout)); err != nil {
		return nil, nil, false
	}
	// With a PROXY header this is the client's address, read from the header.
	release, ok := s.limiter.acquire(addrOf(conn.RemoteAddr()), s.now())
	if !ok {
		s.metrics.outcome(outcomeLimited)
		return nil, nil, false
	}
	reader := bufio.NewReader(conn)
	_, err := reader.Peek(1)
	switch {
	case errors.Is(err, proxyproto.ErrNoProxyProtocol):
		s.misconfigured(conn, outcomeProxyHeaderMissing, "a PROXY header is required here and none came; does the load balancer in front send one?")
	case err != nil:
		s.metrics.outcome(outcomeMalformed)
	case untrustedProxyHeader(reader):
		s.misconfigured(conn, outcomeProxyHeaderUntrusted, "a PROXY header came from a network outside OGCLOUD_LB_TRUSTED_PROXIES")
	default:
		return reader, release, true
	}
	release()
	return nil, nil, false
}

// handle answers a status ping or hands a login to a proxy.
func (s *Server) handle(ctx context.Context, conn net.Conn) {
	defer func() { _ = conn.Close() }()
	reader, release, ok := s.admit(conn)
	if !ok {
		return
	}
	defer release()
	if first, err := reader.Peek(1); err != nil || first[0] == legacyPing {
		s.metrics.outcome(outcomeMalformed)
		return
	}
	id, payload, raw, err := readPacket(reader, s.options.MaxPacketBytes)
	var handshake Handshake
	if err == nil && id == packetHandshake {
		handshake, err = parseHandshake(payload)
	}
	if err != nil || id != packetHandshake {
		s.metrics.outcome(outcomeMalformed)
		return
	}
	switch handshake.NextState {
	case nextStatus:
		network, online, favicon := s.pool.Status()
		response, err := status(network, online, handshake.Protocol)
		if err == nil {
			response.Favicon = favicon
			err = answerStatus(reader, conn, response)
		}
		switch {
		case errors.Is(err, errEncode):
			s.metrics.outcome(outcomeStatusFailed)
			s.logger.Error("could not answer a status ping; are the controller's server-list texts valid JSON?", "error", err)
		case err != nil:
			s.metrics.outcome(outcomeMalformed)
		default:
			s.metrics.outcome(outcomeStatus)
		}
	case nextLogin, nextTransfer:
		s.login(ctx, conn, reader, handshake, raw)
	default:
		s.metrics.outcome(outcomeMalformed)
	}
}

// login connects the client to a proxy: a PROXY v2 header with the client's address, the handshake as
// sent, then both directions as they come.
func (s *Server) login(ctx context.Context, conn net.Conn, reader *bufio.Reader, handshake Handshake, raw []byte) {
	if !supported(handshake.Protocol) {
		s.refuse(conn, outcomeUnsupported, unsupportedVersionMessage)
		return
	}
	proxyID, address, err := s.pool.Select()
	if err != nil {
		s.refuse(conn, outcomeNoProxy, noProxyMessage)
		return
	}
	dialCtx, cancel := context.WithTimeout(ctx, s.options.DialTimeout)
	upstream, err := s.dialer.DialContext(dialCtx, "tcp", address)
	cancel()
	if err != nil {
		s.logger.Warn("proxy unreachable", "proxyId", proxyID, "error", err)
		s.refuse(conn, outcomeDialFailed, noProxyMessage)
		return
	}
	defer func() { _ = upstream.Close() }()
	header := proxyproto.HeaderProxyFromAddrs(proxyHeaderV2, conn.RemoteAddr(), conn.LocalAddr())
	if _, err := header.WriteTo(upstream); err != nil {
		s.refuse(conn, outcomeDialFailed, noProxyMessage)
		return
	}
	if _, err := upstream.Write(raw); err != nil {
		s.refuse(conn, outcomeDialFailed, noProxyMessage)
		return
	}
	if err := conn.SetDeadline(time.Time{}); err != nil {
		return
	}
	s.metrics.outcome(outcomeLogin)
	s.metrics.active.Inc()
	defer s.metrics.active.Dec()
	pipe(conn, reader, upstream)
}

// misconfigured counts and logs connections that point at wrong PROXY settings rather than at a bad client.
func (s *Server) misconfigured(conn net.Conn, outcome, problem string) {
	s.metrics.outcome(outcome)
	s.logger.Warn(problem, "remote", conn.RemoteAddr().String())
}

// untrustedProxyHeader looks at what already arrived without waiting for more: a PROXY header starts with
// one of two signatures, which no Minecraft handshake does.
func untrustedProxyHeader(reader *bufio.Reader) bool {
	arrived, _ := reader.Peek(min(reader.Buffered(), len(proxyV2Signature)))
	if len(arrived) < len(proxyV1Signature) {
		return false
	}
	return bytes.HasPrefix(arrived, []byte(proxyV1Signature)) || bytes.HasPrefix([]byte(proxyV2Signature), arrived)
}

func (s *Server) refuse(conn net.Conn, outcome, message string) {
	s.metrics.outcome(outcome)
	if err := refuseLogin(conn, message); err != nil {
		s.logger.Debug("refusal not sent", "outcome", outcome, "error", err)
	}
}

// pipe copies both ways until either side closes, then closes both.
func pipe(client net.Conn, fromClient io.Reader, upstream net.Conn) {
	done := make(chan struct{}, 2)
	go func() {
		_, _ = io.Copy(upstream, fromClient)
		done <- struct{}{}
	}()
	go func() {
		_, _ = io.Copy(client, upstream)
		done <- struct{}{}
	}()
	<-done
	_ = client.Close()
	_ = upstream.Close()
	<-done
}

// addrOf returns the IP of a TCP address; anything else shares the zero address.
func addrOf(addr net.Addr) netip.Addr {
	if tcp, ok := addr.(*net.TCPAddr); ok {
		return tcp.AddrPort().Addr().Unmap()
	}
	return netip.Addr{}
}
