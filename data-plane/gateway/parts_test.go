package gateway

import (
	"bytes"
	"context"
	"errors"
	"net/http"
	"slices"
	"strings"
	"testing"
	"time"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	"github.com/jevzo/ogcloud/data-plane/internal/tests3"
	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/objects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

func TestPodsSeeAndFillOnlyTheirOwnGroupsParts(t *testing.T) {
	h := start(t, patience)
	ctx := as(t, lobbyToken)
	stored, missing := templateparts.SumOf([]byte("stored")), templateparts.SumOf([]byte("missing"))
	h.objects.stored = []string{templateparts.Key("lobby", stored), "template-parts/lobby/no-part", templateparts.Key("smp", missing)}
	slices.Sort(h.objects.stored)

	var listed [][]byte
	for after := ""; ; {
		page, err := h.agents.ListTemplateParts(ctx, &nodev1.ListTemplatePartsRequest{After: after})
		if err != nil {
			t.Fatalf("ListTemplateParts: %v", err)
		}
		listed = append(listed, page.GetSha256()...)
		if after = page.GetNext(); after == "" {
			break
		}
	}
	if len(listed) != 1 || !bytes.Equal(listed[0], stored[:]) {
		t.Errorf("listed %x", listed)
	}
	upload, err := h.agents.CreateTemplatePartUpload(ctx, &nodev1.CreateTemplatePartUploadRequest{Sha256: missing[:], SizeBytes: 9})
	if want := "new:" + templateparts.Key("lobby", missing) + ":9"; err != nil || upload.GetUrl() != want {
		t.Errorf("upload = %v, %v, want %s", upload, err, want)
	}
	if again, err := h.agents.CreateTemplatePartUpload(ctx, &nodev1.CreateTemplatePartUploadRequest{Sha256: stored[:], SizeBytes: 9}); err != nil || again.GetUrl() != "" {
		t.Errorf("a URL that replaces a stored part: %v, %v", again, err)
	}
	downloads, err := h.agents.GetTemplatePartDownloads(ctx, &nodev1.GetTemplatePartDownloadsRequest{Sha256: [][]byte{missing[:], stored[:]}})
	want := []string{"get:" + templateparts.Key("lobby", missing), "get:" + templateparts.Key("lobby", stored)}
	if err != nil || !slices.Equal(downloads.GetUrls(), want) {
		t.Errorf("downloads = %v, %v", downloads, err)
	}
}

func TestSavesAreRegisteredAndMissingPartsReachTheAgent(t *testing.T) {
	h := start(t, patience)
	ctx := as(t, lobbyToken)
	save, err := h.agents.CreateTemplateSave(ctx, &nodev1.CreateTemplateSaveRequest{SizeBytes: 40})
	if err != nil {
		t.Fatalf("CreateTemplateSave: %v", err)
	}
	complete := &nodev1.CompleteTemplateSaveRequest{SaveId: save.GetSaveId(), Sha256: archiveSHA, SizeBytes: 40}
	completed, err := h.agents.CompleteTemplateSave(ctx, complete)
	if err != nil || completed.GetTemplateVersionId() != "v-1" || !completed.GetPromoted() {
		t.Errorf("completed %v, %v", completed, err)
	}
	key := "templates/lobby/" + save.GetSaveId() + ".parts"
	if save.GetUrl() != "new:"+key+":40" || h.controller.registrations[0].GetObjectKey() != key || h.controller.registrations[0].GetServerId() != "s-lobby" {
		t.Errorf("save %v, registered %v", save, h.controller.registrations)
	}

	h.controller.err = status.Error(codes.Aborted, "3 parts are not stored")
	if _, err := h.agents.CompleteTemplateSave(ctx, complete); status.Code(err) != codes.Aborted {
		t.Errorf("missing parts: %v", err)
	}
}

func TestMalformedPartsAndSavesAreRefused(t *testing.T) {
	h := start(t, patience)
	ctx := as(t, lobbyToken)
	sum := templateparts.SumOf(nil)
	upload := func(sum []byte, size uint32) error {
		_, err := h.agents.CreateTemplatePartUpload(ctx, &nodev1.CreateTemplatePartUploadRequest{Sha256: sum, SizeBytes: size})
		return err
	}
	tests := map[string]error{
		"no sum":       upload(nil, 9),
		"a short sum":  upload(sum[:31], 9),
		"no size":      upload(sum[:], 0),
		"a large part": upload(sum[:], templateobjects.MaxStoredPartBytes+1),
	}
	_, tests["an escaping page"] = h.agents.ListTemplateParts(ctx, &nodev1.ListTemplatePartsRequest{After: strings.Repeat("a", 65)})
	_, tests["a crowd of downloads"] = h.agents.GetTemplatePartDownloads(ctx, &nodev1.GetTemplatePartDownloadsRequest{Sha256: make([][]byte, 101)})
	_, tests["a nameless download"] = h.agents.GetTemplatePartDownloads(ctx, &nodev1.GetTemplatePartDownloadsRequest{Sha256: make([][]byte, 1)})
	_, tests["an empty list"] = h.agents.CreateTemplateSave(ctx, &nodev1.CreateTemplateSaveRequest{})
	_, tests["an endless list"] = h.agents.CreateTemplateSave(ctx, &nodev1.CreateTemplateSaveRequest{SizeBytes: templateobjects.MaxManifestBytes + 1})
	_, tests["an escaping save id"] = h.agents.CompleteTemplateSave(ctx, &nodev1.CompleteTemplateSaveRequest{SaveId: "../smp/x", Sha256: archiveSHA, SizeBytes: 4})
	for name, err := range tests {
		if status.Code(err) != codes.InvalidArgument {
			t.Errorf("%s: %v", name, err)
		}
	}

	h.objects.err = errors.New("storage is away")
	if err := upload(sum[:], 9); status.Code(err) != codes.Unavailable {
		t.Errorf("without storage: %v", err)
	}
}

func TestPodsLearnThatTheirTemplateIsInParts(t *testing.T) {
	h := start(t, patience)
	h.state.models[string(valkeykeys.ReadModelRuntimeBundle)+":paper-26.3"] = marshal(t, &internalv1.RuntimeBundle{})
	for key, want := range map[string]bool{"templates/lobby/t.parts": true, "templates/lobby/t.tar.gz": false} {
		h.state.models[string(valkeykeys.ReadModelActiveTemplate)+":lobby"] = marshal(t, &internalv1.ActiveTemplate{GroupId: "lobby", ObjectKey: key, Sha256: archiveSHA})
		assets, err := h.agents.GetPodAssets(as(t, lobbyToken), &nodev1.GetPodAssetsRequest{})
		if err != nil || assets.GetTemplateInParts() != want || assets.GetTemplate().GetUrl() != "get:"+key {
			t.Errorf("%s: %v, %v", key, assets, err)
		}
	}
}

func putPart(t *testing.T, url, content, ifNoneMatch string) int {
	t.Helper()
	request, err := http.NewRequestWithContext(t.Context(), http.MethodPut, url, strings.NewReader(content))
	if err != nil {
		t.Fatal(err)
	}
	if ifNoneMatch != "" {
		request.Header.Set("If-None-Match", ifNoneMatch)
	}
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	_ = response.Body.Close()
	return response.StatusCode
}

func TestPartsAreStoredOnceInSeaweedFS(t *testing.T) {
	endpoint := tests3.Start(t)
	dependencies := testDependencies(&fakeState{}, &recorder{events: make(chan published, 1)}, time.Now)
	dependencies.Objects = objects.NewStore(objects.Settings{
		Endpoint: endpoint, Region: tests3.Region, Bucket: tests3.Bucket, AccessKey: tests3.AccessKey, SecretKey: tests3.SecretKey, PathStyle: true,
	}, time.Minute)
	agent := NewAgentService(dependencies)
	smp := context.WithValue(context.Background(), peerKey{}, Peer{ServerID: "s-smp", GroupID: "smp"})
	other := context.WithValue(context.Background(), peerKey{}, Peer{ServerID: "s-smp-2", GroupID: "smp-2"})
	sum := templateparts.SumOf([]byte("chunk"))
	request := &nodev1.CreateTemplatePartUploadRequest{Sha256: sum[:], SizeBytes: 6}

	upload, err := agent.CreateTemplatePartUpload(smp, request)
	if err != nil {
		t.Fatalf("CreateTemplatePartUpload: %v", err)
	}
	// Anything in the pod may ask, and use its address when it likes.
	early, err := agent.CreateTemplatePartUpload(smp, request)
	if err != nil {
		t.Fatalf("CreateTemplatePartUpload: %v", err)
	}
	for _, put := range []struct {
		url, content, only string
		want               int
	}{
		{upload.GetUrl(), "packed", "*", http.StatusOK},
		{early.GetUrl(), "broken", "*", http.StatusPreconditionFailed},
		{early.GetUrl(), "broken", "", http.StatusForbidden},
	} {
		if got := putPart(t, put.url, put.content, put.only); got != put.want {
			t.Errorf("%q with If-None-Match %q answered %d, want %d", put.content, put.only, got, put.want)
		}
	}
	if again, err := agent.CreateTemplatePartUpload(smp, request); err != nil || again.GetUrl() != "" {
		t.Errorf("a URL that replaces a stored part: %v, %v", again, err)
	}
	if elsewhere, err := agent.CreateTemplatePartUpload(other, request); err != nil || !strings.Contains(elsewhere.GetUrl(), "/template-parts/smp-2/") {
		t.Errorf("another group's upload: %v, %v", elsewhere, err)
	}
	for pod, want := range map[context.Context]int{smp: 1, other: 0} {
		if page, err := agent.ListTemplateParts(pod, &nodev1.ListTemplatePartsRequest{}); err != nil || len(page.GetSha256()) != want {
			t.Errorf("listed %v, %v, want %d", page, err, want)
		}
	}
	downloads, err := agent.GetTemplatePartDownloads(smp, &nodev1.GetTemplatePartDownloadsRequest{Sha256: [][]byte{sum[:]}})
	if err != nil {
		t.Fatalf("GetTemplatePartDownloads: %v", err)
	}
	if body := fetch(t, http.MethodGet, downloads.GetUrls()[0], nil); body != "packed" {
		t.Errorf("downloaded %q", body)
	}
}
