// Package kube talks to the Kubernetes API for the data plane: it builds clients, checks the projected
// service-account tokens pods present with TokenReview, and sends a service's own token (D-0013).
package kube

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"strings"
	"sync"
	"time"

	authenticationv1 "k8s.io/api/authentication/v1"
	metav1 "k8s.io/apimachinery/pkg/apis/meta/v1"
	"k8s.io/client-go/kubernetes"
	"k8s.io/client-go/rest"
	"k8s.io/client-go/tools/clientcmd"
)

const (
	podNameExtra     = "authentication.kubernetes.io/pod-name"
	podUIDExtra      = "authentication.kubernetes.io/pod-uid"
	serviceAccountID = "system:serviceaccount:"
	// A verdict is reused for at most this long, so a revoked token stops working soon after.
	maxCacheAge = 2 * time.Minute
	// While the API server cannot be asked, a token it accepted stays valid for this long (D-0327).
	maxOutageAge = 15 * time.Minute
	// How often the API server is asked again meanwhile, for each token.
	outageRetry = 30 * time.Second
	// A caller whose token was accepted before waits no longer than this: a login has 5 seconds in all.
	defaultPatience = time.Second
	// Long enough for a busy API server; the caller's own deadline ends its wait earlier.
	reviewTimeout = 10 * time.Second
	unlimitedQPS  = -1
)

// ErrUnauthenticated means the token is invalid, expired, or for another audience.
var ErrUnauthenticated = errors.New("token not authenticated")

// ErrTooManyReviews means the caller asked for more reviews than it may.
var ErrTooManyReviews = errors.New("too many tokens to review")

// Identity is who a token belongs to; the pod fields are set for pod-bound tokens only.
type Identity struct {
	Namespace      string
	ServiceAccount string
	PodName        string
	PodUID         string
}

// NewClient connects with kubeconfig, or from inside the cluster when it is empty.
func NewClient(kubeconfig string) (kubernetes.Interface, error) {
	var config *rest.Config
	var err error
	if kubeconfig == "" {
		config, err = rest.InClusterConfig()
	} else {
		config, err = clientcmd.BuildConfigFromFlags("", kubeconfig)
	}
	if err != nil {
		return nil, fmt.Errorf("kubernetes config: %w", err)
	}
	// client-go allows 5 requests a second by default, so after a lost gateway replica the last of its 300 nodes would
	// wait a minute for its TokenReview. The API server shares its capacity out by itself.
	config.QPS = unlimitedQPS
	client, err := kubernetes.NewForConfig(config)
	if err != nil {
		return nil, fmt.Errorf("kubernetes client: %w", err)
	}
	return client, nil
}

// Reviewer checks tokens for one audience and caches positive verdicts for at most two minutes and never past
// the token's expiry, keeping TokenReview off the hot path (D-0053). They stand in longer while the API server is away.
type Reviewer struct {
	client   kubernetes.Interface
	audience string
	now      func() time.Time
	patience time.Duration

	mu      sync.Mutex
	cache   map[[sha256.Size]byte]verdict
	running map[[sha256.Size]byte]*review
}

// review is one TokenReview under way; done closes once identity and err are set.
type review struct {
	done     chan struct{}
	identity Identity
	err      error
}

// verdict needs no new review until fresh ends; until usable ends it stands in for one that cannot be had.
type verdict struct {
	identity Identity
	fresh    time.Time
	usable   time.Time
}

// NewReviewer checks tokens for audience; now is the clock.
func NewReviewer(client kubernetes.Interface, audience string, now func() time.Time) *Reviewer {
	return &Reviewer{
		client: client, audience: audience, now: now, patience: defaultPatience,
		cache: map[[sha256.Size]byte]verdict{}, running: map[[sha256.Size]byte]*review{},
	}
}

// Review returns the token's identity, or an error wrapping ErrUnauthenticated. Callers that ask for the same token at
// the same time, as a pod's server and template agent do, share one request. admit is asked before a request goes to the
// API server; when it says no, the error is ErrTooManyReviews.
func (r *Reviewer) Review(ctx context.Context, token string, admit func() bool) (Identity, error) {
	key := sha256.Sum256([]byte(token))
	r.mu.Lock()
	now := r.now()
	earlier := r.cache[key]
	if now.Before(earlier.fresh) {
		r.mu.Unlock()
		return earlier.identity, nil
	}
	current, ok := r.running[key]
	if !ok {
		if !admit() {
			r.mu.Unlock()
			return Identity{}, ErrTooManyReviews
		}
		current = &review{done: make(chan struct{})}
		r.running[key] = current
		// Detached, so a caller that gives up does not fail the others.
		go r.run(context.WithoutCancel(ctx), key, token, current)
	}
	r.mu.Unlock()

	var waitedEnough <-chan time.Time
	accepted := now.Before(earlier.usable)
	if accepted {
		timer := time.NewTimer(r.patience)
		defer timer.Stop()
		waitedEnough = timer.C
	}
	select {
	case <-current.done:
		if accepted && current.err != nil && !errors.Is(current.err, ErrUnauthenticated) {
			return earlier.identity, nil
		}
		return current.identity, current.err
	case <-waitedEnough:
		return earlier.identity, nil
	case <-ctx.Done():
		return Identity{}, fmt.Errorf("token review: %w", ctx.Err())
	}
}

func (r *Reviewer) run(ctx context.Context, key [sha256.Size]byte, token string, result *review) {
	ctx, cancel := context.WithTimeout(ctx, reviewTimeout)
	defer cancel()
	asked := r.now()
	result.identity, result.err = r.ask(ctx, token)
	r.mu.Lock()
	delete(r.running, key)
	switch {
	case result.err == nil:
		r.remember(key, result.identity, asked, expiryOf(token))
	case errors.Is(result.err, ErrUnauthenticated):
		delete(r.cache, key)
	default:
		r.askLater(key)
	}
	r.mu.Unlock()
	close(result.done)
}

func (r *Reviewer) ask(ctx context.Context, token string) (Identity, error) {
	review, err := r.client.AuthenticationV1().TokenReviews().Create(ctx, &authenticationv1.TokenReview{
		Spec: authenticationv1.TokenReviewSpec{Token: token, Audiences: []string{r.audience}},
	}, metav1.CreateOptions{})
	if err != nil {
		return Identity{}, fmt.Errorf("token review: %w", err)
	}
	if !review.Status.Authenticated {
		return Identity{}, fmt.Errorf("%w: %s", ErrUnauthenticated, review.Status.Error)
	}
	// An audience-aware API server echoes the audiences it checked; anything else was not checked for ours.
	if !slices.Contains(review.Status.Audiences, r.audience) {
		return Identity{}, fmt.Errorf("%w: the review did not confirm audience %s", ErrUnauthenticated, r.audience)
	}
	return identityOf(review.Status.User)
}

// remember keeps a verdict given at asked; the caller holds the lock.
func (r *Reviewer) remember(key [sha256.Size]byte, identity Identity, asked, expiry time.Time) {
	for cachedKey, cached := range r.cache {
		if !asked.Before(cached.usable) {
			delete(r.cache, cachedKey)
		}
	}
	usable := asked.Add(maxOutageAge)
	if !expiry.IsZero() {
		usable = earliest(usable, expiry)
	}
	r.cache[key] = verdict{identity: identity, fresh: earliest(asked.Add(maxCacheAge), usable), usable: usable}
}

// askLater lets an earlier verdict stand for a while, so an outage does not hold up every call; the caller holds the lock.
func (r *Reviewer) askLater(key [sha256.Size]byte) {
	if cached, ok := r.cache[key]; ok {
		cached.fresh = earliest(r.now().Add(outageRetry), cached.usable)
		r.cache[key] = cached
	}
}

func earliest(a, b time.Time) time.Time {
	if a.Before(b) {
		return a
	}
	return b
}

func identityOf(user authenticationv1.UserInfo) (Identity, error) {
	namespace, account, ok := strings.Cut(strings.TrimPrefix(user.Username, serviceAccountID), ":")
	if !strings.HasPrefix(user.Username, serviceAccountID) || !ok {
		return Identity{}, fmt.Errorf("%w: %s is not a service account", ErrUnauthenticated, user.Username)
	}
	identity := Identity{Namespace: namespace, ServiceAccount: account}
	if values := user.Extra[podNameExtra]; len(values) == 1 {
		identity.PodName = values[0]
	}
	if values := user.Extra[podUIDExtra]; len(values) == 1 {
		identity.PodUID = values[0]
	}
	return identity, nil
}

// expiryOf reads the exp claim of a JWT without verifying it; it only bounds how long a verdict that
// TokenReview gave is cached. Zero when the token has none.
func expiryOf(token string) time.Time {
	parts := strings.Split(token, ".")
	if len(parts) != 3 {
		return time.Time{}
	}
	payload, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil {
		return time.Time{}
	}
	var claims struct {
		Exp int64 `json:"exp"`
	}
	if json.Unmarshal(payload, &claims) != nil || claims.Exp == 0 {
		return time.Time{}
	}
	return time.Unix(claims.Exp, 0)
}
