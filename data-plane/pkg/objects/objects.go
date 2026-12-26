// Package objects hands out presigned URLs for templates and runtime bundles, so pods never hold
// object-storage credentials (D-0010), and looks up what is stored.
package objects

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/credentials"
	"github.com/aws/aws-sdk-go-v2/service/s3"
	"github.com/aws/aws-sdk-go-v2/service/s3/types"
)

// Settings reach the bucket on Hetzner Object Storage or SeaweedFS.
type Settings struct {
	Endpoint  string
	Region    string
	Bucket    string
	AccessKey string
	SecretKey string
	// SeaweedFS in the cluster needs path-style URLs.
	PathStyle bool
}

// pageSize is the most names one answer of S3 holds.
const pageSize = 1000

// Store is one bucket. The URLs it signs stay valid for a fixed time.
type Store struct {
	client    *s3.Client
	presigner *s3.PresignClient
	bucket    string
	expiry    time.Duration
}

// NewClient reaches the bucket's endpoint with the settings' credentials. Checksums are sent only where S3 requires
// them: SeaweedFS and Hetzner Object Storage refuse some of the SDK's newer default ones.
func NewClient(s Settings) *s3.Client {
	return s3.New(s3.Options{
		BaseEndpoint:               aws.String(s.Endpoint),
		Region:                     s.Region,
		Credentials:                credentials.NewStaticCredentialsProvider(s.AccessKey, s.SecretKey, ""),
		UsePathStyle:               s.PathStyle,
		RequestChecksumCalculation: aws.RequestChecksumCalculationWhenRequired,
		ResponseChecksumValidation: aws.ResponseChecksumValidationWhenRequired,
	})
}

// NewStore reaches s.Bucket; URLs expire after expiry.
func NewStore(s Settings, expiry time.Duration) *Store {
	client := NewClient(s)
	return &Store{client: client, presigner: s3.NewPresignClient(client), bucket: s.Bucket, expiry: expiry}
}

// Exists reports whether key is stored.
func (s *Store) Exists(ctx context.Context, key string) (bool, error) {
	_, err := s.client.HeadObject(ctx, &s3.HeadObjectInput{Bucket: &s.bucket, Key: &key})
	var missing *types.NotFound
	if errors.As(err, &missing) {
		return false, nil
	}
	if err != nil {
		return false, fmt.Errorf("look for %s: %w", key, err)
	}
	return true, nil
}

// Page returns the next names under prefix, in their order and without it, and where to go on after them: "" at the end.
func (s *Store) Page(ctx context.Context, prefix, after string) ([]string, string, error) {
	input := &s3.ListObjectsV2Input{Bucket: &s.bucket, Prefix: &prefix, MaxKeys: aws.Int32(pageSize)}
	if after != "" {
		input.StartAfter = aws.String(prefix + after)
	}
	page, err := s.client.ListObjectsV2(ctx, input)
	if err != nil {
		return nil, "", fmt.Errorf("list %s: %w", prefix, err)
	}
	names := make([]string, 0, len(page.Contents))
	for _, object := range page.Contents {
		names = append(names, strings.TrimPrefix(aws.ToString(object.Key), prefix))
	}
	if !aws.ToBool(page.IsTruncated) || len(names) == 0 {
		return names, "", nil
	}
	return names, names[len(names)-1], nil
}

// Get returns a URL that downloads key.
func (s *Store) Get(ctx context.Context, key string) (string, error) {
	request, err := s.presigner.PresignGetObject(ctx, &s3.GetObjectInput{Bucket: &s.bucket, Key: &key}, s3.WithPresignExpires(s.expiry))
	if err != nil {
		return "", fmt.Errorf("presign download of %s: %w", key, err)
	}
	return request.URL, nil
}

// Put returns a URL that uploads key and takes exactly size bytes, or any number when size is 0.
func (s *Store) Put(ctx context.Context, key string, size int64) (string, error) {
	return s.presignPut(ctx, &s3.PutObjectInput{Key: &key}, size)
}

// PutNew is Put for what nothing may replace: the upload must carry the header If-None-Match: *, and storage answers 412
// once key is there.
func (s *Store) PutNew(ctx context.Context, key string, size int64) (string, error) {
	return s.presignPut(ctx, &s3.PutObjectInput{Key: &key, IfNoneMatch: aws.String("*")}, size)
}

func (s *Store) presignPut(ctx context.Context, input *s3.PutObjectInput, size int64) (string, error) {
	input.Bucket = &s.bucket
	if size > 0 {
		input.ContentLength = &size
	}
	request, err := s.presigner.PresignPutObject(ctx, input, s3.WithPresignExpires(s.expiry))
	if err != nil {
		return "", fmt.Errorf("presign upload of %s: %w", aws.ToString(input.Key), err)
	}
	return request.URL, nil
}
