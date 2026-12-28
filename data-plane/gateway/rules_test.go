package gateway

import (
	"errors"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/prometheus/client_golang/prometheus/testutil"
	"google.golang.org/grpc/codes"
	"google.golang.org/protobuf/proto"
	"google.golang.org/protobuf/types/known/durationpb"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkakeys"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/runtimeprofiles"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

func TestEachPodRoleRunsItsNodeTypes(t *testing.T) {
	allowed := map[runtimeprofiles.Role][]eventsv1.NodeType{
		runtimeprofiles.RoleProxy:   {eventsv1.NodeType_NODE_TYPE_PROXY, eventsv1.NodeType_NODE_TYPE_TEMPLATE_AGENT},
		runtimeprofiles.RoleBackend: {eventsv1.NodeType_NODE_TYPE_BACKEND, eventsv1.NodeType_NODE_TYPE_TEMPLATE_AGENT},
	}
	for role, types := range allowed {
		for value := range eventsv1.NodeType_name {
			nodeType := eventsv1.NodeType(value)
			want := false
			for _, ok := range types {
				want = want || ok == nodeType
			}
			err := checkHello(Peer{Role: role}, hello(nodeType))
			if (err == nil) != want {
				t.Errorf("%s pod running %v: %v", role, nodeType, err)
			}
		}
	}
}

// commandResult sends a server command and returns its result.
func commandResult(t *testing.T, stream nodev1.GatewayService_SessionClient, request *nodev1.ServerCommandRequest) *nodev1.ServerCommandResult {
	t.Helper()
	send(t, stream, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_ServerCommand{ServerCommand: request}})
	return result(t, stream, request.GetRequestId())
}

func TestServerCommandRules(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", PermissionGroupId: "admin"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":admin"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminServer}})
	sessions := map[string]nodev1.GatewayService_SessionClient{
		"proxy":   h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY),
		"backend": h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND),
		"agent":   h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_TEMPLATE_AGENT),
	}
	kill := &nodev1.ServerCommandRequest_Kill{Kill: &eventsv1.KillServer{}}
	push := &nodev1.ServerCommandRequest_PushTemplate{PushTemplate: &eventsv1.PushTemplate{}}
	tests := []struct {
		name, from, want string
		request          *nodev1.ServerCommandRequest
	}{
		{"plugin kills its own server", "backend", "", &nodev1.ServerCommandRequest{Command: kill}},
		{"plugin pushes another server", "backend", errNotOwnServer.Error(), &nodev1.ServerCommandRequest{ServerId: "s-other", Command: push}},
		{"template agents send none", "agent", rejectNodeType, &nodev1.ServerCommandRequest{Command: kill}},
		{"backends act for no admin", "backend", rejectNodeType, &nodev1.ServerCommandRequest{ActingPlayerUuid: adminUUID, ServerId: "s-x", Command: kill}},
		{"admins name their target", "proxy", rejectInvalid, &nodev1.ServerCommandRequest{ActingPlayerUuid: adminUUID, Command: kill}},
		{"admins push any server", "proxy", "", &nodev1.ServerCommandRequest{ActingPlayerUuid: adminUUID, ServerId: "s-other", Command: push}},
		{"acting player must be a uuid", "proxy", rejectInvalid, &nodev1.ServerCommandRequest{ActingPlayerUuid: "Jevzo", ServerId: "s-x", Command: kill}},
		{"requests name a group", "backend", rejectInvalid, &nodev1.ServerCommandRequest{Command: &nodev1.ServerCommandRequest_Request{Request: &eventsv1.RequestServer{}}}},
		{"no command", "backend", rejectInvalid, &nodev1.ServerCommandRequest{}},
	}
	for i, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			tt.request.RequestId = string(rune('a' + i))

			if got := commandResult(t, sessions[tt.from], tt.request); got.GetError() != tt.want {
				t.Errorf("result %v, want error %q", got, tt.want)
			}
		})
	}
}

func TestAServerCommandThatCannotBePublishedIsNotReportedAsDone(t *testing.T) {
	h := start(t, patience)
	h.published.failing = kafkatopics.ServerCommand
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	got := commandResult(t, backend, &nodev1.ServerCommandRequest{RequestId: "r", Command: &nodev1.ServerCommandRequest_Stop{Stop: &eventsv1.StopServer{}}})

	if got.GetError() != rejectUnavailable {
		t.Errorf("result %v", got)
	}
}

func consoleCommand(actor string, command *eventsv1.NodeCommand) *nodev1.SessionRequest {
	return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_NodeCommand{NodeCommand: &nodev1.NodeCommandRequest{ActingPlayerUuid: actor, Command: command}}}
}

func TestConsoleCommandsFailClosedAndKeyByTarget(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", PermissionGroupId: "owner"}
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-proxy", PermissionGroupId: "missing"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":owner"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.Wildcard}})
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)

	send(t, proxy, consoleCommand(visitorUUID, &eventsv1.NodeCommand{Target: &eventsv1.NodeCommand_All{All: true}, Command: "op x"}))
	send(t, proxy, consoleCommand(adminUUID, &eventsv1.NodeCommand{Target: &eventsv1.NodeCommand_ServerId{ServerId: "s-lobby"}, Command: "say 1"}))
	send(t, proxy, consoleCommand(adminUUID, &eventsv1.NodeCommand{Target: &eventsv1.NodeCommand_GroupId{GroupId: "bedwars"}, Command: "say 2"}))
	send(t, proxy, consoleCommand(adminUUID, &eventsv1.NodeCommand{Target: &eventsv1.NodeCommand_All{All: true}, Command: "say 3"}))
	send(t, proxy, consoleCommand(adminUUID, &eventsv1.NodeCommand{Command: "say 4"}))

	published := h.settle(t, proxy)
	var keys []string
	for _, event := range published {
		keys = append(keys, event.key)
	}
	if len(keys) != 3 || keys[0] != "s-lobby" || keys[1] != "bedwars" || keys[2] != kafkakeys.AllNodes {
		t.Errorf("published keys %v; a wildcard grants console commands", keys)
	}
	if testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageNodeCommand, rejectUnavailable)) != 1 ||
		testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageNodeCommand, rejectInvalid)) != 1 {
		t.Error("a missing permission group must refuse as unavailable, an untargeted command as invalid")
	}
}

func TestAValkeyOutageRefusesAdminCommands(t *testing.T) {
	h := start(t, patience)
	h.state.sessionErr = errors.New("valkey is down")
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)

	send(t, proxy, consoleCommand(adminUUID, &eventsv1.NodeCommand{Target: &eventsv1.NodeCommand_All{All: true}, Command: "op x"}))

	if published := h.settle(t, proxy); len(published) != 0 {
		t.Errorf("published %v", published)
	}
	if testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageNodeCommand, rejectUnavailable)) != 1 {
		t.Error("the outage was not counted")
	}
}

func TestNodeEventsArePublishedWithTheirKeys(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-proxy", ServerId: "s-lobby"}
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	toLobby := &eventsv1.TransferRequested_GroupId{GroupId: "lobby"}

	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID}, Destination: toLobby,
	}}})
	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID},
	}}})
	// Not a uuid, but part of another session key.
	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: "name:jevzo"}, Destination: toLobby,
	}}})
	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_PlayerActivity{PlayerActivity: &nodev1.PlayerActivityReport{
		PlayerUuid: visitorUUID, Activity: &nodev1.PlayerActivityReport_Disconnected{Disconnected: &eventsv1.PlayerDisconnected{ProxyId: "forged"}},
	}}})
	fromProxy := h.settle(t, proxy)
	send(t, backend, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID}, Destination: toLobby,
	}}})
	send(t, backend, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_GameState{GameState: &nodev1.GameStateUpdate{GameState: eventsv1.GameState_GAME_STATE_INGAME}}})
	fromBackend := h.settle(t, backend)

	if len(fromProxy) != 2 || fromProxy[0].topic != kafkatopics.PlayerTransfer || fromProxy[0].key != visitorUUID ||
		fromProxy[1].event.(*eventsv1.PlayerActivity).GetDisconnected().GetProxyId() != "s-proxy" {
		t.Errorf("from the proxy %+v; a transfer without destination is invalid and the proxy id is the pod's", fromProxy)
	}
	if actor := fromProxy[0].event.(*eventsv1.TransferRequested).GetMetadata().GetActor().GetSystem(); actor != "server s-proxy" {
		t.Errorf("the transfer's actor is %q", actor)
	}
	if len(fromBackend) != 2 || fromBackend[0].key != visitorUUID || fromBackend[1].topic != kafkatopics.ServerGamestate || fromBackend[1].key != "s-lobby" {
		t.Errorf("from the backend %+v", fromBackend)
	}
}

func TestNodesKickOnlyWhomTheirNodeTypeMayAndNeverMoveAWholeServer(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-other-proxy", ServerId: "s-lobby"}
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", ServerId: "s-other"}
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	kick := func(player string) *nodev1.SessionRequest {
		return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
			Subject:     &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: player},
			Destination: &eventsv1.TransferRequested_KickMessage{KickMessage: "<red>Banned"},
		}}}
	}
	wholeServer := &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_FromServerId{FromServerId: "s-lobby"}, Destination: &eventsv1.TransferRequested_GroupId{GroupId: "lobby"},
	}}}

	// Only the controller knows of a newer login.
	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_ReplacedLogin{ReplacedLogin: &eventsv1.ReplacedLogin{PlayerUuid: visitorUUID, ProxyId: "s-other-proxy"}},
	}}})
	// A proxy kicks anyone, also a player on another proxy; a backend only the player on it.
	send(t, proxy, kick(visitorUUID))
	send(t, proxy, kick(adminUUID))
	send(t, proxy, wholeServer)
	fromProxy := h.settle(t, proxy)
	send(t, backend, kick(visitorUUID))
	send(t, backend, kick(adminUUID))
	send(t, backend, kick("0192d2c1-0000-7000-8000-0000000000ff"))
	send(t, backend, wholeServer)
	h.awaitRefusals(t, messageTransfer, rejectNotOwnServer, 2)
	fromBackend := h.settle(t, backend)

	if len(fromProxy) != 2 || fromProxy[0].key != visitorUUID || fromProxy[1].key != adminUUID {
		t.Errorf("from the proxy %+v", fromProxy)
	}
	if len(fromBackend) != 1 || fromBackend[0].key != visitorUUID {
		t.Errorf("from the backend %+v; only its own player may be kicked", fromBackend)
	}
	if got := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageTransfer, rejectNodeType)); got != 2 {
		t.Errorf("whole-server refusals = %v, want 2", got)
	}
}

// Kafka keeps every transfer for days and a proxy looks its destination up, so a plugin may not fill either.
func TestTransfersNameTheirDestinationInBounds(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	transfer := func(request *eventsv1.TransferRequested) *nodev1.SessionRequest {
		request.Subject = &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID}
		return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: request}}
	}

	send(t, proxy, transfer(&eventsv1.TransferRequested{Destination: &eventsv1.TransferRequested_KickMessage{KickMessage: strings.Repeat("ü", maxKickMessage)}}))
	send(t, proxy, transfer(&eventsv1.TransferRequested{Destination: &eventsv1.TransferRequested_KickMessage{KickMessage: strings.Repeat("ü", maxKickMessage+1)}}))
	send(t, proxy, transfer(&eventsv1.TransferRequested{Destination: &eventsv1.TransferRequested_GroupId{GroupId: strings.Repeat("g", maxDestinationID+1)}}))
	send(t, proxy, transfer(&eventsv1.TransferRequested{Destination: &eventsv1.TransferRequested_ServerId{ServerId: strings.Repeat("s", maxDestinationID+1)}}))
	published := h.settle(t, proxy)

	if len(published) != 1 {
		t.Errorf("published %d transfers, want only the one within the bounds", len(published))
	}
	if got := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageTransfer, rejectInvalid)); got != 3 {
		t.Errorf("refusals = %v, want 3", got)
	}
}

func TestABackendMovesOnlyThePlayersOnIt(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-other-proxy", ServerId: "s-lobby"}
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", ServerId: "s-other"}
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	toGroup := func(player string) *nodev1.SessionRequest {
		return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
			Subject:     &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: player},
			Destination: &eventsv1.TransferRequested_GroupId{GroupId: "bedwars"},
		}}}
	}
	toServer := &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: adminUUID}, Destination: &eventsv1.TransferRequested_ServerId{ServerId: "s-lobby"},
	}}}

	send(t, proxy, toGroup(visitorUUID))
	send(t, proxy, toGroup(adminUUID))
	fromProxy := h.settle(t, proxy)
	send(t, backend, toGroup(visitorUUID))
	send(t, backend, toGroup(adminUUID))
	send(t, backend, toServer)
	h.awaitRefusals(t, messageTransfer, rejectNotOwnServer, 2)
	fromBackend := h.settle(t, backend)

	if len(fromProxy) != 2 {
		t.Errorf("from the proxy %+v; a proxy moves anyone", fromProxy)
	}
	if len(fromBackend) != 1 || fromBackend[0].key != visitorUUID {
		t.Errorf("from the backend %+v; only its own player may be moved", fromBackend)
	}
}

// A plugin that moves a player as they join asks before their proxy's report has come through Kafka.
func TestABackendMovesAPlayerWhoseArrivalDoesNotShowYet(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ServerId: "s-other"}
	h.state.arriving = map[string]*arrival{visitorUUID: {serverID: "s-lobby"}}
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	send(t, backend, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject:     &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID},
		Destination: &eventsv1.TransferRequested_GroupId{GroupId: "bedwars"},
	}}})

	if waited := h.settle(t, backend); len(waited) != 0 {
		t.Errorf("published %+v before the player showed", waited)
	}
	select {
	case event := <-h.published.events:
		if event.topic != kafkatopics.PlayerTransfer || event.key != visitorUUID {
			t.Errorf("published %+v", event)
		}
	case <-time.After(patience):
		t.Fatal("the move was never published")
	}
}

// Each waiting move reads the live state again and again, so a plugin may not pile them up.
func TestABackendMayWaitForOnlySoManyArrivals(t *testing.T) {
	h := start(t, patience)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	session, ok := h.sessions.Get("s-lobby", eventsv1.NodeType_NODE_TYPE_BACKEND)
	if !ok {
		t.Fatal("no session")
	}
	for range maxArrivals {
		session.arrivals <- struct{}{}
	}

	send(t, backend, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject:     &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID},
		Destination: &eventsv1.TransferRequested_GroupId{GroupId: "bedwars"},
	}}})
	h.settle(t, backend)

	if got := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageTransfer, rejectNotOwnServer)); got != 1 {
		t.Errorf("refusals = %v, want 1 at once", got)
	}
}

func TestABackendTransferIsRefusedWhileSessionsCannotBeRead(t *testing.T) {
	h := start(t, patience)
	h.state.sessionErr = errors.New("valkey down")
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	send(t, backend, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject:     &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID},
		Destination: &eventsv1.TransferRequested_KickMessage{KickMessage: "Bye"},
	}}})

	if published := h.settle(t, backend); len(published) != 0 {
		t.Errorf("published %+v", published)
	}
	if testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageTransfer, rejectUnavailable)) != 1 {
		t.Error("the refusal was not counted as unavailable")
	}
}

func TestTemplateAgentsOnlyAnswerAndPush(t *testing.T) {
	h := start(t, patience)
	for _, token := range []string{lobbyToken, proxyToken} {
		agent := h.welcomed(t, token, eventsv1.NodeType_NODE_TYPE_TEMPLATE_AGENT)

		send(t, agent, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Heartbeat{Heartbeat: &nodev1.Heartbeat{Players: 1}}})
		send(t, agent, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_LivePublish{LivePublish: &nodev1.LiveChannelPublish{Channel: "c", TypeId: "T"}}})
		send(t, agent, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
			Subject: &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID}, Destination: &eventsv1.TransferRequested_GroupId{GroupId: "lobby"},
		}}})
		// The command's result is the barrier: everything sent before it has been handled.
		commandResult(t, agent, &nodev1.ServerCommandRequest{RequestId: token, Command: &nodev1.ServerCommandRequest_Kill{Kill: &eventsv1.KillServer{}}})
	}

	select {
	case event := <-h.published.events:
		t.Errorf("a template agent published %+v", event)
	default:
	}
	for _, message := range []string{messageLivePublish, messageTransfer} {
		if testutil.ToFloat64(h.metrics.rejected.WithLabelValues(message, rejectNodeType)) != 2 {
			t.Errorf("%s from agents was not refused", message)
		}
	}
}

func TestProxiesSnapshotTheirPlayers(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	players := []*eventsv1.SnapshotPlayer{{PlayerUuid: visitorUUID, PlayerName: "Jevzo", ServerId: "s-lobby"}}

	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_PlayerSnapshot{PlayerSnapshot: &nodev1.PlayerSnapshot{Players: players}}})
	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_PlayerSnapshot{PlayerSnapshot: &nodev1.PlayerSnapshot{
		Players: []*eventsv1.SnapshotPlayer{{PlayerUuid: "Jevzo"}},
	}}})
	send(t, backend, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_PlayerSnapshot{PlayerSnapshot: &nodev1.PlayerSnapshot{Players: players}}})

	published := append(h.settle(t, proxy), h.settle(t, backend)...)
	if len(published) != 1 || published[0].topic != kafkatopics.PlayerSnapshot || published[0].key != "s-proxy" ||
		published[0].event.(*eventsv1.ProxyPlayersSnapshot).GetProxyId() != "s-proxy" {
		t.Errorf("published %+v; only the proxy's valid snapshot counts", published)
	}
}

// All players of the largest network OgCloud is made for (D-0053) on one proxy still fit into its snapshot.
func TestAMessageMayBeAsLargeAsAProxysPlayersNeedAndNoLarger(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	snapshot := func(players int) *nodev1.SessionRequest {
		player := &eventsv1.SnapshotPlayer{PlayerUuid: visitorUUID, PlayerName: "SixteenCharacter", ServerId: adminUUID}
		return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_PlayerSnapshot{PlayerSnapshot: &nodev1.PlayerSnapshot{
			Players: slices.Repeat([]*eventsv1.SnapshotPlayer{player}, players),
		}}}
	}

	send(t, proxy, snapshot(5_000))
	if published := h.settle(t, proxy); len(published) != 1 {
		t.Fatalf("published %d snapshots, want the one of 5,000 players", len(published))
	}

	send(t, proxy, snapshot(20_000))
	if got := code(t, proxy); got != codes.ResourceExhausted {
		t.Errorf("a message of 2 MB: %v", got)
	}
}

func TestInGameNpcEditsNeedAnAdminOnTheBackend(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", ServerId: "s-lobby", PermissionGroupId: "builder"}
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-proxy", ServerId: "s-other", PermissionGroupId: "builder"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":builder"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminNpc}})
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	const shop, old = "0192d2c1-0000-7000-8000-00000000000a", "0192d2c1-0000-7000-8000-00000000000b"
	change := func(actor string, request *nodev1.NpcChangeRequest) *nodev1.SessionRequest {
		request.ActingPlayerUuid = actor
		return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_NpcChange{NpcChange: request}}
	}
	create := func(group string) *nodev1.NpcChangeRequest {
		return &nodev1.NpcChangeRequest{Change: &nodev1.NpcChangeRequest_Create{Create: &nodev1.Npc{NpcId: shop, GroupId: group, Title: "Shop"}}}
	}
	update := func(id string) *nodev1.NpcChangeRequest {
		return &nodev1.NpcChangeRequest{Change: &nodev1.NpcChangeRequest_Update{Update: &nodev1.NpcPatch{NpcId: id, Title: proto.String("Shop")}}}
	}

	send(t, backend, change(adminUUID, create("lobby")))
	send(t, backend, change(adminUUID, update(shop)))
	send(t, backend, change(adminUUID, &nodev1.NpcChangeRequest{Change: &nodev1.NpcChangeRequest_DeleteNpcId{DeleteNpcId: old}}))
	send(t, backend, change(adminUUID, create("bedwars")))
	send(t, backend, change(adminUUID, update("shop")))
	send(t, backend, change(visitorUUID, create("lobby")))

	published := h.settle(t, backend)
	if len(published) != 3 || published[0].topic != kafkatopics.NpcChange {
		t.Fatalf("published %+v", published)
	}
	created := published[0].event.(*internalv1.NpcChangeRequested)
	if id := created.GetCreate().GetNpcId(); id == shop || !uuidText.MatchString(id) || published[0].key != id ||
		created.GetCreate().GetTitle() != "Shop" || created.GetGroupId() != "lobby" || created.GetMetadata().GetActor().GetPlayerUuid() != adminUUID {
		t.Errorf("a new NPC gets a gateway id and the admin as actor: %v", created)
	}
	if published[1].key != shop || published[1].event.(*internalv1.NpcChangeRequested).GetUpdate() == nil || published[2].key != old {
		t.Errorf("published %+v", published[1:])
	}
	if testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageNpcChange, rejectInvalid)) != 2 ||
		testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageNpcChange, errPlayerElsewhere.Error())) != 1 {
		t.Error("another group's NPC, a malformed id and a player on another server must be refused")
	}
}

func TestInGamePortalEditsNeedAnAdminOnTheBackend(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", ServerId: "s-lobby", PermissionGroupId: "builder"}
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-proxy", ServerId: "s-lobby", PermissionGroupId: "npcs"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":builder"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminPortal}})
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":npcs"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminNpc}})
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	const gate, old = "0192d2c1-0000-7000-8000-00000000000a", "0192d2c1-0000-7000-8000-00000000000b"
	change := func(actor string, request *nodev1.PortalChangeRequest) *nodev1.SessionRequest {
		request.ActingPlayerUuid = actor
		return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_PortalChange{PortalChange: request}}
	}
	create := func(group string) *nodev1.PortalChangeRequest {
		return &nodev1.PortalChangeRequest{Change: &nodev1.PortalChangeRequest_Create{Create: &nodev1.Portal{PortalId: gate, GroupId: group, Name: "gate"}}}
	}
	update := func(id string) *nodev1.PortalChangeRequest {
		return &nodev1.PortalChangeRequest{Change: &nodev1.PortalChangeRequest_Update{Update: &nodev1.PortalPatch{PortalId: id, Name: proto.String("gate")}}}
	}

	send(t, backend, change(adminUUID, create("lobby")))
	send(t, backend, change(adminUUID, update(gate)))
	send(t, backend, change(adminUUID, &nodev1.PortalChangeRequest{Change: &nodev1.PortalChangeRequest_DeletePortalId{DeletePortalId: old}}))
	send(t, backend, change(adminUUID, create("bedwars")))
	send(t, backend, change(adminUUID, update("gate")))
	send(t, backend, change(adminUUID, &nodev1.PortalChangeRequest{}))
	send(t, backend, change("Jevzo", create("lobby")))
	send(t, backend, change(visitorUUID, create("lobby")))

	published := h.settle(t, backend)
	if len(published) != 3 || published[0].topic != kafkatopics.PortalChange {
		t.Fatalf("published %+v", published)
	}
	created := published[0].event.(*internalv1.PortalChangeRequested)
	if id := created.GetCreate().GetPortalId(); id == gate || !uuidText.MatchString(id) || published[0].key != id ||
		created.GetCreate().GetName() != "gate" || created.GetGroupId() != "lobby" || created.GetMetadata().GetActor().GetPlayerUuid() != adminUUID {
		t.Errorf("a new portal gets a gateway id and the admin as actor: %v", created)
	}
	if published[1].key != gate || published[1].event.(*internalv1.PortalChangeRequested).GetUpdate() == nil || published[2].key != old {
		t.Errorf("published %+v", published[1:])
	}
	if invalid := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messagePortalChange, rejectInvalid)); invalid != 4 {
		t.Errorf("%v invalid edits were refused, want 4", invalid)
	}
	if denied := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messagePortalChange, errNotPermitted.Error())); denied != 1 {
		t.Errorf("%v edits without the permission were refused, want 1", denied)
	}
}

// adminResult reads session messages until the result of requestID arrives.
func adminResult(t *testing.T, stream nodev1.GatewayService_SessionClient, requestID string) *nodev1.AdminRequestResult {
	t.Helper()
	for {
		response, err := stream.Recv()
		if err != nil {
			t.Fatalf("Recv: %v", err)
		}
		if got := response.GetAdminRequestResult(); got.GetRequestId() == requestID {
			return got
		}
	}
}

func TestInGameAdminChangesNeedTheirAdminNodeAndAKnownTarget(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", PermissionGroupId: "staff"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":staff"] = marshal(t, &nodev1.PermissionGroup{
		Permissions: []string{permissionnodes.AdminGroup, permissionnodes.AdminPermission},
	})
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":vip"] = marshal(t, &nodev1.PermissionGroup{PermissionGroupId: "vip"})
	h.state.models[string(valkeykeys.ReadModelGroup)+":lobby"] = marshal(t, &eventsv1.GroupUpdated{GroupId: "lobby"})
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	maintenance := func(group string) *nodev1.AdminRequest {
		return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_GroupMaintenance{GroupMaintenance: &nodev1.GroupMaintenanceChange{GroupId: group, Enabled: true}}}
	}
	rank := func(group string, duration *durationpb.Duration) *nodev1.AdminRequest {
		return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_Rank{Rank: &nodev1.RankChange{
			PlayerUuid: visitorUUID, PermissionGroupId: group, Duration: duration,
		}}}
	}
	cases := []struct {
		id      string
		request *nodev1.AdminRequest
		want    string
	}{
		{"lobby", maintenance("lobby"), ""},
		{"bedwars", maintenance("bedwars"), errUnknownGroup.Error()},
		{"network", &nodev1.AdminRequest{Change: &nodev1.AdminRequest_NetworkMaintenance{NetworkMaintenance: &nodev1.NetworkMaintenanceChange{}}}, errNotPermitted.Error()},
		{"rank", rank("vip", durationpb.New(time.Hour)), ""},
		{"permanent", rank("vip", nil), ""},
		{"ghost", rank("ghost", durationpb.New(time.Hour)), errUnknownPermissionGroup.Error()},
		{"negative", rank("vip", durationpb.New(-time.Hour)), rejectInvalid},
	}

	for _, c := range cases {
		c.request.RequestId, c.request.ActingPlayerUuid = c.id, adminUUID
		send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_AdminRequest{AdminRequest: c.request}})
		if got := adminResult(t, proxy, c.id); got.GetError() != c.want {
			t.Errorf("%s: error %q, want %q", c.id, got.GetError(), c.want)
		}
	}

	published := h.settle(t, proxy)
	if len(published) != 3 || published[0].topic != kafkatopics.AdminChange || published[0].key != "lobby" || published[1].key != visitorUUID {
		t.Fatalf("published %+v", published)
	}
	timed, permanent := published[1].event.(*internalv1.AdminChangeRequested), published[2].event.(*internalv1.AdminChangeRequested)
	if actor := timed.GetMetadata().GetActor().GetPlayerUuid(); actor != adminUUID {
		t.Errorf("actor %s", actor)
	}
	if timed.GetRank().GetDuration().AsDuration() != time.Hour || permanent.GetRank().GetDuration() != nil {
		t.Errorf("durations %v and %v, want 1h and permanent", timed.GetRank().GetDuration(), permanent.GetRank().GetDuration())
	}
}

// Who an admin moves in game stands in the audit log under their name (D-0352), so a proxy cannot just claim one.
func TestAdminsMovesNeedTheRightOnTheSendingProxy(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", PermissionGroupId: "admin"}
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-proxy", PermissionGroupId: "default"}
	h.state.sessions[elsewhereUUID] = &internalv1.PlayerSession{PlayerUuid: elsewhereUUID, ProxyId: "s-other", PermissionGroupId: "admin"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":admin"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminPlayer}})
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":default"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminCommand}})
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	toBedwars := func() *eventsv1.TransferRequested {
		return &eventsv1.TransferRequested{
			Subject:     &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID},
			Destination: &eventsv1.TransferRequested_GroupId{GroupId: "bedwars"},
		}
	}
	wholeServer := &eventsv1.TransferRequested{
		Subject: &eventsv1.TransferRequested_FromServerId{FromServerId: "s-lobby"}, Destination: &eventsv1.TransferRequested_GroupId{GroupId: "bedwars"},
	}

	for _, c := range []struct {
		id, actor string
		transfer  *eventsv1.TransferRequested
		want      string
	}{
		{"visitor", visitorUUID, toBedwars(), errNotPermitted.Error()},
		{"elsewhere", elsewhereUUID, toBedwars(), errPlayerElsewhere.Error()},
		{"no uuid", "jevzo", toBedwars(), rejectInvalid},
		{"a whole server", adminUUID, wholeServer, rejectInvalid},
		{"nothing", adminUUID, nil, rejectInvalid},
		{"admin", adminUUID, toBedwars(), ""},
	} {
		send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_AdminRequest{AdminRequest: &nodev1.AdminRequest{
			RequestId: c.id, ActingPlayerUuid: c.actor, Change: &nodev1.AdminRequest_Transfer{Transfer: c.transfer},
		}}})
		if got := adminResult(t, proxy, c.id); got.GetError() != c.want {
			t.Errorf("%s: error %q, want %q", c.id, got.GetError(), c.want)
		}
	}

	published := h.settle(t, proxy)
	if len(published) != 1 {
		t.Fatalf("published %v", published)
	}
	moved, ok := published[0].event.(*eventsv1.TransferRequested)
	if !ok || published[0].topic != kafkatopics.PlayerTransfer || published[0].key != visitorUUID ||
		moved.GetGroupId() != "bedwars" || moved.GetMetadata().GetActor().GetPlayerUuid() != adminUUID {
		t.Errorf("published %+v", published[0])
	}
}
