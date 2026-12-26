// Command template-loader runs in every game pod: `load` fills the data directory before the server starts
// (init container), `agent` pushes it back as a template version (native sidecar). A Geyser pod runs `fetch` for a build
// its network names itself (init container).
package main

import (
	"context"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/backoff"
	"google.golang.org/grpc/credentials"

	"github.com/jevzo/ogcloud/data-plane/pkg/command"
	"github.com/jevzo/ogcloud/data-plane/pkg/config"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kube"
	"github.com/jevzo/ogcloud/data-plane/pkg/logging"
	"github.com/jevzo/ogcloud/data-plane/pkg/podenv"
	"github.com/jevzo/ogcloud/data-plane/pkg/runtimeprofiles"
	"github.com/jevzo/ogcloud/data-plane/pkg/sessionkeepalive"
	"github.com/jevzo/ogcloud/data-plane/pkg/tlsfiles"
	templateloader "github.com/jevzo/ogcloud/data-plane/template-loader"
)

const (
	component  = "template-loader"
	proxyGroup = "PROXY"
	// A world whose volume was lost may take hours. The controller ends other servers that prepare for too long much
	// earlier, and that is no crash of the server's (D-0324).
	loadTimeout = 6 * time.Hour
	dataDir     = "/data"
	// Only for an agent whose controller does not say yet: below the grace period all of them had then.
	pushTimeout     = 80 * time.Second
	maxExtractBytes = 64 << 30
	// A stopping server has little time left, so a gateway that is back must be found soon.
	reconnectDelay = 5 * time.Second
)

// version is set at build time, e.g. -ldflags "-X main.version=2.0.0".
var version = "dev"

func main() {
	command.Main(component, run)
}

func run(args []string) error {
	subcommand, err := command.Subcommand(component, args, "load", "agent", "fetch")
	if err != nil {
		return err
	}
	env := config.FromEnvironment()
	logger, err := logging.New(os.Stdout, component, env.String(podenv.LoaderLogLevel, "info"))
	if err != nil {
		return err
	}
	if subcommand == "fetch" {
		return fetch(env, logger)
	}
	address := env.Required(podenv.GatewayAddress)
	tokenFile := env.Required(podenv.GatewayTokenFile)
	caFile := env.Required(podenv.GatewayCaFile)
	profileID := env.String(podenv.ProfileId, "")
	pushOnShutdown := env.Bool(podenv.PushOnShutdown, false)
	shutdownTimeout := env.Duration(podenv.PushTimeout, pushTimeout)
	saveInterval := env.Duration(podenv.SaveInterval, 0)
	groupType := env.String(podenv.GroupType, "")
	if err := env.Err(); err != nil {
		return err
	}
	gateway, err := dial(address, caFile, tokenFile)
	if err != nil {
		return err
	}
	defer func() { _ = gateway.Close() }()
	data, err := os.OpenRoot(dataDir)
	if err != nil {
		return fmt.Errorf("data directory: %w", err)
	}
	defer func() { _ = data.Close() }()
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, os.Interrupt)
	defer stop()

	if subcommand == "load" {
		profile, ok := runtimeprofiles.Find(profileID)
		if !ok {
			return fmt.Errorf("OGCLOUD_PROFILE_ID: unknown profile %q", profileID)
		}
		ctx, cancel := context.WithTimeout(ctx, loadTimeout)
		defer cancel()
		loader := &templateloader.Loader{
			Assets: nodev1.NewTemplateAgentServiceClient(gateway), HTTP: http.DefaultClient, Data: data, Profile: profile,
			MaxExtractBytes: maxExtractBytes, Logger: logger, Pause: templateloader.Sleep,
		}
		return loader.Run(ctx)
	}
	agent := &templateloader.Agent{
		Gateway: nodev1.NewGatewayServiceClient(gateway), Saves: nodev1.NewTemplateAgentServiceClient(gateway),
		HTTP: http.DefaultClient, Data: data, HoldServer: groupType != proxyGroup, PushOnShutdown: pushOnShutdown,
		ShutdownTimeout: shutdownTimeout, SaveInterval: saveInterval, Version: version,
		Logger: logger.With(slog.Bool("pushOnShutdown", pushOnShutdown)), Pause: templateloader.Sleep, Now: time.Now,
	}
	return agent.Run(ctx)
}

// fetch needs no gateway: the pod names the file itself.
func fetch(env *config.Source, logger *slog.Logger) error {
	url, sha256 := env.Required("OGCLOUD_FETCH_URL"), env.Required("OGCLOUD_FETCH_SHA256")
	name, dir := env.Required("OGCLOUD_FETCH_FILE"), env.Required("OGCLOUD_FETCH_DIR")
	if err := env.Err(); err != nil {
		return err
	}
	root, err := os.OpenRoot(dir)
	if err != nil {
		return fmt.Errorf("target directory: %w", err)
	}
	defer func() { _ = root.Close() }()
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, os.Interrupt)
	defer stop()
	ctx, cancel := context.WithTimeout(ctx, loadTimeout)
	defer cancel()
	return templateloader.Fetch(ctx, http.DefaultClient, root, name, url, sha256, logger)
}

// dial reaches the gateway over TLS from the internal CA with the pod's projected token (D-0013, D-0041).
func dial(address, caFile, tokenFile string) (*grpc.ClientConn, error) {
	reconnects := backoff.DefaultConfig
	reconnects.MaxDelay = reconnectDelay
	clientTLS, err := tlsfiles.Client(caFile, "")
	if err != nil {
		return nil, err
	}
	conn, err := grpc.NewClient(address,
		grpc.WithTransportCredentials(credentials.NewTLS(clientTLS)),
		grpc.WithPerRPCCredentials(kube.NewTokenFile(tokenFile, os.ReadFile, time.Now)),
		sessionkeepalive.Pinging(),
		grpc.WithConnectParams(grpc.ConnectParams{Backoff: reconnects, MinConnectTimeout: reconnectDelay}),
	)
	if err != nil {
		return nil, fmt.Errorf("gateway client: %w", err)
	}
	return conn, nil
}
