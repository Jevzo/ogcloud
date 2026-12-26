package templateloader

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"io/fs"
	"os"
	"path"
	"slices"
	"sync"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

var indexFile = path.Join(stateDir, "parts.index")

// settled is how old a change must be before a file's time tells it from the next one: file systems count in steps.
const settled = 2 * time.Second

// indexMark starts the index file; another format gets another one, and the index of the old is then not used.
const indexMark = "ogcloud parts 1\n"

// composition names pieces of files as they were at one moment: any write to one of them gives it another time.
type composition [sha256.Size]byte

// partIndex remembers what part pieces of files made, so that files nobody wrote to are not read again.
type partIndex struct {
	mu    sync.Mutex
	parts map[composition]templateparts.Sum
}

func newPartIndex() *partIndex { return &partIndex{parts: map[composition]templateparts.Sum{}} }

// readIndex returns the volume's index. It only saves work, so one that cannot be read counts as empty.
func readIndex(root *os.Root) *partIndex {
	index := newPartIndex()
	content, err := root.ReadFile(indexFile)
	if err != nil {
		return index
	}
	content, marked := bytes.CutPrefix(content, []byte(indexMark))
	const entry = 2 * sha256.Size
	if !marked || len(content)%entry != sha256.Size {
		return index
	}
	entries, check := content[:len(content)-sha256.Size], content[len(content)-sha256.Size:]
	if sha256.Sum256(entries) != [sha256.Size]byte(check) {
		return index
	}
	for pair := range slices.Chunk(entries, entry) {
		index.parts[composition(pair[:sha256.Size])] = templateparts.Sum(pair[sha256.Size:])
	}
	return index
}

// write stores the entries of those compositions alone: whatever else it knows is about files as they are no more.
func (x *partIndex) write(root *os.Root, compositions []composition) error {
	x.mu.Lock()
	defer x.mu.Unlock()
	var entries bytes.Buffer
	for _, made := range compositions {
		if part, known := x.parts[made]; known {
			entries.Write(made[:])
			entries.Write(part[:])
		}
	}
	check := sha256.Sum256(entries.Bytes())
	return replaceFile(root, indexFile, bytes.NewReader(slices.Concat([]byte(indexMark), entries.Bytes(), check[:])))
}

func (x *partIndex) find(made composition) (templateparts.Sum, bool) {
	x.mu.Lock()
	defer x.mu.Unlock()
	part, known := x.parts[made]
	return part, known
}

func (x *partIndex) add(made composition, part templateparts.Sum) {
	x.mu.Lock()
	defer x.mu.Unlock()
	x.parts[made] = part
}

// compose names the pieces of files; modified holds the time of each file they are of.
func compose(files []templateparts.File, modified map[string]time.Time, segments []templateparts.Segment) composition {
	var text []byte
	for _, segment := range segments {
		file := files[segment.File]
		text = binary.AppendUvarint(text, uint64(len(file.Path)))
		text = append(text, file.Path...)
		for _, number := range []int64{file.Size, modified[file.Path].UnixNano(), segment.Offset, segment.Size} {
			text = binary.AppendVarint(text, number)
		}
	}
	return sha256.Sum256(text)
}

// unchanged reports whether the files of those pieces are still as they were listed, and were for long enough before
// reading them began that any later write shows.
func unchanged(root *os.Root, files []templateparts.File, modified map[string]time.Time, segments []templateparts.Segment, began time.Time,
) (bool, error) {
	for _, segment := range segments {
		file := files[segment.File]
		info, err := root.Lstat(file.Path)
		if errors.Is(err, fs.ErrNotExist) {
			return false, nil
		}
		if err != nil {
			return false, err //nolint:wrapcheck // names the file already.
		}
		if info.Size() != file.Size || !info.ModTime().Equal(modified[file.Path]) || began.Sub(info.ModTime()) < settled {
			return false, nil
		}
	}
	return true, nil
}
