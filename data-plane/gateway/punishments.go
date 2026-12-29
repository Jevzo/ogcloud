package gateway

import (
	"context"
	"errors"
	"strings"
	"unicode/utf8"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/nodeerrors"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

// maxReason is what the API takes, in characters.
const maxReason = 200

var errUnknownPunishment = errors.New(nodeerrors.UnknownPunishment)

// punishingNodes are the permissions each kind of punishment needs (D-0364).
var punishingNodes = map[eventsv1.PunishmentKind]string{
	eventsv1.PunishmentKind_PUNISHMENT_KIND_MUTE: permissionnodes.ModMute,
	eventsv1.PunishmentKind_PUNISHMENT_KIND_KICK: permissionnodes.ModKick,
	eventsv1.PunishmentKind_PUNISHMENT_KIND_BAN:  permissionnodes.ModBan,
}

// punishment is an in-game moderator's order for the API; false when it is malformed.
func punishment(order *nodev1.PunishmentOrder) (adminChange, bool) {
	change := adminChange{
		topic: kafkatopics.AdminChange,
		event: forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_Punish{Punish: order}}),
		key:   strings.ToLower(order.GetPlayerName()),
	}
	if !playerName.MatchString(order.GetPlayerName()) {
		return change, false
	}
	custom := order.GetCustom()
	if custom == nil {
		change.template = order.GetTemplateName()
		return change, change.template != ""
	}
	node, known := punishingNodes[custom.GetKind()]
	change.permissions = []string{node, permissionnodes.ModCustom}
	length := utf8.RuneCountInString(custom.GetReason())
	return change, known && length > 0 && length <= maxReason && (custom.GetDuration() == nil || custom.GetDuration().AsDuration() > 0)
}

// lift is an in-game moderator's request to end a player's mutes or bans; false when it is malformed.
func lift(request *nodev1.PunishmentLift) (adminChange, bool) {
	_, known := punishingNodes[request.GetKind()]
	return adminChange{
		topic:       kafkatopics.AdminChange,
		event:       forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_Lift{Lift: request}}),
		key:         strings.ToLower(request.GetPlayerName()),
		permissions: []string{permissionnodes.ModLift},
	}, known && request.GetKind() != eventsv1.PunishmentKind_PUNISHMENT_KIND_KICK && playerName.MatchString(request.GetPlayerName())
}

// punishingNode is the permission a template's kind needs.
func (s *Service) punishingNode(ctx context.Context, template string) (string, error) {
	templates := &nodev1.ListPunishmentTemplatesResponse{}
	if err := s.listModel(ctx, valkeykeys.ReadModelPunishmentTemplateList, templates); err != nil {
		s.Logger.Warn("punishment templates unreadable", "error", err)
		return "", errUnavailable
	}
	for _, known := range templates.GetTemplates() {
		if strings.EqualFold(known.GetName(), template) {
			return punishingNodes[known.GetKind()], nil
		}
	}
	return "", errUnknownPunishment
}

// ListPunishmentTemplates returns what moderators may punish with from its read model.
func (s *Service) ListPunishmentTemplates(ctx context.Context, _ *nodev1.ListPunishmentTemplatesRequest) (*nodev1.ListPunishmentTemplatesResponse, error) {
	if err := proxiesOnly(ctx); err != nil {
		return nil, err
	}
	templates := &nodev1.ListPunishmentTemplatesResponse{}
	return templates, s.listModel(ctx, valkeykeys.ReadModelPunishmentTemplateList, templates)
}

// GetPunishments asks the controller for a player's punishments. The proxy checks who may read them, and other plugins'
// servers are no place for them.
func (s *Service) GetPunishments(ctx context.Context, request *nodev1.GetPunishmentsRequest) (*nodev1.GetPunishmentsResponse, error) {
	if err := proxiesOnly(ctx); err != nil {
		return nil, err
	}
	if !playerName.MatchString(request.GetPlayerName()) {
		return nil, status.Error(codes.InvalidArgument, "a player name is required")
	}
	response, err := s.Punishments.GetPunishments(ctx, &internalv1.GetPunishmentsRequest{Request: request})
	if err != nil {
		return nil, controllerError("punishments", err)
	}
	return response.GetResult(), nil
}
