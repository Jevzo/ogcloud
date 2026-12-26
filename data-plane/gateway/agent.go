package gateway

import (
	"context"
	"math"
	"regexp"
	"strings"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	internalv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/internalapi/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/valkeykeys"
)

var sha256Hex = regexp.MustCompile(`^[0-9a-f]{64}$`)

// AgentService serves the template loader and the push agent of a game pod (D-0080, D-0081).
type AgentService struct {
	nodev1.UnimplementedTemplateAgentServiceServer
	Dependencies
}

// NewAgentService serves template agents.
func NewAgentService(dependencies Dependencies) *AgentService {
	return &AgentService{Dependencies: dependencies}
}

// GetPodAssets presigns the group's active template and the profile's runtime bundle.
func (a *AgentService) GetPodAssets(ctx context.Context, _ *nodev1.GetPodAssetsRequest) (*nodev1.GetPodAssetsResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	response := &nodev1.GetPodAssetsResponse{}
	// Every group has a template read model, empty when it has no template, so a missing one is an outage the
	// loader waits out rather than a reason to start an empty world (D-0122).
	template := &internalv1.ActiveTemplate{}
	if err := a.readModel(ctx, valkeykeys.ReadModelActiveTemplate, peer.GroupID, template); err != nil {
		return nil, status.Errorf(codes.Unavailable, "template of %s: %s", peer.GroupID, status.Convert(err).Message())
	}
	if template.GetObjectKey() != "" {
		download, err := a.download(ctx, template.GetObjectKey(), template.GetSha256(), template.GetSizeBytes())
		if err != nil {
			return nil, err
		}
		response.Template = download
		response.TemplateInParts = strings.HasSuffix(template.GetObjectKey(), templateobjects.ManifestSuffix)
	}
	bundle := &internalv1.RuntimeBundle{}
	if err := a.readModel(ctx, valkeykeys.ReadModelRuntimeBundle, peer.ProfileID, bundle); err != nil {
		// The controller publishes every profile's bundle; until then the loader retries (D-0080).
		return nil, status.Errorf(codes.Unavailable, "runtime bundle of %s: %s", peer.ProfileID, status.Convert(err).Message())
	}
	for _, artifact := range bundle.GetArtifacts() {
		download, err := a.download(ctx, artifact.GetObjectKey(), artifact.GetSha256(), artifact.GetSizeBytes())
		if err != nil {
			return nil, err
		}
		response.Artifacts = append(response.Artifacts, &nodev1.BundleArtifact{Path: artifact.GetPath(), Download: download})
	}
	return response, nil
}

// CreateTemplateUpload presigns an upload of the declared size into the pod's group (D-0081, D-0295).
func (a *AgentService) CreateTemplateUpload(ctx context.Context, request *nodev1.CreateTemplateUploadRequest) (*nodev1.CreateTemplateUploadResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	if request.GetSizeBytes() == 0 || request.GetSizeBytes() > math.MaxInt64 {
		return nil, status.Error(codes.InvalidArgument, "an upload names the size of its archive")
	}
	size := int64(request.GetSizeBytes()) //nolint:gosec // G115: checked above.
	id, err := a.IDs.Next()
	if err != nil {
		return nil, status.Errorf(codes.Internal, "upload id: %v", err)
	}
	url, err := a.Objects.Put(ctx, templateKey(peer.GroupID, id), size)
	if err != nil {
		return nil, status.Errorf(codes.Unavailable, "presign: %v", err)
	}
	return &nodev1.CreateTemplateUploadResponse{UploadId: id, Url: url}, nil
}

// CompleteTemplateUpload registers an uploaded archive with the controller, which promotes it for STATIC groups.
func (a *AgentService) CompleteTemplateUpload(ctx context.Context, request *nodev1.CompleteTemplateUploadRequest) (*nodev1.CompleteTemplateUploadResponse, error) {
	peer, ok := PeerFrom(ctx)
	if !ok {
		return nil, status.Error(codes.Internal, "unauthenticated call")
	}
	registered, err := a.register(ctx, peer, request.GetUploadId(), templateKey, request.GetSha256(), request.GetSizeBytes())
	if err != nil {
		return nil, err
	}
	return &nodev1.CompleteTemplateUploadResponse{TemplateVersionId: registered.GetTemplateVersionId(), Promoted: registered.GetPromoted()}, nil
}

// register hands what the pod uploaded under id to the controller.
func (a *AgentService) register(ctx context.Context, peer Peer, id string, keyOf func(groupID, id string) string, sha256 string, size uint64,
) (*internalv1.RegisterTemplateVersionResponse, error) {
	if !uuidText.MatchString(id) || !sha256Hex.MatchString(sha256) || size == 0 {
		return nil, status.Error(codes.InvalidArgument, "an upload id, a lower-case SHA-256 and a size are required")
	}
	registered, err := a.Templates.RegisterTemplateVersion(ctx, &internalv1.RegisterTemplateVersionRequest{
		ServerId: peer.ServerID, ObjectKey: keyOf(peer.GroupID, id), Sha256: sha256, SizeBytes: size,
	})
	if err != nil {
		return nil, controllerError("template registration", err)
	}
	return registered, nil
}

func (a *AgentService) download(ctx context.Context, key, sha256 string, size uint64) (*nodev1.Download, error) {
	url, err := a.Objects.Get(ctx, key)
	if err != nil {
		return nil, status.Errorf(codes.Unavailable, "presign: %v", err)
	}
	return &nodev1.Download{Url: url, Sha256: sha256, SizeBytes: size}, nil
}

// templateKey is an archive's, by the layout the API and the controller use (D-0081).
func templateKey(groupID, id string) string {
	return templateobjects.Prefix + groupID + "/" + id + templateobjects.ArchiveSuffix
}
