package kube

import (
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	authenticationv1 "k8s.io/api/authentication/v1"
	"k8s.io/apimachinery/pkg/runtime"
	"k8s.io/client-go/kubernetes/fake"
	k8stesting "k8s.io/client-go/testing"
)

var start = time.Date(2026, 11, 2, 12, 0, 0, 0, time.UTC)

// reviewing answers TokenReviews with status and counts them.
func reviewing(status authenticationv1.TokenReviewStatus, calls *int) *fake.Clientset {
	client := fake.NewClientset()
	client.PrependReactor("create", "tokenreviews", func(k8stesting.Action) (bool, runtime.Object, error) {
		*calls++
		return true, &authenticationv1.TokenReview{Status: status}, nil
	})
	return client
}

func podToken(expiry time.Time) string {
	payload := base64.RawURLEncoding.EncodeToString([]byte(fmt.Sprintf(`{"exp":%d}`, expiry.Unix())))
	return "header." + payload + ".signature"
}

func TestPodTokensAreReviewedOnceUntilTheyExpire(t *testing.T) {
	calls := 0
	now := start
	reviewer := NewReviewer(reviewing(authenticationv1.TokenReviewStatus{
		Authenticated: true, Audiences: []string{"ogcloud-gateway"},
		User: authenticationv1.UserInfo{
			Username: "system:serviceaccount:ogcloud-servers:game",
			Extra: map[string]authenticationv1.ExtraValue{
				podNameExtra: {"lobby-0192"}, podUIDExtra: {"uid-1"},
			},
		},
	}, &calls), "ogcloud-gateway", func() time.Time { return now })
	token := podToken(start.Add(time.Minute))

	identity, err := reviewer.Review(context.Background(), token, always)
	if err != nil {
		t.Fatalf("Review: %v", err)
	}
	want := Identity{Namespace: "ogcloud-servers", ServiceAccount: "game", PodName: "lobby-0192", PodUID: "uid-1"}
	if identity != want {
		t.Errorf("identity = %+v", identity)
	}
	if _, err := reviewer.Review(context.Background(), token, always); err != nil || calls != 1 {
		t.Errorf("cached review: calls %d, err %v", calls, err)
	}
	now = start.Add(time.Minute)
	if _, err := reviewer.Review(context.Background(), token, always); err != nil || calls != 2 {
		t.Errorf("after expiry: calls %d, err %v", calls, err)
	}
}

// A pod's server and its template agent present the same token at the same moment.
func TestConcurrentReviewsOfOneTokenShareARequest(t *testing.T) {
	const callers = 8
	var calls atomic.Int32
	answer := make(chan struct{})
	client := fake.NewClientset()
	client.PrependReactor("create", "tokenreviews", func(k8stesting.Action) (bool, runtime.Object, error) {
		calls.Add(1)
		<-answer
		return true, &authenticationv1.TokenReview{Status: authenticationv1.TokenReviewStatus{
			Authenticated: true, Audiences: []string{"ogcloud-gateway"},
			User: authenticationv1.UserInfo{Username: "system:serviceaccount:ogcloud-servers:game"},
		}}, nil
	})
	reviewer := NewReviewer(client, "ogcloud-gateway", func() time.Time { return start })

	impatient, cancel := context.WithCancel(context.Background())
	gaveUp := make(chan error)
	go func() {
		_, err := reviewer.Review(impatient, "token", always)
		gaveUp <- err
	}()
	cancel()
	if err := <-gaveUp; !errors.Is(err, context.Canceled) {
		t.Errorf("the impatient caller got %v", err)
	}
	results := make(chan error)
	for range callers {
		go func() {
			_, err := reviewer.Review(context.Background(), "token", always)
			results <- err
		}()
	}
	close(answer)

	for range callers {
		if err := <-results; err != nil {
			t.Errorf("Review: %v", err)
		}
	}
	if calls.Load() != 1 {
		t.Errorf("calls = %d, want 1", calls.Load())
	}
}

// With client-go's own limit of 5 a second, 300 nodes that lost their gateway wait a minute to come back.
func TestTheClientDoesNotLimitItself(t *testing.T) {
	kubeconfig := filepath.Join(t.TempDir(), "kubeconfig")
	content := `{"apiVersion":"v1","kind":"Config","current-context":"c","clusters":[{"name":"c","cluster":` +
		`{"server":"http://127.0.0.1:1"}}],"contexts":[{"name":"c","context":{"cluster":"c","user":"u"}}],"users":[{"name":"u"}]}`
	if err := os.WriteFile(kubeconfig, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}

	client, err := NewClient(kubeconfig)
	if err != nil {
		t.Fatalf("NewClient: %v", err)
	}
	if limiter := client.AuthenticationV1().RESTClient().GetRateLimiter(); limiter != nil {
		t.Errorf("the client allows %v requests a second", limiter.QPS())
	}
}

func always() bool { return true }

func TestOnlyReviewsThatReachTheAPIServerAreAdmittedFirst(t *testing.T) {
	calls, asked, admitted := 0, 0, true
	reviewer := NewReviewer(reviewing(authenticationv1.TokenReviewStatus{
		Authenticated: true, Audiences: []string{"ogcloud-gateway"},
		User: authenticationv1.UserInfo{Username: "system:serviceaccount:ogcloud-servers:game"},
	}, &calls), "ogcloud-gateway", func() time.Time { return start })
	admit := func() bool {
		asked++
		return admitted
	}

	for range 3 {
		if _, err := reviewer.Review(context.Background(), "known", admit); err != nil {
			t.Fatalf("Review: %v", err)
		}
	}
	admitted = false
	if _, err := reviewer.Review(context.Background(), "invented", admit); !errors.Is(err, ErrTooManyReviews) {
		t.Errorf("a review that was not admitted: %v", err)
	}
	if _, err := reviewer.Review(context.Background(), "known", admit); err != nil {
		t.Errorf("the known token: %v", err)
	}
	if calls != 1 || asked != 2 {
		t.Errorf("%d requests after asking %d times, want 1 and 2", calls, asked)
	}
}

func TestVerdictsAreCachedForAtMostTwoMinutes(t *testing.T) {
	calls := 0
	now := start
	reviewer := NewReviewer(reviewing(authenticationv1.TokenReviewStatus{
		Authenticated: true, Audiences: []string{"ogcloud-gateway"},
		User: authenticationv1.UserInfo{Username: "system:serviceaccount:ogcloud:controller"},
	}, &calls), "ogcloud-gateway", func() time.Time { return now })
	token := podToken(start.Add(time.Hour))

	for _, at := range []time.Duration{0, time.Minute, 2 * time.Minute} {
		now = start.Add(at)
		if _, err := reviewer.Review(context.Background(), token, always); err != nil {
			t.Fatalf("Review: %v", err)
		}
	}
	if calls != 2 {
		t.Errorf("calls = %d, want 2", calls)
	}
}

// apiServer answers TokenReviews as its fields say at that moment.
type apiServer struct {
	calls   atomic.Int32
	down    bool
	refuses bool
	hang    chan struct{}
}

func (a *apiServer) client() *fake.Clientset {
	client := fake.NewClientset()
	client.PrependReactor("create", "tokenreviews", func(k8stesting.Action) (bool, runtime.Object, error) {
		a.calls.Add(1)
		if a.hang != nil {
			<-a.hang
		}
		if a.down {
			return true, nil, errors.New("connection refused")
		}
		return true, &authenticationv1.TokenReview{Status: authenticationv1.TokenReviewStatus{
			Authenticated: !a.refuses, Audiences: []string{"ogcloud-gateway"},
			User: authenticationv1.UserInfo{Username: "system:serviceaccount:ogcloud-servers:game"},
		}}, nil
	})
	return client
}

// Logins go on while the control plane of a k3s install restarts, say (D-0327).
func TestAnAcceptedTokenStaysValidWhileTheAPIServerIsAway(t *testing.T) {
	now := start
	api := &apiServer{}
	reviewer := NewReviewer(api.client(), "ogcloud-gateway", func() time.Time { return now })
	long, short := podToken(start.Add(time.Hour)), podToken(start.Add(5*time.Minute))
	review := func(token string, at time.Duration) error {
		now = start.Add(at)
		_, err := reviewer.Review(context.Background(), token, always)
		return err
	}
	for _, token := range []string{long, short} {
		if err := review(token, 0); err != nil {
			t.Fatalf("Review: %v", err)
		}
	}

	api.down = true
	if err := review("never seen", time.Minute); err == nil || errors.Is(err, ErrUnauthenticated) {
		t.Errorf("a token nobody accepted before: %v", err)
	}
	if err := review(short, 4*time.Minute); err != nil {
		t.Errorf("4 minutes into the outage: %v", err)
	}
	if err := review(short, 5*time.Minute); err == nil {
		t.Error("an expired token was accepted")
	}
	if err := review(long, 15*time.Minute-time.Second); err != nil {
		t.Errorf("just within 15 minutes: %v", err)
	}
	if err := review(long, 15*time.Minute); err == nil {
		t.Error("the outage lasted longer than 15 minutes and the token still worked")
	}
}

func TestAnOutageIsNotAskedAboutOnEveryCall(t *testing.T) {
	now := start
	api := &apiServer{}
	reviewer := NewReviewer(api.client(), "ogcloud-gateway", func() time.Time { return now })
	review := func(at time.Duration) error {
		now = start.Add(at)
		_, err := reviewer.Review(context.Background(), "token", always)
		return err
	}
	if err := review(0); err != nil {
		t.Fatalf("Review: %v", err)
	}
	api.down = true
	for _, at := range []time.Duration{2 * time.Minute, 2*time.Minute + time.Second, 2*time.Minute + 29*time.Second} {
		if err := review(at); err != nil {
			t.Fatalf("Review: %v", err)
		}
	}
	if calls := api.calls.Load(); calls != 2 {
		t.Errorf("%d requests, want 2", calls)
	}

	api.down, api.refuses = false, true
	if err := review(2*time.Minute + 30*time.Second); !errors.Is(err, ErrUnauthenticated) {
		t.Errorf("a token refused once the API server is back: %v", err)
	}
	api.down = true
	if err := review(3 * time.Minute); err == nil {
		t.Error("a refused token came back with the next outage")
	}
}

func TestNobodyWaitsForAnAPIServerThatHangs(t *testing.T) {
	now := start
	api := &apiServer{}
	reviewer := NewReviewer(api.client(), "ogcloud-gateway", func() time.Time { return now })
	reviewer.patience = time.Millisecond
	if _, err := reviewer.Review(context.Background(), "token", always); err != nil {
		t.Fatalf("Review: %v", err)
	}
	api.hang = make(chan struct{})
	defer close(api.hang)

	now = start.Add(maxCacheAge)
	if _, err := reviewer.Review(context.Background(), "token", always); err != nil {
		t.Errorf("Review: %v", err)
	}
}

func TestRefusedTokensAndNonServiceAccountsAreUnauthenticated(t *testing.T) {
	for name, status := range map[string]authenticationv1.TokenReviewStatus{
		"refused":              {Authenticated: false, Error: "invalid bearer token"},
		"user":                 {Authenticated: true, Audiences: []string{"ogcloud-gateway"}, User: authenticationv1.UserInfo{Username: "admin"}},
		"unconfirmed audience": {Authenticated: true, User: authenticationv1.UserInfo{Username: "system:serviceaccount:a:b"}},
		"other audience": {
			Authenticated: true, Audiences: []string{"kubernetes"}, User: authenticationv1.UserInfo{Username: "system:serviceaccount:a:b"},
		},
	} {
		t.Run(name, func(t *testing.T) {
			calls := 0
			reviewer := NewReviewer(reviewing(status, &calls), "ogcloud-gateway", func() time.Time { return start })
			for range 2 {
				if _, err := reviewer.Review(context.Background(), "token", always); !errors.Is(err, ErrUnauthenticated) {
					t.Errorf("got %v", err)
				}
			}
			if calls != 2 {
				t.Errorf("a refusal was cached: calls %d", calls)
			}
		})
	}
}
