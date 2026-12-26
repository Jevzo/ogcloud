package templateparts

import (
	"bufio"
	"bytes"
	"compress/gzip"
	"encoding/binary"
	"errors"
	"fmt"
	"io"

	"google.golang.org/protobuf/encoding/protodelim"
	"google.golang.org/protobuf/proto"

	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

// TemplateManifest's fields as they are written: the number, then whether a varint or something of a length follows.
const (
	filesTag            = 1<<3 | 2
	partsTag            = 2<<3 | 2
	emptyDirectoriesTag = 3<<3 | 2
	backgroundTag       = 4 << 3
)

// maxEntryBytes is the most one entry takes: a path, and little else.
const maxEntryBytes = templateobjects.MaxPathBytes + 64

// entries takes what a manifest holds, one after the other; what is nil is only checked.
type entries struct {
	file      func(File)
	part      func(Part)
	directory func(string)
}

// readEntries goes through a stored manifest without keeping what it holds, since anybody's plugin can upload one, and
// returns whether it is a background save's. It checks everything but whether two names clash.
func readEntries(stored []byte, take entries) (bool, error) {
	packed := bytes.NewReader(stored)
	unpacked, err := gzip.NewReader(packed)
	if err != nil {
		return false, unusable(err)
	}
	unpacked.Multistream(false)
	limited := &io.LimitedReader{R: unpacked, N: templateobjects.MaxUnpackedManifestBytes + 1}
	source := &entryReader{Reader: bufio.NewReader(limited), take: take}
	for {
		tag, err := binary.ReadUvarint(source)
		if errors.Is(err, io.EOF) {
			break
		}
		if err == nil {
			err = source.entry(tag)
		}
		if err != nil {
			return false, unusable(err)
		}
	}
	switch {
	case limited.N <= 0:
		return false, fmt.Errorf("%w: over %d bytes", ErrManifest, templateobjects.MaxUnpackedManifestBytes)
	case packed.Len() > 0:
		return false, fmt.Errorf("%w: %d bytes follow it", ErrManifest, packed.Len())
	case source.fileBytes != source.partBytes:
		return false, fmt.Errorf("%w: its files hold %d bytes and its parts %d", ErrManifest, source.fileBytes, source.partBytes)
	}
	return source.background, nil
}

func unusable(err error) error {
	if errors.Is(err, ErrManifest) {
		return err
	}
	return fmt.Errorf("%w: %w", ErrManifest, err)
}

type entryReader struct {
	*bufio.Reader
	take                 entries
	files, parts         int
	fileBytes, partBytes int64
	background           bool

	file internalv1.TemplateFile
	part internalv1.TemplatePart
}

func (r *entryReader) entry(tag uint64) error {
	switch tag {
	case filesTag:
		if err := r.message(&r.file); err != nil {
			return err
		}
		size := int64(r.file.GetSizeBytes()) //nolint:gosec // G115: a negative result is refused.
		if err := r.path(r.file.GetPath()); err != nil {
			return err
		}
		// Together with what came before, so that no sum runs over.
		if size < 0 || size > maxVersionBytes-r.fileBytes {
			return fmt.Errorf("%w: %q has an impossible size", ErrManifest, r.file.GetPath())
		}
		r.fileBytes += size
		if r.take.file != nil {
			r.take.file(File{Path: r.file.GetPath(), Size: size})
		}
	case partsTag:
		if err := r.message(&r.part); err != nil {
			return err
		}
		sum, err := SumFrom(r.part.GetSha256())
		size := int64(r.part.GetSizeBytes())
		if r.parts++; err != nil || size < 1 || size > templateobjects.PartBytes || r.parts > templateobjects.MaxParts {
			return fmt.Errorf("%w: its part %d has %d bytes", ErrManifest, r.parts, size)
		}
		r.partBytes += size
		if r.take.part != nil {
			r.take.part(Part{Sum: sum, Size: size})
		}
	case emptyDirectoriesTag:
		path, err := r.text()
		if err != nil {
			return err
		}
		if err := r.path(path); err != nil {
			return err
		}
		if r.take.directory != nil {
			r.take.directory(path)
		}
	case backgroundTag:
		value, err := binary.ReadUvarint(r)
		r.background = value != 0
		return err //nolint:wrapcheck // the caller says what it read.
	default:
		return fmt.Errorf("%w: it has a field %d", ErrManifest, tag>>3)
	}
	return nil
}

// maxVersionBytes is what the most parts hold.
const maxVersionBytes = templateobjects.MaxParts * templateobjects.PartBytes

func (r *entryReader) message(into proto.Message) error {
	return protodelim.UnmarshalOptions{MaxSize: maxEntryBytes}.UnmarshalFrom(r, into) //nolint:wrapcheck // the caller says what it read.
}

func (r *entryReader) text() (string, error) {
	length, err := binary.ReadUvarint(r)
	if err != nil {
		return "", err //nolint:wrapcheck // the caller says what it read.
	}
	if length > templateobjects.MaxPathBytes {
		return "", fmt.Errorf("%w: a path of %d bytes", ErrManifest, length)
	}
	content := make([]byte, length)
	_, err = io.ReadFull(r, content)
	return string(content), err //nolint:wrapcheck // as above.
}

func (r *entryReader) path(name string) error {
	if r.files++; r.files > templateobjects.MaxFiles {
		return fmt.Errorf("%w: over %d files", ErrManifest, templateobjects.MaxFiles)
	}
	return checkPath(name)
}
