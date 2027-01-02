package gateway

import (
	"fmt"
	"slices"
	"strings"
	"testing"

	"github.com/prometheus/client_golang/prometheus/testutil"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/types/known/timestamppb"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/permissionnodes"
)

const (
	lobbyUUID   = "0190f3c4-6b2a-7c3e-9f00-0000000000a1"
	bedwarsUUID = "0190f3c4-6b2a-7c3e-9f00-0000000000a2"
)

func reporting(player, reason string) *nodev1.AdminRequest {
	return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_Report{Report: &nodev1.PlayerReport{PlayerName: player, Reason: reason}}}
}

func working(command *nodev1.CaseCommand) *nodev1.AdminRequest {
	return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_CaseCommand{CaseCommand: command}}
}

func silencing() *nodev1.AdminRequest {
	return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_ReportNotices{ReportNotices: &nodev1.ReportNotices{Shown: false}}}
}

func hidingThemselves() *nodev1.AdminRequest {
	return &nodev1.AdminRequest{Change: &nodev1.AdminRequest_Hiding{Hiding: &nodev1.HidingChange{Hidden: true}}}
}

func take(number uint64) *nodev1.CaseCommand {
	return &nodev1.CaseCommand{Number: number, Command: &nodev1.CaseCommand_Take{Take: true}}
}

func said(text string) *nodev1.ChatLine {
	return &nodev1.ChatLine{ServerId: lobbyUUID, Said: &eventsv1.SaidLine{PlayerUuid: visitorUUID, PlayerName: "Steve", Text: text, SaidAt: timestamppb.Now()}}
}

func TestAnybodyReportsButOnlyModeratorsWorkOnCases(t *testing.T) {
	h, proxy := moderating(t)
	for id, c := range map[string]struct {
		request *nodev1.AdminRequest
		want    string
	}{
		"a report":              {reporting("Steve", "Cheating"), ""},
		"about nobody":          {reporting("Ste ve", "Cheating"), rejectInvalid},
		"for nothing":           {reporting("Steve", ""), rejectInvalid},
		"for a whole story":     {reporting("Steve", strings.Repeat("ü", maxReason+1)), rejectInvalid},
		"taking a case":         {working(take(12)), errNotPermitted.Error()},
		"switching notices off": {silencing(), errNotPermitted.Error()},
	} {
		if got := h.ask(t, proxy, id, c.request); got != c.want {
			t.Errorf("%s: error %q, want %q", id, got, c.want)
		}
	}

	published := h.settle(t, proxy)
	if len(published) != 1 || published[0].key != "steve" || published[0].event.(*internalv1.AdminChangeRequested).GetReport().GetReason() != "Cheating" {
		t.Errorf("published %+v", published)
	}
}

func TestOnePlayersReportsAreLimited(t *testing.T) {
	h, proxy := moderating(t, permissionnodes.ModReports)
	for i := range int(reportRate.Burst) {
		if got := h.ask(t, proxy, fmt.Sprint(i), reporting("Steve", "Cheating")); got != "" {
			t.Fatalf("report %d: %q", i, got)
		}
	}

	if got := h.ask(t, proxy, "one too many", reporting("Steve", "Cheating")); got != errRateLimited.Error() {
		t.Errorf("one report too many: %q", got)
	}
	if got := h.ask(t, proxy, "take", working(take(12))); got != "" {
		t.Errorf("work on a case after it: %q", got)
	}
}

func TestAReportThatKafkaKeepsWaitingHoldsNothingUp(t *testing.T) {
	h, proxy := moderating(t)
	h.published.holdsReports = make(chan struct{})
	report := reporting("Steve", "Cheating")
	report.RequestId, report.ActingPlayerUuid = "waits", adminUUID
	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_AdminRequest{AdminRequest: report}})

	h.settle(t, proxy)

	close(h.published.holdsReports)
	if got := adminResult(t, proxy, "waits").GetError(); got != "" {
		t.Errorf("the report: %q", got)
	}
}

func TestHidingAndJoiningNeedARightOfTheirOwn(t *testing.T) {
	joining := working(&nodev1.CaseCommand{Number: 12, Command: &nodev1.CaseCommand_Join{Join: true}})
	for name, c := range map[string]struct {
		held                []string
		wantHide, wantJoins string
	}{
		"both":         {[]string{permissionnodes.ModReports, permissionnodes.ModVanish}, "", ""},
		"only cases":   {[]string{permissionnodes.ModReports}, errNotPermitted.Error(), errNotPermitted.Error()},
		"only to hide": {[]string{permissionnodes.ModVanish}, "", errNotPermitted.Error()},
	} {
		t.Run(name, func(t *testing.T) {
			h, proxy := moderating(t, c.held...)

			if got := h.ask(t, proxy, "hide", hidingThemselves()); got != c.wantHide {
				t.Errorf("hiding: error %q, want %q", got, c.wantHide)
			}
			if got := h.ask(t, proxy, "join", joining); got != c.wantJoins {
				t.Errorf("joining: error %q, want %q", got, c.wantJoins)
			}
		})
	}
}

func TestACaseCommandSaysWhatToDoWithWhichCase(t *testing.T) {
	h, proxy := moderating(t, permissionnodes.ModReports)
	assign := func(name string) *nodev1.CaseCommand {
		return &nodev1.CaseCommand{Number: 12, Command: &nodev1.CaseCommand_AssignTo{AssignTo: name}}
	}
	closing := func(outcome eventsv1.CaseOutcome) *nodev1.CaseCommand {
		return &nodev1.CaseCommand{Number: 12, Command: &nodev1.CaseCommand_Close{Close: outcome}}
	}
	for id, c := range map[string]struct {
		command *nodev1.CaseCommand
		want    string
	}{
		"take":              {take(12), ""},
		"release":           {&nodev1.CaseCommand{Number: 12, Command: &nodev1.CaseCommand_Release{Release: true}}, ""},
		"assign":            {assign("Rita"), ""},
		"assign to nobody":  {assign("Ri ta"), rejectInvalid},
		"close":             {closing(eventsv1.CaseOutcome_CASE_OUTCOME_HANDLED), ""},
		"close without how": {closing(eventsv1.CaseOutcome_CASE_OUTCOME_UNSPECIFIED), rejectInvalid},
		"close as nonsense": {closing(99), rejectInvalid},
		"no case":           {take(0), rejectInvalid},
		"nothing":           {&nodev1.CaseCommand{Number: 12}, rejectInvalid},
	} {
		if got := h.ask(t, proxy, id, working(c.command)); got != c.want {
			t.Errorf("%s: error %q, want %q", id, got, c.want)
		}
	}
	if got := h.ask(t, proxy, "notices", silencing()); got != "" {
		t.Errorf("switching notices off: %q", got)
	}

	for _, sent := range h.settle(t, proxy) {
		if sent.key != "12" && sent.key != adminUUID {
			t.Errorf("published %+v", sent)
		}
	}
}

func TestChatIsPassedOnByServerWithoutWhatMakesNoSense(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	line := func(server string, change func(*eventsv1.SaidLine)) *nodev1.ChatLine {
		line := said("Hi")
		line.ServerId = server
		change(line.GetSaid())
		return line
	}
	asIs := func(*eventsv1.SaidLine) {}

	send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Chat{Chat: &nodev1.ChatLines{Lines: []*nodev1.ChatLine{
		line(lobbyUUID, asIs),
		line(bedwarsUUID, func(said *eventsv1.SaidLine) { said.RecipientName = ".Bedrock_1" }),
		line(bedwarsUUID, func(said *eventsv1.SaidLine) { said.RecipientUuid = visitorUUID }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.Text = strings.Repeat("ü", maxChatText) }),
		line("lobby", asIs),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.PlayerUuid = "nobody" }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.PlayerName = "Ste ve" }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.RecipientName = "Ri ta" }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.Text = "" }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.Text = strings.Repeat("ü", maxChatText+1) }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.SaidAt = nil }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.Text = "Hi\x00" }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.RecipientName, said.Reply = "Rita", true }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.RecipientName, said.RecipientUuid = "Rita", visitorUUID }),
		line(lobbyUUID, func(said *eventsv1.SaidLine) { said.RecipientUuid = "Rita" }),
	}}}})

	passedOn := map[string]int{}
	for _, sent := range h.settle(t, proxy) {
		said, ok := sent.event.(*eventsv1.ChatSaid)
		if !ok || sent.topic != kafkatopics.ChatSaid || said.GetServerId() != sent.key || said.GetMetadata().GetEventId() == "" {
			t.Fatalf("published %+v", sent)
		}
		passedOn[sent.key] = len(said.GetLines())
	}
	if len(passedOn) != 2 || passedOn[lobbyUUID] != 2 || passedOn[bedwarsUUID] != 2 {
		t.Errorf("passed on %v", passedOn)
	}
	if got := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageChat, rejectInvalid)); got != 11 {
		t.Errorf("%v lines rejected, want 11", got)
	}
}

func TestAProxysChatIsLimited(t *testing.T) {
	h := start(t, patience)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)
	lines := slices.Repeat([]*nodev1.ChatLine{said("Hi")}, maxChatLines)
	for range 2 {
		send(t, proxy, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Chat{Chat: &nodev1.ChatLines{Lines: lines}}})
	}

	published := h.settle(t, proxy)

	if len(published) != 1 || len(published[0].event.(*eventsv1.ChatSaid).GetLines()) != maxChatLines {
		t.Errorf("passed on %d records", len(published))
	}
	if got := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageChat, errRateLimited.Error())); got != maxChatLines {
		t.Errorf("%v lines rejected, want %d", got, maxChatLines)
	}
}

const (
	ruleUUID    = "0190f3c4-6b2a-7c3e-9f00-0000000000c1"
	joiningUUID = "0190f3c4-6b2a-7c3e-9f00-0000000000c2"
)

func held(rule, player, text string) *nodev1.SessionRequest {
	return &nodev1.SessionRequest{Message: &nodev1.SessionRequest_HeldMessage{HeldMessage: &nodev1.HeldMessage{RuleId: rule, PlayerUuid: player, Text: text}}}
}

func TestANodeTellsWhatItHeldBackOfItsOwnPlayers(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, PlayerName: "Steve", ProxyId: "s-proxy", ServerId: "s-lobby"}
	h.state.sessions[adminUUID] = &internalv1.PlayerSession{PlayerUuid: adminUUID, PlayerName: "Admin", ProxyId: "s-other", ServerId: "s-other"}
	h.state.sessions[joiningUUID] = &internalv1.PlayerSession{PlayerUuid: joiningUUID, PlayerName: "Alex", ProxyId: "s-proxy"}
	lobby := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	proxy := h.welcomed(t, proxyToken, eventsv1.NodeType_NODE_TYPE_PROXY)

	send(t, proxy, held(ruleUUID, visitorUUID, "You idiot"))
	send(t, proxy, held(ruleUUID, adminUUID, "You idiot"))
	send(t, proxy, held(ruleUUID, joiningUUID, "You idiot"))
	send(t, lobby, held(ruleUUID, visitorUUID, "You idiot"))
	send(t, lobby, held(ruleUUID, adminUUID, "You idiot"))
	for _, nonsense := range []*nodev1.SessionRequest{
		held("insults", visitorUUID, "x"), held(ruleUUID, "steve", "x"), held(ruleUUID, visitorUUID, ""), held(ruleUUID, visitorUUID, "a\nb"),
		held(ruleUUID, visitorUUID, strings.Repeat("ü", maxHeldText+1)),
	} {
		send(t, lobby, nonsense)
	}

	published := append(h.settle(t, lobby), h.settle(t, proxy)...)
	if len(published) != 2 {
		t.Fatalf("published %+v", published)
	}
	// A proxy names the server the player is on, as the server itself does.
	for _, record := range published {
		event := record.event.(*eventsv1.ChatHeld)
		if record.topic != kafkatopics.ChatHeld || record.key != visitorUUID || event.GetServerId() != "s-lobby" || event.GetRuleId() != ruleUUID ||
			event.GetPlayerUuid() != visitorUUID || event.GetText() != "You idiot" {
			t.Errorf("published %s %s: %v", record.topic, record.key, event)
		}
	}
	for reason, want := range map[string]float64{rejectNotOwnServer: 2, rejectInvalid: 6} {
		if got := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageHeldMessage, reason)); got != want {
			t.Errorf("%v held messages rejected as %s, want %v", got, reason, want)
		}
	}
}

func TestWhatWasHeldBackOfOnePlayerIsLimited(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, PlayerName: "Steve", ProxyId: "s-proxy", ServerId: "s-lobby"}
	lobby := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	for range int(heldRate.Burst) + 1 {
		send(t, lobby, held(ruleUUID, visitorUUID, "You idiot"))
	}

	if published := h.settle(t, lobby); len(published) != int(heldRate.Burst) {
		t.Errorf("passed on %d", len(published))
	}
}

func TestNoServerUsesUpWhatCountsForPlayersOfAnother(t *testing.T) {
	h := start(t, patience)
	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, PlayerName: "Steve", ProxyId: "s-proxy", ServerId: "s-other"}
	lobby := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	for range int(heldRate.Burst) {
		send(t, lobby, held(ruleUUID, visitorUUID, "You idiot"))
	}
	h.settle(t, lobby)

	h.state.sessions[visitorUUID] = &internalv1.PlayerSession{PlayerUuid: visitorUUID, PlayerName: "Steve", ProxyId: "s-proxy", ServerId: "s-lobby"}
	send(t, lobby, held(ruleUUID, visitorUUID, "You idiot"))

	if published := h.settle(t, lobby); len(published) != 1 {
		t.Errorf("passed on %d", len(published))
	}
}

func TestOnlyProxiesSendChatAndReadCases(t *testing.T) {
	h := start(t, patience)
	lobby := h.welcomed(t, lobbyToken, eventsv1.NodeType_NODE_TYPE_BACKEND)
	send(t, lobby, &nodev1.SessionRequest{Message: &nodev1.SessionRequest_Chat{Chat: &nodev1.ChatLines{Lines: []*nodev1.ChatLine{said("Hi")}}}})
	if published := h.settle(t, lobby); len(published) != 0 {
		t.Errorf("published %+v", published)
	}
	if got := testutil.ToFloat64(h.metrics.rejected.WithLabelValues(messageChat, rejectNodeType)); got != 1 {
		t.Errorf("a backend's chat was rejected %v times, want once", got)
	}

	cases, err := h.client.ListCases(as(t, proxyToken), &nodev1.ListCasesRequest{ActingPlayerUuid: adminUUID})
	_, nobody := h.client.ListCases(as(t, proxyToken), &nodev1.ListCasesRequest{})
	_, backend := h.client.ListCases(as(t, lobbyToken), &nodev1.ListCasesRequest{ActingPlayerUuid: adminUUID})

	if err != nil || cases.GetCases()[0].GetNumber() != 12 {
		t.Errorf("cases = %v, %v", cases, err)
	}
	if status.Code(nobody) != codes.InvalidArgument || status.Code(backend) != codes.PermissionDenied {
		t.Errorf("without a player: %v; from a backend: %v", nobody, backend)
	}
}
