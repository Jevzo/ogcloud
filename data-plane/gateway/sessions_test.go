package gateway

import (
	"bytes"
	"context"
	"errors"
	"testing"
	"testing/synctest"
	"time"

	"github.com/prometheus/client_golang/prometheus/testutil"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/metadata"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/proto"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/sessionkeepalive"
)

func TestEveryCallNeedsAPodToken(t *testing.T) {
	h := start(t, patience)
	calls := map[string]func(ctx context.Context) error{
		"GetServer": func(ctx context.Context) error {
			_, err := h.client.GetServer(ctx, &nodev1.GetServerRequest{ServerId: "s-lobby"})
			return err
		},
		"ListServers": func(ctx context.Context) error {
			_, err := h.client.ListServers(ctx, &nodev1.ListServersRequest{})
			return err
		},
		"FindPlayer": func(ctx context.Context) error {
			_, err := h.client.FindPlayer(ctx, &nodev1.FindPlayerRequest{Player: &nodev1.FindPlayerRequest_PlayerName{PlayerName: "x"}})
			return err
		},
		"GetPlayerProfile": func(ctx context.Context) error {
			_, err := h.client.GetPlayerProfile(ctx, &nodev1.GetPlayerProfileRequest{PlayerUuid: visitorUUID})
			return err
		},
		"GetPermissionGroup": func(ctx context.Context) error {
			_, err := h.client.GetPermissionGroup(ctx, &nodev1.GetPermissionGroupRequest{PermissionGroupId: "x"})
			return err
		},
		"ListNpcs": func(ctx context.Context) error {
			_, err := h.client.ListNpcs(ctx, &nodev1.ListNpcsRequest{GroupId: "x"})
			return err
		},
		"ListPortals": func(ctx context.Context) error {
			_, err := h.client.ListPortals(ctx, &nodev1.ListPortalsRequest{GroupId: "x"})
			return err
		},
		"ListChatRules": func(ctx context.Context) error {
			_, err := h.client.ListChatRules(ctx, &nodev1.ListChatRulesRequest{})
			return err
		},
		"ListPunishmentTemplates": func(ctx context.Context) error {
			_, err := h.client.ListPunishmentTemplates(ctx, &nodev1.ListPunishmentTemplatesRequest{})
			return err
		},
		"GetPunishments": func(ctx context.Context) error {
			_, err := h.client.GetPunishments(ctx, &nodev1.GetPunishmentsRequest{PlayerName: "Steve"})
			return err
		},
		"ListCases": func(ctx context.Context) error {
			_, err := h.client.ListCases(ctx, &nodev1.ListCasesRequest{ActingPlayerUuid: adminUUID})
			return err
		},
		"ResolveLogin": func(ctx context.Context) error {
			_, err := h.client.ResolveLogin(ctx, &nodev1.ResolveLoginRequest{})
			return err
		},
		"GetPodAssets": func(ctx context.Context) error {
			_, err := h.agents.GetPodAssets(ctx, &nodev1.GetPodAssetsRequest{})
			return err
		},
		"CreateTemplateUpload": func(ctx context.Context) error {
			_, err := h.agents.CreateTemplateUpload(ctx, &nodev1.CreateTemplateUploadRequest{})
			return err
		},
	}
	for name, call := range calls {
		for token, label := range map[string]string{"": "no token", "forged": "a forged token"} {
			ctx, cancel := context.WithTimeout(context.Background(), patience)
			if token != "" {
				ctx = as(t, token)
			}
			if err := call(ctx); status.Code(err) != codes.Unauthenticated {
				t.Errorf("%s with %s: %v", name, label, err)
			}
			cancel()
		}
	}
	if testutil.ToFloat64(h.metrics.authFailed.WithLabelValues(codes.Unauthenticated.String())) != float64(2*len(calls)) {
		t.Error("refused calls were not counted")
	}
}

func TestAReplacedSessionLeavesItsSuccessorsGameMetrics(t *testing.T) {
	h := start(t, patience)
	first := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	h.settle(t, first)

	second := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	if got := code(t, first); got != codes.Aborted {
		t.Fatalf("the replaced session ended with %v", got)
	}
	send(t, second, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Heartbeat{Heartbeat: &nodev1.Heartbeat{Players: 9}}})
	for event := range h.published.events {
		if event.topic == kafkatopics.NodeHeartbeat && event.event.(*eventsv1.NodeHeartbeat).GetPlayers() == 9 {
			break
		}
	}

	if players := testutil.ToFloat64(h.metrics.players.WithLabelValues("s-lobby", "lobby", "backend")); players != 9 {
		t.Errorf("players = %v; the replaced session took its successor's series", players)
	}
}

func TestANodeThatStopsReadingIsDisconnected(t *testing.T) {
	h := start(t, patience)
	reader := h.open(t, proxyToken, hello(eventsv1.NodeType_NODE_TYPE_PROXY))
	if _, err := reader.Recv(); err != nil {
		t.Fatal(err)
	}
	session, ok := h.sessions.Get("s-proxy", eventsv1.NodeType_NODE_TYPE_PROXY)
	if !ok {
		t.Fatal("no session")
	}
	big := &nodev1.SessionResponse{Message: &nodev1.SessionResponse_LiveMessage{LiveMessage: &nodev1.LiveChannelDelivery{
		Channel: "c", TypeId: "T", Payload: bytes.Repeat([]byte("x"), maxLivePayloadBytes),
	}}}
	if proto.Size(big) < maxLivePayloadBytes {
		t.Fatal("the message is too small to fill the window")
	}

	// The client never reads again: the HTTP/2 window fills, sends block, and the queue overflows. The
	// session must still end, which a send blocked inside the handler used to prevent.
	deadline := time.Now().Add(patience)
	for testutil.ToFloat64(h.metrics.ended.WithLabelValues(endSlow)) != 1 {
		if time.Now().After(deadline) {
			t.Fatal("a node that stopped reading kept its session")
		}
		session.Send(big)
		time.Sleep(10 * time.Millisecond)
	}

	h.sessions.WhileCurrent(session, func() { t.Error("the ended session is still routed to") })
}

// Without its own pings the gateway would keep the session of a node that is gone for as long as TCP does.
func TestASessionWhoseNodeIsGoneEnds(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		h := start(t, patience)
		stream, err := h.client.Session(metadata.AppendToOutgoingContext(t.Context(), "authorization", "Bearer "+lobbyToken))
		if err != nil {
			t.Fatal(err)
		}
		send(t, stream, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Hello{Hello: hello(eventsv1.NodeType_NODE_TYPE_BACKEND)}})
		if _, err := stream.Recv(); err != nil {
			t.Fatal(err)
		}
		noticed := (serverPingFactor*sessionkeepalive.PingSeconds + sessionkeepalive.PongTimeoutSeconds) * time.Second

		time.Sleep(2 * noticed)
		synctest.Wait()
		if len(h.sessions.All()) != 1 {
			t.Fatal("a quiet node that answers pings lost its session")
		}
		h.link.dead.Store(true)
		time.Sleep(2 * noticed)
		synctest.Wait()

		if len(h.sessions.All()) != 0 {
			t.Errorf("the session is still open %v after its node was gone", 2*noticed)
		}
	})
}

func TestDeliveriesOfASessionThatEndsCountAsDropped(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	session, ok := h.sessions.Get("s-proxy", eventsv1.NodeType_NODE_TYPE_PROXY)
	if !ok {
		t.Fatal("no session")
	}
	command := marshal(t, &eventsv1.NodeCommand{Target: &eventsv1.NodeCommand_All{All: true}, Command: "say hi"})
	h.router.Handle(context.Background(), kafkatopics.NodeCommand, command)
	if _, err := proxy.Recv(); err != nil {
		t.Fatalf("the delivery: %v", err)
	}
	if err := proxy.CloseSend(); err != nil {
		t.Fatal(err)
	}
	for {
		if _, err := proxy.Recv(); err != nil {
			break
		}
	}
	// One whose target was looked up just before the session ended.
	h.router.deliver([]*Session{session}, deliveryTransfer, func(*nodev1.Delivery) {})

	for _, kind := range []deliveryKind{deliveryCommand, deliveryTransfer} {
		if got := testutil.ToFloat64(h.metrics.deliveries.WithLabelValues(string(kind), outcomeDropped)); got != 1 {
			t.Errorf("%s: %v dropped, want 1", kind, got)
		}
	}
}

func TestAStoppingGatewayLetsItsNodesGoAtOnce(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	lobby := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	started := time.Now()

	Stop(h.server, h.sessions, patience)

	if took := time.Since(started); took > patience/2 {
		t.Errorf("the gateway held its sessions for %v", took)
	}
	for _, stream := range []nodev1.GatewayService_SessionClient{proxy, lobby} {
		if got := code(t, stream); got != codes.Unavailable {
			t.Errorf("a session ended with %v, want Unavailable", got)
		}
	}
	if left := len(h.sessions.All()); left != 0 {
		t.Errorf("%d sessions are left", left)
	}
}

func TestASessionThatOpensWhileTheGatewayStopsEndsToo(t *testing.T) {
	sessions := NewRegistry()
	sessions.Close()
	var ended error

	sessions.Add(newSession(Peer{ServerID: "s-lobby"}, hello(eventsv1.NodeType_NODE_TYPE_BACKEND), 1, func(cause error) { ended = cause }))

	if !errors.Is(ended, ErrStopping) {
		t.Errorf("the session ended with %v", ended)
	}
}
