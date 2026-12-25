package loadbalancer

import (
	"net/netip"
	"slices"
	"testing"
	"time"

	"google.golang.org/protobuf/types/known/timestamppb"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
)

func proxyRecord(id string, state eventsv1.ServerState, players, maxPlayers uint32) *internalv1.ServerRecord {
	return &internalv1.ServerRecord{
		ServerId: id, GroupId: "proxy", GroupType: eventsv1.GroupType_GROUP_TYPE_PROXY, State: state,
		Host: "10.0.0." + id[len(id)-1:], Port: 25577, Players: players, MaxPlayers: maxPlayers,
	}
}

const running = eventsv1.ServerState_SERVER_STATE_RUNNING

var (
	noon       = time.Date(2026, 12, 25, 12, 0, 0, 0, time.UTC)
	roundRobin = &eventsv1.NetworkSettingsUpdated{RoutingStrategy: eventsv1.RoutingStrategy_ROUTING_STRATEGY_ROUND_ROBIN}
)

// picks selects a proxy count times at now, "-" where there was none.
func picks(pool *Pool, now time.Time, count int, tried ...string) []string {
	var ids []string
	for range count {
		id := "-"
		if login, err := pool.Select(now, tried...); err == nil {
			id = login.id
		}
		ids = append(ids, id)
	}
	return ids
}

func TestADrainingProxyNeverTakesLogins(t *testing.T) {
	// v1 bug 1: heartbeats of a draining proxy put it back into the pool.
	pool := NewPool()
	pool.Update(0, []*internalv1.ServerRecord{
		proxyRecord("p-1", eventsv1.ServerState_SERVER_STATE_DRAINING, 0, 100),
		proxyRecord("p-2", running, 90, 100),
	}, network)

	for range 5 {
		if got := picks(pool, noon, 1); got[0] != "p-2" {
			t.Fatalf("selected %v", got)
		}
	}
	if _, online, _ := pool.Status(); online != 90 {
		t.Errorf("online = %d; draining proxies' players still count", online)
	}
}

func TestLoginsGoToTheLeastFilledProxyAndSkipFullOnes(t *testing.T) {
	pool := NewPool()
	pool.Update(0, []*internalv1.ServerRecord{
		proxyRecord("p-1", running, 50, 100), proxyRecord("p-2", running, 10, 20), proxyRecord("p-3", running, 20, 20),
		{ServerId: "lobby-1", GroupType: eventsv1.GroupType_GROUP_TYPE_DYNAMIC, State: running, Host: "10.0.1.1", Port: 25565, MaxPlayers: 100},
	}, network)

	// Both open proxies start half full; each pending login raises p-2's share five times as much as p-1's.
	if got, want := picks(pool, noon, 4), []string{"p-1", "p-2", "p-1", "p-1"}; !slices.Equal(got, want) {
		t.Errorf("picks %v, want %v", got, want)
	}
}

func TestRoundRobinGoesInTurnsWhateverTheProxiesHold(t *testing.T) {
	pool := NewPool()
	pool.Update(0, []*internalv1.ServerRecord{
		proxyRecord("p-1", running, 90, 100), proxyRecord("p-2", running, 0, 100), proxyRecord("p-3", running, 50, 100), proxyRecord("p-4", running, 100, 100),
	}, roundRobin)

	if got, want := picks(pool, noon, 6), []string{"p-1", "p-2", "p-3", "p-1", "p-2", "p-3"}; !slices.Equal(got, want) {
		t.Errorf("picks %v, want %v", got, want)
	}
	pool.Remove("p-2")
	if got := picks(pool, noon, 4); slices.Contains(got, "p-2") {
		t.Errorf("a removed proxy was picked: %v", got)
	}
}

func TestNobodyIsSentToFullProxiesOrAnEmptyPool(t *testing.T) {
	pool := NewPool()
	if got := picks(pool, noon, 1); got[0] != "-" {
		t.Errorf("an empty pool selected %v", got)
	}
	for _, settings := range []*eventsv1.NetworkSettingsUpdated{network, roundRobin} {
		pool.Update(0, []*internalv1.ServerRecord{proxyRecord("p-1", running, 100, 100), proxyRecord("p-2", running, 20, 20)}, settings)
		if got := picks(pool, noon, 1); got[0] != "-" {
			t.Errorf("%v: %v was full", settings.GetRoutingStrategy(), got)
		}
	}
}

func TestALoginCountsUntilAHeartbeatDoes(t *testing.T) {
	at := func(players uint32, heartbeat time.Time) []*internalv1.ServerRecord {
		record := proxyRecord("p-1", running, players, 100)
		record.LastHeartbeatAt = timestamppb.New(heartbeat)
		return []*internalv1.ServerRecord{record}
	}
	pool := NewPool()
	stale := at(97, noon.Add(-2*time.Second))
	pool.Update(0, stale, network)

	taken := picks(pool, noon, 2)
	// The refresh every 2 seconds reads the same heartbeat again.
	pool.Update(0, stale, network)
	taken = append(taken, picks(pool, noon.Add(time.Second), 2)...)
	if want := []string{"p-1", "p-1", "p-1", "-"}; !slices.Equal(taken, want) {
		t.Errorf("3 free places took %v, want %v", taken, want)
	}

	// Sent a second before this heartbeat, the third player may not be in it yet.
	pool.Update(0, at(99, noon.Add(3*time.Second)), network)
	if got := picks(pool, noon.Add(3*time.Second), 1); got[0] != "-" {
		t.Error("the last login was forgotten before a heartbeat counted it")
	}
	pool.Update(0, at(99, noon.Add(5*time.Second)), network)
	if got := picks(pool, noon.Add(5*time.Second), 2); !slices.Equal(got, []string{"p-1", "-"}) {
		t.Errorf("one free place took %v", got)
	}
}

func TestALoginStopsCountingWithoutHeartbeats(t *testing.T) {
	pool := NewPool()
	pool.Update(0, []*internalv1.ServerRecord{proxyRecord("p-1", running, 99, 100)}, network)

	got := append(picks(pool, noon, 2), picks(pool, noon.Add(loginCounts), 1)...)

	if want := []string{"p-1", "-", "p-1"}; !slices.Equal(got, want) {
		t.Errorf("picks %v, want %v", got, want)
	}
}

func TestALoginThatEndedGivesItsPlaceBack(t *testing.T) {
	records := []*internalv1.ServerRecord{proxyRecord("p-1", running, 98, 100)}
	pool := NewPool()
	pool.Update(0, records, network)
	dropped, err := pool.Select(noon)
	if err != nil {
		t.Fatal(err)
	}
	taken := picks(pool, noon.Add(time.Millisecond), 1)
	pool.Update(0, records, network)

	pool.Ended(dropped)
	pool.Ended(dropped)

	taken = append(taken, picks(pool, noon.Add(time.Second), 2)...)
	if want := []string{"p-1", "p-1", "-"}; !slices.Equal(taken, want) {
		t.Errorf("picks %v, want %v", taken, want)
	}
}

func TestAProxyThatDoesNotAnswerIsLeftOutForAWhile(t *testing.T) {
	records := []*internalv1.ServerRecord{proxyRecord("p-1", running, 0, 100), proxyRecord("p-2", running, 90, 100)}
	pool := NewPool()
	pool.Update(0, records, network)

	first, err := pool.Select(noon)
	if err != nil {
		t.Fatal(err)
	}
	pool.Unreachable(first, noon)
	pool.Update(0, records, network)
	left := picks(pool, noon.Add(unreachableFor-time.Second), 2)
	back := picks(pool, noon.Add(unreachableFor), 1)

	if got, want := slices.Concat([]string{first.id}, left, back), []string{"p-1", "p-2", "p-2", "p-1"}; !slices.Equal(got, want) {
		t.Errorf("picks %v, want %v", got, want)
	}
}

func TestSilentProxiesAreAskedWhenNoOtherIsLeft(t *testing.T) {
	pool := NewPool()
	pool.Update(0, []*internalv1.ServerRecord{proxyRecord("p-1", running, 0, 100), proxyRecord("p-2", running, 100, 100)}, network)
	silent, err := pool.Select(noon)
	if err != nil {
		t.Fatal(err)
	}
	pool.Unreachable(silent, noon)

	if got := picks(pool, noon, 1); got[0] != "p-1" {
		t.Errorf("picked %v although only p-1 has room", got)
	}
	if got := picks(pool, noon, 1, "p-1"); got[0] != "-" {
		t.Errorf("a login asked %v twice", got)
	}
}

// An IPv6 connection comes with 2^64 addresses of one network, which are one client here.
func TestTheAddressesOfOneIPv6NetworkAreOneClient(t *testing.T) {
	clients := map[netip.Addr]bool{}
	for _, address := range []string{"2001:db8:1:2::1", "2001:db8:1:2:ffff::3", "2001:db8:1:3::1", "203.0.113.7", "203.0.113.8"} {
		clients[clientOf(netip.MustParseAddr(address))] = true
	}
	if len(clients) != 4 {
		t.Errorf("counts %d clients, want 4: %v", len(clients), clients)
	}
}

func TestARefreshReadBeforeARemovalCannotBringTheProxyBack(t *testing.T) {
	pool := NewPool()
	records := []*internalv1.ServerRecord{proxyRecord("p-1", running, 0, 100), proxyRecord("p-2", running, 0, 100)}
	pool.Update(pool.Generation(), records, network)
	staleRead := pool.Generation()

	// p-1 starts draining after the refresh read Valkey, but before it applied what it read.
	pool.Remove("p-1")
	pool.Update(staleRead, records, network)

	for range 3 {
		if got := picks(pool, noon, 1); got[0] != "p-2" {
			t.Fatalf("selected %v", got)
		}
	}
	// A later read shows the drain itself, so the removal need not be remembered any longer.
	pool.Update(pool.Generation(), []*internalv1.ServerRecord{proxyRecord("p-1", eventsv1.ServerState_SERVER_STATE_DRAINING, 0, 100), records[1]}, network)
	if _, ok := pool.removed["p-1"]; ok {
		t.Error("the removal outlived a read that already reflects it")
	}
}
