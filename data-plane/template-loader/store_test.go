package templateloader

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"maps"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials/insecure"
	"google.golang.org/grpc/status"
	"google.golang.org/grpc/test/bufconn"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

const (
	partsPath = "/parts/"
	listsPath = "/lists/"
)

// partStore is object storage behind presigned addresses.
type partStore struct {
	address string

	mu       sync.Mutex
	objects  map[string][]byte
	puts     []string
	gets     []string
	onUpload func()
	// How many uploads it refuses before it takes one; negative refuses all.
	refuse int
}

func startStore(t *testing.T) *partStore {
	t.Helper()
	store := &partStore{objects: map[string][]byte{}}
	server := httptest.NewServer(store)
	t.Cleanup(server.Close)
	store.address = server.URL
	return store
}

func (p *partStore) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(r.Body)
	p.mu.Lock()
	defer p.mu.Unlock()
	if r.Method == http.MethodGet {
		content, found := p.objects[r.URL.Path]
		if !found {
			http.NotFound(w, r)
			return
		}
		p.gets = append(p.gets, r.URL.Path)
		_, _ = w.Write(content)
		return
	}
	if p.refuse != 0 {
		p.refuse--
		http.Error(w, "full", http.StatusInsufficientStorage)
		return
	}
	if _, stored := p.objects[r.URL.Path]; stored && r.Header.Get("If-None-Match") == "*" {
		http.Error(w, "stored", http.StatusPreconditionFailed)
		return
	}
	if p.onUpload != nil {
		p.onUpload()
	}
	p.puts = append(p.puts, r.URL.Path)
	p.objects[r.URL.Path] = body
}

func (p *partStore) partNames() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	var names []string
	for _, name := range slices.Sorted(maps.Keys(p.objects)) {
		if rest, found := strings.CutPrefix(name, partsPath); found {
			names = append(names, rest)
		}
	}
	return names
}

// object, put and remove take the lock, since a download that was given up may still be answered.
func (p *partStore) object(name string) []byte {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.objects[name]
}

func (p *partStore) put(name string, content []byte) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.objects[name] = content
}

func (p *partStore) remove(name string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delete(p.objects, name)
}

// uploaded returns the parts, or lists, uploaded since it was last asked.
func (p *partStore) uploaded(prefix string) []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return take(&p.puts, prefix)
}

func (p *partStore) downloaded(prefix string) []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return take(&p.gets, prefix)
}

func take(paths *[]string, prefix string) []string {
	var taken, rest []string
	for _, name := range *paths {
		if strings.HasPrefix(name, prefix) {
			taken = append(taken, name)
		} else {
			rest = append(rest, name)
		}
	}
	*paths = rest
	return taken
}

func (p *partStore) version(t *testing.T, id string) templateparts.Version {
	t.Helper()
	p.mu.Lock()
	defer p.mu.Unlock()
	version, err := templateparts.Read(p.objects[listsPath+id])
	if err != nil {
		t.Fatalf("save %s: %v", id, err)
	}
	return version
}

// contents puts a saved version's files together.
func (p *partStore) contents(t *testing.T, id string) map[string]string {
	t.Helper()
	version := p.version(t, id)
	p.mu.Lock()
	defer p.mu.Unlock()
	files := map[string]string{}
	for _, file := range version.Files {
		files[file.Path] = ""
	}
	for i, segments := range version.Segments() {
		part := version.Parts[i]
		content, err := templateparts.Unpack(bytes.NewReader(p.objects[partsPath+part.Sum.String()]), part, make([]byte, part.Size))
		if err != nil {
			t.Fatalf("part %d of %s: %v", i, id, err)
		}
		for _, segment := range segments {
			files[version.Files[segment.File].Path] += string(content[:segment.Size])
			content = content[segment.Size:]
		}
	}
	return files
}

// fakeGateway asks the agent for one push per session, hands out the store's addresses and records what came back.
type fakeGateway struct {
	nodev1.UnimplementedGatewayServiceServer
	nodev1.UnimplementedTemplateAgentServiceServer
	store    *partStore
	promoted bool
	// What the gateway asks of the agent; a push unless set.
	delivery *nodev1.Delivery
	// How many sessions it ends right after the welcome, as one that restarts does.
	dropped int
	// How many uploads and registrations it is away for, and how many registrations it answers into the void.
	createsAway, registersAway, answersLost int
	refusal                                 error
	// How many pages of stored parts it was asked for, and how many it refuses.
	pagesAsked, pagesRefused int
	// How many calls for the addresses of parts it is away for.
	addressesAway int
	// A part that goes missing while it is being registered, as one the cleanup had taken.
	vanishing string
	// What pods get to load.
	assets *nodev1.GetPodAssetsResponse

	mu            sync.Mutex
	hello         *nodev1.Hello
	saves         int
	registrations []*nodev1.CompleteTemplateSaveRequest
	results       chan *nodev1.DeliveryResult
}

// passes counts one failure down and reports whether none is left.
func (g *fakeGateway) passes(failures *int) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	if *failures == 0 {
		return true
	}
	*failures--
	return false
}

func (g *fakeGateway) Session(stream nodev1.GatewayService_SessionServer) error {
	first, err := stream.Recv()
	if err != nil {
		return err
	}
	g.mu.Lock()
	g.hello = first.GetHello()
	g.mu.Unlock()
	if err := stream.Send(&nodev1.SessionResponse{Message: &nodev1.SessionResponse_Welcome{Welcome: &nodev1.Welcome{}}}); err != nil {
		return err
	}
	if !g.passes(&g.dropped) {
		return status.Error(codes.Unavailable, "restarting")
	}
	delivery := g.delivery
	if delivery == nil {
		delivery = &nodev1.Delivery{DeliveryId: "d-1", Action: &nodev1.Delivery_PushTemplate{}}
	}
	if err := stream.Send(&nodev1.SessionResponse{Message: &nodev1.SessionResponse_Delivery{Delivery: delivery}}); err != nil {
		return err
	}
	answer, err := stream.Recv()
	if err != nil {
		return err
	}
	g.results <- answer.GetDeliveryResult()
	<-stream.Context().Done()
	return nil
}

// ListTemplateParts answers with pages of two.
func (g *fakeGateway) ListTemplateParts(_ context.Context, in *nodev1.ListTemplatePartsRequest) (*nodev1.ListTemplatePartsResponse, error) {
	g.mu.Lock()
	g.pagesAsked++
	g.mu.Unlock()
	// The first page works, so that a listing that starts over shows.
	if in.GetAfter() != "" && !g.passes(&g.pagesRefused) {
		return nil, status.Error(codes.ResourceExhausted, "too many calls")
	}
	page := &nodev1.ListTemplatePartsResponse{}
	for _, name := range g.store.partNames() {
		if name <= in.GetAfter() {
			continue
		}
		if len(page.GetSha256()) == 2 {
			page.Next = fmt.Sprintf("%x", page.GetSha256()[1])
			break
		}
		part, err := templateparts.ParseSum(name)
		if err != nil {
			return nil, err
		}
		page.Sha256 = append(page.Sha256, part[:])
	}
	return page, nil
}

func (g *fakeGateway) CreateTemplatePartUpload(_ context.Context, in *nodev1.CreateTemplatePartUploadRequest) (*nodev1.CreateTemplatePartUploadResponse, error) {
	if !g.passes(&g.createsAway) {
		return nil, status.Error(codes.Unavailable, "restarting")
	}
	name := fmt.Sprintf("%x", in.GetSha256())
	if slices.Contains(g.store.partNames(), name) {
		return &nodev1.CreateTemplatePartUploadResponse{}, nil
	}
	return &nodev1.CreateTemplatePartUploadResponse{Url: g.store.address + partsPath + name}, nil
}

func (g *fakeGateway) CreateTemplateSave(context.Context, *nodev1.CreateTemplateSaveRequest) (*nodev1.CreateTemplateSaveResponse, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.saves++
	id := fmt.Sprintf("s-%d", g.saves)
	return &nodev1.CreateTemplateSaveResponse{SaveId: id, Url: g.store.address + listsPath + id}, nil
}

// CompleteTemplateSave checks the parts, as the controller does.
func (g *fakeGateway) CompleteTemplateSave(_ context.Context, in *nodev1.CompleteTemplateSaveRequest) (*nodev1.CompleteTemplateSaveResponse, error) {
	if g.refusal != nil {
		return nil, g.refusal
	}
	if !g.passes(&g.registersAway) {
		return nil, status.Error(codes.Unavailable, "restarting")
	}
	if g.vanishing != "" {
		g.store.remove(partsPath + g.vanishing)
		g.vanishing = ""
	}
	version, err := templateparts.Read(g.store.object(listsPath + in.GetSaveId()))
	if err != nil {
		return nil, status.Error(codes.InvalidArgument, err.Error())
	}
	stored := g.store.partNames()
	for _, part := range version.Parts {
		if !slices.Contains(stored, part.Sum.String()) {
			return nil, status.Error(codes.Aborted, "parts are missing")
		}
	}
	g.mu.Lock()
	g.registrations = append(g.registrations, in)
	g.mu.Unlock()
	if !g.passes(&g.answersLost) {
		return nil, status.Error(codes.Unavailable, "connection lost")
	}
	return &nodev1.CompleteTemplateSaveResponse{TemplateVersionId: in.GetSaveId(), Promoted: g.promoted}, nil
}

func (g *fakeGateway) GetPodAssets(context.Context, *nodev1.GetPodAssetsRequest) (*nodev1.GetPodAssetsResponse, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	return g.assets, nil
}

func (g *fakeGateway) GetTemplatePartDownloads(_ context.Context, in *nodev1.GetTemplatePartDownloadsRequest) (*nodev1.GetTemplatePartDownloadsResponse, error) {
	if !g.passes(&g.addressesAway) {
		return nil, status.Error(codes.Unavailable, "restarting")
	}
	response := &nodev1.GetTemplatePartDownloadsResponse{}
	for _, part := range in.GetSha256() {
		response.Urls = append(response.Urls, fmt.Sprintf("%s%s%x", g.store.address, partsPath, part))
	}
	return response, nil
}

// activate makes a save the group's template, as the controller does when it promotes one.
func (g *fakeGateway) activate(id string) {
	list := templateparts.SumOf(g.store.object(listsPath + id))
	g.mu.Lock()
	defer g.mu.Unlock()
	g.assets = &nodev1.GetPodAssetsResponse{
		Template: &nodev1.Download{Url: g.store.address + listsPath + id, Sha256: list.String()}, TemplateInParts: true,
	}
}

// lastSave is the newest registered one's id.
func (g *fakeGateway) lastSave(t *testing.T) string {
	t.Helper()
	g.mu.Lock()
	defer g.mu.Unlock()
	if len(g.registrations) == 0 {
		t.Fatal("nothing was registered")
	}
	return g.registrations[len(g.registrations)-1].GetSaveId()
}

func startGateway(t *testing.T, promoted bool) (*fakeGateway, *grpc.ClientConn) {
	t.Helper()
	gateway := &fakeGateway{store: startStore(t), promoted: promoted, results: make(chan *nodev1.DeliveryResult, 1)}
	server := grpc.NewServer()
	nodev1.RegisterGatewayServiceServer(server, gateway)
	nodev1.RegisterTemplateAgentServiceServer(server, gateway)
	listener := bufconn.Listen(1 << 20)
	go func() { _ = server.Serve(listener) }()
	t.Cleanup(server.Stop)
	conn, err := grpc.NewClient("passthrough:///bufnet",
		grpc.WithContextDialer(func(ctx context.Context, _ string) (net.Conn, error) { return listener.DialContext(ctx) }),
		grpc.WithTransportCredentials(insecure.NewCredentials()))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	return gateway, conn
}

// startAgent returns an agent beside a server's files, and their directory.
func startAgent(t *testing.T, promoted, pushOnShutdown bool) (*Agent, *fakeGateway, string) {
	t.Helper()
	gateway, conn := startGateway(t, promoted)
	root, dir := dataRoot(t)
	for name, content := range map[string]string{
		"server.properties": "motd=hi", "world/level.dat": "level", "world/session.lock": "lock",
		"plugins/Essentials.jar": "group", "plugins/ogcloud.jar": "bundle", "logs/latest.log": "log",
		"cache/mojang.jar": "cache", ".fabric/processedMods/fabric-api.jar": "fabric cache",
		".ogcloud/bundle.txt": "plugins/ogcloud.jar\n",
	} {
		write(t, root, name, content)
	}
	// A plugin may plant links; saves carry files, never what links point at.
	outside := t.TempDir()
	if err := os.WriteFile(filepath.Join(outside, "secret"), []byte("secret"), 0o600); err != nil {
		t.Fatal(err)
	}
	for name, target := range map[string]string{"secret.txt": filepath.Join(outside, "secret"), "world/outside": outside} {
		if err := os.Symlink(target, filepath.Join(dir, name)); err != nil {
			t.Fatal(err)
		}
	}
	agent := &Agent{
		Gateway: nodev1.NewGatewayServiceClient(conn), Saves: nodev1.NewTemplateAgentServiceClient(conn), HTTP: http.DefaultClient,
		Data: root, PushOnShutdown: pushOnShutdown, ShutdownTimeout: patience, Version: "2.0.0", Logger: quiet(), Pause: noPause,
		// Later than any change a test makes, so that those count as settled.
		Now: func() time.Time { return time.Now().Add(time.Minute) },
	}
	return agent, gateway, dir
}

// write puts a file in place that was last written to long ago, so that its time counts.
func write(t *testing.T, root *os.Root, name, content string) {
	t.Helper()
	if err := writeFile(root, name, strings.NewReader(content)); err != nil {
		t.Fatal(err)
	}
	age(t, root, name, time.Now().Add(-time.Hour))
}

func age(t *testing.T, root *os.Root, name string, modified time.Time) {
	t.Helper()
	if err := root.Chtimes(name, modified, modified); err != nil {
		t.Fatal(err)
	}
}
