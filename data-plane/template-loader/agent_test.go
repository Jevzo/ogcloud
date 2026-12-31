package templateloader

import (
	"context"
	"errors"
	"maps"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

const patience = 10 * time.Second

// noPause tries again at once.
func noPause(ctx context.Context, _ time.Duration) error { return ctx.Err() }

// savedFiles are those of startAgent's server that belong in a save.
var savedFiles = map[string]string{"plugins/Essentials.jar": "group", "server.properties": "motd=hi", "world/level.dat": "level"}

func TestAPushDeliverySavesTheServerWithoutBundleOrChurn(t *testing.T) {
	agent, gateway, dir := startAgent(t, true, false)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() { _ = agent.Run(ctx) }()

	var result *nodev1.DeliveryResult
	select {
	case result = <-gateway.results:
	case <-time.After(patience):
		t.Fatal("no delivery result")
	}

	if !result.GetSuccess() || result.GetDeliveryId() != "d-1" || result.GetMessage() != "s-1" {
		t.Errorf("result = %v", result)
	}
	if got := gateway.store.contents(t, "s-1"); !maps.Equal(got, savedFiles) {
		t.Errorf("saved %v, want %v", got, savedFiles)
	}
	gateway.mu.Lock()
	defer gateway.mu.Unlock()
	list := gateway.store.object(listsPath + "s-1")
	registered := gateway.registrations[0]
	if gateway.hello.GetNodeType().String() != "NODE_TYPE_TEMPLATE_AGENT" || registered.GetSha256() != templateparts.SumOf(list).String() ||
		int(registered.GetSizeBytes()) != len(list) {
		t.Errorf("hello %v, registered %v", gateway.hello, registered)
	}
	if marker, _ := os.ReadFile(filepath.Join(dir, ".ogcloud", "template.sha256")); string(marker) != registered.GetSha256()+"\n" {
		t.Errorf("marker = %q; a promoted push must mark the volume", marker)
	}
	// The server plays on, so what it changes from now on is not in this push.
	if saved(dir) {
		t.Error("a push of a running server marked its volume as saved")
	}
}

func saved(dir string) bool {
	_, err := os.Stat(filepath.Join(dir, ".ogcloud", "saved"))
	return err == nil
}

// shutDown runs the agent without a gateway session and stops it, so only the push on shutdown happens.
func shutDown(t *testing.T, agent *Agent) error {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	return agent.Run(ctx)
}

func TestTheStopPushOutlivesAnOutage(t *testing.T) {
	for name, tt := range map[string]struct {
		outage        func(*fakeGateway)
		registrations int
	}{
		"the gateway restarts":              {func(g *fakeGateway) { g.createsAway = 2 }, 1},
		"storage refuses":                   {func(g *fakeGateway) { g.store.refuse = 2 }, 1},
		"the registration fails":            {func(g *fakeGateway) { g.registersAway = 2 }, 1},
		"the registration's answer is lost": {func(g *fakeGateway) { g.answersLost = 1 }, 2},
	} {
		t.Run(name, func(t *testing.T) {
			agent, gateway, dir := startAgent(t, true, true)
			tt.outage(gateway)

			if err := shutDown(t, agent); err != nil {
				t.Fatalf("Run: %v", err)
			}

			if len(gateway.registrations) != tt.registrations {
				t.Errorf("registered %v", gateway.registrations)
			}
			// The controller answers a repeated registration of one save with the version it made first.
			if lists := gateway.store.uploaded(listsPath); len(lists) != 1 {
				t.Errorf("uploaded %v; a retry must not make another version", lists)
			}
			if got := gateway.store.contents(t, "s-1"); !maps.Equal(got, savedFiles) {
				t.Errorf("saved %v", got)
			}
			if !saved(dir) {
				t.Error("the volume is not marked as saved")
			}
		})
	}
}

func TestAStopPushThatDoesNotComeThroughLeavesTheVolumeUnsaved(t *testing.T) {
	for name, outage := range map[string]func(*fakeGateway){
		"storage stays away":     func(g *fakeGateway) { g.store.refuse = -1 },
		"the group was deleted":  func(g *fakeGateway) { g.refusal = status.Error(codes.NotFound, "no such group") },
		"nobody answers in time": func(g *fakeGateway) { g.registersAway = -1 },
	} {
		t.Run(name, func(t *testing.T) {
			agent, gateway, dir := startAgent(t, true, true)
			outage(gateway)
			// Each pause uses up a good part of the budget, as the real ones do.
			agent.ShutdownTimeout = time.Hour
			var pauses atomic.Int64
			agent.Pause = func(ctx context.Context, _ time.Duration) error {
				if pauses.Add(1) >= 5 {
					return context.DeadlineExceeded
				}
				return ctx.Err()
			}

			if err := shutDown(t, agent); err == nil {
				t.Error("Run reported a push that failed as done")
			}

			if saved(dir) {
				t.Error("the volume is marked as saved")
			}
		})
	}
}

func TestALostSessionIsOpenedAgainInsteadOfPushing(t *testing.T) {
	agent, gateway, _ := startAgent(t, true, true)
	gateway.dropped = 2
	gateway.delivery = &nodev1.Delivery{DeliveryId: "d-1", Action: &nodev1.Delivery_Command{}}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- agent.Run(ctx) }()

	select {
	case <-gateway.results:
	case <-time.After(patience):
		t.Fatal("the agent did not open a third session")
	}
	if len(gateway.store.uploaded("/")) != 0 {
		t.Error("a lost session was taken for the server's stop")
	}
	cancel()
	if err := <-done; err != nil || len(gateway.registrations) != 1 {
		t.Errorf("Run = %v after registering %v", err, gateway.registrations)
	}
}

func TestStaticServersAreSavedOnShutdownAndUnpromotedPushesLeaveTheMarker(t *testing.T) {
	agent, gateway, dir := startAgent(t, false, true)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- agent.Run(ctx) }()
	<-gateway.results

	cancel()

	if err := <-done; err != nil {
		t.Fatalf("Run: %v", err)
	}
	if len(gateway.registrations) != 2 {
		t.Errorf("registered %v; the delivery and the shutdown should each save", gateway.registrations)
	}
	if _, err := os.Stat(filepath.Join(dir, ".ogcloud", "template.sha256")); !errors.Is(err, os.ErrNotExist) {
		t.Error("an unpromoted push marked the volume")
	}
	if !saved(dir) {
		t.Error("the volume is not marked as saved")
	}
}

func TestDeliveriesOtherThanPushesAndFailedPushesAreAnsweredAsFailures(t *testing.T) {
	for name, setup := range map[string]func(*fakeGateway){
		"not a push": func(g *fakeGateway) {
			g.delivery = &nodev1.Delivery{DeliveryId: "d-1", Action: &nodev1.Delivery_Command{}}
		},
		"upload refused": func(g *fakeGateway) { g.store.refuse = -1 },
	} {
		t.Run(name, func(t *testing.T) {
			agent, gateway, _ := startAgent(t, true, false)
			setup(gateway)
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			go func() { _ = agent.Run(ctx) }()

			select {
			case result := <-gateway.results:
				if result.GetSuccess() || result.GetDeliveryId() != "d-1" || result.GetMessage() == "" {
					t.Errorf("result = %v", result)
				}
			case <-time.After(patience):
				t.Fatal("the delivery was never answered")
			}
		})
	}
}
