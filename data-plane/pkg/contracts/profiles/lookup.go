package profiles

import (
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// userAgent identifies codegen to the APIs it asks for new releases; PaperMC and Modrinth ask for that.
const userAgent = "ogcloud-codegen (github.com/Jevzo/ogcloud)"

// Enough for a checksum file or a Maven metadata listing of every build.
const maxTextBytes = 1 << 20

// ErrTooNew says that a pin stays because everything newer came out too recently.
var ErrTooNew = errors.New("every newer release is too young")

// Lookup is an API or a Maven repository that codegen asks for new releases.
type Lookup struct {
	Client  *http.Client
	BaseURL string
	// Until is when a release has to be out by (D-0339): hijacked and broken ones are mostly found within days.
	Until time.Time
}

func (l Lookup) oldEnough(released time.Time) bool {
	return !released.After(l.Until)
}

// noneIn explains why a listing held nothing to take; young tells that it held younger releases.
func noneIn(young bool, format string, args ...any) error {
	if young {
		return ErrTooNew
	}
	return fmt.Errorf(format, args...)
}

func (l Lookup) json(ctx context.Context, endpoint string, into any) error {
	response, err := l.request(ctx, http.MethodGet, endpoint)
	if err != nil {
		return err
	}
	defer func() { _ = response.Body.Close() }()
	if err := json.NewDecoder(response.Body).Decode(into); err != nil {
		return fmt.Errorf("decode %s: %w", endpoint, err)
	}
	return nil
}

func (l Lookup) text(ctx context.Context, endpoint string) (string, error) {
	response, err := l.request(ctx, http.MethodGet, endpoint)
	if err != nil {
		return "", err
	}
	defer func() { _ = response.Body.Close() }()
	body, err := io.ReadAll(io.LimitReader(response.Body, maxTextBytes))
	if err != nil {
		return "", fmt.Errorf("read %s: %w", endpoint, err)
	}
	return strings.TrimSpace(string(body)), nil
}

func (l Lookup) xml(ctx context.Context, endpoint string, into any) error {
	body, err := l.text(ctx, endpoint)
	if err != nil {
		return err
	}
	if err := xml.Unmarshal([]byte(body), into); err != nil {
		return fmt.Errorf("decode %s: %w", endpoint, err)
	}
	return nil
}

// uploaded is when a Maven repository got a file, the only date these name.
func (l Lookup) uploaded(ctx context.Context, file string) (time.Time, error) {
	response, err := l.request(ctx, http.MethodHead, file)
	if err != nil {
		return time.Time{}, err
	}
	defer func() { _ = response.Body.Close() }()
	at, err := http.ParseTime(response.Header.Get("Last-Modified"))
	if err != nil {
		return time.Time{}, fmt.Errorf("when %s was uploaded: %w", file, err)
	}
	return at, nil
}

// request returns the answer when its status is 200; the caller closes its body.
func (l Lookup) request(ctx context.Context, method, endpoint string) (*http.Response, error) {
	request, err := http.NewRequestWithContext(ctx, method, endpoint, nil)
	if err != nil {
		return nil, fmt.Errorf("build request: %w", err)
	}
	request.Header.Set("User-Agent", userAgent)
	response, err := l.Client.Do(request)
	if err != nil {
		return nil, fmt.Errorf("query %s: %w", endpoint, err)
	}
	if response.StatusCode != http.StatusOK {
		_ = response.Body.Close()
		return nil, fmt.Errorf("query %s: HTTP %d", endpoint, response.StatusCode)
	}
	return response, nil
}
