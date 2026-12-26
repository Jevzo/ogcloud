package gateway

import (
	"context"
	"time"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

const (
	// storageTimeout bounds one look into object storage, so that calls do not pile up while it hangs.
	storageTimeout = 15 * time.Second
	// maxPartDownloads is how many parts one call may ask for.
	maxPartDownloads = 100
	// maxPartName is the length of a part's name, which pages go on after.
	maxPartName = 64
)

// ListTemplateParts names the parts the pod's group has stored, a page at a time (D-0323).
func (a *AgentService) ListTemplateParts(ctx context.Context, request *nodev1.ListTemplatePartsRequest) (*nodev1.ListTemplatePartsResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	if len(request.GetAfter()) > maxPartName {
		return nil, status.Error(codes.InvalidArgument, "after is the previous page's next")
	}
	ctx, cancel := context.WithTimeout(ctx, storageTimeout)
	defer cancel()
	names, next, err := a.Objects.Page(ctx, templateparts.GroupPrefix(peer.GroupID), request.GetAfter())
	if err != nil {
		return nil, status.Errorf(codes.Unavailable, "stored parts: %v", err)
	}
	response := &nodev1.ListTemplatePartsResponse{Next: next}
	for _, name := range names {
		if sum, err := templateparts.ParseSum(name); err == nil {
			response.Sha256 = append(response.Sha256, sum[:])
		}
	}
	return response, nil
}

// CreateTemplatePartUpload presigns the upload of one part of exactly that size, unless it is stored: other versions
// may be made of it, so nothing replaces one, not even through an address from before it was there.
func (a *AgentService) CreateTemplatePartUpload(ctx context.Context, request *nodev1.CreateTemplatePartUploadRequest) (*nodev1.CreateTemplatePartUploadResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	sum, err := templateparts.SumFrom(request.GetSha256())
	if err != nil || request.GetSizeBytes() == 0 || request.GetSizeBytes() > templateobjects.MaxStoredPartBytes {
		return nil, status.Errorf(codes.InvalidArgument, "a part has a SHA-256 and at most %d bytes", templateobjects.MaxStoredPartBytes)
	}
	key := templateparts.Key(peer.GroupID, sum)
	ctx, cancel := context.WithTimeout(ctx, storageTimeout)
	defer cancel()
	stored, err := a.Objects.Exists(ctx, key)
	if err != nil {
		return nil, status.Errorf(codes.Unavailable, "stored part: %v", err)
	}
	if stored {
		return &nodev1.CreateTemplatePartUploadResponse{}, nil
	}
	url, err := a.Objects.PutNew(ctx, key, int64(request.GetSizeBytes()))
	if err != nil {
		return nil, status.Errorf(codes.Unavailable, "presign: %v", err)
	}
	return &nodev1.CreateTemplatePartUploadResponse{Url: url}, nil
}

// GetTemplatePartDownloads presigns downloads of the group's parts.
func (a *AgentService) GetTemplatePartDownloads(ctx context.Context, request *nodev1.GetTemplatePartDownloadsRequest) (*nodev1.GetTemplatePartDownloadsResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	if len(request.GetSha256()) > maxPartDownloads {
		return nil, status.Errorf(codes.InvalidArgument, "at most %d parts a call", maxPartDownloads)
	}
	response := &nodev1.GetTemplatePartDownloadsResponse{}
	for _, raw := range request.GetSha256() {
		sum, err := templateparts.SumFrom(raw)
		if err != nil {
			return nil, status.Errorf(codes.InvalidArgument, "%v", err)
		}
		url, err := a.Objects.Get(ctx, templateparts.Key(peer.GroupID, sum))
		if err != nil {
			return nil, status.Errorf(codes.Unavailable, "presign: %v", err)
		}
		response.Urls = append(response.Urls, url)
	}
	return response, nil
}

// CreateTemplateSave presigns the upload of a version's list of parts.
func (a *AgentService) CreateTemplateSave(ctx context.Context, request *nodev1.CreateTemplateSaveRequest) (*nodev1.CreateTemplateSaveResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	if request.GetSizeBytes() == 0 || request.GetSizeBytes() > templateobjects.MaxManifestBytes {
		return nil, status.Errorf(codes.InvalidArgument, "a list of parts has at most %d bytes", templateobjects.MaxManifestBytes)
	}
	id, err := a.IDs.Next()
	if err != nil {
		return nil, status.Errorf(codes.Internal, "save id: %v", err)
	}
	url, err := a.Objects.PutNew(ctx, templateparts.ManifestKey(peer.GroupID, id), int64(request.GetSizeBytes()))
	if err != nil {
		return nil, status.Errorf(codes.Unavailable, "presign: %v", err)
	}
	return &nodev1.CreateTemplateSaveResponse{SaveId: id, Url: url}, nil
}

// CompleteTemplateSave registers an uploaded list with the controller, which checks its parts and promotes it for STATIC
// groups.
func (a *AgentService) CompleteTemplateSave(ctx context.Context, request *nodev1.CompleteTemplateSaveRequest) (*nodev1.CompleteTemplateSaveResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	registered, err := a.register(ctx, peer, request.GetSaveId(), templateparts.ManifestKey, request.GetSha256(), uint64(request.GetSizeBytes()))
	if err != nil {
		return nil, err
	}
	return &nodev1.CompleteTemplateSaveResponse{TemplateVersionId: registered.GetTemplateVersionId(), Promoted: registered.GetPromoted()}, nil
}
