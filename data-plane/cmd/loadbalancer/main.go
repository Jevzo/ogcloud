// Command loadbalancer serves Minecraft clients in front of Velocity, and Bedrock clients' joins in front of Geyser,
// with health and metrics on the admin port.
package main

import (
	"context"
	"crypto/rand"
	"crypto/tls"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/netip"
	"time"

	"github.com/pires/go-proxyproto"
	"github.com/twmb/franz-go/pkg/kgo"

	"github.com/jevzo/ogcloud/data-plane/loadbalancer"
	"github.com/jevzo/ogcloud/data-plane/pkg/config"
	"github.com/jevzo/ogcloud/data-plane/pkg/ids"
	"github.com/jevzo/ogcloud/data-plane/pkg/kafka"
	"github.com/jevzo/ogcloud/data-plane/pkg/service"
	"github.com/jevzo/ogcloud/data-plane/pkg/tlsfiles"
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
	refreshInterval  = 2 * time.Second
)

type settings struct {
	listen  string
	trusted []netip.Prefix
	bedrock bedrockSettings
	refresh time.Duration
	kafka   kafka.Settings
	valkey  valkey.Settings
	options loadbalancer.Options
}

// bedrockSettings are the two more ports of a network with Bedrock on (D-0286).
type bedrockSettings struct {
	// listen takes Bedrock clients' joins; empty while Bedrock is off.
	listen string
	// internalListen takes Geyser's Java connections, which always name the player's address.
	internalListen    string
	geysers           []string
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
		kafka:   kafka.FromConfig(env, clientID, clientTLS),
		valkey:  valkey.FromConfig(env, clientTLS),
		options: loadbalancer.Options{
			HandshakeTimeout: env.Duration("OGCLOUD_LB_HANDSHAKE_TIMEOUT", handshakeTimeout),
			MaxPacketBytes:   env.Int("OGCLOUD_LB_MAX_PACKET_BYTES", maxPacketBytes),
			DialTimeout:      env.Duration("OGCLOUD_LB_DIAL_TIMEOUT", dialTimeout),
			Limits: loadbalancer.Limits{
				Open:  env.Int("OGCLOUD_LB_MAX_OPEN_PER_IP", maxOpenPerIP),
				Rate:  float64(env.Int("OGCLOUD_LB_NEW_PER_SECOND", newPerSecond)),
				Burst: float64(env.Int("OGCLOUD_LB_NEW_BURST", newBurst)),
			},
		},
	}
	if s.bedrock.listen = env.String("OGCLOUD_LB_BEDROCK_LISTEN", ""); s.bedrock.listen != "" {
		s.bedrock.internalListen = env.Required("OGCLOUD_LB_INTERNAL_LISTEN")
		s.bedrock.certFile = env.String("OGCLOUD_LB_BEDROCK_CERT_FILE", "")
		s.bedrock.keyFile = env.String("OGCLOUD_LB_BEDROCK_KEY_FILE", "")
		if s.bedrock.geysers = env.List("OGCLOUD_LB_GEYSERS"); len(s.bedrock.geysers) == 0 {
			return settings{}, errors.New("OGCLOUD_LB_GEYSERS names no Geyser, but OGCLOUD_LB_BEDROCK_LISTEN is set")
		}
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

func serve(ctx context.Context, s settings, env service.Env) error {
	logger := env.Logger
	s.kafka.Logger, s.valkey.Logger = logger, logger
	store, err := valkey.Connect(s.valkey)
	if err != nil {
		return err
	}
	defer store.Close()
	replica, err := ids.New(time.Now, rand.Reader).Next()
	if err != nil {
		return err
	}
	broadcast, err := kafka.NewBroadcast(s.kafka, logger, "ogcloud-loadbalancer-"+replica, loadbalancer.Topics...)
	if err != nil {
		return err
	}
	metrics := loadbalancer.NewMetrics(env.Registry)
	pool := loadbalancer.NewPool()
	refresher := loadbalancer.NewRefresher(store, pool, metrics, logger)
	if err := refresher.Refresh(ctx); err != nil {
		return err
	}
	server, err := loadbalancer.NewServer(pool, s.options, metrics, logger, time.Now)
	if err != nil {
		return err
	}

	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	served, err := s.listenAll(ctx, server, logger)
	if err != nil {
		return err
	}
	go refresher.Run(ctx, s.refresh)
	consumed := make(chan error, 1)
	go func() {
		consumed <- broadcast.Run(ctx, func(ctx context.Context, record *kgo.Record) { refresher.Handle(ctx, record.Topic, record.Value) })
	}()
	env.Readiness.Set(true)
	logger.Info("serving", "address", s.listen, "bedrock", s.bedrock.listen, "replica", replica)

	select {
	case err := <-served:
		return err
	case err := <-consumed:
		if ctx.Err() != nil {
			return nil
		}
		return fmt.Errorf("kafka broadcast: %w", err)
	case <-ctx.Done():
		return nil
	}
}

// listenAll opens every port and serves it in the background; the channel gets the first port's end.
func (s settings) listenAll(ctx context.Context, server *loadbalancer.Server, logger *slog.Logger) (<-chan error, error) {
	type port struct {
		listener net.Listener
		serve    func(net.Listener) error
	}
	java, err := s.open(ctx, s.listen, loadbalancer.ProxyPolicy(s.trusted))
	if err != nil {
		return nil, err
	}
	serveJava := func(listener net.Listener) error { return server.Serve(ctx, listener) }
	ports := []port{{java, serveJava}}
	if s.bedrock.listen != "" {
		clientTLS, err := s.bedrock.tls(logger)
		if err != nil {
			return nil, err
		}
		joins, err := s.open(ctx, s.bedrock.listen, loadbalancer.ProxyPolicy(s.trusted))
		if err != nil {
			return nil, err
		}
		internal, err := s.open(ctx, s.bedrock.internalListen, loadbalancer.RequireProxyHeader)
		if err != nil {
			return nil, err
		}
		target := loadbalancer.Bedrock{Geysers: s.bedrock.geysers, TLS: clientTLS}
		ports = append(ports, port{internal, serveJava}, port{joins, func(listener net.Listener) error {
			return server.ServeBedrock(ctx, listener, target)
		}})
	}
	served := make(chan error, len(ports))
	for _, p := range ports {
		go func() { served <- p.serve(p.listener) }()
	}
	return served, nil
}

func (s settings) open(ctx context.Context, address string, policy proxyproto.ConnPolicyFunc) (net.Listener, error) {
	tcp, err := (&net.ListenConfig{}).Listen(ctx, "tcp", address)
	if err != nil {
		return nil, fmt.Errorf("listener: %w", err)
	}
	return &proxyproto.Listener{Listener: tcp, ConnPolicy: policy, ReadHeaderTimeout: s.options.HandshakeTimeout}, nil
}

// tls serves the public certificate, or nothing without one. Bedrock on Windows 10 speaks TLS 1.2 at most.
func (b bedrockSettings) tls(logger *slog.Logger) (*tls.Config, error) {
	if b.certFile == "" {
		return nil, nil //nolint:nilnil // No certificate means plain HTTP.
	}
	config, err := tlsfiles.Server(b.certFile, b.keyFile, logger)
	if err != nil {
		return nil, err
	}
	config.MinVersion = tls.VersionTLS12
	return config, nil
}
