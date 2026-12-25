package gateway

import (
	"context"
	"net/netip"
	"testing"

	corev1 "k8s.io/api/core/v1"
	"k8s.io/client-go/kubernetes/fake"

	"github.com/jevzo/ogcloud/data-plane/pkg/podlabels"
)

func TestThePodCacheHoldsOnlyTheControllersPods(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	foreign := gamePod("rogue", "s-x", "backend", "dynamic")
	foreign.Labels[podlabels.ManagedBy] = "someone"
	foreign.Status.PodIPs = []corev1.PodIP{{IP: "10.42.0.9"}}
	lobby := gamePod("lobby-1", "s-lobby", "backend", "dynamic")
	lobby.Status.PodIPs = []corev1.PodIP{{IP: "10.42.0.7"}, {IP: "fd00:0::7"}}
	client := fake.NewClientset(lobby, foreign)

	cache, err := StartPodCache(ctx, client, namespace)
	if err != nil {
		t.Fatalf("StartPodCache: %v", err)
	}

	if pod, ok := cache.Pod("lobby-1"); !ok || pod.Labels[podlabels.ServerId] != "s-lobby" {
		t.Errorf("lobby-1 = %v, %v", pod, ok)
	}
	if _, ok := cache.Pod("rogue"); ok {
		t.Error("a pod the controller does not manage was cached")
	}
	for address, want := range map[string]bool{"10.42.0.7": true, "fd00::7": true, "10.42.0.9": false} {
		if got := cache.HasAddress(netip.MustParseAddr(address)); got != want {
			t.Errorf("HasAddress(%s) = %v, want %v", address, got, want)
		}
	}
}
