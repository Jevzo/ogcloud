package templateloader

import (
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"math"
	"net/http"
	"os"
	"path"
	"slices"
	"strings"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/runtimeprofiles"
)

// Files in the state directory.
var (
	templateMarker = path.Join(stateDir, "template.sha256")
	bundleList     = path.Join(stateDir, "bundle.txt")
	// There from a stopped server's successful push until the next server starts; without it, the volume holds play
	// that only it has (D-0320).
	savedMarker = path.Join(stateDir, "saved")
)

const (
	firstRetry = time.Second
	lastRetry  = 30 * time.Second
)

// AssetSource is the gateway's template agent service.
type AssetSource interface {
	GetPodAssets(ctx context.Context, in *nodev1.GetPodAssetsRequest, opts ...grpc.CallOption) (*nodev1.GetPodAssetsResponse, error)
	GetTemplatePartDownloads(ctx context.Context, in *nodev1.GetTemplatePartDownloadsRequest, opts ...grpc.CallOption) (*nodev1.GetTemplatePartDownloadsResponse, error)
}

// Loader fills the data directory before the server starts.
type Loader struct {
	Assets  AssetSource
	HTTP    *http.Client
	Data    *os.Root
	Profile runtimeprofiles.Profile
	// Template content written at most, against archives that unpack without end.
	MaxExtractBytes int64
	Logger          *slog.Logger
	Pause           Pause
}

// Pause waits before the next try, or returns why there is none.
type Pause func(ctx context.Context, wait time.Duration) error

// Sleep is the Pause of a real run.
func Sleep(ctx context.Context, wait time.Duration) error {
	select {
	case <-ctx.Done():
		return ctx.Err() //nolint:wrapcheck // the caller adds what it was trying.
	case <-time.After(wait):
		return nil
	}
}

// Run loads until it succeeds, fails for good, or ctx ends; the pod does not restart a failed init
// container, so transient failures are retried here.
func (l *Loader) Run(ctx context.Context) error {
	return retry(ctx, l.Logger, l.Pause, forever, l.load)
}

// forever tries again until it works or the time is over.
const forever = math.MaxInt

// retry runs step until it succeeds, fails for good or for the last of its tries, or pause ends it.
func retry(ctx context.Context, logger *slog.Logger, pause Pause, tries int, step func(context.Context) error) error {
	wait := firstRetry
	for try := 1; ; try++ {
		err := step(ctx)
		if err == nil || permanent(err) || try == tries {
			return err
		}
		logger.Warn("failed, trying again", "error", err, "in", wait)
		if ended := pause(ctx, wait); ended != nil {
			return errors.Join(err, ended)
		}
		wait = min(2*wait, lastRetry)
	}
}

func (l *Loader) load(ctx context.Context) error {
	assets, err := l.Assets.GetPodAssets(ctx, &nodev1.GetPodAssetsRequest{})
	if err != nil {
		return fmt.Errorf("pod assets: %w", err)
	}
	previous, err := installedBundle(l.Data)
	if err != nil {
		return err
	}
	if template := assets.GetTemplate(); template != nil {
		replaced, err := l.template(ctx, template, assets.GetTemplateInParts())
		if err != nil {
			return err
		}
		if replaced {
			// The old bundle's files went with the rest; one at such a path now is the template's.
			previous = nil
		}
	}
	paths := make([]string, 0, len(assets.GetArtifacts()))
	for _, artifact := range assets.GetArtifacts() {
		name := path.Clean(artifact.GetPath())
		if !fs.ValidPath(name) || name == "." || strings.SplitN(name, "/", 2)[0] == stateDir {
			return fmt.Errorf("%w: bundle path %q", ErrUnsafe, artifact.GetPath())
		}
		if err := install(ctx, l.HTTP, l.Data, name, artifact.GetDownload()); err != nil {
			return err
		}
		paths = append(paths, name)
	}
	// Files the bundle no longer carries would otherwise stay on a STATIC volume and end up in its pushes.
	for _, stale := range previous {
		if !slices.Contains(paths, stale) {
			if err := l.Data.Remove(stale); err != nil && !errors.Is(err, fs.ErrNotExist) {
				return fmt.Errorf("remove the old bundle file %s: %w", stale, err)
			}
		}
	}
	// A new template with a broken file fails until it is repaired; a server's own files start with a fresh one, since
	// no template may replace them (D-0320).
	broken, err := applyOverlays(l.Data, runtimeprofiles.OverlaysOf(l.Profile.Platform), previous != nil)
	if err != nil {
		return fmt.Errorf("%w: %w", ErrPermanent, err)
	}
	for _, file := range broken {
		l.Logger.Warn("a settings file could not be read and was set aside", "file", file, "kept", file+brokenSuffix)
	}
	// The agent leaves bundle files out of pushes (D-0119). From here on the volume counts as played on.
	if err := writeState(l.Data, bundleList, strings.Join(paths, "\n")); err != nil {
		return err
	}
	// The server starts now and changes what the last push saved.
	if err := l.Data.Remove(savedMarker); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return fmt.Errorf("mark the volume as in use: %w", err)
	}
	return nil
}

// installedBundle returns the bundle files the last load installed, one a line, or nil if no load got that far.
func installedBundle(root *os.Root) ([]string, error) {
	list, err := root.ReadFile(bundleList)
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("read bundle list: %w", err)
	}
	return strings.FieldsFunc(string(list), func(r rune) bool { return r == '\n' }), nil
}

// permanent tells failures a retry cannot fix from outages.
func permanent(err error) bool {
	if errors.Is(err, ErrUnsafe) || errors.Is(err, ErrPermanent) {
		return true
	}
	switch status.Code(err) {
	case codes.PermissionDenied, codes.Unauthenticated, codes.InvalidArgument, codes.NotFound, codes.FailedPrecondition:
		return true
	default:
		return false
	}
}

// template puts the group's template in place and reports whether it did. A data directory that already holds it stays,
// as a STATIC volume does after a restart; another template replaces everything (D-0119), but never unsaved play (D-0320).
func (l *Loader) template(ctx context.Context, template *nodev1.Download, inParts bool) (bool, error) {
	if current, err := l.Data.ReadFile(templateMarker); err == nil && strings.TrimSpace(string(current)) == template.GetSha256() {
		l.Logger.Info("the data directory already holds the template", "sha256", template.GetSha256())
		return false, nil
	} else if err != nil && !errors.Is(err, fs.ErrNotExist) {
		return false, fmt.Errorf("read marker: %w", err)
	}
	unsaved, err := holdsUnsavedPlay(l.Data)
	if err != nil {
		return false, err
	}
	if unsaved {
		l.Logger.Warn("the last server's files were never pushed, so they stay in place of the group's template",
			"sha256", template.GetSha256())
		return false, nil
	}
	if inParts {
		if err := l.fillWithParts(ctx, template); err != nil {
			return false, err
		}
		return true, l.inPlace(ctx, template)
	}
	if err := wipe(l.Data); err != nil {
		return false, err
	}
	err = fetch(ctx, l.HTTP, template, func(body io.Reader) error { return extract(l.Data, body, l.MaxExtractBytes) })
	if err != nil {
		// A half-written or tampered template must not be mistaken for data on the next try.
		return false, errors.Join(fmt.Errorf("template: %w", err), wipe(l.Data))
	}
	l.Logger.Info("template extracted", "sha256", template.GetSha256(), "bytes", template.GetSizeBytes())
	return true, l.inPlace(ctx, template)
}

// inPlace marks the volume as holding template, once its files are on the disk: after a power cut the mark could be there
// without them.
func (l *Loader) inPlace(ctx context.Context, template *nodev1.Download) error {
	if err := syncFiles(ctx, l.Data); err != nil {
		return err
	}
	return writeState(l.Data, templateMarker, template.GetSha256())
}

// holdsUnsavedPlay reports whether a server ran on this volume since its last push. The bundle list is the last thing a
// load leaves, so without it no server started from what is there.
func holdsUnsavedPlay(root *os.Root) (bool, error) {
	loaded, err := exists(root, bundleList)
	if err != nil || !loaded {
		return false, err
	}
	saved, err := exists(root, savedMarker)
	return !saved, err
}

func exists(root *os.Root, name string) (bool, error) {
	_, err := root.Stat(name)
	if errors.Is(err, fs.ErrNotExist) {
		return false, nil
	}
	if err != nil {
		return false, fmt.Errorf("look for %s: %w", name, err)
	}
	return true, nil
}

func writeState(root *os.Root, name, content string) error {
	return replaceFile(root, name, strings.NewReader(content+"\n"))
}
