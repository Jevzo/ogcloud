package gateway

import (
	"strconv"
	"testing"
	"time"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/nodeerrors"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

func stop(target, actor, requestID string) *nodev1.SessionRequest {
	return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_ServerCommand{ServerCommand: &nodev1.ServerCommandRequest{
		RequestId: requestID, ServerId: target, ActingPlayerUuid: actor, Command: &nodev1.ServerCommandRequest_Stop{Stop: &eventsv1.StopServer{}},
	}}}
}

// result reads session messages until the result of requestID arrives.
func result(t *testing.T, stream nodev1.GatewayService_SessionClient, requestID string) *nodev1.ServerCommandResult {
	t.Helper()
	for {
		response, err := stream.Recv()
		if err != nil {
			t.Fatalf("Recv: %v", err)
		}
		if got := response.GetServerCommandResult(); got.GetRequestId() == requestID {
			return got
		}
	}
}

func TestPluginsMayStopOnlyTheirOwnServer(t *testing.T) {
	h := start(t, patience)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	send(t, backend, stop("", "", "own"))
	send(t, backend, stop("s-other", "", "other"))

	if own := result(t, backend, "own"); own.GetError() != "" || own.GetServerId() != "s-lobby" {
		t.Errorf("own = %v", own)
	}
	if other := result(t, backend, "other"); other.GetError() != errNotOwnServer.Error() || other.GetServerId() != "s-other" {
		t.Errorf("other = %v", other)
	}
	published := h.settle(t, backend)
	if len(published) != 1 || published[0].topic != kafkatopics.ServerCommand || published[0].key != "s-lobby" {
		t.Errorf("published %v", published)
	}
}

func requestServer(groupID, actor, requestID string) *nodev1.SessionRequest {
	return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_ServerCommand{ServerCommand: &nodev1.ServerCommandRequest{
		RequestId: requestID, ActingPlayerUuid: actor, Command: &nodev1.ServerCommandRequest_Request{Request: &eventsv1.RequestServer{GroupId: groupID}},
	}}}
}

// groups writes the group-list read model: each group and the most servers it may run, and the static ones.
func (h *harness) groups(t *testing.T, maxInstances map[string]uint32, static ...string) {
	t.Helper()
	list := &nodev1.ListGroupsResponse{}
	for id, most := range maxInstances {
		list.Groups = append(list.Groups, &nodev1.GroupInfo{GroupId: id, MaxInstances: most})
	}
	for _, id := range static {
		list.Groups = append(list.Groups, &nodev1.GroupInfo{GroupId: id, GroupType: eventsv1.GroupType_GROUP_TYPE_STATIC})
	}
	h.state.models[string(valkeykeys.ReadModelGroupList)+":"+valkeykeys.ListId] = marshal(t, list)
}

func TestPluginsMayRequestServersAndLearnTheirIds(t *testing.T) {
	h := start(t, patience)
	h.groups(t, map[string]uint32{"bedwars": 1})
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	send(t, backend, requestServer("bedwars", "", "r-1"))

	got := result(t, backend, "r-1")
	if got.GetError() != "" || !uuidText.MatchString(got.GetServerId()) {
		t.Fatalf("result = %v", got)
	}
	published := h.settle(t, backend)
	command, ok := published[0].event.(*eventsv1.ServerCommand)
	if !ok || command.GetServerId() != got.GetServerId() || command.GetRequest().GetGroupId() != "bedwars" ||
		command.GetMetadata().GetActor().GetSystem() != "server s-lobby" {
		t.Errorf("published %v", published)
	}
}

func TestPluginsGetNoServersBeyondTheGroupsMaximum(t *testing.T) {
	h := start(t, patience)
	h.groups(t, map[string]uint32{"lobby": 2, "bedwars": 1}, "smp", "citybuild")
	h.state.servers = append(h.state.servers,
		&internalv1.ServerRecord{ServerId: "smp-1", GroupId: "smp", State: eventsv1.ServerState_SERVER_STATE_RUNNING},
		&internalv1.ServerRecord{ServerId: "b-1", GroupId: "bedwars", State: eventsv1.ServerState_SERVER_STATE_DRAINING},
		&internalv1.ServerRecord{ServerId: "l-2", GroupId: "lobby", State: eventsv1.ServerState_SERVER_STATE_STOPPED})
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", PermissionGroupId: "admin"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":admin"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminServer}})
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)

	for _, test := range []struct{ group, actor, want string }{
		{"lobby", "", ""},
		{"bedwars", "", nodeerrors.GroupFull},
		{"ghost", "", nodeerrors.UnknownGroup},
		// An admin in game may go past it, as in the dashboard, which also knows its groups and their static ones.
		{"bedwars", adminUUID, ""},
		{"ghost", adminUUID, nodeerrors.UnknownGroup},
		{"smp", adminUUID, nodeerrors.GroupFull},
		// Kept off by its maximum of 0, which holds for the autoscaler alone.
		{"citybuild", adminUUID, ""},
	} {
		send(t, proxy, requestServer(test.group, test.actor, test.group+test.actor))
		if got := result(t, proxy, test.group+test.actor); got.GetError() != test.want {
			t.Errorf("a server of %s for %q: %v, want error %q", test.group, test.actor, got, test.want)
		}
	}

	if published := h.settle(t, proxy); len(published) != 3 {
		t.Errorf("published %v", published)
	}
}

func TestPluginsMayRequestOnlyAFewServersAMinute(t *testing.T) {
	h := start(t, patience)
	h.groups(t, map[string]uint32{"bedwars": 100})
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	request := func(id string) string {
		send(t, backend, requestServer("bedwars", "", id))
		return result(t, backend, id).GetError()
	}

	for i := range serverRequestsPerMinute {
		if got := request(strconv.Itoa(i)); got != "" {
			t.Fatalf("request %d: %s", i, got)
		}
		h.settle(t, backend)
	}
	if got := request("over"); got != nodeerrors.RateLimited {
		t.Errorf("one more: %q", got)
	}
	// The budget is the server's, so a plugin gets no new one by connecting again.
	backend = h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	if got := request("reconnected"); got != nodeerrors.RateLimited {
		t.Errorf("after a reconnect: %q", got)
	}
	*h.now = h.now.Add(time.Minute / serverRequestsPerMinute)
	if got := request("later"); got != "" {
		t.Errorf("after a while: %q", got)
	}
}

func TestAdminsOnTheSendingProxyMayTargetAnyServer(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", PermissionGroupId: "admin"}
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-proxy", PermissionGroupId: "default"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":admin"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.Wildcard}})
	// Console commands are a different permission (D-0115) and do not stop servers.
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":default"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.AdminCommand}})
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	send(t, proxy, stop("s-lobby", adminUUID, "admin"))
	send(t, proxy, stop("s-lobby", visitorUUID, "visitor"))
	send(t, backend, stop("s-other", adminUUID, "from-backend"))

	if got := result(t, proxy, "admin"); got.GetError() != "" {
		t.Errorf("admin = %v", got)
	}
	if got := result(t, proxy, "visitor"); got.GetError() != errNotPermitted.Error() {
		t.Errorf("visitor = %v", got)
	}
	if got := result(t, backend, "from-backend"); got.GetError() != rejectNodeType {
		t.Errorf("from a backend = %v", got)
	}
	published := h.settle(t, proxy)
	if len(published) != 1 || published[0].event.(*eventsv1.ServerCommand).GetMetadata().GetActor().GetPlayerUuid() != adminUUID {
		t.Errorf("published %v", published)
	}
}

func TestCommandsWithoutARequestIdAreRefused(t *testing.T) {
	h := start(t, patience)
	backend := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)

	send(t, backend, stop("", "", ""))

	if got := result(t, backend, ""); got.GetError() != rejectInvalid {
		t.Errorf("result = %v", got)
	}
	if published := h.settle(t, backend); len(published) != 0 {
		t.Errorf("published %v", published)
	}
}
