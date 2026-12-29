package gateway

import (
	"context"
	"log/slog"
	"net"
	"net/netip"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/peer"
	"google.golang.org/grpc/status"

	"github.com/jevzo/ogcloud/data-plane/pkg/connlimit"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/logging"
	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

// What one game server, its plugins included, may ask of each gateway replica (D-0333).
var (
	// Sessions it opens: the server's and its template agent's, each again after every lost connection.
	sessionRate = tokenbucket.Limits{Burst: 10, PerSecond: 0.5}
	// Messages it sends; more of them wait instead of being lost. A proxy sends one for each player who moves.
	messageRate = tokenbucket.Limits{Burst: 1000, PerSecond: 300}
	// Logins and the ranks they need count on their own, so no plugin's other queries hold them up; when a proxy is lost,
	// hundreds of its players log in through another within seconds.
	loginRate = tokenbucket.Limits{Burst: 500, PerSecond: 100}
	// A server that lost its gateway asks for the profile and the group of each of its players at once.
	rankRate  = tokenbucket.Limits{Burst: 2000, PerSecond: 200}
	queryRate = tokenbucket.Limits{Burst: 500, PerSecond: 100}
	// ListServers reads every server of the network, ListPlayers every player.
	serverListRate = tokenbucket.Limits{Burst: 60, PerSecond: 20}
	playerListRate = tokenbucket.Limits{Burst: 10, PerSecond: 1}
	// Each of these is a request to object storage, which takes 750 a second for everybody on Hetzner. A page holds 1,000
	// parts, and a part up to 4 MiB of a world.
	partListRate   = tokenbucket.Limits{Burst: 300, PerSecond: 10}
	partUploadRate = tokenbucket.Limits{Burst: 200, PerSecond: 100}
	// A call signs up to 100 addresses, which takes milliseconds of CPU: enough for 4 GB of a world a second.
	partDownloadRate = tokenbucket.Limits{Burst: 30, PerSecond: 10}
	// The controller compares each save with everything the group has stored, one after the other for all groups.
	saveRate = tokenbucket.Limits{Burst: 10, PerSecond: 0.1}
	// Lines of chat, each of which stays in memory for 15 minutes (D-0365); 500 players write fewer.
	chatRate = tokenbucket.Limits{Burst: maxChatLines, PerSecond: 100}
	// Reports of one player, the refused ones too: everybody may send them, and the API looks into each.
	reportRate = tokenbucket.Limits{Burst: 5, PerSecond: 0.1}
	// What chat rules held back of one player (D-0366). Nobody needs to write faster than this to be punished for it.
	heldRate = tokenbucket.Limits{Burst: 20, PerSecond: 2}
	// Reports by a server's plugins, and their punishments (D-0364): enough for an anticheat, but no flood of cases.
	pluginRate = tokenbucket.Limits{Burst: 30, PerSecond: 0.5}
)

const (
	// maxStreams is how many calls one connection has under way; a client holds the next ones back by itself.
	maxStreams = 100
	// maxMessageBytes is as much as Kafka takes in one record. A snapshot of 5,000 players has half of it.
	maxMessageBytes = 1 << 20
)

// nodeLimits count by server id, so a new connection refills nothing, but reports and held messages by player.
type nodeLimits struct {
	sessions, messages, queries, chat, reports, held, pluginReports, pluginPunishments *tokenbucket.Buckets[string]
	// Queries with a limit of their own, by method.
	special map[string]*tokenbucket.Buckets[string]
}

func newNodeLimits() nodeLimits {
	ranks := tokenbucket.NewBuckets[string](rankRate)
	return nodeLimits{
		sessions:          tokenbucket.NewBuckets[string](sessionRate),
		messages:          tokenbucket.NewBuckets[string](messageRate),
		queries:           tokenbucket.NewBuckets[string](queryRate),
		chat:              tokenbucket.NewBuckets[string](chatRate),
		reports:           tokenbucket.NewBuckets[string](reportRate),
		held:              tokenbucket.NewBuckets[string](heldRate),
		pluginReports:     tokenbucket.NewBuckets[string](pluginRate),
		pluginPunishments: tokenbucket.NewBuckets[string](pluginRate),
		special: map[string]*tokenbucket.Buckets[string]{
			nodev1.GatewayService_ResolveLogin_FullMethodName:       tokenbucket.NewBuckets[string](loginRate),
			nodev1.GatewayService_GetPlayerProfile_FullMethodName:   ranks,
			nodev1.GatewayService_GetPermissionGroup_FullMethodName: ranks,
			nodev1.GatewayService_ListServers_FullMethodName:        tokenbucket.NewBuckets[string](serverListRate),
			nodev1.GatewayService_ListPlayers_FullMethodName:        tokenbucket.NewBuckets[string](playerListRate),

			nodev1.TemplateAgentService_ListTemplateParts_FullMethodName:        tokenbucket.NewBuckets[string](partListRate),
			nodev1.TemplateAgentService_CreateTemplatePartUpload_FullMethodName: tokenbucket.NewBuckets[string](partUploadRate),
			nodev1.TemplateAgentService_GetTemplatePartDownloads_FullMethodName: tokenbucket.NewBuckets[string](partDownloadRate),
			nodev1.TemplateAgentService_CreateTemplateSave_FullMethodName:       tokenbucket.NewBuckets[string](saveRate),
			nodev1.TemplateAgentService_CompleteTemplateSave_FullMethodName:     tokenbucket.NewBuckets[string](saveRate),
		},
	}
}

func (l nodeLimits) ofQuery(method string) *tokenbucket.Buckets[string] {
	if special, ok := l.special[method]; ok {
		return special
	}
	return l.queries
}

// limitQueries refuses an authenticated server's queries past its limits.
func (s *Service) limitQueries(ctx context.Context, request any, info *grpc.UnaryServerInfo, handler grpc.UnaryHandler) (any, error) {
	if err := s.admit(ctx, s.limits.ofQuery(info.FullMethod), info.FullMethod); err != nil {
		return nil, err
	}
	return handler(ctx, request)
}

// limitSessions refuses an authenticated server's new sessions past its limit.
func (s *Service) limitSessions(server any, stream grpc.ServerStream, info *grpc.StreamServerInfo, handler grpc.StreamHandler) error {
	if err := s.admit(stream.Context(), s.limits.sessions, info.FullMethod); err != nil {
		return err
	}
	return handler(server, stream)
}

func (s *Service) admit(ctx context.Context, buckets *tokenbucket.Buckets[string], method string) error {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return status.Error(codes.Internal, "unauthenticated call")
	}
	if buckets.Take(peer.ServerID, s.Now()) {
		return nil
	}
	s.Metrics.rejected.WithLabelValues(method, errRateLimited.Error()).Inc()
	s.quiet.Warn(peer.ServerID+method, "a server calls too often", "serverId", peer.ServerID, "method", method)
	return status.Error(codes.ResourceExhausted, "too many calls from this server")
}

// awaitTurn holds a session's next message back while its server sends too many; false once ctx ends. Nothing more is
// read meanwhile, so the node's own queue grows instead of Kafka's.
func (s *Service) awaitTurn(ctx context.Context, session *Session) bool {
	wait := s.limits.messages.Reserve(session.Peer.ServerID, s.Now())
	if wait <= 0 {
		return true
	}
	s.quiet.Warn(session.Peer.ServerID, "a server sends too many messages, they wait", "serverId", session.Peer.ServerID)
	timer := time.NewTimer(wait)
	defer timer.Stop()
	select {
	case <-timer.C:
		return true
	case <-ctx.Done():
		return false
	}
}

// Connections and token reviews are limited by address, since nobody has proven yet who they are: a game pod's own
// address tightly, any other loosely, as a node's stands for all its pods where the cluster's network rewrites them.
var (
	podConnections   = connlimit.Limits{Open: 16, New: tokenbucket.Limits{Burst: 20, PerSecond: 1}}
	otherConnections = connlimit.Limits{Open: 512, New: tokenbucket.Limits{Burst: 512, PerSecond: 50}}
	// A verdict holds for two minutes, and a pod's server and template agent share their token.
	podReviews   = tokenbucket.Limits{Burst: 10, PerSecond: 0.2}
	otherReviews = tokenbucket.Limits{Burst: 512, PerSecond: 50}
)

type podAddresses interface {
	HasAddress(address netip.Addr) bool
}

type addressLimits struct {
	connections *connlimit.Limiter
	reviews     *tokenbucket.Buckets[netip.Addr]
}

// Clients limits what an address may do before its token is known to be good (D-0333).
type Clients struct {
	addresses   podAddresses
	pods, other addressLimits
	metrics     *Metrics
	quiet       *logging.Quiet
	now         func() time.Time
}

// NewClients tells the game pods' addresses from others by addresses.
func NewClients(addresses podAddresses, metrics *Metrics, logger *slog.Logger, now func() time.Time) *Clients {
	return &Clients{
		addresses: addresses,
		pods:      addressLimits{connlimit.New(podConnections), tokenbucket.NewBuckets[netip.Addr](podReviews)},
		other:     addressLimits{connlimit.New(otherConnections), tokenbucket.NewBuckets[netip.Addr](otherReviews)},
		metrics:   metrics, quiet: logging.NewQuiet(logger, now), now: now,
	}
}

func (c *Clients) of(address netip.Addr) addressLimits {
	if c.addresses.HasAddress(address) {
		return c.pods
	}
	return c.other
}

// admitsReview spends one of the calling address's token reviews.
func (c *Clients) admitsReview(ctx context.Context) bool {
	address := callerOf(ctx)
	return c.of(address).reviews.Take(address, c.now())
}

func callerOf(ctx context.Context) netip.Addr {
	if caller, ok := peer.FromContext(ctx); ok {
		return connlimit.AddrOf(caller.Addr)
	}
	return netip.Addr{}
}

// Limit closes the connections listener accepts beyond their address's limits.
func (c *Clients) Limit(listener net.Listener) net.Listener {
	return &limitedListener{Listener: listener, clients: c}
}

type limitedListener struct {
	net.Listener
	clients *Clients
}

// Accept returns the next connection within its address's limits.
func (l *limitedListener) Accept() (net.Conn, error) {
	for {
		conn, err := l.Listener.Accept()
		if err != nil {
			return nil, err //nolint:wrapcheck // the gRPC server looks for the listener's own errors.
		}
		address := connlimit.AddrOf(conn.RemoteAddr())
		release, ok := l.clients.of(address).connections.Acquire(address, l.clients.now())
		if ok {
			return &limitedConn{Conn: conn, release: release}, nil
		}
		_ = conn.Close()
		l.clients.metrics.unconnected.Inc()
		l.clients.quiet.Warn(address.String(), "an address has too many connections", "address", address.String())
	}
}

// limitedConn is no *net.TCPConn, so gRPC sets no TCP user timeout on it: the server's own pings find a dead peer.
type limitedConn struct {
	net.Conn
	release func()
}

// Close gives the connection's place back.
func (c *limitedConn) Close() error {
	c.release()
	return c.Conn.Close() //nolint:wrapcheck // stands in for the connection.
}
