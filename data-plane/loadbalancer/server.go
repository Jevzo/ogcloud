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
	"sync"
	"time"

	"github.com/pires/go-proxyproto"

	"github.com/jevzo/ogcloud/data-plane/pkg/connlimit"
	"github.com/jevzo/ogcloud/data-plane/pkg/logging"
)

const (
	// Accept errors such as running out of file descriptors are retried after a pause.
	acceptBackoff = 50 * time.Millisecond
	proxyHeaderV2 = 2
	// The PROXY protocol's signatures, version 1 and version 2.
	proxyV1Signature = "PROXY "
	proxyV2Signature = "\r\n\r\n\x00\r\nQUIT\n"
	// maxProxiesAsked bounds how long a player waits while proxies do not answer.
	maxProxiesAsked = 3
	// linger is how long a closing connection waits for the other side to have read the last words.
	linger = 2 * time.Second
	// geyserHeadStart is for Floodgate, which reads a handshake on a thread of its own: a login that arrives as it finishes
	// overtakes the handshake, and Velocity hangs up. Of 40,000 logins, 236 were lost without it and none with it.
	geyserHeadStart = 100 * time.Millisecond
)

// Options tune connections (D-0118).
type Options struct {
	HandshakeTimeout time.Duration
	MaxPacketBytes   int
	DialTimeout      time.Duration
	// How long a logged-in client may take nothing of what it was sent before it counts as gone.
	ClientTimeout time.Duration
	// Per client, see clientOf.
	Limits connlimit.Limits
}

// Server accepts Minecraft clients.
type Server struct {
	pool    *Pool
	limiter *connlimit.Limiter
	options Options
	metrics *Metrics
	logger  *slog.Logger
	// quiet logs what a stranger can cause over and over.
	quiet  *logging.Quiet
	now    func() time.Time
	pause  func(time.Duration)
	dialer net.Dialer
	// open counts the connections that are still served.
	open sync.WaitGroup
}

// NewServer routes logins to proxies in pool.
func NewServer(pool *Pool, options Options, metrics *Metrics, logger *slog.Logger, now func() time.Time) (*Server, error) {
	limits := options.Limits
	if options.HandshakeTimeout <= 0 || options.DialTimeout <= 0 || options.ClientTimeout <= 0 || options.MaxPacketBytes <= 0 ||
		limits.Open < 1 || limits.New.PerSecond <= 0 || limits.New.Burst < 1 {
		return nil, fmt.Errorf("load balancer options must be positive, with a burst of at least 1: %+v", options)
	}
	return &Server{
		pool: pool, limiter: connlimit.New(limits), options: options, metrics: metrics,
		logger: logger, quiet: logging.NewQuiet(logger, now), now: now, pause: time.Sleep,
	}, nil
}

// ProxyPolicy requires a PROXY header from trusted networks, the cloud load balancer (D-0118). Other
// connections are taken as they are: no header is looked for, so their address is known at once for the
// per-IP limits, and a header they send fails the handshake like any other garbage.
func ProxyPolicy(trusted []netip.Prefix) proxyproto.ConnPolicyFunc {
	return func(options proxyproto.ConnPolicyOptions) (proxyproto.Policy, error) {
		addr := connlimit.AddrOf(options.Upstream)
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

// Serve accepts Java clients until ctx ends; the connections it took by then go on, see Drain.
func (s *Server) Serve(ctx context.Context, listener net.Listener) error {
	return s.accept(ctx, listener, func(ctx context.Context, conn net.Conn) { s.handle(ctx, conn, 0) })
}

// ServeGeyser is Serve for the port that only Geyser reaches, whose handshakes get a head start.
func (s *Server) ServeGeyser(ctx context.Context, listener net.Listener) error {
	return s.accept(ctx, listener, func(ctx context.Context, conn net.Conn) { s.handle(ctx, conn, geyserHeadStart) })
}

// Drain waits until the last connection ended, or for ctx's end. It is for after Serve, when nobody new comes any more.
func (s *Server) Drain(ctx context.Context) {
	ended := make(chan struct{})
	go func() {
		s.open.Wait()
		close(ended)
	}()
	select {
	case <-ended:
	case <-ctx.Done():
	}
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
			if err == nil {
				_ = conn.Close()
			}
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
		// A connection outlives the listener: whoever got in stays, even when this process is told to stop.
		s.open.Go(func() { handle(context.WithoutCancel(ctx), conn) })
	}
}

// admit waits for a connection's first byte and checks its client's limits and PROXY header. It returns the reader
// that holds what already arrived and the release of the client's slot; the handshake's deadline stays set.
func (s *Server) admit(conn net.Conn) (*bufio.Reader, func(), bool) {
	if err := conn.SetDeadline(s.now().Add(s.options.HandshakeTimeout)); err != nil {
		return nil, nil, false
	}
	// With a PROXY header this is the client's address, read from the header.
	release, ok := s.limiter.Acquire(clientOf(connlimit.AddrOf(conn.RemoteAddr())), s.now())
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
	case startsWithProxyHeader(reader) && namedByProxy(conn):
		// The settings are right: the client itself sent a second one.
		s.metrics.outcome(outcomeMalformed)
	case startsWithProxyHeader(reader):
		s.misconfigured(conn, outcomeProxyHeaderUntrusted, "a PROXY header came from a network outside OGCLOUD_LB_TRUSTED_PROXIES")
	default:
		return reader, release, true
	}
	release()
	return nil, nil, false
}

// handle answers a status ping or hands a login to a proxy, its handshake ahead of the rest by headStart.
func (s *Server) handle(ctx context.Context, conn net.Conn, headStart time.Duration) {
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
		s.login(ctx, conn, reader, handshake, raw, headStart)
	default:
		s.metrics.outcome(outcomeMalformed)
	}
}

// login connects the client to a proxy: a PROXY v2 header with the client's address, the handshake as
// sent, then, after its head start, both directions as they come.
func (s *Server) login(
	ctx context.Context, conn net.Conn, reader *bufio.Reader, handshake Handshake, raw []byte, headStart time.Duration,
) {
	if !supported(handshake.Protocol) {
		s.refuse(conn, outcomeUnsupported, unsupportedVersionMessage)
		return
	}
	upstream, taken, refusal := s.reachProxy(ctx, conn, raw)
	if upstream == nil {
		s.refuse(conn, refusal, noProxyMessage)
		return
	}
	defer s.pool.Ended(taken)
	defer func() { _ = upstream.Close() }()
	if err := conn.SetDeadline(time.Time{}); err != nil {
		return
	}
	if err := dropWhenSilent(rawOf(conn), s.options.ClientTimeout); err != nil {
		s.quiet.Warn("silence", "a player who is gone will hold their place for minutes", "error", err)
	}
	s.metrics.outcome(outcomeLogin)
	s.metrics.active.Inc()
	defer s.metrics.active.Dec()
	s.pause(headStart)
	pipe(conn, reader, upstream)
}

// reachProxy hands the login to a proxy, one after the other until one takes it; without any it returns the outcome.
func (s *Server) reachProxy(ctx context.Context, conn net.Conn, raw []byte) (net.Conn, *Pick, string) {
	var tried []string
	for range maxProxiesAsked {
		login, err := s.pool.Select(s.now(), tried...)
		if err != nil {
			break
		}
		upstream, err := s.handOver(ctx, conn, login.address, raw)
		if err == nil {
			return upstream, login, ""
		}
		s.quiet.Warn(login.id, "proxy unreachable", "proxyId", login.id, "error", err)
		s.pool.Unreachable(login, s.now())
		tried = append(tried, login.id)
	}
	if len(tried) == 0 {
		return nil, nil, outcomeNoProxy
	}
	return nil, nil, outcomeDialFailed
}

// handOver connects to a proxy and sends it the client's address and handshake.
func (s *Server) handOver(ctx context.Context, conn net.Conn, address string, raw []byte) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(ctx, s.options.DialTimeout)
	defer cancel()
	upstream, err := s.dialer.DialContext(ctx, "tcp", address)
	if err != nil {
		return nil, fmt.Errorf("dial: %w", err)
	}
	header, err := proxyproto.HeaderProxyFromAddrs(proxyHeaderV2, conn.RemoteAddr(), conn.LocalAddr()).Format()
	if err == nil {
		_, err = upstream.Write(append(header, raw...))
	}
	if err != nil {
		_ = upstream.Close()
		return nil, fmt.Errorf("hand over: %w", err)
	}
	return upstream, nil
}

// misconfigured counts and logs connections that point at wrong PROXY settings rather than at a bad client.
func (s *Server) misconfigured(conn net.Conn, outcome, problem string) {
	s.metrics.outcome(outcome)
	s.quiet.Warn(outcome, problem, "remote", conn.RemoteAddr().String())
}

// startsWithProxyHeader looks at what already arrived without waiting for more: a PROXY header starts with one of two
// signatures, which no Minecraft handshake does.
func startsWithProxyHeader(reader *bufio.Reader) bool {
	arrived, _ := reader.Peek(min(reader.Buffered(), len(proxyV2Signature)))
	if len(arrived) < len(proxyV1Signature) {
		return false
	}
	return bytes.HasPrefix(arrived, []byte(proxyV1Signature)) || bytes.HasPrefix([]byte(proxyV2Signature), arrived)
}

// namedByProxy tells whether a trusted PROXY header came with the connection.
func namedByProxy(conn net.Conn) bool {
	named, ok := conn.(*proxyproto.Conn)
	return ok && named.ProxyHeader() != nil
}

// refuse sends the reason and closes the connection. Asking the proxies may have used up the handshake's time before.
func (s *Server) refuse(conn net.Conn, outcome, message string) {
	s.metrics.outcome(outcome)
	err := conn.SetDeadline(s.now().Add(s.options.HandshakeTimeout))
	if err == nil {
		err = refuseLogin(conn, message)
	}
	if err != nil {
		s.logger.Debug("refusal not sent", "outcome", outcome, "error", err)
		return
	}
	hangUp(conn)
	drainAndClose(conn)
}

// pipe copies both ways until either side closes. What the proxy sent last, such as a kick's reason, still arrives.
func pipe(client net.Conn, fromClient io.Reader, upstream net.Conn) {
	ended := make(chan struct{})
	go func() {
		defer close(ended)
		_, _ = io.Copy(upstream, fromClient)
		hangUp(upstream)
		// Whoever left may not read any more either, and must not keep the proxy's last words waiting.
		_ = client.SetWriteDeadline(time.Now().Add(linger))
	}()
	_, _ = io.Copy(client, upstream)
	hangUp(client)
	<-ended
	drainAndClose(client)
	_ = upstream.Close()
}

// hangUp ends the sending half; the other side has a moment to read what came last and to close as well.
func hangUp(conn net.Conn) {
	half, ok := rawOf(conn).(interface{ CloseWrite() error })
	if !ok || half.CloseWrite() != nil || conn.SetReadDeadline(time.Now().Add(linger)) != nil {
		_ = conn.Close()
	}
}

// drainAndClose reads until the other side closed too. Closed with something unread, a connection is reset, and a reset
// can take away what the other side has not read yet.
func drainAndClose(conn net.Conn) {
	_, _ = io.Copy(io.Discard, conn)
	_ = conn.Close()
}

func rawOf(conn net.Conn) net.Conn {
	if named, ok := conn.(*proxyproto.Conn); ok {
		return named.Raw()
	}
	return conn
}
