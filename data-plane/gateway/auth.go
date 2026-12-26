// Package gateway is the node gateway (D-0008): the only endpoint plugins, mods and template agents reach.
// Every call is authenticated by the pod's projected token and bound to the server that pod runs (D-0013).
package gateway

import (
	"context"
	"errors"
	"net/netip"
	"strings"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/metadata"
	"google.golang.org/grpc/status"
	corev1 "k8s.io/api/core/v1"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	"github.com/jevzo/ogcloud/data-plane/pkg/kube"
	"github.com/jevzo/ogcloud/data-plane/pkg/logging"
	"github.com/jevzo/ogcloud/data-plane/pkg/podlabels"
	"github.com/jevzo/ogcloud/data-plane/pkg/runtimeprofiles"
)

// Peer is the game server behind an authenticated call.
type Peer struct {
	ServerID  string
	GroupID   string
	GroupType eventsv1.GroupType
	// The runtime profile, e.g. paper-26.3, whose bundle the pod loads.
	ProfileID string
	Role      runtimeprofiles.Role
	PodName   string
}

type peerKey struct{}

// PeerFrom returns the authenticated peer of a call.
func PeerFrom(ctx context.Context) (Peer, bool) {
	peer, ok := ctx.Value(peerKey{}).(Peer)
	return peer, ok
}

// TokenReviewer says whose token it is (D-0013).
type TokenReviewer interface {
	Review(ctx context.Context, token string, admit func() bool) (kube.Identity, error)
}

// Pods are the game pods the controller manages.
type Pods interface {
	Pod(name string) (*corev1.Pod, bool)
	HasAddress(address netip.Addr) bool
}

// Authenticator turns a bearer token into the Peer it belongs to.
type Authenticator struct {
	reviewer  TokenReviewer
	pods      Pods
	clients   *Clients
	namespace string
	metrics   *Metrics
	quiet     *logging.Quiet
}

// NewAuthenticator accepts pod tokens from game pods in namespace (D-0056); refusals are logged and counted.
func NewAuthenticator(reviewer TokenReviewer, pods Pods, clients *Clients, namespace string) *Authenticator {
	return &Authenticator{
		reviewer: reviewer, pods: pods, clients: clients, namespace: namespace, metrics: clients.metrics, quiet: clients.quiet,
	}
}

// Authenticate checks the token with TokenReview and binds it to a live game pod: the pod must exist with
// the token's uid and carry the controller's labels, so a token of a deleted pod opens nothing either.
func (a *Authenticator) Authenticate(ctx context.Context) (Peer, error) {
	token, err := bearer(ctx)
	if err != nil {
		return Peer{}, err
	}
	identity, err := a.reviewer.Review(ctx, token, func() bool { return a.clients.admitsReview(ctx) })
	if errors.Is(err, kube.ErrUnauthenticated) {
		return Peer{}, status.Error(codes.Unauthenticated, "token not accepted")
	}
	if errors.Is(err, kube.ErrTooManyReviews) {
		return Peer{}, status.Error(codes.ResourceExhausted, "too many tokens to check from this address")
	}
	if err != nil {
		return Peer{}, status.Errorf(codes.Unavailable, "token review: %v", err)
	}
	if identity.Namespace != a.namespace || identity.PodName == "" {
		return Peer{}, status.Error(codes.PermissionDenied, "not a game pod's token")
	}
	pod, ok := a.pods.Pod(identity.PodName)
	if !ok {
		// The review vouches for the pod, so the cache lags, as after an outage of the API server: worth another try.
		return Peer{}, status.Error(codes.Unavailable, "the token's pod is not known yet")
	}
	if string(pod.UID) != identity.PodUID {
		return Peer{}, status.Error(codes.PermissionDenied, "the token's pod is gone")
	}
	return peerOf(pod)
}

// peerOf reads the server a pod runs from the controller's labels; anything unexpected is refused.
func peerOf(pod *corev1.Pod) (Peer, error) {
	labels := pod.Labels
	groupType, knownType := eventsv1.GroupType_value["GROUP_TYPE_"+strings.ToUpper(labels[podlabels.GroupType])]
	profile, knownProfile := runtimeprofiles.Find(labels[podlabels.Profile])
	peer := Peer{
		ServerID:  labels[podlabels.ServerId],
		GroupID:   labels[podlabels.Group],
		GroupType: eventsv1.GroupType(groupType),
		ProfileID: profile.ID,
		Role:      runtimeprofiles.Role(labels[podlabels.Role]),
		PodName:   pod.Name,
	}
	if labels[podlabels.ManagedBy] != podlabels.ControllerName || peer.ServerID == "" || peer.GroupID == "" ||
		!knownType || peer.GroupType == eventsv1.GroupType_GROUP_TYPE_UNSPECIFIED || !knownProfile || profile.Role != peer.Role {
		return Peer{}, status.Error(codes.PermissionDenied, "the pod is not a game server")
	}
	return peer, nil
}

// authenticate wraps Authenticate with the logging and counting of refusals.
func (a *Authenticator) authenticate(ctx context.Context) (Peer, error) {
	peer, err := a.Authenticate(ctx)
	if err != nil {
		code := status.Code(err)
		a.metrics.authFailed.WithLabelValues(code.String()).Inc()
		address := callerOf(ctx).String()
		a.quiet.Warn(address+code.String(), "call refused", "address", address, "code", code.String(), "error", err)
	}
	return peer, err
}

// UnaryInterceptor authenticates every unary call.
func (a *Authenticator) UnaryInterceptor() grpc.UnaryServerInterceptor {
	return func(ctx context.Context, request any, _ *grpc.UnaryServerInfo, handler grpc.UnaryHandler) (any, error) {
		peer, err := a.authenticate(ctx)
		if err != nil {
			return nil, err
		}
		return handler(context.WithValue(ctx, peerKey{}, peer), request)
	}
}

// StreamInterceptor authenticates every stream once, when it opens.
func (a *Authenticator) StreamInterceptor() grpc.StreamServerInterceptor {
	return func(server any, stream grpc.ServerStream, _ *grpc.StreamServerInfo, handler grpc.StreamHandler) error {
		peer, err := a.authenticate(stream.Context())
		if err != nil {
			return err
		}
		return handler(server, &peerStream{ServerStream: stream, ctx: context.WithValue(stream.Context(), peerKey{}, peer)})
	}
}

type peerStream struct {
	grpc.ServerStream
	ctx context.Context //nolint:containedctx // a stream's context travels with the stream.
}

func (s *peerStream) Context() context.Context { return s.ctx }

func bearer(ctx context.Context) (string, error) {
	values := metadata.ValueFromIncomingContext(ctx, "authorization")
	if len(values) != 1 {
		return "", status.Error(codes.Unauthenticated, "one bearer token is required")
	}
	token, ok := strings.CutPrefix(values[0], "Bearer ")
	if !ok || token == "" {
		return "", status.Error(codes.Unauthenticated, "one bearer token is required")
	}
	return token, nil
}
