package gateway

import (
	"context"

	"google.golang.org/protobuf/proto"

	"github.com/jevzo/ogcloud/data-plane/pkg/events"
	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
)

// groupEdit is an in-game admin's edit of what the sending server's group shows its players.
type groupEdit struct {
	message    string
	permission string
	topic      string
	actor      string
	// id is what the edit is about and its key, so edits of one thing stay in order.
	id  string
	err error
}

// npcChange forwards an in-game admin's NPC edit of the sending server's group to the API (D-0129).
func (s *Service) npcChange(ctx context.Context, session *Session, request *nodev1.NpcChangeRequest) {
	edit := groupEdit{message: messageNpcChange, permission: permissionnodes.AdminNpc, topic: kafkatopics.NpcChange, actor: request.GetActingPlayerUuid()}
	change := &internalv1.NpcChangeRequested{GroupId: session.Peer.GroupID}
	switch requested := request.GetChange().(type) {
	case *nodev1.NpcChangeRequest_Create:
		edit.id, edit.err = s.createdID(session, requested.Create.GetGroupId())
		npc := proto.CloneOf(requested.Create)
		if edit.err == nil {
			npc.NpcId = edit.id
		}
		change.Change = &internalv1.NpcChangeRequested_Create{Create: npc}
	case *nodev1.NpcChangeRequest_Update:
		edit.id, edit.err = editedID(requested.Update.GetNpcId())
		change.Change = &internalv1.NpcChangeRequested_Update{Update: requested.Update}
	case *nodev1.NpcChangeRequest_DeleteNpcId:
		edit.id, edit.err = editedID(requested.DeleteNpcId)
		change.Change = &internalv1.NpcChangeRequested_DeleteNpcId{DeleteNpcId: requested.DeleteNpcId}
	default:
		edit.err = errInvalid
	}
	s.forwardEdit(ctx, session, edit, func(metadata *eventsv1.EventMetadata) proto.Message {
		change.Metadata = metadata
		return change
	})
}

// portalChange forwards an in-game admin's edit of the group's portals to the API (D-0361).
func (s *Service) portalChange(ctx context.Context, session *Session, request *nodev1.PortalChangeRequest) {
	edit := groupEdit{message: messagePortalChange, permission: permissionnodes.AdminPortal, topic: kafkatopics.PortalChange, actor: request.GetActingPlayerUuid()}
	change := &internalv1.PortalChangeRequested{GroupId: session.Peer.GroupID}
	switch requested := request.GetChange().(type) {
	case *nodev1.PortalChangeRequest_Create:
		edit.id, edit.err = s.createdID(session, requested.Create.GetGroupId())
		portal := proto.CloneOf(requested.Create)
		if edit.err == nil {
			portal.PortalId = edit.id
		}
		change.Change = &internalv1.PortalChangeRequested_Create{Create: portal}
	case *nodev1.PortalChangeRequest_Update:
		edit.id, edit.err = editedID(requested.Update.GetPortalId())
		change.Change = &internalv1.PortalChangeRequested_Update{Update: requested.Update}
	case *nodev1.PortalChangeRequest_DeletePortalId:
		edit.id, edit.err = editedID(requested.DeletePortalId)
		change.Change = &internalv1.PortalChangeRequested_DeletePortalId{DeletePortalId: requested.DeletePortalId}
	default:
		edit.err = errInvalid
	}
	s.forwardEdit(ctx, session, edit, func(metadata *eventsv1.EventMetadata) proto.Message {
		change.Metadata = metadata
		return change
	})
}

// createdID gives what an edit adds to the sender's own group its id.
func (s *Service) createdID(session *Session, groupID string) (string, error) {
	if groupID != session.Peer.GroupID {
		return "", errInvalid
	}
	id, err := s.IDs.Next()
	if err != nil {
		s.Logger.Error("no id for an in-game edit", "error", err)
		return "", errUnavailable
	}
	return id, nil
}

// editedID checks the id an edit names; the API checks that what it names belongs to the sender's group.
func editedID(id string) (string, error) {
	if !uuidText.MatchString(id) {
		return "", errInvalid
	}
	return id, nil
}

// forwardEdit publishes a valid edit of an admin who plays on the sending server and may make it.
func (s *Service) forwardEdit(ctx context.Context, session *Session, edit groupEdit, event func(*eventsv1.EventMetadata) proto.Message) {
	err := edit.err
	if err == nil && !uuidText.MatchString(edit.actor) {
		err = errInvalid
	}
	if err == nil {
		err = s.adminCheck(ctx, session, edit.actor, edit.permission)
	}
	if err != nil {
		s.reject(session, edit.message, err.Error())
		return
	}
	s.emit(ctx, session, edit.message, edit.topic, edit.id, events.Player(edit.actor), event)
}
