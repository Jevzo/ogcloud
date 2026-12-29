package gateway

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strings"

	"github.com/jevzo/ogcloud/data-plane/pkg/nodeerrors"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

var (
	errPlayerElsewhere = errors.New(nodeerrors.PlayerElsewhere)
	errNotPermitted    = errors.New(nodeerrors.NotPermitted)
)

// actingAdmin checks an in-game admin command (D-0115, D-0117, D-0129, D-0132): the player must be connected
// through the proxy, or play on the backend, that sent it and hold every one of permissions.
func (s *Service) actingAdmin(ctx context.Context, sender *Session, playerUUID string, permissions []string) error {
	player, err := s.State.Session(ctx, playerUUID)
	if err != nil {
		return fmt.Errorf("session of %s: %w", playerUUID, err)
	}
	where := player.GetServerId()
	if sender.NodeType == eventsv1.NodeType_NODE_TYPE_PROXY {
		where = player.GetProxyId()
	}
	if player == nil || where != sender.Peer.ServerID {
		return errPlayerElsewhere
	}
	group, err := s.rankOf(ctx, player)
	if err != nil {
		return err
	}
	for _, permission := range permissions {
		if !grants(group, permission) {
			return errNotPermitted
		}
	}
	return nil
}

// rankOf is an online player's permission group. A missing read model is an outage, not a group without permissions.
func (s *Service) rankOf(ctx context.Context, player *internalv1.PlayerSession) (*nodev1.PermissionGroup, error) {
	group := &nodev1.PermissionGroup{}
	if err := s.readModel(ctx, valkeykeys.ReadModelPermissionGroup, player.GetPermissionGroupId(), group); err != nil {
		return nil, fmt.Errorf("permission group of %s: %w", player.GetPlayerUuid(), err)
	}
	return group, nil
}

// adminCheck runs actingAdmin and reduces the outcome to a reason the node may see: the player is elsewhere or
// lacks a permission, or the check itself failed, which is logged and reported as unavailable.
func (s *Service) adminCheck(ctx context.Context, sender *Session, playerUUID string, permissions ...string) error {
	err := s.actingAdmin(ctx, sender, playerUUID, permissions)
	if err == nil || errors.Is(err, errPlayerElsewhere) || errors.Is(err, errNotPermitted) {
		return err
	}
	s.Logger.Warn("admin check failed", "serverId", sender.Peer.ServerID, "error", err)
	return errUnavailable
}

// grants follows contracts/text's GrantedNodes (D-0326): capitals do not matter, "*" grants every node and "plugin.*"
// every node below plugin.
func grants(group *nodev1.PermissionGroup, permission string) bool {
	asked := strings.ToLower(permission)
	return slices.ContainsFunc(group.GetPermissions(), func(node string) bool {
		held := strings.ToLower(node)
		below, wildcard := strings.CutSuffix(held, "."+permissionnodes.Wildcard)
		return held == permissionnodes.Wildcard || held == asked || wildcard && strings.HasPrefix(asked, below+".")
	})
}
