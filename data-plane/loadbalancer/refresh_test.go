package loadbalancer

import (
	"bytes"
	"context"
	"errors"
	"io"
	"log/slog"
	"strings"
	"testing"

	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/testutil"
	"google.golang.org/protobuf/proto"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafkatopics"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

type fakeSource struct {
	records []*internalv1.ServerRecord
	network []byte
	icon    []byte
	err     error
}

func (f *fakeSource) Servers(context.Context) ([]*internalv1.ServerRecord, error) {
	return f.records, f.err
}

func (f *fakeSource) ReadModel(_ context.Context, kind valkeykeys.ReadModelKind, id string) ([]byte, error) {
	if id != valkeykeys.NetworkSettingsId {
		return nil, nil
	}
	switch kind {
	case valkeykeys.ReadModelNetworkSettings:
		return f.network, nil
	case valkeykeys.ReadModelServerIcon:
		return f.icon, nil
	default:
		return nil, nil
	}
}

func TestTheRefresherFollowsValkeyAndDropsLeavingProxiesAtOnce(t *testing.T) {
	encoded, err := proto.Marshal(network)
	if err != nil {
		t.Fatal(err)
	}
	source := &fakeSource{records: []*internalv1.ServerRecord{proxyRecord("p-1", running, 3, 100), proxyRecord("p-2", running, 4, 100)}, network: encoded}
	pool := NewPool()
	metrics := NewMetrics(prometheus.NewRegistry())
	refresher := NewRefresher(source, pool, metrics, slog.New(slog.NewTextHandler(io.Discard, nil)))

	if err := refresher.Refresh(context.Background()); err != nil {
		t.Fatal(err)
	}
	draining, err := proto.Marshal(&eventsv1.ServerLifecycleChanged{
		ServerId: "p-1", GroupType: eventsv1.GroupType_GROUP_TYPE_PROXY, State: eventsv1.ServerState_SERVER_STATE_DRAINING,
	})
	if err != nil {
		t.Fatal(err)
	}
	refresher.Handle(context.Background(), kafkatopics.ServerLifecycle, draining)

	settings, online, _ := pool.Status()
	if settings.GetServerList().GetMotdJson() != network.GetServerList().GetMotdJson() || online != 7 || testutil.ToFloat64(metrics.proxies) != 2 {
		t.Errorf("status %v %d, proxies %v", settings, online, testutil.ToFloat64(metrics.proxies))
	}
	for range 3 {
		if id, _, err := pool.Select(noon); err != nil || id != "p-2" {
			t.Fatalf("selected %s, %v; the draining proxy must be gone before the next refresh", id, err)
		}
	}
	select {
	case <-refresher.nudges:
	default:
		t.Error("the event did not nudge a refresh")
	}
}

func TestAFailedReadKeepsTheProxies(t *testing.T) {
	source := &fakeSource{records: []*internalv1.ServerRecord{proxyRecord("p-1", running, 3, 100)}}
	pool := NewPool()
	refresher := NewRefresher(source, pool, NewMetrics(prometheus.NewRegistry()), slog.New(slog.DiscardHandler))
	if err := refresher.Refresh(context.Background()); err != nil {
		t.Fatal(err)
	}

	source.records, source.err = nil, errors.New("Valkey is failing over")

	if err := refresher.Refresh(context.Background()); err == nil {
		t.Error("the failure was not reported")
	}
	if id, _, err := pool.Select(noon); err != nil || id != "p-1" {
		t.Errorf("selected %s, %v", id, err)
	}
}

func TestTheIconFollowsValkeyAndGoesWhenRemoved(t *testing.T) {
	source := &fakeSource{}
	pool := NewPool()
	refresher := NewRefresher(source, pool, NewMetrics(prometheus.NewRegistry()), slog.New(slog.DiscardHandler))

	for _, step := range []struct{ stored, shown string }{{"aWNvbg==", "data:image/png;base64,aWNvbg=="}, {"", ""}} {
		source.icon = []byte(step.stored)
		if err := refresher.Refresh(context.Background()); err != nil {
			t.Fatal(err)
		}
		if _, _, favicon := pool.Status(); favicon != step.shown {
			t.Errorf("stored %q shows %q, want %q", step.stored, favicon, step.shown)
		}
	}
}

func TestMissingServerListTextsAreReportedOncePerGap(t *testing.T) {
	var logs bytes.Buffer
	refresher := NewRefresher(nil, NewPool(), nil, slog.New(slog.NewTextHandler(&logs, nil)))
	old := &eventsv1.NetworkSettingsUpdated{}
	rendered := &eventsv1.NetworkSettingsUpdated{ServerList: &eventsv1.ServerListTexts{}}

	for _, settings := range []*eventsv1.NetworkSettingsUpdated{old, old, rendered, old} {
		refresher.checkServerList(settings)
	}

	if got := strings.Count(logs.String(), "no server-list texts"); got != 2 {
		t.Errorf("warnings = %d, want 2:\n%s", got, logs.String())
	}
}
