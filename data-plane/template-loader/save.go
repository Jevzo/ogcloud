package templateloader

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net/http"
	"os"
	"slices"
	"sync"
	"sync/atomic"
	"time"

	"google.golang.org/grpc"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/parallel"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

const (
	// transfers is how many parts are read, checked and sent or fetched at once; each holds two of them in memory at most.
	transfers = 8
	// partTries is how often one part is tried before the whole save or load starts over, which finds the others done.
	partTries = 3
	// callTries is how often a call that thousands of others may follow is made: it waits for a minute in all.
	callTries = 7
	// partTimeout ends a transfer that hangs.
	partTimeout = 5 * time.Minute
	// passes is how often a save looks for files that changed while it read them, with a pause in between.
	passes    = 5
	passPause = time.Second
	// namedPaths is how many files a log line names.
	namedPaths = 20
)

// Saves are the gateway's calls for saving in parts (D-0323).
type Saves interface {
	ListTemplateParts(ctx context.Context, in *nodev1.ListTemplatePartsRequest, opts ...grpc.CallOption) (*nodev1.ListTemplatePartsResponse, error)
	CreateTemplatePartUpload(ctx context.Context, in *nodev1.CreateTemplatePartUploadRequest, opts ...grpc.CallOption) (*nodev1.CreateTemplatePartUploadResponse, error)
	CreateTemplateSave(ctx context.Context, in *nodev1.CreateTemplateSaveRequest, opts ...grpc.CallOption) (*nodev1.CreateTemplateSaveResponse, error)
	CompleteTemplateSave(ctx context.Context, in *nodev1.CompleteTemplateSaveRequest, opts ...grpc.CallOption) (*nodev1.CompleteTemplateSaveResponse, error)
}

// save is one save, however many attempts it takes. What an attempt got done stays done: parts it sent are stored, and
// what it read is in the index.
type save struct {
	*Agent
	// The server runs beside it.
	running bool
	// A save nobody asked for, of which only the newest is kept.
	background bool
	index      *partIndex
	// Whether the log names already what no save can carry.
	namedLeft bool

	// The list as last uploaded. Registering it again after a lost answer finds the version the first time made.
	list   string
	saveID string
}

// attempt saves the server's files once and returns the new version's id, or "" when a background save finds the
// version from before.
func (s *save) attempt(ctx context.Context) (string, error) {
	began := time.Now()
	stored, err := s.storedParts(ctx)
	if err != nil {
		return "", err
	}
	version, sent, err := s.saveFiles(ctx, stored)
	if err != nil {
		return "", err
	}
	content, err := version.Marshal()
	if err != nil {
		return "", fmt.Errorf("%w: %w", ErrPermanent, err)
	}
	list := templateparts.SumOf(content).String()
	if current, err := s.Data.ReadFile(templateMarker); s.background && err == nil && string(bytes.TrimSpace(current)) == list {
		return "", nil
	}
	if s.list != list {
		created, err := s.Saves.CreateTemplateSave(ctx, &nodev1.CreateTemplateSaveRequest{SizeBytes: uint32(len(content))}) //nolint:gosec // G115: at most MaxManifestBytes.
		if err != nil {
			return "", fmt.Errorf("create save: %w", err)
		}
		if err := s.put(ctx, created.GetUrl(), content); err != nil {
			return "", err
		}
		s.list, s.saveID = list, created.GetSaveId()
	}
	completed, err := s.Saves.CompleteTemplateSave(ctx, &nodev1.CompleteTemplateSaveRequest{
		SaveId: s.saveID, Sha256: list, SizeBytes: uint32(len(content)), //nolint:gosec // G115: as above.
	})
	if err != nil {
		return "", fmt.Errorf("complete save: %w", err)
	}
	// The volume now holds the active template, so the next start keeps it (D-0119). Without the marker a saved volume is
	// compared with that same template again, which costs time but loses nothing.
	if completed.GetPromoted() {
		if err := writeState(s.Data, templateMarker, list); err != nil {
			s.Logger.Error("saved, but the volume is not marked as holding the template", "error", err)
		}
	}
	s.Logger.Info("template saved", "version", completed.GetTemplateVersionId(), "promoted", completed.GetPromoted(),
		"background", s.background, "files", len(version.Files), "bytes", version.Size(), "parts", len(version.Parts),
		"sentParts", sent.parts.Load(), "sentBytes", sent.bytes.Load(), "took", time.Since(began).Round(time.Millisecond))
	return completed.GetTemplateVersionId(), nil
}

// partSet holds the names of stored parts.
type partSet struct {
	mu    sync.Mutex
	names map[templateparts.Sum]struct{}
}

func (p *partSet) has(part templateparts.Sum) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	_, found := p.names[part]
	return found
}

func (p *partSet) add(part templateparts.Sum) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.names[part] = struct{}{}
}

func (s *save) storedParts(ctx context.Context) (*partSet, error) {
	stored := &partSet{names: map[templateparts.Sum]struct{}{}}
	for after := ""; ; {
		var page *nodev1.ListTemplatePartsResponse
		// Page by page, since a large world has hundreds and one that is refused must not start it all over.
		err := retry(ctx, s.Logger, s.Pause, callTries, func(ctx context.Context) error {
			var err error
			page, err = s.Saves.ListTemplateParts(ctx, &nodev1.ListTemplatePartsRequest{After: after})
			return err //nolint:wrapcheck // named below.
		})
		if err != nil {
			return nil, fmt.Errorf("list stored parts: %w", err)
		}
		for _, raw := range page.GetSha256() {
			part, err := templateparts.SumFrom(raw)
			if err != nil {
				return nil, fmt.Errorf("list stored parts: %w", err)
			}
			stored.names[part] = struct{}{}
		}
		if after = page.GetNext(); after == "" {
			return stored, nil
		}
	}
}

// sent counts what one attempt uploaded.
type sent struct{ parts, bytes atomic.Int64 }

// piece is a part as it was read: how much of each of its segments was still there.
type piece struct {
	part templateparts.Part
	held []int64
}

// saveFiles uploads what storage lacks of the server's files and returns the version they make. Files that change while
// they are read are read again, since half a write is a damaged file.
func (s *save) saveFiles(ctx context.Context, stored *partSet) (templateparts.Version, *sent, error) {
	counted := &sent{}
	if s.running && s.HoldServer {
		// Most is sent while the server still saves as it likes, so that it is held only for what changed since.
		if _, _, err := s.pass(ctx, stored, counted); err != nil {
			return templateparts.Version{}, nil, err
		}
		// Who asks for a push wants what they just built; a regular save must not make the players' server stutter.
		defer s.hold(ctx, !s.background)()
	}
	for try := 1; ; try++ {
		version, changed, err := s.pass(ctx, stored, counted)
		if err != nil {
			return templateparts.Version{}, nil, err
		}
		if len(changed.files) == 0 {
			return version, counted, nil
		}
		if try < passes {
			if err := s.Pause(ctx, passPause); err != nil {
				return templateparts.Version{}, nil, err
			}
			continue
		}
		// It would take the place of the last good one, while an asked-for push leaves the older versions there.
		if s.background && len(changed.worldFiles) > 0 {
			return templateparts.Version{}, nil, fmt.Errorf("the server kept writing its world: %q", firstOf(changed.worldFiles))
		}
		s.Logger.Warn("files changed while they were read; this save may have them incomplete", "paths", firstOf(changed.files))
		return version, counted, nil
	}
}

// changes are the files that were written to while a pass read them, and which of them belong to a world.
type changes struct{ files, worldFiles []string }

// pass reads whatever changed since the last one and uploads the parts storage lacks.
func (s *save) pass(ctx context.Context, stored *partSet, counted *sent) (templateparts.Version, changes, error) {
	skip, err := newExcluder(s.Data)
	if err != nil {
		return templateparts.Version{}, changes{}, err
	}
	found, err := scan(s.Data, skip)
	if err != nil {
		return templateparts.Version{}, changes{}, err
	}
	if len(found.left) > 0 && !s.namedLeft {
		s.namedLeft = true
		s.Logger.Info("links, special files, names that are not text and what nobody may read are not saved", "paths", firstOf(found.left))
	}
	version, files, err := s.sendParts(ctx, found, stored, counted)
	return version, changes{files, found.inWorlds(files)}, err
}

// sendParts reads the files that were found and uploads the parts storage lacks. It names the files that changed
// meanwhile, which the version may have incomplete.
func (s *save) sendParts(ctx context.Context, found scanned, stored *partSet, counted *sent) (templateparts.Version, []string, error) {
	files, sizes := templateparts.Cut(found.files)
	segments := templateparts.Segments(files, sizes)
	compositions := make([]composition, len(sizes))
	for i := range sizes {
		compositions[i] = compose(files, segments[i])
	}
	pieces := make([]piece, len(sizes))
	changed := &pathList{}
	err := parallel.Each(ctx, transfers, len(sizes), func(ctx context.Context, i int) error {
		known, ok := s.index.find(compositions[i])
		if ok && stored.has(known) {
			pieces[i] = whole(known, segments[i])
			return nil
		}
		read, err := s.sendPart(ctx, reading{files, segments[i], compositions[i]}, stored, counted, changed)
		pieces[i] = read
		return err
	})
	if stale := s.index.write(s.Data, compositions); stale != nil {
		s.Logger.Warn("the next save reads everything again", "error", stale)
	}
	if err != nil {
		return templateparts.Version{}, nil, err //nolint:wrapcheck // names its part already.
	}
	return assemble(files, segments, pieces, found.empty, s.background), changed.paths, nil
}

func whole(part templateparts.Sum, segments []templateparts.Segment) piece {
	read := piece{part: templateparts.Part{Sum: part}, held: make([]int64, len(segments))}
	for i, segment := range segments {
		read.held[i] = segment.Size
		read.part.Size += segment.Size
	}
	return read
}

// assemble makes a version of what was read. A file that lost its end meanwhile is that much shorter in it, and one
// that is gone is not in it, so its files and parts always fit together.
func assemble(files []templateparts.File, segments [][]templateparts.Segment, pieces []piece, empty []string, background bool,
) templateparts.Version {
	held := make([]int64, len(files))
	version := templateparts.Version{EmptyDirectories: empty, Background: background}
	for i, read := range pieces {
		for j, segment := range segments[i] {
			held[segment.File] += read.held[j]
		}
		if read.part.Size > 0 {
			version.Parts = append(version.Parts, read.part)
		}
	}
	for i, file := range files {
		if file.Size > 0 && held[i] == 0 {
			continue
		}
		version.Files = append(version.Files, templateparts.File{Path: file.Path, Size: held[i]})
	}
	return version
}

// reading is what a part is read from.
type reading struct {
	files    []templateparts.File
	segments []templateparts.Segment
	made     composition
}

var (
	partBuffers = sync.Pool{New: func() any {
		buffer := make([]byte, templateobjects.PartBytes)
		return &buffer
	}}
	packBuffers = sync.Pool{New: func() any { return new(bytes.Buffer) }}
)

// sendPart reads one part and uploads it unless it is stored.
func (s *save) sendPart(ctx context.Context, from reading, stored *partSet, counted *sent, changed *pathList) (piece, error) {
	buffer, _ := partBuffers.Get().(*[]byte)
	defer partBuffers.Put(buffer)
	began := s.Now()
	content, held, err := readSegments(s.Data, from.files, from.segments, *buffer)
	if err != nil {
		return piece{}, err
	}
	same, err := unchanged(s.Data, from.files, from.segments, began)
	if err != nil {
		return piece{}, err
	}
	read := piece{part: templateparts.Part{Sum: templateparts.SumOf(content), Size: int64(len(content))}, held: held}
	if same {
		s.index.add(from.made, read.part.Sum)
	} else {
		changed.addChanged(s.Agent, from)
	}
	if len(content) == 0 || stored.has(read.part.Sum) {
		return read, nil
	}
	packed, _ := packBuffers.Get().(*bytes.Buffer)
	defer packBuffers.Put(packed)
	if err := templateparts.Pack(content, packed); err != nil {
		return piece{}, fmt.Errorf("%w: %w", ErrPermanent, err)
	}
	err = retry(ctx, s.Logger, s.Pause, partTries, func(ctx context.Context) error { return s.upload(ctx, read.part.Sum, packed.Bytes(), counted) })
	if err != nil {
		return piece{}, err
	}
	stored.add(read.part.Sum)
	return read, nil
}

func (s *save) upload(ctx context.Context, part templateparts.Sum, packed []byte, counted *sent) error {
	created, err := s.Saves.CreateTemplatePartUpload(ctx, &nodev1.CreateTemplatePartUploadRequest{
		Sha256: part[:], SizeBytes: uint32(len(packed)), //nolint:gosec // G115: a little over PartBytes at most.
	})
	if err != nil {
		return fmt.Errorf("upload part: %w", err)
	}
	if created.GetUrl() == "" {
		return nil
	}
	if err := s.put(ctx, created.GetUrl(), packed); err != nil {
		return err
	}
	counted.parts.Add(1)
	counted.bytes.Add(int64(len(packed)))
	return nil
}

// readSegments fills buffer with what is there of each segment.
func readSegments(root *os.Root, files []templateparts.File, segments []templateparts.Segment, buffer []byte) ([]byte, []int64, error) {
	content, held := buffer[:0], make([]int64, len(segments))
	for i, segment := range segments {
		name := files[segment.File].Path
		file, err := root.Open(name)
		if errors.Is(err, fs.ErrNotExist) {
			continue
		}
		if err != nil {
			return nil, nil, fmt.Errorf("read %s: %w", name, err)
		}
		space := buffer[len(content) : int64(len(content))+segment.Size]
		read, err := io.ReadFull(io.NewSectionReader(file, segment.Offset, segment.Size), space)
		_ = file.Close()
		if err != nil && !errors.Is(err, io.EOF) && !errors.Is(err, io.ErrUnexpectedEOF) {
			return nil, nil, fmt.Errorf("read %s: %w", name, err)
		}
		held[i] = int64(read)
		content = buffer[:len(content)+read]
	}
	return content, held, nil
}

func (s *save) put(ctx context.Context, url string, content []byte) error {
	ctx, cancel := context.WithTimeout(ctx, partTimeout)
	defer cancel()
	request, err := http.NewRequestWithContext(ctx, http.MethodPut, url, bytes.NewReader(content))
	if err != nil {
		return fmt.Errorf("upload request: %w", withoutURL(err))
	}
	// The addresses are signed with it: nothing replaces what is stored.
	request.Header.Set("If-None-Match", "*")
	response, err := s.HTTP.Do(request)
	if err != nil {
		return fmt.Errorf("upload: %w", withoutURL(err))
	}
	defer func() { _ = response.Body.Close() }()
	// Stored already, by a try whose answer was lost or by another server of the group.
	if response.StatusCode != http.StatusOK && response.StatusCode != http.StatusPreconditionFailed {
		return fmt.Errorf("upload: status %d", response.StatusCode)
	}
	return nil
}

// pathList collects the files that changed while they were read.
type pathList struct {
	mu    sync.Mutex
	paths []string
}

// addChanged notes which files of a part are not as they were listed. One that only changed shortly before is whole.
func (l *pathList) addChanged(agent *Agent, from reading) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, segment := range from.segments {
		file := from.files[segment.File]
		info, err := agent.Data.Lstat(file.Path)
		if err == nil && info.Size() == file.Size && stampOf(info) == file.Stamp || slices.Contains(l.paths, file.Path) {
			continue
		}
		l.paths = append(l.paths, file.Path)
	}
}

// firstOf keeps a log line to a length somebody reads.
func firstOf(paths []string) []string {
	slices.Sort(paths)
	return paths[:min(len(paths), namedPaths)]
}
