package gateway

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"github.com/prometheus/client_golang/prometheus"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/metadata"
	"google.golang.org/grpc/peer"
	"google.golang.org/grpc/status"
	authenticationv1 "k8s.io/api/authentication/v1"
	"k8s.io/apimachinery/pkg/runtime"
	"k8s.io/client-go/kubernetes/fake"
	k8stesting "k8s.io/client-go/testing"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kube"
	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

func TestAServerThatAsksTooOftenIsRefusedAloneAndForThatQueryOnly(t *testing.T) {
	h := start(t, patience)
	listPlayers := func(token string) codes.Code {
		_, err := h.client.ListPlayers(as(t, token), &nodev1.ListPlayersRequest{ServerId: "s-lobby"})
		return status.Code(err)
	}
	for i := range int(playerListRate.Burst) {
		if got := listPlayers(lobbyToken); got != codes.OK {
			t.Fatalf("list %d: %v", i+1, got)
		}
	}

	if got := listPlayers(lobbyToken); got != codes.ResourceExhausted {
		t.Errorf("past the limit: %v", got)
	}
	if got := listPlayers(proxyToken); got != codes.OK {
		t.Errorf("another server: %v", got)
	}
	if _, err := h.client.GetServer(as(t, lobbyToken), &nodev1.GetServerRequest{ServerId: "s-lobby"}); err != nil {
		t.Errorf("another query: %v", err)
	}
	*h.now = h.now.Add(time.Second)
	if got := listPlayers(lobbyToken); got != codes.OK {
		t.Errorf("a second later: %v", got)
	}
}

// Every group waits for the controller to compare these, so no server may fill that queue (D-0323).
func TestSavesHaveLimitsOfTheirOwn(t *testing.T) {
	h := start(t, patience)
	ctx := as(t, lobbyToken)
	for name, test := range map[string]struct {
		burst float64
		call  func() error
	}{
		"registering": {saveRate.Burst, func() error {
			_, err := h.agents.CompleteTemplateSave(ctx, &nodev1.CompleteTemplateSaveRequest{SaveId: "none"})
			return err
		}},
		"new lists": {saveRate.Burst, func() error {
			_, err := h.agents.CreateTemplateSave(ctx, &nodev1.CreateTemplateSaveRequest{SizeBytes: 1})
			return err
		}},
		"downloads": {partDownloadRate.Burst, func() error {
			_, err := h.agents.GetTemplatePartDownloads(ctx, &nodev1.GetTemplatePartDownloadsRequest{})
			return err
		}},
	} {
		for i := range int(test.burst) {
			if code := status.Code(test.call()); code == codes.ResourceExhausted {
				t.Fatalf("%s: refused after %d", name, i)
			}
		}
		if code := status.Code(test.call()); code != codes.ResourceExhausted {
			t.Errorf("%s past the limit: %v", name, code)
		}
	}
}

func TestAPluginsQueriesDoNotHoldUpLogins(t *testing.T) {
	h := start(t, patience)
	last := codes.OK
	for range int(queryRate.Burst) + 1 {
		_, err := h.client.GetServer(as(t, proxyToken), &nodev1.GetServerRequest{ServerId: "s-lobby"})
		last = status.Code(err)
	}

	_, login := h.client.ResolveLogin(as(t, proxyToken), &nodev1.ResolveLoginRequest{PlayerUuid: visitorUUID, PlayerName: "Jevzo"})
	// The proxy asks for the player's rank next and turns them away without an answer.
	_, rank := h.client.GetPermissionGroup(as(t, proxyToken), &nodev1.GetPermissionGroupRequest{PermissionGroupId: "vip"})

	if last != codes.ResourceExhausted || login != nil || status.Code(rank) == codes.ResourceExhausted {
		t.Errorf("the last query answered %v, the login %v, its rank %v", last, login, rank)
	}
}

func TestSessionsOpenedInALoopAreRefused(t *testing.T) {
	h := start(t, patience)
	for i := range int(sessionRate.Burst) {
		stream := h.open(t, lobbyToken, hello(eventsv1.NodeType_NODE_TYPE_BACKEND))
		if _, err := stream.Recv(); err != nil {
			t.Fatalf("session %d: %v", i+1, err)
		}
	}

	if got := code(t, h.open(t, lobbyToken, hello(eventsv1.NodeType_NODE_TYPE_BACKEND))); got != codes.ResourceExhausted {
		t.Errorf("past the limit: %v", got)
	}
}

func TestMessagesPastTheLimitWaitTheirTurn(t *testing.T) {
	now := time.Date(2026, 12, 25, 12, 0, 0, 0, time.UTC)
	service, err := NewService(testDependencies(&fakeState{}, &recorder{}, func() time.Time { return now }), testOptions())
	if err != nil {
		t.Fatal(err)
	}
	session := &Session{Peer: Peer{ServerID: "s-lobby"}}
	ended, end := context.WithCancel(context.Background())
	end()

	for i := range int(messageRate.Burst) {
		if !service.awaitTurn(ended, session) {
			t.Fatalf("message %d waited", i+1)
		}
	}

	if service.awaitTurn(ended, session) {
		t.Error("a message past the burst did not wait")
	}
	if !service.awaitTurn(context.Background(), session) {
		t.Error("a waiting message never got its turn")
	}
	if !service.awaitTurn(ended, &Session{Peer: Peer{ServerID: "s-other"}}) {
		t.Error("another server's message waited")
	}
}

func TestASessionsMessagesPastTheLimitWait(t *testing.T) {
	h := start(t, patience)
	rate := tokenbucket.Limits{Burst: 3, PerSecond: 5}
	h.service.limits.messages = tokenbucket.NewBuckets[string](rate)
	started := time.Now()
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	for range int(rate.Burst) {
		h.settle(t, backend)
	}
	h.settle(t, backend)

	if took, wait := time.Since(started), time.Second/time.Duration(rate.PerSecond); took < wait {
		t.Errorf("the message past the limit was handled after %v, before its turn at %v", took, wait)
	}
}

func TestOneConnectionHasOnlySoManyCallsUnderWay(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		h := start(t, patience)
		var underWay atomic.Int32
		answered := make(chan struct{})
		h.state.reading = func() {
			underWay.Add(1)
			<-answered
		}
		var calls sync.WaitGroup
		for range maxStreams + 20 {
			calls.Go(func() {
				if _, err := h.client.GetServer(as(t, lobbyToken), &nodev1.GetServerRequest{ServerId: "s-lobby"}); err != nil {
					t.Errorf("a call that had to wait: %v", err)
				}
			})
		}
		synctest.Wait()

		if got := underWay.Load(); got != maxStreams {
			t.Errorf("%d calls under way, want %d", got, maxStreams)
		}
		close(answered)
		calls.Wait()
	})
}

// from is a call from address that carries token.
func from(address, token string) context.Context {
	ctx := metadata.NewIncomingContext(context.Background(), metadata.Pairs("authorization", "Bearer "+token))
	return peer.NewContext(ctx, &peer.Peer{Addr: &net.TCPAddr{IP: net.ParseIP(address), Port: 40000}})
}

func TestOnePodsInventedTokensDoNotReachTheAPIServerWithoutEnd(t *testing.T) {
	reviews := 0
	client := fake.NewClientset()
	client.PrependReactor("create", "tokenreviews", func(action k8stesting.Action) (bool, runtime.Object, error) {
		reviews++
		create, _ := action.(k8stesting.CreateAction)
		review, _ := create.GetObject().(*authenticationv1.TokenReview)
		if review.Spec.Token != "real" {
			return true, &authenticationv1.TokenReview{}, nil
		}
		return true, &authenticationv1.TokenReview{Status: authenticationv1.TokenReviewStatus{
			Authenticated: true, Audiences: []string{"gateway"},
			User: authenticationv1.UserInfo{Username: "system:serviceaccount:" + namespace + ":game", Extra: map[string]authenticationv1.ExtraValue{
				"authentication.kubernetes.io/pod-name": {"lobby-1"}, "authentication.kubernetes.io/pod-uid": {"lobby-1-uid"},
			}},
		}}, nil
	})
	rogue, lobby := gamePod("rogue-1", "s-rogue", "backend", "dynamic"), gamePod("lobby-1", "s-lobby", "backend", "dynamic")
	rogue.Status.PodIP, lobby.Status.PodIP = "10.42.0.66", "10.42.0.7"
	pods := fakePods{"rogue-1": rogue, "lobby-1": lobby}
	now := func() time.Time { return time.Date(2026, 12, 25, 12, 0, 0, 0, time.UTC) }
	clients := NewClients(pods, NewMetrics(prometheus.NewRegistry()), slog.New(slog.NewTextHandler(io.Discard, nil)), now)
	auth := NewAuthenticator(kube.NewReviewer(client, "gateway", now), pods, clients, namespace)

	last := codes.OK
	for i := range 500 {
		_, err := auth.Authenticate(from("10.42.0.66", fmt.Sprintf("invented-%d", i)))
		last = status.Code(err)
	}

	if last != codes.ResourceExhausted || reviews > int(podReviews.Burst) {
		t.Errorf("%d reviews for one pod, the last call answered %v", reviews, last)
	}
	if _, err := auth.Authenticate(from("10.42.0.7", "real")); err != nil {
		t.Errorf("another pod: %v", err)
	}
}

func TestConnectionsAreLimitedPerPod(t *testing.T) {
	pod := gamePod("lobby-1", "s-lobby", "backend", "dynamic")
	for name, test := range map[string]struct {
		podIP string
		want  int
	}{
		"a game pod": {"127.0.0.1", podConnections.Open},
		// A node's address stands for all its pods where the cluster's network rewrites them.
		"any other address": {"10.42.0.7", 3 * podConnections.Open},
	} {
		t.Run(name, func(t *testing.T) {
			pod.Status.PodIP = test.podIP
			clients := NewClients(fakePods{"lobby-1": pod}, NewMetrics(prometheus.NewRegistry()), slog.New(slog.NewTextHandler(io.Discard, nil)), time.Now)
			inner, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			listener := clients.Limit(inner)
			// Echoes a greeting, so a client knows it was let in.
			go func() {
				for {
					conn, err := listener.Accept()
					if err != nil {
						return
					}
					_, _ = conn.Write([]byte("in"))
					t.Cleanup(func() { _ = conn.Close() })
				}
			}()
			t.Cleanup(func() { _ = listener.Close() })

			accepted := 0
			for range 3 * podConnections.Open {
				conn, err := (&net.Dialer{Timeout: patience}).DialContext(t.Context(), "tcp", inner.Addr().String())
				if err != nil {
					t.Fatal(err)
				}
				t.Cleanup(func() { _ = conn.Close() })
				if err := conn.SetReadDeadline(time.Now().Add(patience)); err != nil {
					t.Fatal(err)
				}
				if _, err := io.ReadFull(conn, make([]byte, 2)); err == nil {
					accepted++
				} else if errors.Is(err, context.DeadlineExceeded) {
					t.Fatalf("neither greeted nor closed: %v", err)
				}
			}
			if accepted != test.want {
				t.Errorf("%d connections, want %d", accepted, test.want)
			}
		})
	}
}

func TestAClosedConnectionMakesRoom(t *testing.T) {
	pod := gamePod("lobby-1", "s-lobby", "backend", "dynamic")
	pod.Status.PodIP = "10.42.0.7"
	clients := NewClients(fakePods{"lobby-1": pod}, NewMetrics(prometheus.NewRegistry()), slog.New(slog.NewTextHandler(io.Discard, nil)), time.Now)
	limits := clients.of(netip.MustParseAddr("10.42.0.7")).connections
	server, client := net.Pipe()
	defer func() { _ = client.Close() }()
	release, ok := limits.Acquire(netip.MustParseAddr("10.42.0.7"), time.Now())
	if !ok {
		t.Fatal("the first connection was refused")
	}
	conn := &limitedConn{Conn: server, release: release}
	for range podConnections.Open - 1 {
		if _, ok := limits.Acquire(netip.MustParseAddr("10.42.0.7"), time.Now()); !ok {
			t.Fatal("refused before the limit")
		}
	}

	if err := conn.Close(); err != nil {
		t.Fatal(err)
	}

	if _, ok := limits.Acquire(netip.MustParseAddr("10.42.0.7"), time.Now()); !ok {
		t.Error("the closed connection still counts")
	}
}
