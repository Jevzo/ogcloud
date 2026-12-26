package loadbalancer

import (
	"errors"
	"net"
	"slices"
	"strconv"
	"sync"
	"time"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
)

var errNoProxy = errors.New("no running proxy with room")

const (
	// A heartbeat counts the players who logged in at least this long before it.
	loginTakes = 3 * time.Second
	// A login counts no longer than this, whatever the clocks say.
	loginCounts = 15 * time.Second
	// A proxy that did not answer is left out for this long; its record says it runs until its heartbeats are missed.
	unreachableFor = 10 * time.Second
)

type proxy struct {
	id      string
	address string
	players uint32
	max     uint32
	// When players was true.
	countedAt time.Time
	*memory
}

// memory is what the pool itself learned about a proxy, which no record holds.
type memory struct {
	// When logins were sent that the records do not count yet, oldest first, so a burst does not all land on one proxy.
	sent             []time.Time
	unreachableUntil time.Time
}

// Pick is the proxy selected for one login, which counts as one of its players until a heartbeat does or it ended.
type Pick struct {
	id, address string
	at          time.Time
	proxy       *memory
}

// used is the players the proxy has or is about to have.
func (p *proxy) used() uint32 { return p.players + uint32(len(p.sent)) } //nolint:gosec // G115: a few hundred at most.

// fill is the share of the proxy in use; a proxy that has not reported its capacity yet counts its players.
func (p *proxy) fill() float64 { return float64(p.used()) / float64(max(p.max, 1)) }

// full is never true before the proxy reported its capacity.
func (p *proxy) full() bool { return p.max > 0 && p.used() >= p.max }

// settle forgets the logins that the record counts by now.
func (p *proxy) settle(now time.Time) {
	p.sent = slices.DeleteFunc(p.sent, func(at time.Time) bool {
		return !p.countedAt.Before(at.Add(loginTakes)) || now.Sub(at) >= loginCounts
	})
}

// Pool holds the proxies that may take logins and the network's state for status pings.
type Pool struct {
	mu      sync.Mutex
	proxies []*proxy
	online  uint32
	network *eventsv1.NetworkSettingsUpdated
	// favicon is the server icon as a data URL, or empty for Minecraft's own (D-0291).
	favicon string
	next    int
	// generation counts removals; removed holds the generation each removed proxy left at, so a refresh
	// that read Valkey before a removal cannot bring the proxy back.
	generation uint64
	removed    map[string]uint64
}

// NewPool starts empty; until the first refresh every login is refused.
func NewPool() *Pool {
	return &Pool{network: &eventsv1.NetworkSettingsUpdated{}, removed: map[string]uint64{}}
}

// Generation is taken before reading the records Update receives.
func (p *Pool) Generation() uint64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.generation
}

// Update replaces the membership with the RUNNING proxies among records, read at generation since.
// Membership comes from the controller's state only, never from heartbeats, so a draining proxy cannot come
// back (v1 bug 1).
func (p *Pool) Update(since uint64, records []*internalv1.ServerRecord, network *eventsv1.NetworkSettingsUpdated) {
	var proxies []*proxy
	var online uint32
	for _, record := range records {
		if record.GetGroupType() != eventsv1.GroupType_GROUP_TYPE_PROXY {
			continue
		}
		online += record.GetPlayers()
		if record.GetState() != eventsv1.ServerState_SERVER_STATE_RUNNING || record.GetHost() == "" || record.GetPort() == 0 {
			continue
		}
		proxies = append(proxies, &proxy{
			id: record.GetServerId(), address: net.JoinHostPort(record.GetHost(), strconv.FormatUint(uint64(record.GetPort()), 10)),
			players: record.GetPlayers(), max: record.GetMaxPlayers(), countedAt: record.GetLastHeartbeatAt().AsTime(),
		})
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	known := map[string]*memory{}
	for _, former := range p.proxies {
		known[former.id] = former.memory
	}
	kept := proxies[:0]
	for _, candidate := range proxies {
		if left, removed := p.removed[candidate.id]; !removed || left <= since {
			if candidate.memory = known[candidate.id]; candidate.memory == nil {
				candidate.memory = &memory{}
			}
			kept = append(kept, candidate)
		}
	}
	// Records read after a removal already show it, so it need not be remembered any longer.
	for id, left := range p.removed {
		if left <= since {
			delete(p.removed, id)
		}
	}
	p.proxies, p.online = kept, online
	if network != nil {
		p.network = network
	}
}

// Remove drops a proxy at once, e.g. when it starts draining.
func (p *Pool) Remove(serverID string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.generation++
	p.removed[serverID] = p.generation
	for i, candidate := range p.proxies {
		if candidate.id == serverID {
			p.proxies = append(p.proxies[:i:i], p.proxies[i+1:]...)
			return
		}
	}
}

func (p *Pool) size() int {
	p.mu.Lock()
	defer p.mu.Unlock()
	return len(p.proxies)
}

// SetIcon replaces the server icon with a PNG in base64; an empty one shows Minecraft's own.
func (p *Pool) SetIcon(png []byte) {
	favicon := ""
	if len(png) > 0 {
		favicon = faviconPrefix + string(png)
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.favicon = favicon
}

// Status returns what a status ping shows: the network, its online players and its icon.
func (p *Pool) Status() (network *eventsv1.NetworkSettingsUpdated, online uint32, favicon string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.network, p.online, p.favicon
}

// Select picks a proxy with room by the network's routing strategy: round robin, or the least filled. Those in tried are
// out; one that recently did not answer is only taken when no other is left.
func (p *Pool) Select(now time.Time, tried ...string) (*Pick, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	var open, silent []*proxy
	for _, candidate := range p.proxies {
		candidate.settle(now)
		switch {
		case candidate.full() || slices.Contains(tried, candidate.id):
		case now.Before(candidate.unreachableUntil):
			silent = append(silent, candidate)
		default:
			open = append(open, candidate)
		}
	}
	if len(open) == 0 {
		open = silent
	}
	if len(open) == 0 {
		return nil, errNoProxy
	}
	chosen := open[0]
	if p.network.GetRoutingStrategy() == eventsv1.RoutingStrategy_ROUTING_STRATEGY_ROUND_ROBIN {
		chosen = open[p.next%len(open)]
		p.next++
	} else {
		for _, candidate := range open[1:] {
			if candidate.fill() < chosen.fill() {
				chosen = candidate
			}
		}
	}
	chosen.sent = append(chosen.sent, now)
	return &Pick{id: chosen.id, address: chosen.address, at: now, proxy: chosen.memory}, nil
}

// Ended gives the login's place back, or logins that are dropped at once would fill a proxy that nobody is on.
func (p *Pool) Ended(login *Pick) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if i := slices.Index(login.proxy.sent, login.at); i >= 0 {
		login.proxy.sent = slices.Delete(login.proxy.sent, i, i+1)
	}
}

// Unreachable leaves a proxy out for a while after it did not take the login it was selected for.
func (p *Pool) Unreachable(login *Pick, now time.Time) {
	p.Ended(login)
	p.mu.Lock()
	defer p.mu.Unlock()
	login.proxy.unreachableUntil = now.Add(unreachableFor)
}
