package gateway

import (
	"testing"
	"time"

	"github.com/prometheus/client_golang/prometheus"
	dto "github.com/prometheus/client_model/go"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/proto"
	"google.golang.org/protobuf/types/known/timestamppb"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/runtimeprofiles"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

// legacyProtocol is PandaSpigot's protocol from the catalog, which proxies hand to ViaVersion (D-0133).
func legacyProtocol(t *testing.T) uint32 {
	t.Helper()
	profile, ok := runtimeprofiles.Find("pandaspigot-1.8.8")
	if !ok {
		t.Fatal("pandaspigot-1.8.8 is not in the catalog")
	}
	return uint32(profile.Protocol) //nolint:gosec // G115: catalog protocols are small positive numbers.
}

func TestQueriesAnswerFromLiveStateAndReadModels(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, PlayerName: "Jevzo", ProxyId: "s-proxy", ServerId: "s-lobby"}
	h.state.models[string(valkeykeys.ReadModelPlayerProfile)+":"+visitorUUID] = marshal(t, &nodev1.PlayerProfile{
		PlayerUuid: visitorUUID, PermissionGroupId: "vip", Mute: &eventsv1.Punishment{Reason: "Spam"}, Ban: &eventsv1.Punishment{Reason: "Cheating"},
	})
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":vip"] = marshal(t, &nodev1.PermissionGroup{PermissionGroupId: "vip", Weight: 5})
	h.state.models[string(valkeykeys.ReadModelPortalsByGroup)+":lobby"] = marshal(t, &nodev1.ListPortalsResponse{Portals: []*nodev1.Portal{{PortalId: "p-1"}}})
	h.state.models[string(valkeykeys.ReadModelChatRuleList)+":"+valkeykeys.ListId] = marshal(t, &nodev1.ListChatRulesResponse{Rules: []*nodev1.ChatRule{{RuleId: "r-1"}}})
	h.state.models[string(valkeykeys.ReadModelNpcsByGroup)+":lobby"] = marshal(t, &nodev1.ListNpcsResponse{Npcs: []*nodev1.Npc{{NpcId: "n-1"}}})
	h.state.models[string(valkeykeys.ReadModelGroupList)+":"+valkeykeys.ListId] = marshal(t, &nodev1.ListGroupsResponse{
		Groups: []*nodev1.GroupInfo{{GroupId: "lobby", MinOnline: 2}},
	})
	h.state.models[string(valkeykeys.ReadModelPermissionGroupList)+":"+valkeykeys.ListId] = marshal(t, &nodev1.ListPermissionGroupsResponse{
		PermissionGroups: []*nodev1.PermissionGroup{{PermissionGroupId: "default", IsDefault: true}},
	})
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, PlayerName: "Admin", ProxyId: "s-proxy", ServerId: "s-other"}
	ctx := as(t, lobbyToken)

	server, err := h.client.GetServer(ctx, &nodev1.GetServerRequest{ServerId: "s-lobby"})
	if err != nil || !server.GetServer().GetGroupMaintenance() || server.GetServer().GetState() != eventsv1.ServerState_SERVER_STATE_RUNNING ||
		server.GetServer().GetDisplayName() != "lobby-0b1b1e" || server.GetServer().GetProtocol() != legacyProtocol(t) {
		t.Errorf("GetServer = %v, %v", server, err)
	}
	listed, err := h.client.ListServers(ctx, &nodev1.ListServersRequest{GroupId: "bedwars"})
	if err != nil || len(listed.GetServers()) != 0 {
		t.Errorf("ListServers(bedwars) = %v, %v", listed, err)
	}
	found, err := h.client.FindPlayer(ctx, &nodev1.FindPlayerRequest{Player: &nodev1.FindPlayerRequest_PlayerName{PlayerName: "jevzo"}})
	if err != nil || found.GetLocation().GetServerId() != "s-lobby" || found.GetLocation().GetProxyId() != "s-proxy" {
		t.Errorf("FindPlayer = %v, %v", found, err)
	}
	profile, err := h.client.GetPlayerProfile(ctx, &nodev1.GetPlayerProfileRequest{PlayerUuid: visitorUUID})
	if err != nil || profile.GetProfile().GetPermissionGroupId() != "vip" {
		t.Errorf("GetPlayerProfile = %v, %v", profile, err)
	}
	if profile.GetProfile().GetMute() == nil || profile.GetProfile().GetBan() != nil {
		t.Errorf("a server hears of a mute, not of a ban: %v", profile)
	}
	onTheProxy, err := h.client.GetPlayerProfile(as(t, proxyToken), &nodev1.GetPlayerProfileRequest{PlayerUuid: visitorUUID})
	if err != nil || onTheProxy.GetProfile().GetBan().GetReason() != "Cheating" {
		t.Errorf("GetPlayerProfile from a proxy = %v, %v", onTheProxy, err)
	}
	group, err := h.client.GetPermissionGroup(ctx, &nodev1.GetPermissionGroupRequest{PermissionGroupId: "vip"})
	if err != nil || group.GetPermissionGroup().GetWeight() != 5 {
		t.Errorf("GetPermissionGroup = %v, %v", group, err)
	}
	npcs, err := h.client.ListNpcs(ctx, &nodev1.ListNpcsRequest{GroupId: "lobby"})
	if err != nil || len(npcs.GetNpcs()) != 1 {
		t.Errorf("ListNpcs = %v, %v", npcs, err)
	}
	portals, err := h.client.ListPortals(ctx, &nodev1.ListPortalsRequest{GroupId: "lobby"})
	if err != nil || len(portals.GetPortals()) != 1 {
		t.Errorf("ListPortals = %v, %v", portals, err)
	}
	rules, err := h.client.ListChatRules(ctx, &nodev1.ListChatRulesRequest{})
	if err != nil || len(rules.GetRules()) != 1 {
		t.Errorf("ListChatRules = %v, %v", rules, err)
	}
	groups, err := h.client.ListGroups(ctx, &nodev1.ListGroupsRequest{})
	if err != nil || len(groups.GetGroups()) != 1 || groups.GetGroups()[0].GetMinOnline() != 2 {
		t.Errorf("ListGroups = %v, %v", groups, err)
	}
	ranks, err := h.client.ListPermissionGroups(ctx, &nodev1.ListPermissionGroupsRequest{})
	if err != nil || len(ranks.GetPermissionGroups()) != 1 || !ranks.GetPermissionGroups()[0].GetIsDefault() {
		t.Errorf("ListPermissionGroups = %v, %v", ranks, err)
	}
	onBackend, err := h.client.ListPlayers(ctx, &nodev1.ListPlayersRequest{ServerId: "s-lobby"})
	if err != nil || len(onBackend.GetPlayers()) != 1 || onBackend.GetPlayers()[0].GetPlayerName() != "Jevzo" {
		t.Errorf("ListPlayers(s-lobby) = %v, %v", onBackend, err)
	}
	onProxy, err := h.client.ListPlayers(ctx, &nodev1.ListPlayersRequest{ServerId: "s-proxy"})
	if err != nil || len(onProxy.GetPlayers()) != 2 {
		t.Errorf("ListPlayers(s-proxy) = %v, %v", onProxy, err)
	}
}

// Whoever asks decides whom they show a moderator who hides (D-0363).
func TestWhoHidesIsMarkedWhileTheirRankAllowsIt(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, PlayerName: "Mod", ServerId: "s-lobby", PermissionGroupId: "mod"}
	h.state.models[string(valkeykeys.ReadModelPlayerProfile)+":"+visitorUUID] = marshal(t, &nodev1.PlayerProfile{PlayerUuid: visitorUUID, Hidden: true})
	ctx, onServer := as(t, proxyToken), as(t, lobbyToken)

	for rank, hidden := range map[string]bool{permissionnodes.ModVanish: true, permissionnodes.ModReports: false} {
		h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":mod"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{rank}})
		found, err := h.client.FindPlayer(ctx, &nodev1.FindPlayerRequest{Player: &nodev1.FindPlayerRequest_PlayerName{PlayerName: "mod"}})
		if err != nil || found.GetLocation() == nil || found.GetLocation().GetHidden() != hidden {
			t.Errorf("FindPlayer with %s = %v, %v", rank, found, err)
		}
		listed, err := h.client.ListPlayers(ctx, &nodev1.ListPlayersRequest{ServerId: "s-lobby"})
		if err != nil || len(listed.GetPlayers()) != 1 || listed.GetPlayers()[0].GetHidden() != hidden {
			t.Errorf("ListPlayers with %s = %v, %v", rank, listed, err)
		}
		found, err = h.client.FindPlayer(onServer, &nodev1.FindPlayerRequest{Player: &nodev1.FindPlayerRequest_PlayerName{PlayerName: "mod"}})
		if err != nil || (found.GetLocation() == nil) != hidden {
			t.Errorf("a server's FindPlayer with %s = %v, %v", rank, found, err)
		}
		listed, err = h.client.ListPlayers(onServer, &nodev1.ListPlayersRequest{ServerId: "s-lobby"})
		if err != nil || (len(listed.GetPlayers()) == 0) != hidden {
			t.Errorf("a server's ListPlayers with %s = %v, %v", rank, listed, err)
		}
	}
}

// A game server runs plugins of others, so it hears neither who hides nor what the team decided about players elsewhere.
func TestAServerHearsLittleOfPlayersElsewhere(t *testing.T) {
	h := start(t, patience)
	ends := timestamppb.New(time.Unix(2_000_000_000, 0))
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, PlayerName: "Mod", ServerId: "s-lobby", PermissionGroupId: "mod"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":mod"] = marshal(t, &nodev1.PermissionGroup{Permissions: []string{permissionnodes.ModVanish}})
	h.state.models[string(valkeykeys.ReadModelPlayerProfile)+":"+visitorUUID] = marshal(t, &nodev1.PlayerProfile{
		PlayerUuid: visitorUUID, PermissionGroupId: "mod", Version: 7, Hidden: true, ReportNoticesOff: true,
		Mute: &eventsv1.Punishment{Number: 7, Kind: eventsv1.PunishmentKind_PUNISHMENT_KIND_MUTE, Reason: "Spam", Moderator: "Admin", EndsAt: ends},
	})
	ask := func(token string) *nodev1.PlayerProfile {
		t.Helper()
		answer, err := h.client.GetPlayerProfile(as(t, token), &nodev1.GetPlayerProfileRequest{PlayerUuid: visitorUUID})
		if err != nil {
			t.Fatal(err)
		}
		return answer.GetProfile()
	}

	here := ask(lobbyToken)
	if here.GetElsewhere() || !here.GetHidden() || here.GetMute().GetReason() != "Spam" || here.GetReportNoticesOff() {
		t.Errorf("the server they are on hears %v", here)
	}
	if onProxy := ask(proxyToken); onProxy.GetElsewhere() || !onProxy.GetHidden() || !onProxy.GetReportNoticesOff() {
		t.Errorf("a proxy hears %v", onProxy)
	}

	h.state.sessions[visitorUUID].ServerId = "s-other"
	want := &nodev1.PlayerProfile{
		PlayerUuid: visitorUUID, PermissionGroupId: "mod", Version: 7, Elsewhere: true,
		Mute: &eventsv1.Punishment{Kind: eventsv1.PunishmentKind_PUNISHMENT_KIND_MUTE, EndsAt: ends},
	}
	if elsewhere := ask(lobbyToken); !proto.Equal(elsewhere, want) {
		t.Errorf("another server hears %v", elsewhere)
	}
	delete(h.state.sessions, visitorUUID)
	if offline := ask(lobbyToken); !proto.Equal(offline, want) {
		t.Errorf("of somebody offline a server hears %v", offline)
	}
}

func TestQueriesForMissingThings(t *testing.T) {
	h := start(t, patience)
	ctx := as(t, lobbyToken)

	_, serverErr := h.client.GetServer(ctx, &nodev1.GetServerRequest{ServerId: "gone"})
	_, profileErr := h.client.GetPlayerProfile(ctx, &nodev1.GetPlayerProfileRequest{PlayerUuid: visitorUUID})
	_, findErr := h.client.FindPlayer(ctx, &nodev1.FindPlayerRequest{})
	_, notUUIDErr := h.client.FindPlayer(ctx, &nodev1.FindPlayerRequest{Player: &nodev1.FindPlayerRequest_PlayerUuid{PlayerUuid: "name:jevzo"}})
	offline, err := h.client.FindPlayer(ctx, &nodev1.FindPlayerRequest{Player: &nodev1.FindPlayerRequest_PlayerUuid{PlayerUuid: visitorUUID}})
	npcs, npcErr := h.client.ListNpcs(ctx, &nodev1.ListNpcsRequest{GroupId: "bedwars"})
	portals, portalErr := h.client.ListPortals(ctx, &nodev1.ListPortalsRequest{GroupId: "bedwars"})
	_, groupsErr := h.client.ListGroups(ctx, &nodev1.ListGroupsRequest{})
	_, ranksErr := h.client.ListPermissionGroups(ctx, &nodev1.ListPermissionGroupsRequest{})
	_, playersErr := h.client.ListPlayers(ctx, &nodev1.ListPlayersRequest{})

	if status.Code(serverErr) != codes.NotFound || status.Code(profileErr) != codes.NotFound || status.Code(findErr) != codes.InvalidArgument || status.Code(notUUIDErr) != codes.InvalidArgument {
		t.Errorf("errors = %v, %v, %v, %v", serverErr, profileErr, findErr, notUUIDErr)
	}
	if err != nil || offline.GetLocation() != nil {
		t.Errorf("an offline player = %v, %v", offline, err)
	}
	if npcErr != nil || len(npcs.GetNpcs()) != 0 {
		t.Errorf("a group without NPCs = %v, %v", npcs, npcErr)
	}
	if portalErr != nil || len(portals.GetPortals()) != 0 {
		t.Errorf("a group without portals = %v, %v", portals, portalErr)
	}
	// A missing group list is not yet written, never an empty network.
	if status.Code(groupsErr) != codes.Unavailable || status.Code(ranksErr) != codes.Unavailable || status.Code(playersErr) != codes.InvalidArgument {
		t.Errorf("errors = %v, %v, %v", groupsErr, ranksErr, playersErr)
	}
}

func TestOnlyProxiesResolveLogins(t *testing.T) {
	h := start(t, patience)
	request := &nodev1.ResolveLoginRequest{PlayerUuid: visitorUUID, PlayerName: "Jevzo"}

	allowed, err := h.client.ResolveLogin(as(t, proxyToken), request)
	_, refused := h.client.ResolveLogin(as(t, lobbyToken), request)

	if err != nil || !allowed.GetAllowed() {
		t.Fatalf("ResolveLogin = %v, %v", allowed, err)
	}
	if len(h.controller.logins) != 1 || h.controller.logins[0].GetProxyServerId() != "s-proxy" || h.controller.logins[0].GetLogin().GetPlayerName() != "Jevzo" {
		t.Errorf("the controller was asked %v", h.controller.logins)
	}
	if status.Code(refused) != codes.PermissionDenied {
		t.Errorf("a backend resolved a login: %v", refused)
	}
	// Only the controller's answers are timed (D-0175); a refused caller asked nothing.
	if got := h.loginsTimed(t, loginAllowed); got != 1 {
		t.Errorf("%d allowed logins were timed", got)
	}
}

func TestControllerOutagesStayRetryable(t *testing.T) {
	h := start(t, patience)
	h.controller.err = status.Error(codes.Unavailable, "no leader")

	_, err := h.client.ResolveLogin(as(t, proxyToken), &nodev1.ResolveLoginRequest{PlayerUuid: visitorUUID})

	if status.Code(err) != codes.Unavailable {
		t.Errorf("got %v", err)
	}
	if got := h.loginsTimed(t, loginFailed); got != 1 {
		t.Errorf("%d failed login resolutions were timed", got)
	}
}

// loginsTimed is how many login resolutions with this result the histogram holds.
func (h *harness) loginsTimed(t *testing.T, result string) uint64 {
	t.Helper()
	observer, err := h.metrics.logins.GetMetricWithLabelValues(result)
	if err != nil {
		t.Fatal(err)
	}
	var sample dto.Metric
	if err := observer.(prometheus.Histogram).Write(&sample); err != nil {
		t.Fatal(err)
	}
	return sample.GetHistogram().GetSampleCount()
}
