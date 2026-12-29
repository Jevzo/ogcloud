package gateway

import (
	"fmt"
	"strings"
	"testing"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/moderationlimits"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

func pluginReport(player, reason string) *nodev1.PluginModeration {
	return &nodev1.PluginModeration{PlayerUuid: player, Request: &nodev1.PluginModeration_ReportReason{ReportReason: reason}}
}

func pluginPunishment(player, template string) *nodev1.PluginModeration {
	return &nodev1.PluginModeration{PlayerUuid: player, Request: &nodev1.PluginModeration_PunishTemplate{PunishTemplate: template}}
}

// asPlugin sends what a plugin asks for and returns why it was refused; nobody stands behind it.
func (h *harness) asPlugin(t *testing.T, node nodev1.GatewayService_SessionClient, id string, asked *nodev1.PluginModeration) string {
	t.Helper()
	request := &nodev1.AdminRequest{RequestId: id, Change: &nodev1.AdminRequest_Plugin{Plugin: asked}}
	send(t, node, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_AdminRequest{AdminRequest: request}})
	return adminResult(t, node, id).GetError()
}

// plugins has Steve on the lobby, a protected admin beside him and Alex elsewhere.
func plugins(t *testing.T) (*harness, nodev1.GatewayService_SessionClient, nodev1.GatewayService_SessionClient) {
	t.Helper()
	h, proxy := moderating(t, permissionnodes.ModProtected)
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":default"] = marshal(t, &nodev1.PermissionGroup{})
	h.state.sessions[adminUUID].ServerId = "s-lobby"
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, ProxyId: "s-proxy", ServerId: "s-lobby", PermissionGroupId: "default"}
	h.state.sessions[alexUUID] = &internalv1.PlayerSession{PlayerUuid: alexUUID, ProxyId: "s-proxy", ServerId: "s-other", PermissionGroupId: "default"}
	return h, proxy, h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
}

const alexUUID = "0190f3c4-6b2a-7c3e-9f00-0000000000a7"

func TestABackendsPluginsModerateOnlyThePlayersOnIt(t *testing.T) {
	h, _, lobby := plugins(t)
	for id, c := range map[string]struct {
		asked *nodev1.PluginModeration
		want  string
	}{
		"a report":            {pluginReport(visitorUUID, "Killaura, 14 hits in 2 s"), ""},
		"a punishment":        {pluginPunishment(visitorUUID, "cheating"), ""},
		"somebody else's":     {pluginReport(alexUUID, "Killaura"), rejectNotOwnServer},
		"no such template":    {pluginPunishment(visitorUUID, "Nonsense"), errUnknownPunishment.Error()},
		"a protected player":  {pluginPunishment(adminUUID, "Cheating"), errPlayerProtected.Error()},
		"a protected one too": {pluginReport(adminUUID, "Killaura"), ""},
		"no player":           {pluginReport("Steve", "Killaura"), rejectInvalid},
		"no reason":           {pluginReport(visitorUUID, " "), rejectInvalid},
		"a reason of lines":   {pluginReport(visitorUUID, "a\nb"), rejectInvalid},
		"a colour code":       {pluginReport(visitorUUID, "§cKillaura"), rejectInvalid},
		"an invisible one":    {pluginReport(visitorUUID, "\u200b"), rejectInvalid},
		"one written back":    {pluginReport(visitorUUID, "\u202earuallik"), rejectInvalid},
		"a space around it":   {pluginReport(visitorUUID, "Killaura "), rejectInvalid},
		"a reason too long":   {pluginReport(visitorUUID, strings.Repeat("ü", moderationlimits.MaxPluginReason+1)), rejectInvalid},
		"nothing":             {&nodev1.PluginModeration{PlayerUuid: visitorUUID}, rejectInvalid},
	} {
		if got := h.asPlugin(t, lobby, id, c.asked); got != c.want {
			t.Errorf("%s: error %q, want %q", id, got, c.want)
		}
	}

	published := h.settle(t, lobby)
	if len(published) != 3 {
		t.Fatalf("published %+v", published)
	}
	for _, request := range published {
		event := request.event.(*internalv1.AdminChangeRequested)
		asked := event.GetPlugin()
		if request.topic != kafkatopics.AdminChange || request.key != asked.GetModeration().GetPlayerUuid() || asked.GetGroupId() != "lobby" ||
			asked.GetServerId() != "s-lobby" ||
			event.GetMetadata().GetActor().GetSystem() != "server s-lobby" {
			t.Errorf("published %+v", request)
		}
	}
}

func TestAProxysPluginsModerateAnybody(t *testing.T) {
	h, proxy, _ := plugins(t)
	const offline = "0190f3c4-6b2a-7c3e-9f00-0000000000a8"

	for id, asked := range map[string]*nodev1.PluginModeration{
		"elsewhere": pluginReport(alexUUID, "Killaura"),
		// Whether they are protected knows the API.
		"offline": pluginPunishment(offline, "Cheating"),
	} {
		if got := h.asPlugin(t, proxy, id, asked); got != "" {
			t.Errorf("%s: error %q", id, got)
		}
	}
	for _, published := range h.settle(t, proxy) {
		if server := published.event.(*internalv1.AdminChangeRequested).GetPlugin().GetServerId(); server != "" {
			t.Errorf("a proxy named %q as where the player is", server)
		}
	}
	if got := h.asPlugin(t, proxy, "protected", pluginPunishment(adminUUID, "Cheating")); got != errPlayerProtected.Error() {
		t.Errorf("a protected player: error %q", got)
	}
}

func TestATemplateAgentModeratesNobody(t *testing.T) {
	h, _, _ := plugins(t)
	agent := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_TEMPLATE_AGENT)
	request := &nodev1.AdminRequest{RequestId: "r", Change: &nodev1.AdminRequest_Plugin{Plugin: pluginReport(visitorUUID, "Killaura")}}
	send(t, agent, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_AdminRequest{AdminRequest: request}})

	h.awaitRefusals(t, messageAdminRequest, rejectNodeType, 1)
	if len(h.published.events) != 0 {
		t.Errorf("published %+v", <-h.published.events)
	}
}

func TestAPluginMayModerateWhoeverHasJustJoined(t *testing.T) {
	h, _, lobby := plugins(t)
	delete(h.state.sessions, visitorUUID)
	h.state.arriving = map[string]*arrival{visitorUUID: {serverID: "s-lobby"}}

	if got := h.asPlugin(t, lobby, "early", pluginReport(visitorUUID, "Killaura")); got != "" {
		t.Errorf("error %q", got)
	}
}

func TestAServersPluginsAskOnlySoOften(t *testing.T) {
	h, _, lobby := plugins(t)
	refused := 0
	for i := range int(pluginRate.Burst) + 2 {
		if h.asPlugin(t, lobby, fmt.Sprint(i), pluginPunishment(visitorUUID, "Nonsense")) == errRateLimited.Error() {
			refused++
		}
	}

	if refused != 2 {
		t.Errorf("%d refused, want 2", refused)
	}
	if got := h.asPlugin(t, lobby, "report", pluginReport(visitorUUID, "Killaura")); got != "" {
		t.Errorf("punishments left no room for a report: error %q", got)
	}
}
