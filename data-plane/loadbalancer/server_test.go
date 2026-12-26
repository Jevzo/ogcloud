package loadbalancer

import (
	"bufio"
	"context"
	"errors"
	"io"
	"log/slog"
	"net"
	"net/netip"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/pires/go-proxyproto"
	"github.com/prometheus/client_golang/prometheus"

	"github.com/jevzo/ogcloud/data-plane/pkg/connlimit"
	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

const patience = 10 * time.Second

var testOptions = Options{HandshakeTimeout: patience, MaxPacketBytes: 4096, DialTimeout: patience, ClientTimeout: patience, Limits: connlimit.Limits{Open: 8, New: tokenbucket.Limits{Burst: 20, PerSecond: 10}}}

type lb struct {
	address string
	pool    *Pool
	metrics *Metrics
	server  *Server
	// stop is the order to end; served gets what Serve returned.
	stop   context.CancelFunc
	served <-chan error
}

// startLB serves on a local port; trusted networks must send a PROXY header.
func startLB(t *testing.T, options Options, trusted ...netip.Prefix) *lb {
	t.Helper()
	return startLBWith(t, options, ProxyPolicy(trusted))
}

func startLBWith(t *testing.T, options Options, policy proxyproto.ConnPolicyFunc) *lb {
	t.Helper()
	return startLBServing(t, options, policy, (*Server).Serve)
}

func startLBServing(
	t *testing.T, options Options, policy proxyproto.ConnPolicyFunc, serve func(*Server, context.Context, net.Listener) error,
) *lb {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	listener, err := (&net.ListenConfig{}).Listen(ctx, "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	pool := NewPool()
	metrics := NewMetrics(prometheus.NewRegistry())
	server, err := NewServer(pool, options, metrics, slog.New(slog.NewTextHandler(io.Discard, nil)), time.Now)
	if err != nil {
		t.Fatal(err)
	}
	served := make(chan error, 1)
	go func() {
		served <- serve(server, ctx, &proxyproto.Listener{Listener: listener, ConnPolicy: policy, ReadHeaderTimeout: patience})
	}()
	return &lb{address: listener.Addr().String(), pool: pool, metrics: metrics, server: server, stop: cancel, served: served}
}

type upstreamConn struct {
	header *proxyproto.Header
	reader *bufio.Reader
	conn   net.Conn
}

// fakeProxy is the network's only proxy.
func fakeProxy(t *testing.T, l *lb) <-chan upstreamConn {
	t.Helper()
	record, accepted := startProxy(t, "p-1")
	l.pool.Update(0, []*internalv1.ServerRecord{record}, network)
	return accepted
}

// deadProxy is one whose address nobody answers on any more.
func deadProxy(t *testing.T, id string) *internalv1.ServerRecord {
	t.Helper()
	record, _ := startProxy(t, id)
	listener, err := (&net.ListenConfig{}).Listen(context.Background(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	record.Port = uint32(listener.Addr().(*net.TCPAddr).Port) //nolint:gosec // G115: a port.
	_ = listener.Close()
	return record
}

// startProxy accepts logins as Velocity would: a PROXY header first.
func startProxy(t *testing.T, id string) (*internalv1.ServerRecord, <-chan upstreamConn) {
	t.Helper()
	listener, err := (&net.ListenConfig{}).Listen(context.Background(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = listener.Close() })
	host, port, _ := net.SplitHostPort(listener.Addr().String())
	number, _ := strconv.Atoi(port)
	record := &internalv1.ServerRecord{
		ServerId: id, GroupType: eventsv1.GroupType_GROUP_TYPE_PROXY, State: eventsv1.ServerState_SERVER_STATE_RUNNING,
		Host: host, Port: uint32(number), MaxPlayers: 100,
	}
	accepted := make(chan upstreamConn, 8)
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			reader := bufio.NewReader(conn)
			header, err := proxyproto.Read(reader)
			if err != nil {
				_ = conn.Close()
				continue
			}
			accepted <- upstreamConn{header: header, reader: reader, conn: conn}
		}
	}()
	return record, accepted
}

func dial(t *testing.T, address string) net.Conn {
	t.Helper()
	conn, err := (&net.Dialer{}).DialContext(context.Background(), "tcp", address)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	if err := conn.SetDeadline(time.Now().Add(patience)); err != nil {
		t.Fatal(err)
	}
	return conn
}

// logIn sends a login of the current Minecraft version.
func logIn(t *testing.T, l *lb) net.Conn {
	t.Helper()
	client := dial(t, l.address)
	if _, err := client.Write(append(handshakePacket(777, "x", 1, nextLogin), loginStart()...)); err != nil {
		t.Fatal(err)
	}
	return client
}

func loginStart() []byte { return frame(appendString(appendVarInt(nil, 0x00), "Jevzo")) }

func TestLoginsReachAProxyWithTheClientAddressAndTheirOwnBytes(t *testing.T) {
	l := startLB(t, testOptions)
	upstream := fakeProxy(t, l)
	client := dial(t, l.address)
	sent := append(handshakePacket(777, "play.ogwars.io", 25565, nextLogin), loginStart()...)

	if _, err := client.Write(sent); err != nil {
		t.Fatal(err)
	}
	proxy := <-upstream
	defer func() { _ = proxy.conn.Close() }()
	received := make([]byte, len(sent))
	if _, err := io.ReadFull(proxy.reader, received); err != nil || string(received) != string(sent) {
		t.Fatalf("the proxy got %x, %v", received, err)
	}
	if source := proxy.header.SourceAddr.(*net.TCPAddr); source.String() != client.LocalAddr().String() || proxy.header.Version != proxyHeaderV2 {
		t.Errorf("PROXY header %v, client %v", proxy.header, client.LocalAddr())
	}
	if _, err := proxy.conn.Write([]byte("welcome")); err != nil {
		t.Fatal(err)
	}
	reply := make([]byte, len("welcome"))
	if _, err := io.ReadFull(client, reply); err != nil || string(reply) != "welcome" {
		t.Errorf("the client got %q, %v", reply, err)
	}
	if l.counted(outcomeLogin) != 1 {
		t.Error("the login was not counted")
	}
}

func TestStatusPingsAreAnsweredWithoutAProxy(t *testing.T) {
	l := startLB(t, testOptions)
	l.pool.Update(0, nil, network)
	l.pool.SetIcon([]byte("aWNvbg=="))
	client := dial(t, l.address)
	ping := append(appendVarInt(nil, packetPing), 1, 2, 3, 4, 5, 6, 7, 8)

	if _, err := client.Write(append(append(handshakePacket(47, "x", 1, nextStatus), frame(appendVarInt(nil, packetStatusRequest))...), frame(ping)...)); err != nil {
		t.Fatal(err)
	}

	reader := bufio.NewReader(client)
	_, body, _, err := readPacket(reader, 4096)
	if err != nil {
		t.Fatal(err)
	}
	// 1.8 reads legacy text (D-0204).
	response := decodeStatus(t, body)
	if string(response.Description) != `{"text":"§6Welcome"}` || response.Version.Protocol != 47 {
		t.Errorf("status %+v", response)
	}
	if response.Favicon != "data:image/png;base64,aWNvbg==" {
		t.Errorf("favicon %q", response.Favicon)
	}
	if _, pong, _, err := readPacket(reader, 64); err != nil || len(pong) != 8 {
		t.Errorf("pong %x, %v", pong, err)
	}
}

func TestLoginsThatCannotBeServedAreRefusedWithAReason(t *testing.T) {
	tests := map[string]struct {
		protocol int32
		want     string
	}{
		"old client": {5, "Unsupported Minecraft version"},
		"no proxy":   {777, "No proxy is available"},
	}
	for name, tt := range tests {
		t.Run(name, func(t *testing.T) {
			l := startLB(t, testOptions)
			client := dial(t, l.address)

			if _, err := client.Write(append(handshakePacket(tt.protocol, "x", 1, nextLogin), loginStart()...)); err != nil {
				t.Fatal(err)
			}

			id, body, _, err := readPacket(bufio.NewReader(client), 4096)
			if err != nil || id != packetLoginDisconnect || !strings.Contains(string(body), tt.want) {
				t.Errorf("got %d %q %v", id, body, err)
			}
		})
	}
}

func TestALoginGoesOnToTheNextProxyWhenOneDoesNotAnswer(t *testing.T) {
	l := startLB(t, testOptions)
	alive, upstream := startProxy(t, "p-alive")
	// The dead one looks emptiest: its players all left.
	alive.Players = 90
	l.pool.Update(0, []*internalv1.ServerRecord{deadProxy(t, "p-dead"), alive}, network)

	for range 3 {
		logIn(t, l)
		select {
		case proxy := <-upstream:
			_ = proxy.conn.Close()
		case <-time.After(patience):
			t.Fatal("the login never reached the living proxy")
		}
	}
	if l.counted(outcomeDialFailed) != 0 {
		t.Error("a login was refused")
	}
}

func TestALoginNoProxyAnswersIsRefusedEvenAfterTheHandshakesTime(t *testing.T) {
	options := testOptions
	options.HandshakeTimeout = 100 * time.Millisecond
	l := startLB(t, options)
	l.server.dialer.Control = func(string, string, syscall.RawConn) error {
		time.Sleep(2 * options.HandshakeTimeout) // As a proxy whose machine is gone: nothing answers for a while.
		return syscall.EHOSTUNREACH
	}
	l.pool.Update(0, []*internalv1.ServerRecord{deadProxy(t, "p-1"), deadProxy(t, "p-2")}, network)

	id, body, _, err := readPacket(bufio.NewReader(logIn(t, l)), 4096)

	if err != nil || id != packetLoginDisconnect || !strings.Contains(string(body), "No proxy is available") {
		t.Errorf("got %d %q %v", id, body, err)
	}
	if l.counted(outcomeDialFailed) != 1 {
		t.Error("the refusal was not counted")
	}
}

func TestAClientThatSendsNothingIsLetGo(t *testing.T) {
	options := testOptions
	options.HandshakeTimeout = 50 * time.Millisecond
	client := dial(t, startLB(t, options).address)

	if _, err := client.Read(make([]byte, 1)); !errors.Is(err, io.EOF) {
		t.Errorf("the connection ended with %v", err)
	}
}

func TestPlayersStayWhenTheLoadBalancerIsToldToStop(t *testing.T) {
	l := startLB(t, testOptions)
	upstream := fakeProxy(t, l)
	player := logIn(t, l)
	proxy := <-upstream

	l.stop()
	if err := <-l.served; err != nil {
		t.Fatal(err)
	}

	if conn, err := (&net.Dialer{}).DialContext(context.Background(), "tcp", l.address); err == nil {
		_ = conn.Close()
		t.Error("a new connection was taken")
	}
	hurried, cancel := context.WithTimeout(context.Background(), 50*time.Millisecond)
	defer cancel()
	l.server.Drain(hurried)
	if hurried.Err() == nil {
		t.Error("did not wait for the player")
	}
	if _, err := proxy.conn.Write([]byte("still here")); err != nil {
		t.Fatal(err)
	}
	if _, err := io.ReadFull(player, make([]byte, len("still here"))); err != nil {
		t.Errorf("the player was cut off: %v", err)
	}

	_ = player.Close()
	drained(t, l)
}

// drained waits until the load balancer holds no connection any more.
func drained(t *testing.T, l *lb) {
	t.Helper()
	patient, cancel := context.WithTimeout(context.Background(), patience)
	defer cancel()
	l.server.Drain(patient)
	if patient.Err() != nil {
		t.Fatal("a connection was never let go")
	}
}

func TestALoginThatIsDroppedAtOnceTakesNobodysPlace(t *testing.T) {
	l := startLB(t, testOptions)
	record, upstream := startProxy(t, "p-1")
	record.MaxPlayers = 1
	l.pool.Update(0, []*internalv1.ServerRecord{record}, network)
	player := logIn(t, l)
	proxy := <-upstream

	_ = player.Close()
	_ = proxy.conn.Close()

	// Sooner than a login stops counting by itself.
	for limit := time.Now().Add(patience); ; time.Sleep(10 * time.Millisecond) {
		if _, err := l.pool.Select(time.Now()); err == nil {
			return
		}
		if time.Now().After(limit) {
			t.Fatal("an empty proxy stayed full")
		}
	}
}

func TestAClientThatHungUpWithoutReadingIsLetGo(t *testing.T) {
	l := startLB(t, testOptions)
	upstream := fakeProxy(t, l)
	client := logIn(t, l)
	proxy := <-upstream
	go func() {
		// More than the buffers in between hold, so the load balancer cannot hand it all over.
		_, _ = proxy.conn.Write(make([]byte, 64*1024*1024))
		_ = proxy.conn.Close()
	}()

	if err := client.(*net.TCPConn).CloseWrite(); err != nil {
		t.Fatal(err)
	}

	drained(t, l)
}

// A player whose line died takes nothing any more and says nothing either.
func TestAClientThatIsGoneWithoutAWordIsLetGo(t *testing.T) {
	if runtime.GOOS != "linux" {
		t.Skip("only Linux ends such a connection early")
	}
	options := testOptions
	options.ClientTimeout = 500 * time.Millisecond
	l := startLB(t, options)
	upstream := fakeProxy(t, l)
	logIn(t, l)
	proxy := <-upstream

	go func() {
		// More than the buffers in between hold, so the load balancer is stuck with it.
		_, _ = proxy.conn.Write(make([]byte, 64*1024*1024))
	}()

	drained(t, l)
}

// A connection that is closed with something unread is reset, which can cost the other side the last message.
func TestTheLastWordsArriveWhileTheClientStillSends(t *testing.T) {
	flood := make([]byte, 64*1024)
	kicked := func(t *testing.T) (net.Conn, string) {
		l := startLB(t, testOptions)
		upstream := fakeProxy(t, l)
		client := logIn(t, l)
		proxy := <-upstream
		if _, err := proxy.conn.Write([]byte("kicked")); err != nil {
			t.Fatal(err)
		}
		// It reads on until the other side closed too: a reset here could overtake its own last words.
		if err := proxy.conn.(*net.TCPConn).CloseWrite(); err != nil {
			t.Fatal(err)
		}
		go func() {
			_, _ = io.Copy(io.Discard, proxy.reader)
			_ = proxy.conn.Close()
		}()
		return client, "kicked"
	}
	refused := func(t *testing.T) (net.Conn, string) {
		return logIn(t, startLB(t, testOptions)), "No proxy is available"
	}
	for name, end := range map[string]func(*testing.T) (net.Conn, string){"kicked": kicked, "refused": refused} {
		t.Run(name, func(t *testing.T) {
			client, words := end(t)
			if _, err := client.Write(flood); err != nil {
				t.Fatal(err)
			}

			if got, err := io.ReadAll(client); err != nil || !strings.Contains(string(got), words) {
				t.Errorf("read %q, %v", got, err)
			}
		})
	}
}

func TestAClientsOwnProxyHeaderBehindATrustedOneIsNoWrongSetting(t *testing.T) {
	l := startLB(t, testOptions, netip.MustParsePrefix("127.0.0.0/8"))
	header := &proxyproto.Header{Version: 2, Command: proxyproto.PROXY, TransportProtocol: proxyproto.TCPv4,
		SourceAddr: &net.TCPAddr{IP: net.ParseIP("198.51.100.9"), Port: 4000}, DestinationAddr: &net.TCPAddr{IP: net.ParseIP("10.0.0.1"), Port: 25565}}
	client := dial(t, l.address)
	for range 2 {
		if _, err := header.WriteTo(client); err != nil {
			t.Fatal(err)
		}
	}

	if _, err := client.Read(make([]byte, 1)); err == nil {
		t.Error("the second header was accepted")
	}

	if l.counted(outcomeMalformed) != 1 || l.counted(outcomeProxyHeaderUntrusted) != 0 {
		t.Error("the client's header was put down to the settings")
	}
}

func TestProxyHeadersAreTakenOnlyFromTrustedNetworks(t *testing.T) {
	spoofed := &proxyproto.Header{Version: 2, Command: proxyproto.PROXY, TransportProtocol: proxyproto.TCPv4,
		SourceAddr: &net.TCPAddr{IP: net.ParseIP("198.51.100.9"), Port: 4000}, DestinationAddr: &net.TCPAddr{IP: net.ParseIP("10.0.0.1"), Port: 25565}}
	login := append(handshakePacket(777, "x", 1, nextLogin), loginStart()...)

	trusted := startLB(t, testOptions, netip.MustParsePrefix("127.0.0.0/8"))
	upstream := fakeProxy(t, trusted)
	client := dial(t, trusted.address)
	if _, err := spoofed.WriteTo(client); err != nil {
		t.Fatal(err)
	}
	if _, err := client.Write(login); err != nil {
		t.Fatal(err)
	}
	proxy := <-upstream
	_ = proxy.conn.Close()
	if source := proxy.header.SourceAddr.(*net.TCPAddr); !source.IP.Equal(net.ParseIP("198.51.100.9")) {
		t.Errorf("a trusted header's client was not used: %v", source)
	}

	untrusted := startLB(t, testOptions)
	direct := dial(t, untrusted.address)
	if _, err := spoofed.WriteTo(direct); err != nil {
		t.Fatal(err)
	}
	if _, err := direct.Write(login); err != nil {
		t.Fatal(err)
	}
	if _, err := direct.Read(make([]byte, 1)); err == nil {
		t.Error("an untrusted PROXY header was accepted")
	}
}

func TestGeysersPortTakesNobodyWhoDoesNotNameThePlayer(t *testing.T) {
	login := append(handshakePacket(777, "x", 1, nextLogin), loginStart()...)
	l := startLBServing(t, testOptions, RequireProxyHeader, (*Server).ServeGeyser)
	upstream := fakeProxy(t, l)

	bare := dial(t, l.address)
	if _, err := bare.Write(login); err != nil {
		t.Fatal(err)
	}
	if _, err := bare.Read(make([]byte, 1)); err == nil {
		t.Error("a login without a PROXY header was served")
	}
	if l.counted(outcomeProxyHeaderMissing) != 1 {
		t.Error("the missing header was not counted")
	}

	named := &proxyproto.Header{Version: 2, Command: proxyproto.PROXY, TransportProtocol: proxyproto.TCPv6,
		SourceAddr: &net.TCPAddr{IP: net.ParseIP("2001:db8::9"), Port: 4000}, DestinationAddr: &net.TCPAddr{IP: net.ParseIP("2001:db8::1"), Port: 25566}}
	geyser := dial(t, l.address)
	if _, err := named.WriteTo(geyser); err != nil {
		t.Fatal(err)
	}
	if _, err := geyser.Write(login); err != nil {
		t.Fatal(err)
	}
	proxy := <-upstream
	_ = proxy.conn.Close()
	if source := proxy.header.SourceAddr.(*net.TCPAddr); !source.IP.Equal(net.ParseIP("2001:db8::9")) {
		t.Errorf("the proxy was told the player is %v", source)
	}
}

func TestAGeysersHandshakeReachesTheProxyAheadOfItsLogin(t *testing.T) {
	paused, goOn := make(chan time.Duration, 1), make(chan struct{})
	l := startLBServing(t, testOptions, ProxyPolicy(nil), func(s *Server, ctx context.Context, listener net.Listener) error {
		s.pause = func(d time.Duration) {
			paused <- d
			<-goOn
		}
		return s.ServeGeyser(ctx, listener)
	})
	upstream := fakeProxy(t, l)
	_ = logIn(t, l)

	proxy := <-upstream
	defer func() { _ = proxy.conn.Close() }()
	handshake := make([]byte, len(handshakePacket(777, "x", 1, nextLogin)))
	if _, err := io.ReadFull(proxy.reader, handshake); err != nil {
		t.Fatal(err)
	}
	if d := <-paused; d != geyserHeadStart || proxy.reader.Buffered() != 0 {
		t.Errorf("after the handshake: a pause of %v, %d bytes ahead of it", d, proxy.reader.Buffered())
	}
	close(goOn)
	login := make([]byte, len(loginStart()))
	if _, err := io.ReadFull(proxy.reader, login); err != nil || string(login) != string(loginStart()) {
		t.Errorf("then the proxy got %x, %v", login, err)
	}
}

func TestEachAddressMayHoldOnlySoManyConnections(t *testing.T) {
	options := testOptions
	options.Limits = connlimit.Limits{Open: 1, New: tokenbucket.Limits{Burst: 100, PerSecond: 100}}
	l := startLB(t, options)
	upstream := fakeProxy(t, l)
	held := dial(t, l.address)
	if _, err := held.Write(append(handshakePacket(777, "x", 1, nextLogin), loginStart()...)); err != nil {
		t.Fatal(err)
	}
	// Once the proxy has the login, the first connection holds the address's only slot.
	proxy := <-upstream
	defer func() { _ = proxy.conn.Close() }()

	refused := dial(t, l.address)

	if _, err := refused.Read(make([]byte, 1)); err == nil {
		t.Error("a second connection from the same address was served")
	}
	if l.counted(outcomeLimited) != 1 {
		t.Error("the refusal was not counted")
	}
}
