package gateway

import (
	"strings"
	"testing"
	"time"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/types/known/durationpb"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

const (
	mute = eventsv1.PunishmentKind_PUNISHMENT_KIND_MUTE
	kick = eventsv1.PunishmentKind_PUNISHMENT_KIND_KICK
	ban  = eventsv1.PunishmentKind_PUNISHMENT_KIND_BAN
)

func byTemplate(player, template string) *nodev1.AdminRequest {
	return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_Punish{Punish: &nodev1.PunishmentOrder{
		PlayerName: player, Sentence: &nodev1.PunishmentOrder_TemplateName{TemplateName: template},
	}}}
}

func byHand(kind eventsv1.PunishmentKind, reason string, duration *durationpb.Duration) *nodev1.AdminRequest {
	return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_Punish{Punish: &nodev1.PunishmentOrder{
		PlayerName: "Steve", Sentence: &nodev1.PunishmentOrder_Custom{Custom: &nodev1.CustomPunishment{Kind: kind, Reason: reason, Duration: duration}},
	}}}
}

func lifting(kind eventsv1.PunishmentKind) *nodev1.AdminRequest {
	return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_Lift{Lift: &nodev1.PunishmentLift{PlayerName: "Steve", Kind: kind}}}
}

// moderating is a proxy with a moderator who holds permissions, and two templates.
func moderating(t *testing.T, permissions ...string) (*harness, nodev1.GatewayService_SessionClient) {
	t.Helper()
	h := start(t, patience)
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, ProxyId: "s-proxy", PermissionGroupId: "staff"}
	h.state.models[string(valkeykeys.ReadModelPermissionGroup)+":staff"] = marshal(t, &nodev1.PermissionGroup{Permissions: permissions})
	h.state.models[string(valkeykeys.ReadModelPunishmentTemplateList)+":"+valkeykeys.ListId] = marshal(t, &nodev1.ListPunishmentTemplatesResponse{
		Templates: []*nodev1.PunishmentTemplate{{Name: "Chat spam", Kind: mute}, {Name: "Cheating", Kind: ban}},
	})
	return h, h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
}

func TestPunishingNeedsTheRightForItsKind(t *testing.T) {
	h, proxy := moderating(t, permissionnodes.ModMute, permissionnodes.ModKick, permissionnodes.ModCustom)
	hour := durationpb.New(time.Hour)
	for id, c := range map[string]struct {
		request *nodev1.AdminRequest
		want    string
	}{
		"a template to mute":     {byTemplate("Steve", "chat SPAM"), ""},
		"a template to ban":      {byTemplate("Steve", "Cheating"), errNotPermitted.Error()},
		"no such template":       {byTemplate("Steve", "Nonsense"), errUnknownPunishment.Error()},
		"no template":            {byTemplate("Steve", ""), rejectInvalid},
		"no player":              {byTemplate("Ste ve", "Chat spam"), rejectInvalid},
		"a mute of one's own":    {byHand(mute, "Rude", hour), ""},
		"a kick":                 {byHand(kick, "Rude", nil), ""},
		"a ban of one's own":     {byHand(ban, "Rude", hour), errNotPermitted.Error()},
		"no reason":              {byHand(mute, "", hour), rejectInvalid},
		"a reason too long":      {byHand(mute, strings.Repeat("ü", maxReason+1), hour), rejectInvalid},
		"no time at all":         {byHand(mute, "Rude", durationpb.New(0)), rejectInvalid},
		"nothing known":          {byHand(eventsv1.PunishmentKind_PUNISHMENT_KIND_UNSPECIFIED, "Rude", hour), rejectInvalid},
		"lifting without rights": {lifting(mute), errNotPermitted.Error()},
		"lifting a kick":         {lifting(kick), rejectInvalid},
	} {
		if got := h.ask(t, proxy, id, c.request); got != c.want {
			t.Errorf("%s: error %q, want %q", id, got, c.want)
		}
	}

	published := h.settle(t, proxy)
	if len(published) != 3 {
		t.Fatalf("published %+v", published)
	}
	for _, order := range published {
		event := order.event.(*internalv1.AdminChangeRequested)
		if order.topic != kafkatopics.AdminChange || order.key != "steve" || event.GetPunish() == nil || event.GetMetadata().GetActor().GetPlayerUuid() != adminUUID {
			t.Errorf("published %+v", order)
		}
	}
}

func TestAReasonOfOnesOwnIsARightOfItsOwn(t *testing.T) {
	h, proxy := moderating(t, permissionnodes.ModMute, permissionnodes.ModLift)

	if got := h.ask(t, proxy, "own", byHand(mute, "Rude", nil)); got != errNotPermitted.Error() {
		t.Errorf("a reason of one's own: %q", got)
	}
	if got := h.ask(t, proxy, "lift", lifting(ban)); got != "" {
		t.Errorf("lifting: %q", got)
	}
}

func TestUnreadableTemplatesRefuseForNow(t *testing.T) {
	h, proxy := moderating(t, permissionnodes.Wildcard)
	delete(h.state.models, string(valkeykeys.ReadModelPunishmentTemplateList)+":"+valkeykeys.ListId)

	if got := h.ask(t, proxy, "early", byTemplate("Steve", "Cheating")); got != errUnavailable.Error() {
		t.Errorf("error %q", got)
	}
}

// ask sends an admin request and returns the error it is answered with.
func (h *harness) ask(t *testing.T, proxy nodev1.GatewayService_SessionClient, id string, request *nodev1.AdminRequest) string {
	t.Helper()
	request.RequestId, request.ActingPlayerUuid = id, adminUUID
	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_AdminRequest{AdminRequest: request}})
	return adminResult(t, proxy, id).GetError()
}

// Only the API knows who may punish whom, so no server may tell a proxy that somebody was.
func TestNoServerPunishesByItself(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)

	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Transfer{Transfer: &eventsv1.TransferRequested{
		Subject:     &eventsv1.TransferRequested_PlayerUuid{PlayerUuid: visitorUUID},
		Destination: &eventsv1.TransferRequested_Punishment{Punishment: &eventsv1.Punishment{Kind: kick}},
	}}})

	if published := h.settle(t, proxy); len(published) != 0 {
		t.Errorf("published %+v", published)
	}
}

func TestOnlyProxiesReadPunishments(t *testing.T) {
	h, _ := moderating(t)

	templates, err := h.client.ListPunishmentTemplates(as(t, proxyToken), &nodev1.ListPunishmentTemplatesRequest{})
	history, historyErr := h.client.GetPunishments(as(t, proxyToken), &nodev1.GetPunishmentsRequest{PlayerName: "Steve"})
	_, invalid := h.client.GetPunishments(as(t, proxyToken), &nodev1.GetPunishmentsRequest{})
	_, noTemplates := h.client.ListPunishmentTemplates(as(t, lobbyToken), &nodev1.ListPunishmentTemplatesRequest{})
	_, noHistory := h.client.GetPunishments(as(t, lobbyToken), &nodev1.GetPunishmentsRequest{PlayerName: "Steve"})

	if err != nil || len(templates.GetTemplates()) != 2 {
		t.Errorf("templates = %v, %v", templates, err)
	}
	if historyErr != nil || history.GetPlayerName() != "Steve" {
		t.Errorf("history = %v, %v", history, historyErr)
	}
	if status.Code(invalid) != codes.InvalidArgument {
		t.Errorf("without a name: %v", invalid)
	}
	if status.Code(noTemplates) != codes.PermissionDenied || status.Code(noHistory) != codes.PermissionDenied {
		t.Errorf("a backend got %v and %v", noTemplates, noHistory)
	}
}
