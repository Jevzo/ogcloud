package objects

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net/http"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/aws/aws-sdk-go-v2/service/s3"
	"golang.org/x/sync/errgroup"

	"github.com/jevzo/ogcloud/data-plane/internal/tests3"
)

func TestPresignedURLsUploadAndDownloadWithoutCredentials(t *testing.T) {
	ctx := context.Background()
	endpoint := tests3.Start(t)
	store := NewStore(Settings{
		Endpoint: endpoint, Region: tests3.Region, Bucket: tests3.Bucket,
		AccessKey: tests3.AccessKey, SecretKey: tests3.SecretKey, PathStyle: true,
	}, time.Minute)
	key := "templates/lobby/0192d2c1-0000-7000-8000-000000000001.tar.gz"

	upload, err := store.Put(ctx, key, int64(len("archive")))
	if err != nil {
		t.Fatalf("Put: %v", err)
	}
	if status := send(t, http.MethodPut, upload, []byte("a longer archive")); status != http.StatusForbidden {
		t.Errorf("more than the signed length answered %d, want 403", status)
	}
	if status := send(t, http.MethodPut, upload, []byte("archive")); status != http.StatusOK {
		t.Fatalf("upload status %d", status)
	}
	download, err := store.Get(ctx, key)
	if err != nil {
		t.Fatalf("Get: %v", err)
	}
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, download, nil)
	if err != nil {
		t.Fatalf("request: %v", err)
	}
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatalf("download: %v", err)
	}
	defer func() { _ = response.Body.Close() }()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read: %v", err)
	}
	if string(body) != "archive" {
		t.Errorf("downloaded %q", body)
	}
	if status := send(t, http.MethodPut, download, []byte("tampered")); status == http.StatusOK {
		t.Error("a download URL accepted an upload")
	}
}

func TestStoredObjectsAreFoundAndListedPageByPage(t *testing.T) {
	ctx := context.Background()
	endpoint := tests3.Start(t)
	store := NewStore(Settings{
		Endpoint: endpoint, Region: tests3.Region, Bucket: tests3.Bucket,
		AccessKey: tests3.AccessKey, SecretKey: tests3.SecretKey, PathStyle: true,
	}, time.Minute)
	const count = pageSize + 5
	var writes errgroup.Group
	writes.SetLimit(32)
	for i := range count {
		writes.Go(func() error { return put(ctx, store, fmt.Sprintf("parts/lobby/%05d", i)) })
	}
	writes.Go(func() error { return put(ctx, store, "parts/lobby-2/other") })
	if err := writes.Wait(); err != nil {
		t.Fatalf("write: %v", err)
	}

	first, next, err := store.Page(ctx, "parts/lobby/", "")
	if err != nil || len(first) != pageSize || first[0] != "00000" || next != "00999" {
		t.Fatalf("first page: %d names, next %q, %v", len(first), next, err)
	}
	last, next, err := store.Page(ctx, "parts/lobby/", next)
	if err != nil || !slices.Equal(last, []string{"01000", "01001", "01002", "01003", "01004"}) || next != "" {
		t.Errorf("last page: %v, next %q, %v", last, next, err)
	}
	if none, next, err := store.Page(ctx, "parts/bedwars/", ""); err != nil || len(none) != 0 || next != "" {
		t.Errorf("an empty prefix: %v, next %q, %v", none, next, err)
	}
	for key, want := range map[string]bool{"parts/lobby/00000": true, "parts/lobby/nothing": false} {
		if found, err := store.Exists(ctx, key); err != nil || found != want {
			t.Errorf("Exists(%s) = %t, %v", key, found, err)
		}
	}
}

func put(ctx context.Context, store *Store, key string) error {
	_, err := store.client.PutObject(ctx, &s3.PutObjectInput{Bucket: &store.bucket, Key: &key, Body: strings.NewReader("x")})
	if err != nil {
		return fmt.Errorf("put %s: %w", key, err)
	}
	return nil
}

func send(t *testing.T, method, url string, body []byte) int {
	t.Helper()
	request, err := http.NewRequestWithContext(context.Background(), method, url, bytes.NewReader(body))
	if err != nil {
		t.Fatalf("request: %v", err)
	}
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatalf("%s: %v", method, err)
	}
	_ = response.Body.Close()
	return response.StatusCode
}
