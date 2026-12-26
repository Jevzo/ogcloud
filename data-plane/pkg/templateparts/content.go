package templateparts

import (
	"bytes"
	"compress/flate"
	"compress/gzip"
	"errors"
	"fmt"
	"io"
	"sync"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

// ErrContent marks a stored part whose content is not what its name says.
var ErrContent = errors.New("a stored part does not hold its content")

// Fast, since most of a world is compressed already.
var writers = sync.Pool{New: func() any {
	writer, _ := gzip.NewWriterLevel(nil, gzip.BestSpeed)
	return writer
}}

// Pack writes content to out as storage holds it: gzipped, and only wrapped in it where compressing saves nothing.
func Pack(content []byte, out *bytes.Buffer) error {
	writer, _ := writers.Get().(*gzip.Writer)
	defer writers.Put(writer)
	if err := packWith(writer, content, out); err != nil {
		return err
	}
	if out.Len() < len(content) {
		return nil
	}
	plain, err := gzip.NewWriterLevel(nil, gzip.NoCompression)
	if err != nil {
		return fmt.Errorf("pack part: %w", err)
	}
	return packWith(plain, content, out)
}

func packWith(writer *gzip.Writer, content []byte, out *bytes.Buffer) error {
	out.Reset()
	writer.Reset(out)
	if _, err := writer.Write(content); err != nil {
		return fmt.Errorf("pack part: %w", err)
	}
	if err := writer.Close(); err != nil {
		return fmt.Errorf("pack part: %w", err)
	}
	return nil
}

// Unpack reads a stored part into buffer, which must hold PartBytes, and checks its content against its name.
func Unpack(stored io.Reader, part Part, buffer []byte) ([]byte, error) {
	unzipped, err := gzip.NewReader(stored)
	if err != nil {
		return nil, broken(part, err)
	}
	defer func() { _ = unzipped.Close() }()
	content := buffer[:min(part.Size, templateobjects.PartBytes)]
	if _, err := io.ReadFull(unzipped, content); err != nil {
		// Only a gzip that arrived whole ends with EOF, so this one was stored too short.
		if _, end := unzipped.Read(make([]byte, 1)); errors.Is(end, io.EOF) {
			return nil, fmt.Errorf("%w: %s: shorter than announced", ErrContent, part.Sum)
		}
		return nil, broken(part, err)
	}
	// One byte more would mean that it is longer than the manifest says; reading it also checks the end of the gzip.
	if more, err := io.CopyN(io.Discard, unzipped, 1); more > 0 || !errors.Is(err, io.EOF) {
		return nil, broken(part, err)
	}
	if SumOf(content) != part.Sum {
		return nil, fmt.Errorf("%w: %s", ErrContent, part.Sum)
	}
	return content, nil
}

// broken tells a part that was stored wrong from a download that broke off.
func broken(part Part, err error) error {
	if err == nil {
		err = errors.New("longer than announced")
	} else if corrupt := flate.CorruptInputError(0); !errors.Is(err, gzip.ErrHeader) && !errors.Is(err, gzip.ErrChecksum) &&
		!errors.As(err, &corrupt) {
		return fmt.Errorf("read part %s: %w", part.Sum, err)
	}
	return fmt.Errorf("%w: %s: %w", ErrContent, part.Sum, err)
}
