package templateloader

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"sync"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
)

// SessionOpener opens the node session with the gateway.
type SessionOpener interface {
	Session(ctx context.Context, opts ...grpc.CallOption) (grpc.BidiStreamingClient[nodev1.SessionRequest, nodev1.SessionResponse], error)
}

// runningTries is how often a running server's save is attempted; there is a next one.
const runningTries = 3

// Agent holds a TEMPLATE_AGENT session and saves the server's files as a new template version when asked, and for
// STATIC servers regularly and on shutdown (D-0042, D-0323).
type Agent struct {
	Gateway SessionOpener
	Saves   Saves
	HTTP    *http.Client
	Data    *os.Root
	// Whether a server runs beside it that can hold its saving back; a proxy has no world.
	HoldServer     bool
	PushOnShutdown bool
	// How long the save on shutdown may take; the pod's grace period bounds it.
	ShutdownTimeout time.Duration
	// How often a running server is saved; 0 for never.
	SaveInterval time.Duration
	Version      string
	Logger       *slog.Logger
	Pause        Pause
	Now          func() time.Time

	mu sync.Mutex
}

// Run keeps the session open until ctx ends, then saves the stopped server's files if it is STATIC.
func (a *Agent) Run(ctx context.Context) error {
	// An agent that died in the middle of a save left its request behind.
	a.release()
	var saving sync.WaitGroup
	if a.SaveInterval > 0 {
		saving.Go(func() { a.saveRegularly(ctx) })
	}
	a.serve(ctx)
	saving.Wait()
	if !a.PushOnShutdown {
		return nil
	}
	pushCtx, cancel := context.WithTimeout(context.WithoutCancel(ctx), a.ShutdownTimeout)
	defer cancel()
	if err := a.saveStopped(pushCtx); err != nil {
		return fmt.Errorf("the server's files were not saved: %w", err)
	}
	a.Logger.Info("saved on shutdown")
	return nil
}

// serve keeps a session open until ctx ends.
func (a *Agent) serve(ctx context.Context) {
	wait := firstRetry
	for ctx.Err() == nil {
		welcomed, err := a.session(ctx)
		if ctx.Err() != nil {
			break
		}
		if welcomed {
			wait = firstRetry
		}
		// A refused token or pod will not heal by reconnecting; it needs someone to look.
		level := slog.LevelWarn
		if code := status.Code(err); code == codes.PermissionDenied || code == codes.Unauthenticated {
			level = slog.LevelError
		}
		a.Logger.Log(ctx, level, "session ended, reconnecting", "error", err, "in", wait)
		if a.Pause(ctx, wait) != nil {
			break
		}
		wait = min(2*wait, lastRetry)
	}
}

// saveStopped saves until that worked or ctx ends. The server is stopped, so the volume then holds nothing that is not
// stored, and the next start may replace it with another template (D-0320).
func (a *Agent) saveStopped(ctx context.Context) error {
	version, err := a.save(ctx, &save{Agent: a}, forever)
	if err != nil {
		return err
	}
	return writeState(a.Data, savedMarker, version)
}

// saveRegularly saves the running server every interval, so that a lost volume costs no more play than that.
func (a *Agent) saveRegularly(ctx context.Context) {
	for a.Pause(ctx, a.SaveInterval) == nil {
		version, err := a.save(ctx, &save{Agent: a, running: true, background: true}, runningTries)
		switch {
		case ctx.Err() != nil:
			return
		case err != nil:
			a.Logger.Error("the regular save failed; the next one is due", "in", a.SaveInterval, "error", err)
		case version == "":
			a.Logger.Debug("nothing changed since the last save")
		}
	}
}

// Push saves the running server's files and returns the new version's id.
func (a *Agent) Push(ctx context.Context) (string, error) {
	return a.save(ctx, &save{Agent: a, running: true}, runningTries)
}

// save runs one save at a time.
func (a *Agent) save(ctx context.Context, save *save, tries int) (string, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	save.index = readIndex(a.Data)
	version := ""
	err := retry(ctx, a.Logger, a.Pause, tries, func(ctx context.Context) error {
		var err error
		version, err = save.attempt(ctx)
		return err
	})
	return version, err
}

// session runs one stream; it reports whether the gateway welcomed it.
func (a *Agent) session(ctx context.Context) (bool, error) {
	stream, err := a.Gateway.Session(ctx)
	if err != nil {
		return false, fmt.Errorf("open session: %w", err)
	}
	err = stream.Send(&nodev1.SessionRequest{Message: &nodev1.SessionRequest_Hello{Hello: &nodev1.Hello{
		ProtocolVersion: nodev1.ProtocolVersion_PROTOCOL_VERSION_1, NodeType: eventsv1.NodeType_NODE_TYPE_TEMPLATE_AGENT,
		IntegrationVersion: a.Version,
	}}})
	if err != nil {
		return false, fmt.Errorf("hello: %w", err)
	}
	welcome, err := stream.Recv()
	if err != nil || welcome.GetWelcome() == nil {
		return false, errors.Join(errors.New("no welcome"), err)
	}
	for {
		response, err := stream.Recv()
		if err != nil {
			return true, fmt.Errorf("receive: %w", err)
		}
		delivery := response.GetDelivery()
		if delivery == nil {
			continue
		}
		result := &nodev1.DeliveryResult{DeliveryId: delivery.GetDeliveryId(), Message: "template agents only push templates"}
		if delivery.GetPushTemplate() != nil {
			if version, err := a.Push(ctx); err != nil {
				a.Logger.Error("push failed", "error", err)
				result.Message = err.Error()
			} else {
				result.Success, result.Message = true, version
			}
		}
		if err := stream.Send(&nodev1.SessionRequest{Message: &nodev1.SessionRequest_DeliveryResult{DeliveryResult: result}}); err != nil {
			return true, fmt.Errorf("delivery result: %w", err)
		}
	}
}
