package gateway

import (
	"context"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/proto"

	"github.com/jevzo/ogcloud/data-plane/pkg/events"
	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
)

const (
	// maxChatText is what Minecraft lets a player write at once, in characters.
	maxChatText = 256
	// maxHeldText is as much as a page of a book holds.
	maxHeldText = 1024
	// maxChatLines is more than a proxy's players write in the second between two messages.
	maxChatLines = 2000
)

// report is what a player tells the team about another one, which anybody may (D-0363); false when it is malformed.
func report(told *nodev1.PlayerReport) (adminChange, bool) {
	reason := utf8.RuneCountInString(told.GetReason())
	return adminChange{
		topic: kafkatopics.AdminChange,
		event: forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_Report{Report: told}}),
		key:   strings.ToLower(told.GetPlayerName()),
	}, playerName.MatchString(told.GetPlayerName()) && reason > 0 && reason <= maxReason
}

// caseCommand is what an in-game moderator does with a case; false when it is malformed.
func caseCommand(command *nodev1.CaseCommand) (adminChange, bool) {
	valid := command.GetNumber() > 0
	permissions := []string{permissionnodes.ModReports}
	switch what := command.GetCommand().(type) {
	case *nodev1.CaseCommand_Take, *nodev1.CaseCommand_Release:
	case *nodev1.CaseCommand_Join:
		permissions = append(permissions, permissionnodes.ModVanish)
	case *nodev1.CaseCommand_AssignTo:
		valid = valid && playerName.MatchString(what.AssignTo)
	case *nodev1.CaseCommand_Close:
		_, known := eventsv1.CaseOutcome_name[int32(what.Close)]
		valid = valid && known && what.Close != eventsv1.CaseOutcome_CASE_OUTCOME_UNSPECIFIED
	default:
		valid = false
	}
	return adminChange{
		topic:       kafkatopics.AdminChange,
		event:       forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_CaseCommand{CaseCommand: command}}),
		key:         strconv.FormatUint(command.GetNumber(), 10),
		permissions: permissions,
	}, valid
}

// reportNotices switches the messages about reports on or off for the moderator who asks.
func reportNotices(player string, notices *nodev1.ReportNotices) (adminChange, bool) {
	return adminChange{
		topic:       kafkatopics.AdminChange,
		event:       forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_ReportNotices{ReportNotices: notices}}),
		key:         player,
		permissions: []string{permissionnodes.ModReports},
	}, true
}

// hiding hides the moderator who asks from everybody but the team, or shows them again (D-0363).
func hiding(player string, change *nodev1.HidingChange) (adminChange, bool) {
	return adminChange{
		topic:       kafkatopics.AdminChange,
		event:       forTheAPI(&internalv1.AdminChangeRequested{Change: &internalv1.AdminChangeRequested_Hiding{Hiding: change}}),
		key:         player,
		permissions: []string{permissionnodes.ModVanish},
	}, true
}

// ListCases asks the controller which cases wait. The proxy checks who may read them, and other plugins' servers are no
// place for them.
func (s *Service) ListCases(ctx context.Context, request *nodev1.ListCasesRequest) (*nodev1.ListCasesResponse, error) {
	if err := proxiesOnly(ctx); err != nil {
		return nil, err
	}
	if !uuidText.MatchString(request.GetActingPlayerUuid()) {
		return nil, status.Error(codes.InvalidArgument, "the asking player is required")
	}
	response, err := s.Cases.ListCases(ctx, &internalv1.ListCasesRequest{Request: request})
	if err != nil {
		return nil, controllerError("cases", err)
	}
	return response.GetResult(), nil
}

// chat passes on what a proxy's players wrote, a record for each server they wrote on (D-0365). A line that makes no
// sense is dropped, the others are not.
func (s *Service) chat(ctx context.Context, session *Session, written *nodev1.ChatLines) {
	if len(written.GetLines()) > maxChatLines {
		s.reject(session, messageChat, rejectInvalid)
		return
	}
	said := map[string][]*eventsv1.SaidLine{}
	for _, line := range written.GetLines() {
		if !validLine(line) {
			s.reject(session, messageChat, rejectInvalid)
			continue
		}
		if !s.limits.chat.Take(session.Peer.ServerID, s.Now()) {
			s.reject(session, messageChat, errRateLimited.Error())
			continue
		}
		said[line.GetServerId()] = append(said[line.GetServerId()], line.GetSaid())
	}
	for serverID, lines := range said {
		s.emit(ctx, session, messageChat, kafkatopics.ChatSaid, serverID, events.System(component),
			func(metadata *eventsv1.EventMetadata) proto.Message {
				return &eventsv1.ChatSaid{Metadata: metadata, ServerId: serverID, Lines: lines}
			})
	}
}

// validLine admits what Minecraft lets players write. PostgreSQL, where a report keeps it, takes no control characters.
func validLine(line *nodev1.ChatLine) bool {
	said := line.GetSaid()
	addressed := 0
	for _, isSet := range []bool{said.GetRecipientName() != "", said.GetRecipientUuid() != "", said.GetReply()} {
		if isSet {
			addressed++
		}
	}
	length := utf8.RuneCountInString(said.GetText())
	return uuidText.MatchString(line.GetServerId()) && uuidText.MatchString(said.GetPlayerUuid()) && playerName.MatchString(said.GetPlayerName()) &&
		addressed <= 1 && (said.GetRecipientName() == "" || playerName.MatchString(said.GetRecipientName())) &&
		(said.GetRecipientUuid() == "" || uuidText.MatchString(said.GetRecipientUuid())) && said.GetSaidAt().IsValid() &&
		length > 0 && length <= maxChatText && !strings.ContainsFunc(said.GetText(), unicode.IsControl)
}

// heldMessage passes on what a chat rule held back of a player on the sending server, for the API to count (D-0366), or of
// one on the sending proxy, whose plugins may have a chat of their own (D-0402).
func (s *Service) heldMessage(ctx context.Context, session *Session, held *nodev1.HeldMessage) {
	player, length := held.GetPlayerUuid(), utf8.RuneCountInString(held.GetText())
	if !uuidText.MatchString(held.GetRuleId()) || !uuidText.MatchString(player) || length == 0 || length > maxHeldText ||
		strings.ContainsFunc(held.GetText(), unicode.IsControl) {
		s.reject(session, messageHeldMessage, rejectInvalid)
		return
	}
	// Checked first, so that no server uses up what counts for a player of another one.
	where, refusal := s.ownPlayer(ctx, session, player)
	if refusal != "" {
		s.reject(session, messageHeldMessage, refusal)
		return
	}
	if where.GetServerId() == "" {
		// Nobody writes before they are on a server, and a case names the one it happened on.
		s.reject(session, messageHeldMessage, rejectInvalid)
		return
	}
	if !s.limits.held.Take(player, s.Now()) {
		s.reject(session, messageHeldMessage, errRateLimited.Error())
		return
	}
	s.emit(ctx, session, messageHeldMessage, kafkatopics.ChatHeld, player, events.System(component),
		func(metadata *eventsv1.EventMetadata) proto.Message {
			return &eventsv1.ChatHeld{Metadata: metadata, ServerId: where.GetServerId(), RuleId: held.GetRuleId(), PlayerUuid: player, Text: held.GetText()}
		})
}

// caseChanged reaches every proxy, whose moderators may be told; without news only dashboards want it.
func (r *Router) caseChanged(_ context.Context, change *eventsv1.CaseChanged) error {
	if change.GetNews() != nil {
		r.send(r.Sessions.Select(isProxy), &nodev1.SessionResponse{Message: &nodev1.SessionResponse_CaseChanged{CaseChanged: change}})
	}
	return nil
}
