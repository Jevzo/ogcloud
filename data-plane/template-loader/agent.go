package templateloader

import (
	"context"
	"errors"
	"fmt"
	"io"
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

// Uploads are the gateway's template-upload calls.
type Uploads interface {
	CreateTemplateUpload(ctx context.Context, in *nodev1.CreateTemplateUploadRequest, opts ...grpc.CallOption) (*nodev1.CreateTemplateUploadResponse, error)
	CompleteTemplateUpload(ctx context.Context, in *nodev1.CompleteTemplateUploadRequest, opts ...grpc.CallOption) (*nodev1.CompleteTemplateUploadResponse, error)
}

// Agent holds a TEMPLATE_AGENT session and pushes the server's files as a new template version when asked,
// and on shutdown for STATIC servers (D-0042).
type Agent struct {
	Gateway SessionOpener
	Uploads Uploads
	HTTP    *http.Client
	Data    *os.Root
	// Where archives are built before the upload.
	TmpDir         string
	PushOnShutdown bool
	// How long the push on shutdown may take; the pod's grace period bounds it.
	ShutdownTimeout time.Duration
	Version         string
	Logger          *slog.Logger
	Pause           Pause

	mu sync.Mutex
}

// Run keeps the session open until ctx ends, then saves the stopped server's files if it is STATIC.
func (a *Agent) Run(ctx context.Context) error {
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
	if !a.PushOnShutdown {
		return nil
	}
	pushCtx, cancel := context.WithTimeout(context.WithoutCancel(ctx), a.ShutdownTimeout)
	defer cancel()
	if err := a.save(pushCtx); err != nil {
		return fmt.Errorf("the server's files were not saved: %w", err)
	}
	a.Logger.Info("saved on shutdown")
	return nil
}

// save pushes until that worked or ctx ends. The server is stopped, so the volume then holds nothing that is not stored,
// and the next start may replace it with another template (D-0320).
func (a *Agent) save(ctx context.Context) error {
	version, err := a.push(ctx, func(ctx context.Context, step func(context.Context) error) error {
		return retry(ctx, a.Logger, a.Pause, step)
	})
	if err != nil {
		return err
	}
	return writeState(a.Data, savedMarker, version)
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

// Push archives the running server's files, uploads and registers them; it returns the new version's id.
func (a *Agent) Push(ctx context.Context) (string, error) {
	return a.push(ctx, func(ctx context.Context, step func(context.Context) error) error { return step(ctx) })
}

// push packs once and leaves it to try how often the upload and its registration are attempted.
func (a *Agent) push(ctx context.Context, try func(ctx context.Context, step func(context.Context) error) error) (string, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	skip, err := newExcluder(a.Data)
	if err != nil {
		return "", err
	}
	archive, err := os.CreateTemp(a.TmpDir, "template-*.tar.gz")
	if err != nil {
		return "", fmt.Errorf("archive: %w", err)
	}
	defer func() {
		_ = archive.Close()
		_ = os.Remove(archive.Name())
	}()
	written := newDigest()
	left, err := pack(a.Data, io.MultiWriter(archive, written), skip)
	if err != nil {
		return "", err
	}
	if len(left.links) > 0 {
		a.Logger.Info("links and special files left out of the push", "paths", left.links)
	}
	if len(left.changed) > 0 {
		a.Logger.Warn("the server changed files while they were packed; the push has them incomplete or not at all", "paths", left.changed)
	}
	size := uint64(written.size) //nolint:gosec // G115: sizes are never negative.
	var upload *nodev1.CreateTemplateUploadResponse
	err = try(ctx, func(ctx context.Context) error {
		// A new address each time, since one is valid for a while only.
		upload, err = a.Uploads.CreateTemplateUpload(ctx, &nodev1.CreateTemplateUploadRequest{SizeBytes: size})
		if err != nil {
			return fmt.Errorf("create upload: %w", err)
		}
		return a.put(ctx, upload.GetUrl(), archive, written.size)
	})
	if err != nil {
		return "", err
	}
	var completed *nodev1.CompleteTemplateUploadResponse
	err = try(ctx, func(ctx context.Context) error {
		// The same upload id each time: if only the answer got lost, the version it made comes back.
		completed, err = a.Uploads.CompleteTemplateUpload(ctx, &nodev1.CompleteTemplateUploadRequest{
			UploadId: upload.GetUploadId(), Sha256: written.sum(), SizeBytes: size,
		})
		if err != nil {
			return fmt.Errorf("complete upload: %w", err)
		}
		return nil
	})
	if err != nil {
		return "", err
	}
	// The volume now holds the active template, so the next start keeps it (D-0119). Without the marker a saved volume is
	// filled with that same template again, which costs time but loses nothing.
	if completed.GetPromoted() {
		if err := writeState(a.Data, templateMarker, written.sum()); err != nil {
			a.Logger.Error("pushed, but the volume is not marked as holding the template", "error", err)
		}
	}
	a.Logger.Info("template pushed", "version", completed.GetTemplateVersionId(), "promoted", completed.GetPromoted(), "bytes", written.size)
	return completed.GetTemplateVersionId(), nil
}

func (a *Agent) put(ctx context.Context, url string, archive *os.File, size int64) error {
	// A reader of its own: the client closes the body, and may still read it after a failed attempt returned.
	body := io.NewSectionReader(archive, 0, size)
	request, err := http.NewRequestWithContext(ctx, http.MethodPut, url, body)
	if err != nil {
		return fmt.Errorf("upload request: %w", withoutURL(err))
	}
	request.ContentLength = size
	response, err := a.HTTP.Do(request)
	if err != nil {
		return fmt.Errorf("upload: %w", withoutURL(err))
	}
	defer func() { _ = response.Body.Close() }()
	if response.StatusCode != http.StatusOK {
		return fmt.Errorf("upload: status %d", response.StatusCode)
	}
	return nil
}
