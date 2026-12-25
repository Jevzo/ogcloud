package loadbalancer

import (
	"bufio"
	"bytes"
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"slices"
	"sync"
	"sync/atomic"
	"time"
)

// maxSignalBytes bounds a join's offer and its answer; both are a few kilobytes of SDP.
const maxSignalBytes = 64 << 10

// maxGeysersAsked bounds how long a client waits while Geysers do not answer.
const maxGeysersAsked = 3

const headerContentType = "Content-Type"

// tlsHandshake is the first byte of a TLS connection, which no HTTP request starts with.
const tlsHandshake = 0x16

// Bedrock says where Bedrock clients' joins go (D-0286). A join is HTTP: the client posts an offer, and the answer
// names the UDP address of the Geyser that made it, where the game itself is played.
type Bedrock struct {
	// Geysers finds the host:port of each Geyser that takes joins now.
	Geysers func(context.Context) ([]string, error)
	// TLS serves HTTPS beside plain HTTP, where players confirm the server's key once.
	TLS *tls.Config
}

// GeysersBehind looks the host of a headless Service up on every call, so Geysers come and go without a restart here,
// which would drop every player.
func GeysersBehind(address string, lookup func(context.Context, string) ([]string, error)) (func(context.Context) ([]string, error), error) {
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return nil, fmt.Errorf("address of the Geysers: %w", err)
	}
	return func(ctx context.Context) ([]string, error) {
		addresses, err := lookup(ctx, host)
		if err != nil {
			return nil, err
		}
		geysers := make([]string, 0, len(addresses))
		for _, address := range addresses {
			geysers = append(geysers, net.JoinHostPort(address, port))
		}
		// DNS shuffles its answers, while joins are spread by position.
		slices.Sort(geysers)
		return geysers, nil
	}, nil
}

// ServeBedrock passes Bedrock clients' server list requests and joins on to a Geyser until ctx ends.
func (s *Server) ServeBedrock(ctx context.Context, listener net.Listener, bedrock Bedrock) error {
	admitted := &admittedListener{addr: listener.Addr(), conns: make(chan net.Conn), closed: make(chan struct{})}
	web := &http.Server{
		Handler:     s.joins(bedrock.Geysers),
		ReadTimeout: s.options.HandshakeTimeout,
		// The lookup, every Geyser asked, and the answer's way back.
		WriteTimeout:   s.options.HandshakeTimeout + (maxGeysersAsked+2)*s.options.DialTimeout,
		MaxHeaderBytes: s.options.MaxPacketBytes,
		// Clients that hang up or fail the TLS handshake are everyday noise.
		ErrorLog: slog.NewLogLogger(s.logger.Handler(), slog.LevelDebug),
	}
	// A connection takes one of its client's slots, so it ends with its answer.
	web.SetKeepAlivesEnabled(false)
	defer func() {
		// Joins under way get their answer.
		ending, cancel := context.WithTimeout(context.WithoutCancel(ctx), web.WriteTimeout)
		defer cancel()
		if web.Shutdown(ending) != nil {
			_ = web.Close()
		}
	}()
	go func() { _ = web.Serve(admitted) }()
	return s.accept(ctx, listener, func(_ context.Context, conn net.Conn) {
		reader, release, ok := s.admit(conn)
		if !ok || conn.SetDeadline(time.Time{}) != nil {
			_ = conn.Close()
			return
		}
		var client net.Conn = &admittedConn{Conn: conn, reader: reader, release: release}
		// Clients whose HTTPS attempt fails, as on an expired certificate, join over plain HTTP on the same port.
		if first, err := reader.Peek(1); bedrock.TLS != nil && err == nil && first[0] == tlsHandshake {
			client = tls.Server(client, bedrock.TLS)
		}
		admitted.hand(client)
	})
}

// joins answers the two requests of a join and nothing else, so no other path of Geyser's is public.
func (s *Server) joins(geysers func(context.Context) ([]string, error)) http.Handler {
	forward := &forwarder{
		server:  s,
		geysers: geysers,
		// One connection per request: a kept one may lead to a pod that has just been replaced.
		transport: &http.Transport{DisableKeepAlives: true, DisableCompression: true},
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /v1/join", func(w http.ResponseWriter, r *http.Request) {
		forward.send(w, r, outcomeBedrockStatus, "/v1/join")
	})
	mux.HandleFunc("POST /v1/join/{id}", func(w http.ResponseWriter, r *http.Request) {
		forward.send(w, r, outcomeBedrockJoin, "/v1/join/"+url.PathEscape(r.PathValue("id")))
	})
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		s.metrics.outcome(outcomeMalformed)
		http.NotFound(w, r)
	})
	return mux
}

type forwarder struct {
	server    *Server
	geysers   func(context.Context) ([]string, error)
	transport *http.Transport
	next      atomic.Uint64
}

// send asks one Geyser after the other, starting with another one each time, until one answers.
func (f *forwarder) send(w http.ResponseWriter, r *http.Request, outcome, path string) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxSignalBytes))
	if err != nil {
		f.server.metrics.outcome(outcomeMalformed)
		status := http.StatusBadRequest
		if tooLarge := (*http.MaxBytesError)(nil); errors.As(err, &tooLarge) {
			status = http.StatusRequestEntityTooLarge
		}
		http.Error(w, http.StatusText(status), status)
		return
	}
	geysers, err := f.find(r.Context())
	if err != nil && r.Context().Err() == nil {
		f.server.logger.Warn("no Geyser found", "error", err)
	}
	first := f.next.Add(1)
	for i := range uint64(min(len(geysers), maxGeysersAsked)) {
		geyser := geysers[(first+i)%uint64(len(geysers))]
		answer, err := f.ask(r, geyser, path, body)
		if r.Context().Err() != nil {
			break
		}
		if err != nil {
			f.server.logger.Warn("Geyser did not answer", "geyser", geyser, "error", err)
			continue
		}
		f.server.metrics.outcome(outcome)
		if answer.contentType != "" {
			w.Header().Set(headerContentType, answer.contentType)
		}
		w.WriteHeader(answer.status)
		_, _ = w.Write(answer.body)
		return
	}
	// A client that hung up says nothing about the Geysers.
	if r.Context().Err() != nil {
		return
	}
	f.server.metrics.outcome(outcomeNoGeyser)
	http.Error(w, http.StatusText(http.StatusServiceUnavailable), http.StatusServiceUnavailable)
}

func (f *forwarder) find(ctx context.Context) ([]string, error) {
	ctx, cancel := context.WithTimeout(ctx, f.server.options.DialTimeout)
	defer cancel()
	return f.geysers(ctx)
}

type geyserAnswer struct {
	status      int
	contentType string
	body        []byte
}

// ask sends only what a join needs. The client's address is the connection's, never one the client claims.
func (f *forwarder) ask(r *http.Request, geyser, path string, body []byte) (geyserAnswer, error) {
	ctx, cancel := context.WithTimeout(r.Context(), f.server.options.DialTimeout)
	defer cancel()
	target := "http://" + geyser + path
	if r.URL.RawQuery != "" {
		target += "?" + r.URL.RawQuery
	}
	request, err := http.NewRequestWithContext(ctx, r.Method, target, bytes.NewReader(body)) //nolint:gosec // G704: the host is one of the operator's Geysers, the path escaped.
	if err != nil {
		return geyserAnswer{}, fmt.Errorf("build request: %w", err)
	}
	if contentType := r.Header.Get(headerContentType); contentType != "" {
		request.Header.Set(headerContentType, contentType)
	}
	client, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return geyserAnswer{}, fmt.Errorf("client address: %w", err)
	}
	request.Header.Set("X-Forwarded-For", client)
	response, err := f.transport.RoundTrip(request)
	if err != nil {
		return geyserAnswer{}, fmt.Errorf("ask: %w", err)
	}
	defer func() { _ = response.Body.Close() }()
	answer, err := io.ReadAll(io.LimitReader(response.Body, maxSignalBytes))
	if err != nil {
		return geyserAnswer{}, fmt.Errorf("read answer: %w", err)
	}
	return geyserAnswer{status: response.StatusCode, contentType: response.Header.Get(headerContentType), body: answer}, nil
}

// admittedListener gives the HTTP server the connections that passed admit.
type admittedListener struct {
	addr   net.Addr
	conns  chan net.Conn
	closed chan struct{}
	once   sync.Once
}

// hand waits until the HTTP server takes conn, and closes it when the server is gone.
func (l *admittedListener) hand(conn net.Conn) {
	select {
	case l.conns <- conn:
	case <-l.closed:
		_ = conn.Close()
	}
}

func (l *admittedListener) Accept() (net.Conn, error) {
	select {
	case conn := <-l.conns:
		return conn, nil
	case <-l.closed:
		return nil, net.ErrClosed
	}
}

func (l *admittedListener) Close() error {
	l.once.Do(func() { close(l.closed) })
	return nil
}

func (l *admittedListener) Addr() net.Addr { return l.addr }

// admittedConn reads on from what admit already took off the wire and frees the client's slot once closed.
type admittedConn struct {
	net.Conn
	reader  *bufio.Reader
	release func()
}

func (c *admittedConn) Read(b []byte) (int, error) {
	return c.reader.Read(b) //nolint:wrapcheck // net.Conn's errors are the HTTP server's to read.
}

func (c *admittedConn) Close() error {
	c.release()
	return c.Conn.Close() //nolint:wrapcheck // As above.
}
