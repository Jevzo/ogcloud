package gateway

import (
	"context"
	"errors"
	"strings"
	"unicode"
	"unicode/utf8"

	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/moderationlimits"
	"github.com/jevzo/ogcloud/data-plane/pkg/nodeerrors"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
)

var errPlayerProtected = errors.New(nodeerrors.PlayerProtected)

// pluginModeration publishes what a plugin asks the moderation for (D-0364): a proxy's about anybody, a backend's only
// about a player on it.
func (s *Service) pluginModeration(ctx context.Context, session *Session, asked *nodev1.PluginModeration) error {
	if !validPluginModeration(asked) {
		return errInvalid
	}
	// Apart from each other, so a check that reports on every hit leaves room for the punishment.
	limit := s.limits.pluginReports
	if asked.GetPunishTemplate() != "" {
		limit = s.limits.pluginPunishments
	}
	if !limit.Take(session.Peer.ServerID, s.Now()) {
		return errRateLimited
	}
	request := &internalv1.PluginRequest{GroupId: session.Peer.GroupID, Moderation: asked}
	if !isProxy(session) {
		request.ServerId = session.Peer.ServerID
		refusal := s.checkOwnPlayer(ctx, session, asked.GetPlayerUuid())
		if refusal == rejectNotOwnServer {
			refusal = s.awaitArrival(ctx, session, asked.GetPlayerUuid())
		}
		if refusal != "" {
			return errors.New(refusal)
		}
	}
	if template := asked.GetPunishTemplate(); template != "" {
		if _, err := s.punishingNode(ctx, template); err != nil {
			return err
		}
		if err := s.unprotected(ctx, asked.GetPlayerUuid()); err != nil {
			return err
		}
	}
	metadata, err := s.Stamper.Metadata(actingServer(session))
	if err == nil {
		err = s.Events.Publish(ctx, kafkatopics.AdminChange, asked.GetPlayerUuid(),
			&internalv1.AdminChangeRequested{Metadata: metadata, Change: &internalv1.AdminChangeRequested_Plugin{Plugin: request}})
	}
	if err != nil {
		s.quiet.Warn(session.Peer.ServerID, "a plugin's request not published", "serverId", session.Peer.ServerID, "error", err)
		return errUnavailable
	}
	return nil
}

func validPluginModeration(asked *nodev1.PluginModeration) bool {
	if !uuidText.MatchString(asked.GetPlayerUuid()) {
		return false
	}
	return asked.GetPunishTemplate() != "" || plainReason(asked.GetReportReason())
}

// plainReason tells whether moderators read a reason as it is: one line without colour codes, nothing invisible in it and
// no space around it.
func plainReason(reason string) bool {
	return reason != "" && reason == strings.TrimSpace(reason) && utf8.RuneCountInString(reason) <= moderationlimits.MaxPluginReason &&
		!strings.ContainsFunc(reason, func(r rune) bool {
			return r == '§' || unicode.In(r, unicode.Cc, unicode.Cf, unicode.Zl, unicode.Zp)
		})
}

// unprotected refuses an online player whom no plugin may punish. The API decides about everybody else.
func (s *Service) unprotected(ctx context.Context, playerUUID string) error {
	player, err := s.State.Session(ctx, playerUUID)
	if err == nil && player != nil {
		var group *nodev1.PermissionGroup
		if group, err = s.rankOf(ctx, player); err == nil && grants(group, permissionnodes.ModProtected) {
			return errPlayerProtected
		}
	}
	if err != nil {
		s.Logger.Warn("could not see whether a player is protected", "player", playerUUID, "error", err)
		return errUnavailable
	}
	return nil
}
