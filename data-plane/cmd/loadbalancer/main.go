// Command loadbalancer serves Minecraft clients in front of Velocity, and Bedrock clients' joins in front of Geyser,
// with health and metrics on the admin port.
package main

import (
	"context"
	"fmt"
	"log/slog"
	"net"
	"net/netip"
	"time"

	"github.com/pires/go-proxyproto"
	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/jevzo/ogcloud/data-plane/loadbalancer"
	"github.com/jevzo/ogcloud/data-plane/pkg/config"
	"github.com/jevzo/ogcloud/data-plane/pkg/connlimit"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafka"
	"github.com/jevzo/ogcloud/data-plane/pkg/service"
	"github.com/jevzo/ogcloud/data-plane/pkg/tlsfiles"
	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkey"
)

// Defaults follow D-0118.
const (
	clientID         = "loadbalancer"
	handshakeTimeout = 5 * time.Second
	maxPacketBytes   = 4 << 10
	maxOpenPerIP     = 8
	newPerSecond     = 10
	newBurst         = 20
	dialTimeout      = 3 * time.Second
	clientTimeout    = 30 * time.Second // as long as Velocity waits for a silent player
	refreshInterval  = 2 * time.Second
	// How long players keep their connection through a load balancer that was told to stop (D-0321).
	drainTimeout = time.Hour
)

type settings struct {
	listen  string
	trusted []netip.Prefix
	bedrock bedrockSettings
	refresh time.Duration
	drain   time.Duration
	kafka   kafka.Settings
	valkey  valkey.Settings
	options loadbalancer.Options
}

// bedrockSettings are the two more ports of a network with Bedrock on (D-0286).
type bedrockSettings struct {
	// listen takes Bedrock clients' joins; empty while Bedrock is off.
	listen string
	// internalListen takes Geyser's Java connections, which always name the player's address.
	internalListen string
	// geysers is the host:port of the headless Service in front of every Geyser.
	geysers           string
	certFile, keyFile string
}

func main() {
	service.Start(clientID, load, serve)
}

func load(env *config.Source) (settings, error) {
	// Internal TLS everywhere (D-0041).
	clientTLS, err := tlsfiles.Client(env.Required("OGCLOUD_TLS_CA_FILE"), "")
	if err != nil {
		return settings{}, err
	}
	s := settings{
		listen:  env.String("OGCLOUD_LB_LISTEN", ":25565"),
		refresh: env.Duration("OGCLOUD_LB_REFRESH_INTERVAL", refreshInterval),
		drain:   env.Duration("OGCLOUD_LB_DRAIN_TIMEOUT", drainTimeout),
		kafka:   kafka.FromConfig(env, clientID, clientTLS),
		valkey:  valkey.FromConfig(env, clientTLS),
		options: loadbalancer.Options{
			HandshakeTimeout: env.Duration("OGCLOUD_LB_HANDSHAKE_TIMEOUT", handshakeTimeout),
			MaxPacketBytes:   env.Int("OGCLOUD_LB_MAX_PACKET_BYTES", maxPacketBytes),
			DialTimeout:      env.Duration("OGCLOUD_LB_DIAL_TIMEOUT", dialTimeout),
			ClientTimeout:    env.Duration("OGCLOUD_LB_CLIENT_TIMEOUT", clientTimeout),
			Limits: connlimit.Limits{
				Open: env.Int("OGCLOUD_LB_MAX_OPEN_PER_IP", maxOpenPerIP),
				New: tokenbucket.Limits{
					Burst:     float64(env.Int("OGCLOUD_LB_NEW_BURST", newBurst)),
					PerSecond: float64(env.Int("OGCLOUD_LB_NEW_PER_SECOND", newPerSecond)),
				},
			},
		},
	}
	if s.bedrock.listen = env.String("OGCLOUD_LB_BEDROCK_LISTEN", ""); s.bedrock.listen != "" {
		s.bedrock.internalListen = env.Required("OGCLOUD_LB_INTERNAL_LISTEN")
		s.bedrock.certFile = env.String("OGCLOUD_LB_BEDROCK_CERT_FILE", "")
		s.bedrock.keyFile = env.String("OGCLOUD_LB_BEDROCK_KEY_FILE", "")
		s.bedrock.geysers = env.Required("OGCLOUD_LB_GEYSERS")
	}
	for _, cidr := range env.List("OGCLOUD_LB_TRUSTED_PROXIES") {
		prefix, err := netip.ParsePrefix(cidr)
		if err != nil {
			return settings{}, fmt.Errorf("OGCLOUD_LB_TRUSTED_PROXIES: %w", err)
		}
		s.trusted = append(s.trusted, prefix)
	}
	return s, env.Err()
}

// serve takes new connections until it is told to stop, and lets those it has end by themselves.
func serve(ctx context.Context, s settings, env service.Env) error {
	pool := loadbalancer.NewPool()
	metrics := loadbalancer.NewMetrics(env.Registry)
	server, err := loadbalancer.NewServer(pool, s.options, metrics, env.Logger, time.Now)
	if err != nil {
		return err
	}
	if err := s.accept(ctx, server, pool, metrics, env); err != nil {
		return err
	}
	env.Readiness.Set(false)
	env.Logger.Info("no new connections; waiting for the open ones to end", "longest", s.drain)
	draining, cancel := context.WithTimeout(context.WithoutCancel(ctx), s.drain)
	defer cancel()
	server.Drain(draining)
	return nil
}

// accept runs everything that new connections need, until ctx ends or a part of it fails.
func (s settings) accept(ctx context.Context, server *loadbalancer.Server, pool *loadbalancer.Pool, metrics *loadbalancer.Metrics, env service.Env) error {
	logger := env.Logger
	s.kafka.Logger, s.valkey.Logger = logger, logger
	store, err := valkey.Connect(s.valkey)
	if err != nil {
		return err
	}
	defer store.Close()
	broadcast, err := kafka.NewBroadcast(s.kafka, logger, time.Now, loadbalancer.Topics...)
	if err != nil {
		return err
	}
	refresher := loadbalancer.NewRefresher(store, pool, metrics, logger)
	if err := refresher.Refresh(ctx); err != nil {
		return err
	}

	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	served, ports, err := s.listenAll(ctx, server, logger)
	if err != nil {
		return err
	}
	go refresher.Run(ctx, s.refresh)
	consumed := make(chan error, 1)
	go func() {
		consumed <- broadcast.Run(ctx, func(ctx context.Context, record *kgo.Record) { refresher.Handle(ctx, record.Topic, record.Value) })
	}()
	env.Readiness.Set(true)
	logger.Info("serving", "address", s.listen, "bedrock", s.bedrock.listen)

	for ports > 0 {
		select {
		case err := <-served:
			if err != nil || ctx.Err() == nil {
				return err
			}
			ports--
		case err := <-consumed:
			if ctx.Err() == nil {
				return fmt.Errorf("kafka broadcast: %w", err)
			}
			consumed = nil
		}
	}
	return nil
}

// listenAll opens every port and serves it in the background; the channel gets the end of each.
func (s settings) listenAll(ctx context.Context, server *loadbalancer.Server, logger *slog.Logger) (<-chan error, int, error) {
	type port struct {
		listener net.Listener
		serve    func(net.Listener) error
	}
	java, err := s.open(ctx, s.listen, loadbalancer.ProxyPolicy(s.trusted))
	if err != nil {
		return nil, 0, err
	}
	ports := []port{{java, func(listener net.Listener) error { return server.Serve(ctx, listener) }}}
	if s.bedrock.listen != "" {
		joins, err := s.open(ctx, s.bedrock.listen, loadbalancer.ProxyPolicy(s.trusted))
		if err != nil {
			return nil, 0, err
		}
		internal, err := s.open(ctx, s.bedrock.internalListen, loadbalancer.RequireProxyHeader)
		if err != nil {
			return nil, 0, err
		}
		geysers, err := loadbalancer.GeysersBehind(s.bedrock.geysers, net.DefaultResolver.LookupHost)
		if err != nil {
			return nil, 0, err
		}
		target := loadbalancer.Bedrock{Geysers: geysers}
		if s.bedrock.certFile != "" {
			target.TLS = tlsfiles.PublicServer(s.bedrock.certFile, s.bedrock.keyFile, logger)
		}
		ports = append(ports,
			port{internal, func(listener net.Listener) error { return server.ServeGeyser(ctx, listener) }},
			port{joins, func(listener net.Listener) error { return server.ServeBedrock(ctx, listener, target) }})
	}
	served := make(chan error, len(ports))
	for _, p := range ports {
		go func() { served <- p.serve(p.listener) }()
	}
	return served, len(ports), nil
}

func (s settings) open(ctx context.Context, address string, policy proxyproto.ConnPolicyFunc) (net.Listener, error) {
	tcp, err := (&net.ListenConfig{}).Listen(ctx, "tcp", address)
	if err != nil {
		return nil, fmt.Errorf("listener: %w", err)
	}
	return &proxyproto.Listener{Listener: tcp, ConnPolicy: policy, ReadHeaderTimeout: s.options.HandshakeTimeout}, nil
}
