package gateway

import (
	"context"
	"errors"

	"github.com/jevzo/ogcloud/data-plane/pkg/nodeerrors"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/proto"

	"github.com/jevzo/ogcloud/data-plane/pkg/events"
	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkakeys"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

var (
	errUnknownGroup           = errors.New(nodeerrors.UnknownGroup)
	errUnknownPermissionGroup = errors.New(nodeerrors.UnknownPermissionGroup)
)

// adminChange is a checked admin request: the event, where it goes and the nodes the acting player needs.
type adminChange struct {
	topic       string
	event       func(*eventsv1.EventMetadata) proto.Message
	key         string
	permissions []string
	// Punishes by this template, whose kind decides which permission it needs.
	template string
	// The read model that must exist for the change to make sense.
	target     valkeykeys.ReadModelKind
	targetID   string
	targetGone error
}

// adminRequest publishes an in-game admin's change, or what a plugin asks for, and answers it with a result (D-0132).
func (s *Service) adminRequest(ctx context.Context, session *Session, request *nodev1.AdminRequest) {
	result := &nodev1.AdminRequestResult{RequestId: request.GetRequestId()}
	if err := s.issueAdminChange(ctx, session, request); err != nil {
		result.Error = err.Error()
		s.reject(session, messageAdminRequest, err.Error())
	}
	session.Send(&nodev1.SessionResponse{Message: &nodev1.SessionResponse_AdminRequestResult{AdminRequestResult: result}})
}

func (s *Service) issueAdminChange(ctx context.Context, session *Session, request *nodev1.AdminRequest) error {
	if request.GetRequestId() == "" {
		return errInvalid
	}
	if plugin := request.GetPlugin(); plugin != nil {
		return s.pluginModeration(ctx, session, plugin)
	}
	player := request.GetActingPlayerUuid()
	change, ok := adminChangeOf(request)
	if !ok || !uuidText.MatchString(player) {
		return errInvalid
	}
	if request.GetReport() != nil && !s.limits.reports.Take(player, s.Now()) {
		return errRateLimited
	}
	if change.template != "" {
		node, err := s.punishingNode(ctx, change.template)
		if err != nil {
			return err
		}
		change.permissions = []string{node}
	}
	if err := s.adminCheck(ctx, session, player, change.permissions...); err != nil {
		return err
	}
	if change.target != "" {
		if err := s.targetExists(ctx, change); err != nil {
			return err
		}
	}
	metadata, err := s.Stamper.Metadata(events.Player(player))
	if err == nil {
		err = s.Events.Publish(ctx, change.topic, change.key, change.event(metadata))
	}
	if err != nil {
		s.Logger.Warn("admin change not published", "serverId", session.Peer.ServerID, "error", err)
		return errUnavailable
	}
	return nil
}

// adminChangeOf checks a request's shape; false when it is malformed.
func adminChangeOf(request *nodev1.AdminRequest) (adminChange, bool) {
	switch requested := request.GetChange().(type) {
	case *nodev1.AdminRequest_GroupMaintenance:
		id := requested.GroupMaintenance.GetGroupId()
		return adminChange{
			topic:       kafkatopics.AdminChange,
			event:       forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_GroupMaintenance{GroupMaintenance: requested.GroupMaintenance}}),
			key:         id,
			permissions: []string{permissionnodes.AdminGroup},
			target:      valkeykeys.ReadModelGroup, targetID: id, targetGone: errUnknownGroup,
		}, id != ""
	case *nodev1.AdminRequest_NetworkMaintenance:
		return adminChange{
			topic:       kafkatopics.AdminChange,
			event:       forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_NetworkMaintenance{NetworkMaintenance: requested.NetworkMaintenance}}),
			key:         kafkakeys.NetworkSubject,
			permissions: []string{permissionnodes.AdminNetwork},
		}, true
	case *nodev1.AdminRequest_Rank:
		rank := requested.Rank
		// Unset is permanent; a set duration must be positive.
		timed := rank.GetDuration() == nil || rank.GetDuration().AsDuration() > 0
		return adminChange{
			topic:       kafkatopics.AdminChange,
			event:       forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_Rank{Rank: rank}}),
			key:         rank.GetPlayerUuid(),
			permissions: []string{permissionnodes.AdminPermission},
			target:      valkeykeys.ReadModelPermissionGroup, targetID: rank.GetPermissionGroupId(), targetGone: errUnknownPermissionGroup,
		}, uuidText.MatchString(rank.GetPlayerUuid()) && rank.GetPermissionGroupId() != "" && timed
	case *nodev1.AdminRequest_Transfer:
		transfer := requested.Transfer
		return adminChange{
			topic: kafkatopics.PlayerTransfer,
			event: func(metadata *eventsv1.EventMetadata) proto.Message {
				transfer.Metadata = metadata
				return transfer
			},
			key:         transfer.GetPlayerUuid(),
			permissions: []string{permissionnodes.AdminPlayer},
		}, validMove(transfer)
	case *nodev1.AdminRequest_Punish:
		return punishment(requested.Punish)
	case *nodev1.AdminRequest_Lift:
		return lift(requested.Lift)
	case *nodev1.AdminRequest_Report:
		return report(requested.Report)
	case *nodev1.AdminRequest_CaseCommand:
		return caseCommand(requested.CaseCommand)
	case *nodev1.AdminRequest_ReportNotices:
		return reportNotices(request.GetActingPlayerUuid(), requested.ReportNotices)
	case *nodev1.AdminRequest_Hiding:
		return hiding(request.GetActingPlayerUuid(), requested.Hiding)
	default:
		return adminChange{}, false
	}
}

// forTheAPI is a change that the API applies (D-0132).
func forTheAPI(change *internalv1.AdminChangeRequested) func(*eventsv1.EventMetadata) proto.Message {
	return func(metadata *eventsv1.EventMetadata) proto.Message {
		change.Metadata = metadata
		return change
	}
}

// targetExists checks the change's group or permission group against its read model.
func (s *Service) targetExists(ctx context.Context, change adminChange) error {
	var model proto.Message = &eventsv1.GroupUpdated{}
	if change.target == valkeykeys.ReadModelPermissionGroup {
		model = &nodev1.PermissionGroup{}
	}
	err := s.readModel(ctx, change.target, change.targetID, model)
	switch status.Code(err) {
	case codes.OK:
		return nil
	case codes.NotFound:
		return change.targetGone
	default:
		s.Logger.Warn("admin change target unreadable", "target", change.target, "id", change.targetID, "error", err)
		return errUnavailable
	}
}
