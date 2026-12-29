package backup

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"strings"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/service/s3"
	"github.com/aws/aws-sdk-go-v2/service/s3/types"

	"github.com/jevzo/ogcloud/data-plane/pkg/objects"
)

// partSize keeps memory bounded while copying: 20 GiB fit in 1,280 parts, well within S3's 10,000.
const partSize = 16 << 20

// Bucket is one S3 bucket: the data bucket or the backup target.
type Bucket struct {
	client *s3.Client
	name   string
}

// NewBucket reaches s.Bucket.
func NewBucket(s objects.Settings) *Bucket {
	return &Bucket{client: objects.NewClient(s), name: s.Bucket}
}

// List returns every object under prefix.
func (b *Bucket) List(ctx context.Context, prefix string) ([]Object, error) {
	var listed []Object
	err := b.pages(ctx, &s3.ListObjectsV2Input{Prefix: &prefix}, func(page *s3.ListObjectsV2Output) {
		for _, object := range page.Contents {
			listed = append(listed, Object{
				Key:      aws.ToString(object.Key),
				Size:     aws.ToInt64(object.Size),
				Modified: aws.ToTime(object.LastModified),
			})
		}
	})
	return listed, err
}

// names calls each with what comes after prefix in every key; a large world has too many parts to hold a list of them.
func (b *Bucket) names(ctx context.Context, prefix string, each func(name string)) error {
	return b.pages(ctx, &s3.ListObjectsV2Input{Prefix: &prefix}, func(page *s3.ListObjectsV2Output) {
		for _, object := range page.Contents {
			each(strings.TrimPrefix(aws.ToString(object.Key), prefix))
		}
	})
}

// folders returns the names right under prefix that hold objects.
func (b *Bucket) folders(ctx context.Context, prefix string) ([]string, error) {
	var folders []string
	input := &s3.ListObjectsV2Input{Prefix: &prefix, Delimiter: aws.String("/")}
	err := b.pages(ctx, input, func(page *s3.ListObjectsV2Output) {
		for _, folder := range page.CommonPrefixes {
			folders = append(folders, strings.TrimSuffix(strings.TrimPrefix(aws.ToString(folder.Prefix), prefix), "/"))
		}
	})
	return folders, err
}

// empty tells whether the bucket holds nothing at all.
func (b *Bucket) empty(ctx context.Context) (bool, error) {
	page, err := b.client.ListObjectsV2(ctx, &s3.ListObjectsV2Input{Bucket: &b.name, MaxKeys: aws.Int32(1)})
	if err != nil {
		return false, fmt.Errorf("list %s: %w", b.name, err)
	}
	return len(page.Contents) == 0, nil
}

func (b *Bucket) pages(ctx context.Context, input *s3.ListObjectsV2Input, each func(page *s3.ListObjectsV2Output)) error {
	input.Bucket = &b.name
	pages := s3.NewListObjectsV2Paginator(b.client, input)
	for pages.HasMorePages() {
		page, err := pages.NextPage(ctx)
		if err != nil {
			return fmt.Errorf("list %s/%s: %w", b.name, aws.ToString(input.Prefix), err)
		}
		each(page)
	}
	return nil
}

// errNotStored is the failure to read an object that is not there.
var errNotStored = errors.New("not stored")

// open reads key; its size is the one S3 announced.
func (b *Bucket) open(ctx context.Context, key string) (io.ReadCloser, int64, error) {
	object, err := b.client.GetObject(ctx, &s3.GetObjectInput{Bucket: &b.name, Key: &key})
	var missing *types.NoSuchKey
	if errors.As(err, &missing) {
		return nil, 0, fmt.Errorf("read %s/%s: %w", b.name, key, errNotStored)
	}
	if err != nil {
		return nil, 0, fmt.Errorf("read %s/%s: %w", b.name, key, err)
	}
	if object.ContentLength == nil {
		_ = object.Body.Close()
		return nil, 0, fmt.Errorf("read %s/%s: the response names no size", b.name, key)
	}
	return object.Body, *object.ContentLength, nil
}

// read returns all of key, which holds at most limit bytes.
func (b *Bucket) read(ctx context.Context, key string, limit int64) ([]byte, error) {
	body, size, err := b.open(ctx, key)
	if err != nil {
		return nil, err
	}
	defer func() { _ = body.Close() }()
	if size > limit {
		return nil, fmt.Errorf("read %s/%s: %d bytes, more than %d", b.name, key, size, limit)
	}
	content, err := readExactly(body, size)
	if err != nil {
		return nil, fmt.Errorf("read %s/%s: %w", b.name, key, err)
	}
	return content, nil
}

func (b *Bucket) put(ctx context.Context, key string, content []byte) error {
	if _, err := b.client.PutObject(ctx, &s3.PutObjectInput{
		Bucket: &b.name, Key: &key, Body: bytes.NewReader(content),
	}); err != nil {
		return fmt.Errorf("write %s/%s: %w", b.name, key, err)
	}
	return nil
}

// copyTo streams key into target in parts held in memory one at a time: the two buckets may sit behind different
// endpoints, so S3 cannot copy server-side, and one PUT holds at most 5 GiB while templates may reach 20 (D-0103).
func (b *Bucket) copyTo(ctx context.Context, key string, target *Bucket) error {
	body, size, err := b.open(ctx, key)
	if err != nil {
		return err
	}
	defer func() { _ = body.Close() }()
	if size <= partSize {
		content, err := readExactly(body, size)
		if err != nil {
			return fmt.Errorf("read %s/%s: %w", b.name, key, err)
		}
		return target.put(ctx, key, content)
	}
	return target.putInParts(ctx, key, body, size)
}

// readExactly reads all of body and fails unless it held size bytes, so a download cut short is never stored.
func readExactly(body io.Reader, size int64) ([]byte, error) {
	content := make([]byte, size)
	if read, err := io.ReadFull(body, content); err != nil {
		return nil, fmt.Errorf("read %d of %d bytes: %w", read, size, err)
	}
	if _, err := io.ReadFull(body, make([]byte, 1)); !errors.Is(err, io.EOF) {
		return nil, errors.Join(fmt.Errorf("the object does not end after the %d bytes announced", size), err)
	}
	return content, nil
}

func (b *Bucket) putInParts(ctx context.Context, key string, body io.Reader, size int64) error {
	upload, err := b.client.CreateMultipartUpload(ctx, &s3.CreateMultipartUploadInput{Bucket: &b.name, Key: &key})
	if err != nil {
		return fmt.Errorf("start upload of %s/%s: %w", b.name, key, err)
	}
	completed, err := b.uploadParts(ctx, key, upload.UploadId, body, size)
	if err == nil {
		_, err = b.client.CompleteMultipartUpload(ctx, &s3.CompleteMultipartUploadInput{
			Bucket: &b.name, Key: &key, UploadId: upload.UploadId,
			MultipartUpload: &types.CompletedMultipartUpload{Parts: completed},
		})
	}
	if err != nil {
		// Nothing else aborts uploads in the backup target, so an abandoned one would hold its parts for good.
		_, abortErr := b.client.AbortMultipartUpload(ctx, &s3.AbortMultipartUploadInput{
			Bucket: &b.name, Key: &key, UploadId: upload.UploadId,
		})
		return errors.Join(fmt.Errorf("write %s/%s: %w", b.name, key, err), abortErr)
	}
	return nil
}

func (b *Bucket) uploadParts(ctx context.Context, key string, id *string, body io.Reader, size int64) ([]types.CompletedPart, error) {
	var completed []types.CompletedPart
	err := eachPart(body, size, make([]byte, partSize), func(number int32, content []byte) error {
		part, err := b.client.UploadPart(ctx, &s3.UploadPartInput{
			Bucket: &b.name, Key: &key, UploadId: id, PartNumber: aws.Int32(number),
			Body: bytes.NewReader(content),
		})
		if err != nil {
			return fmt.Errorf("upload part %d: %w", number, err)
		}
		completed = append(completed, types.CompletedPart{ETag: part.ETag, PartNumber: aws.Int32(number)})
		return nil
	})
	return completed, err
}

// eachPart hands body to put in parts of len(buffer) and fails unless body held exactly size bytes: a download cut
// short ends like a last part, and would otherwise complete as a shorter copy.
func eachPart(body io.Reader, size int64, buffer []byte, put func(number int32, content []byte) error) error {
	var total int64
	for number := int32(1); ; number++ {
		read, err := io.ReadFull(body, buffer)
		total += int64(read)
		if total > size {
			return fmt.Errorf("read more than the %d bytes announced", size)
		}
		if read > 0 {
			if putErr := put(number, buffer[:read]); putErr != nil {
				return putErr
			}
		}
		switch {
		case errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF):
			if total != size {
				return fmt.Errorf("read %d of %d bytes", total, size)
			}
			return nil
		case err != nil:
			return fmt.Errorf("read part %d: %w", number, err)
		}
	}
}

// putEmpty writes an empty object at each key.
func (b *Bucket) putEmpty(ctx context.Context, keys []string) error {
	for _, key := range keys {
		if err := b.put(ctx, key, nil); err != nil {
			return err
		}
	}
	return nil
}

// delete removes keys, at most a thousand per request as S3 allows.
func (b *Bucket) delete(ctx context.Context, keys []string) error {
	const batch = 1000
	for start := 0; start < len(keys); start += batch {
		end := min(start+batch, len(keys))
		identifiers := make([]types.ObjectIdentifier, 0, end-start)
		for _, key := range keys[start:end] {
			identifiers = append(identifiers, types.ObjectIdentifier{Key: aws.String(key)})
		}
		output, err := b.client.DeleteObjects(ctx, &s3.DeleteObjectsInput{
			Bucket: &b.name,
			Delete: &types.Delete{Objects: identifiers, Quiet: aws.Bool(true)},
		})
		if err != nil {
			return fmt.Errorf("delete from %s: %w", b.name, err)
		}
		if len(output.Errors) > 0 {
			first := output.Errors[0]
			return fmt.Errorf("delete %s/%s: %s", b.name, aws.ToString(first.Key), aws.ToString(first.Message))
		}
	}
	return nil
}
