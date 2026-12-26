package loadbalancer

import (
	"context"
	"crypto/tls"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"slices"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pires/go-proxyproto"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/testutil"

	"github.com/jevzo/ogcloud/data-plane/pkg/connlimit"
	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

type geyserRequest struct {
	method, uri, body string
	header            http.Header
}

// fakeGeyser answers every request with its name.
func fakeGeyser(t *testing.T, name string) (string, <-chan geyserRequest) {
	t.Helper()
	requests := make(chan geyserRequest, 8)
	geyser := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		requests <- geyserRequest{method: r.Method, uri: r.RequestURI, body: string(body), header: r.Header}
		w.Header().Set("Content-Type", "application/sdp")
		w.Header().Set("X-Internal", "secret")
		w.WriteHeader(http.StatusCreated)
		_, _ = w.Write([]byte(name))
	}))
	t.Cleanup(geyser.Close)
	return geyser.Listener.Addr().String(), requests
}

// startBedrock serves joins on a local port; trusted networks must send a PROXY header.
func startBedrock(t *testing.T, options Options, bedrock Bedrock, trusted ...netip.Prefix) *lb {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	listener, err := (&net.ListenConfig{}).Listen(ctx, "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	metrics := NewMetrics(prometheus.NewRegistry())
	server, err := NewServer(NewPool(), options, metrics, slog.New(slog.NewTextHandler(io.Discard, nil)), time.Now)
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		_ = server.ServeBedrock(ctx, &proxyproto.Listener{Listener: listener, ConnPolicy: ProxyPolicy(trusted), ReadHeaderTimeout: patience}, bedrock)
	}()
	return &lb{address: listener.Addr().String(), metrics: metrics}
}

// fixed stands in for the lookup of the Geysers' Service.
func fixed(geysers ...string) func(context.Context) ([]string, error) {
	return func(context.Context) ([]string, error) { return geysers, nil }
}

type reply struct {
	status int
	header http.Header
	body   string
}

// call makes one request on a connection of its own.
func call(t *testing.T, client *http.Client, method, url, body string, header http.Header) reply {
	t.Helper()
	request, err := http.NewRequestWithContext(context.Background(), method, url, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	for name, values := range header {
		request.Header[name] = values
	}
	response, err := client.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = response.Body.Close() }()
	answer, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatal(err)
	}
	return reply{status: response.StatusCode, header: response.Header, body: string(answer)}
}

func plainClient() *http.Client {
	return &http.Client{Timeout: patience, Transport: &http.Transport{DisableKeepAlives: true}}
}

func (l *lb) counted(outcome string) float64 {
	return testutil.ToFloat64(l.metrics.connections.WithLabelValues(outcome))
}

func TestJoinsReachAGeyserWithTheClientsOwnAddress(t *testing.T) {
	geyser, requests := fakeGeyser(t, "answer")
	l := startBedrock(t, testOptions, Bedrock{Geysers: fixed(geyser)})

	got := call(t, plainClient(), http.MethodPost, "http://"+l.address+"/v1/join/42?v=2", "offer", http.Header{
		"Content-Type": {"application/sdp"}, "X-Forwarded-For": {"198.51.100.9"}, "Forwarded": {"for=198.51.100.9"}, "Cookie": {"a=b"},
	})

	if got.status != http.StatusCreated || got.body != "answer" || got.header.Get("Content-Type") != "application/sdp" || got.header.Get("X-Internal") != "" {
		t.Errorf("the client got %+v", got)
	}
	sent := <-requests
	if sent.method != http.MethodPost || sent.uri != "/v1/join/42?v=2" || sent.body != "offer" || sent.header.Get("Content-Type") != "application/sdp" {
		t.Errorf("Geyser got %+v", sent)
	}
	if from := sent.header.Values("X-Forwarded-For"); len(from) != 1 || from[0] != "127.0.0.1" {
		t.Errorf("Geyser was told the client is %v", from)
	}
	if sent.header.Get("Forwarded") != "" || sent.header.Get("Cookie") != "" {
		t.Errorf("client headers were passed on: %v", sent.header)
	}
	if l.counted(outcomeBedrockJoin) != 1 {
		t.Error("the join was not counted")
	}
}

func TestTheServerListAndNothingElseIsAnsweredBesidesJoins(t *testing.T) {
	geyser, requests := fakeGeyser(t, "status")
	l := startBedrock(t, testOptions, Bedrock{Geysers: fixed(geyser)})
	base := "http://" + l.address

	if got := call(t, plainClient(), http.MethodGet, base+"/v1/join", "", nil); got.status != http.StatusCreated || got.body != "status" {
		t.Errorf("the server list got %+v", got)
	}
	<-requests
	for _, refused := range [][2]string{
		{http.MethodGet, "/"}, {http.MethodGet, "/v1/join/42"}, {http.MethodPost, "/v1/join"}, {http.MethodPost, "/v1/join/42/more"}, {http.MethodDelete, "/v1/join/42"},
	} {
		if got := call(t, plainClient(), refused[0], base+refused[1], "", nil); got.status != http.StatusNotFound {
			t.Errorf("%s %s answered %d", refused[0], refused[1], got.status)
		}
	}
	// An id cannot climb out of its path.
	call(t, plainClient(), http.MethodPost, base+"/v1/join/..%2F..%2Fadmin", "", nil)
	if sent := <-requests; sent.uri != "/v1/join/..%2F..%2Fadmin" {
		t.Errorf("Geyser was asked for %s", sent.uri)
	}
	if len(requests) != 0 || l.counted(outcomeBedrockStatus) != 1 {
		t.Errorf("%d more requests reached Geyser, %v status answers", len(requests), l.counted(outcomeBedrockStatus))
	}
}

func TestJoinsAreSpreadAndSkipAGeyserThatIsDown(t *testing.T) {
	first, _ := fakeGeyser(t, "first")
	second, _ := fakeGeyser(t, "second")
	down := httptest.NewServer(http.NotFoundHandler())
	gone := down.Listener.Addr().String()
	down.Close()
	l := startBedrock(t, testOptions, Bedrock{Geysers: fixed(first, gone, second)})

	answers := map[string]int{}
	for range 6 {
		got := call(t, plainClient(), http.MethodPost, "http://"+l.address+"/v1/join/42", "offer", nil)
		answers[got.body]++
	}

	if answers["first"] < 2 || answers["second"] < 2 || answers["first"]+answers["second"] != 6 {
		t.Errorf("answers %v", answers)
	}

	alone := startBedrock(t, testOptions, Bedrock{Geysers: fixed(gone)})
	if got := call(t, plainClient(), http.MethodPost, "http://"+alone.address+"/v1/join/42", "offer", nil); got.status != http.StatusServiceUnavailable {
		t.Errorf("without a Geyser the client got %d", got.status)
	}
	if alone.counted(outcomeNoGeyser) != 1 {
		t.Error("the join no Geyser answered was not counted")
	}
}

func TestAGeyserThatHangsIsSkipped(t *testing.T) {
	stop := make(chan struct{})
	hanging := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { <-stop }))
	t.Cleanup(hanging.Close)
	t.Cleanup(func() { close(stop) })
	geyser, _ := fakeGeyser(t, "answer")
	options := testOptions
	options.DialTimeout = 100 * time.Millisecond
	l := startBedrock(t, options, Bedrock{Geysers: fixed(hanging.Listener.Addr().String(), geyser)})

	for range 2 {
		if got := call(t, plainClient(), http.MethodPost, "http://"+l.address+"/v1/join/42", "offer", nil); got.body != "answer" {
			t.Errorf("the client got %+v", got)
		}
	}
}

// Scanners and impatient players hang up all day; that says nothing about the Geysers.
func TestAClientThatHangsUpIsNoFailureOfTheGeysers(t *testing.T) {
	client, hangUp := context.WithCancel(context.Background())
	defer hangUp()
	var asked atomic.Int32
	slow := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		asked.Add(1)
		_, _ = io.Copy(io.Discard, r.Body)
		hangUp()
		<-r.Context().Done()
	}))
	t.Cleanup(slow.Close)
	geyser := slow.Listener.Addr().String()
	metrics := NewMetrics(prometheus.NewRegistry())
	server, err := NewServer(NewPool(), testOptions, metrics, slog.New(slog.NewTextHandler(io.Discard, nil)), time.Now)
	if err != nil {
		t.Fatal(err)
	}

	server.joins(fixed(geyser, geyser)).ServeHTTP(httptest.NewRecorder(),
		httptest.NewRequestWithContext(client, http.MethodPost, "/v1/join/42", strings.NewReader("offer")))

	if unanswered := testutil.ToFloat64(metrics.connections.WithLabelValues(outcomeNoGeyser)); asked.Load() != 1 || unanswered != 0 {
		t.Errorf("%d Geysers were asked, %v joins counted as unanswered", asked.Load(), unanswered)
	}
}

func TestGeysersAreLookedUpForEveryJoin(t *testing.T) {
	addresses := []string{"10.42.0.9", "10.42.0.7"}
	find, err := GeysersBehind("ogcloud-geyser:19132", func(_ context.Context, host string) ([]string, error) {
		if host != "ogcloud-geyser" {
			t.Errorf("looked up %s", host)
		}
		return addresses, nil
	})
	if err != nil {
		t.Fatal(err)
	}

	// Sorted, since DNS shuffles its answers and joins are spread by position.
	if got, err := find(context.Background()); err != nil || !slices.Equal(got, []string{"10.42.0.7:19132", "10.42.0.9:19132"}) {
		t.Errorf("found %v, %v", got, err)
	}
	addresses = []string{"10.42.0.8"}
	if got, err := find(context.Background()); err != nil || !slices.Equal(got, []string{"10.42.0.8:19132"}) {
		t.Errorf("after one was replaced found %v, %v", got, err)
	}
	if _, err := GeysersBehind("ogcloud-geyser", nil); err == nil {
		t.Error("an address without a port was taken")
	}
}

func TestWithoutAReadyGeyserAJoinIsRefused(t *testing.T) {
	l := startBedrock(t, testOptions, Bedrock{Geysers: func(context.Context) ([]string, error) {
		return nil, &net.DNSError{Err: "no such host", IsNotFound: true}
	}})

	if got := call(t, plainClient(), http.MethodPost, "http://"+l.address+"/v1/join/42", "offer", nil); got.status != http.StatusServiceUnavailable {
		t.Errorf("the client got %d", got.status)
	}
	if l.counted(outcomeNoGeyser) != 1 {
		t.Error("the refused join was not counted")
	}
}

func TestAnOfferIsBounded(t *testing.T) {
	geyser, requests := fakeGeyser(t, "answer")
	l := startBedrock(t, testOptions, Bedrock{Geysers: fixed(geyser)})

	got := call(t, plainClient(), http.MethodPost, "http://"+l.address+"/v1/join/42", strings.Repeat("x", maxSignalBytes+1), nil)

	if got.status != http.StatusRequestEntityTooLarge || len(requests) != 0 {
		t.Errorf("the client got %d, Geyser %d requests", got.status, len(requests))
	}
}

func TestJoinsCountTowardsTheirAddressesLimits(t *testing.T) {
	geyser, _ := fakeGeyser(t, "answer")
	options := testOptions
	options.Limits = connlimit.Limits{Open: 1, New: tokenbucket.Limits{Burst: 2, PerSecond: 0.001}}
	l := startBedrock(t, options, Bedrock{Geysers: fixed(geyser)})
	request, err := http.NewRequestWithContext(context.Background(), http.MethodGet, "http://"+l.address+"/v1/join", nil)
	if err != nil {
		t.Fatal(err)
	}

	for range 2 {
		conn := dial(t, l.address)
		if err := request.Write(conn); err != nil {
			t.Fatal(err)
		}
		// Reads on to the connection's end, before which the only slot is free again; the answer alone comes too early.
		answer, err := io.ReadAll(conn)
		if err != nil || !strings.HasPrefix(string(answer), "HTTP/1.1 201 ") {
			t.Fatalf("the client got %q, %v", answer, err)
		}
	}
	if response, err := plainClient().Do(request); err == nil {
		_ = response.Body.Close()
		t.Errorf("a third request within the budget of two got %d", response.StatusCode)
	}
	if l.counted(outcomeLimited) != 1 {
		t.Error("the refusal was not counted")
	}
}

func TestJoinsBehindTheCloudLoadBalancerCarryTheAddressItNames(t *testing.T) {
	geyser, requests := fakeGeyser(t, "answer")
	l := startBedrock(t, testOptions, Bedrock{Geysers: fixed(geyser)}, netip.MustParsePrefix("127.0.0.0/8"))
	named := &proxyproto.Header{Version: 2, Command: proxyproto.PROXY, TransportProtocol: proxyproto.TCPv4,
		SourceAddr: &net.TCPAddr{IP: net.ParseIP("198.51.100.9"), Port: 4000}, DestinationAddr: &net.TCPAddr{IP: net.ParseIP("10.0.0.1"), Port: 19132}}
	behind := &http.Client{Timeout: patience, Transport: &http.Transport{DisableKeepAlives: true, DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
		conn, err := (&net.Dialer{}).DialContext(ctx, network, address)
		if err != nil {
			return nil, err
		}
		_, err = named.WriteTo(conn)
		return conn, err
	}}}

	if got := call(t, behind, http.MethodGet, "http://"+l.address+"/v1/join", "", nil); got.status != http.StatusCreated {
		t.Errorf("the client got %d", got.status)
	}

	if from := (<-requests).header.Get("X-Forwarded-For"); from != "198.51.100.9" {
		t.Errorf("Geyser was told the client is %s", from)
	}
}

// Clients turn to plain HTTP themselves when HTTPS fails, as with a certificate that is missing or has expired.
func TestJoinsAreServedOverHTTPSAndPlainHTTPAlike(t *testing.T) {
	geyser, _ := fakeGeyser(t, "answer")
	// httptest's certificate stands in for the public one.
	issuer := httptest.NewTLSServer(http.NotFoundHandler())
	defer issuer.Close()
	l := startBedrock(t, testOptions, Bedrock{Geysers: fixed(geyser), TLS: &tls.Config{MinVersion: tls.VersionTLS12, Certificates: issuer.TLS.Certificates}})

	if got := call(t, issuer.Client(), http.MethodPost, "https://"+l.address+"/v1/join/42", "offer", nil); got.body != "answer" {
		t.Errorf("over HTTPS the client got %+v", got)
	}
	if got := call(t, plainClient(), http.MethodPost, "http://"+l.address+"/v1/join/42", "offer", nil); got.body != "answer" {
		t.Errorf("over plain HTTP the client got %+v", got)
	}
}
