package templateloader

import (
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"net/http"
	"net/url"
	"os"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
)

// fetch streams a presigned download into consume and checks it against the announced hash and size
// once everything was read.
func fetch(ctx context.Context, client *http.Client, download *nodev1.Download, consume func(io.Reader) error) error {
	return get(ctx, client, download.GetUrl(), func(content io.Reader) error {
		seen := newDigest()
		body := io.TeeReader(content, seen)
		unreadable := consume(body)
		if unreadable != nil && !errors.Is(unreadable, errUnreadable) {
			return unreadable
		}
		// The consumer may stop early, e.g. at the archive's end; the rest still counts, and tells an archive that was stored
		// unreadable from a download that broke off.
		if _, err := io.Copy(io.Discard, body); err != nil {
			return errors.Join(unreadable, fmt.Errorf("download: %w", err))
		}
		if err := seen.check(download.GetSha256(), download.GetSizeBytes()); err != nil {
			return err
		}
		if unreadable != nil {
			return fmt.Errorf("%w: %w", ErrPermanent, unreadable)
		}
		return nil
	})
}

// get streams what address answers into consume.
func get(ctx context.Context, client *http.Client, address string, consume func(io.Reader) error) error {
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		return fmt.Errorf("download request: %w", withoutURL(err))
	}
	response, err := client.Do(request)
	if err != nil {
		return fmt.Errorf("download: %w", withoutURL(err))
	}
	defer func() { _ = response.Body.Close() }()
	if response.StatusCode != http.StatusOK {
		return fmt.Errorf("download: status %d", response.StatusCode)
	}
	return consume(response.Body)
}

// withoutURL drops the address net/http puts into its errors: a presigned one is a key to the object, and whoever reads
// the logs would hold it.
func withoutURL(err error) error {
	var failed *url.Error
	if errors.As(err, &failed) {
		return failed.Err
	}
	return err
}

// install downloads a bundle file next to its target and moves it into place only once it checks out.
func install(ctx context.Context, client *http.Client, root *os.Root, name string, download *nodev1.Download) error {
	partial := name + ".ogcloud-partial"
	err := fetch(ctx, client, download, func(body io.Reader) error { return writeFile(root, partial, body) })
	if err != nil {
		if removeErr := root.Remove(partial); removeErr != nil && !errors.Is(removeErr, fs.ErrNotExist) {
			err = errors.Join(err, removeErr)
		}
		return fmt.Errorf("%s: %w", name, err)
	}
	if err := root.Rename(partial, name); err != nil {
		return fmt.Errorf("install %s: %w", name, err)
	}
	return nil
}

// Fetch puts the file at address into root as name, checked against its hash: a build of Geyser a network names itself
// (D-0284). It retries like Loader.Run.
func Fetch(ctx context.Context, client *http.Client, root *os.Root, name, address, sha256 string, logger *slog.Logger) error {
	return retry(ctx, logger, Sleep, forever, func(ctx context.Context) error {
		return install(ctx, client, root, name, &nodev1.Download{Url: address, Sha256: sha256})
	})
}
