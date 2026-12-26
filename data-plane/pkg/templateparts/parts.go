// Package templateparts cuts a server's files into parts, which storage holds once each (D-0323). A version's files, one
// after the other, are one long content, and its parts are the pieces of that, so a version is no more than two lists.
package templateparts

import (
	"cmp"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"hash/fnv"
	"slices"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

const (
	// Files below this share parts, since storage counts objects, and servers have thousands of small files.
	smallFile = 1 << 20
	// A shared part ends where the next file would take it past this, or after a file whose path says so: about every
	// sixteenth. So a file that comes, grows or goes changes its own part and hardly ever the ones after it.
	sharedPart = 1 << 20
	sharing    = 16
)

// Sum is the SHA-256 of a part's content, its name in storage.
type Sum [sha256.Size]byte

// SumOf names content.
func SumOf(content []byte) Sum { return sha256.Sum256(content) }

func (s Sum) String() string { return hex.EncodeToString(s[:]) }

var errNoSum = errors.New("not a SHA-256")

// SumFrom reads a sum from a message.
func SumFrom(raw []byte) (Sum, error) {
	if len(raw) != sha256.Size {
		return Sum{}, fmt.Errorf("%w: %d bytes", errNoSum, len(raw))
	}
	return Sum(raw), nil
}

// ParseSum reads a sum from an object's name.
func ParseSum(text string) (Sum, error) {
	raw, err := hex.DecodeString(text)
	if err != nil {
		return Sum{}, fmt.Errorf("%w: %w", errNoSum, err)
	}
	return SumFrom(raw)
}

// GroupPrefix is where a group's parts are stored.
func GroupPrefix(groupID string) string { return templateobjects.PartsPrefix + groupID + "/" }

// ManifestKey is where a group's version is stored.
func ManifestKey(groupID, id string) string {
	return templateobjects.Prefix + groupID + "/" + id + templateobjects.ManifestSuffix
}

// Key is where a group's part is stored.
func Key(groupID string, sum Sum) string { return GroupPrefix(groupID) + sum.String() }

// File is one file of a server.
type File struct {
	// Relative to the server directory.
	Path string
	Size int64
	// Tells this state of the file from any other; no list holds it.
	Stamp Stamp
}

// Stamp is when a file was last written to and when it last changed in any way, in nanoseconds since 1970. A program can
// set the first one, as those do that unpack or copy files.
type Stamp struct{ Written, Changed int64 }

// Segment is the piece of a file that a part holds.
type Segment struct {
	// The file's place in the list.
	File         int
	Offset, Size int64
}

// Cut puts files into the order their parts need, small ones first, and returns how much content each part holds. The
// same files are always cut the same way.
func Cut(files []File) ([]File, []int64) {
	ordered := slices.SortedFunc(slices.Values(files), func(a, b File) int {
		if small := isSmall(a); small != isSmall(b) {
			if small {
				return -1
			}
			return 1
		}
		return cmp.Compare(a.Path, b.Path)
	})
	var parts []int64
	shared := int64(0)
	end := func() {
		if shared > 0 {
			parts = append(parts, shared)
			shared = 0
		}
	}
	for _, file := range ordered {
		if isSmall(file) {
			if shared+file.Size > sharedPart {
				end()
			}
			shared += file.Size
			if endsShared(file.Path) {
				end()
			}
			continue
		}
		end()
		for left := file.Size; left > 0; left -= templateobjects.PartBytes {
			parts = append(parts, min(left, templateobjects.PartBytes))
		}
	}
	end()
	return ordered, parts
}

func isSmall(file File) bool { return file.Size < smallFile }

func endsShared(path string) bool {
	hash := fnv.New32a()
	_, _ = hash.Write([]byte(path))
	return hash.Sum32()%sharing == 0
}

// Segments returns which pieces of files each part holds. The parts must hold as much as the files do.
func Segments(files []File, parts []int64) [][]Segment {
	held := make([][]Segment, len(parts))
	file, offset := 0, int64(0)
	for part, left := range parts {
		for left > 0 {
			size := min(left, files[file].Size-offset)
			if size > 0 {
				held[part] = append(held[part], Segment{File: file, Offset: offset, Size: size})
			}
			left -= size
			offset += size
			if offset == files[file].Size {
				file, offset = file+1, 0
			}
		}
	}
	return held
}
