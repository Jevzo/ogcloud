package deploytest

import (
	"fmt"
	"slices"
	"testing"
)

const hostname = "kubernetes.io/hostname"

// replicated are the services that run more than one pod on Hetzner.
var replicated = []string{"ogcloud-api", "ogcloud-web", "ogcloud-controller", "ogcloud-gateway", "ogcloud-loadbalancer", "ogcloud-infisical"}

// Kubernetes only prefers to spread pods, and nothing moves them apart after a node was away. With three nodes a
// majority of Kafka and Valkey has to survive the loss of one.
func TestReplicasSpreadOverThePlatformNodes(t *testing.T) {
	for values, quorums := range map[string]string{hetznerValues: "DoNotSchedule", minikubeValues: "ScheduleAnyway"} {
		objects := render(t, values)
		valkey := objects.find(t, "StatefulSet", "ogcloud-valkey")
		spreads(t, values, valkey.name(), valkey.podSpec(), podLabels(valkey), quorums)
		kafka, _ := get(objects.find(t, "KafkaNodePool", "nodes"), "spec", "template", "pod").(map[string]any)
		cluster := objects.all("Kafka")[0].name()
		spreads(t, values, "Kafka", kafka, map[string]any{"strimzi.io/cluster": cluster, "strimzi.io/name": cluster + "-kafka"}, quorums)
		for _, name := range replicated {
			deployment := objects.find(t, "Deployment", name)
			spreads(t, values, name, deployment.podSpec(), podLabels(deployment), "ScheduleAnyway")
		}
	}
}

func spreads(t *testing.T, values, name string, pod, labels map[string]any, otherwise string) {
	t.Helper()
	constraints, _ := get(pod, "topologySpreadConstraints").([]any)
	if len(constraints) != 1 {
		t.Errorf("%s: %s has %d spread constraints, want 1", values, name, len(constraints))
		return
	}
	if got := get(constraints[0], "topologyKey"); got != hostname {
		t.Errorf("%s: %s spreads over %v, want %s", values, name, got, hostname)
	}
	if got := get(constraints[0], "whenUnsatisfiable"); got != otherwise {
		t.Errorf("%s: %s: whenUnsatisfiable = %v, want %s", values, name, got, otherwise)
	}
	// A selector that misses the pods themselves counts none and spreads nothing.
	selector, _ := get(constraints[0], "labelSelector", "matchLabels").(map[string]any)
	if len(selector) == 0 {
		t.Errorf("%s: %s's constraint selects no pods", values, name)
	}
	for key, value := range selector {
		if labels[key] != value {
			t.Errorf("%s: %s's constraint selects %s=%v, its pods have %v", values, name, key, value, labels[key])
		}
	}
}

func podLabels(workload object) map[string]any {
	labels, _ := get(workload, "spec", "template", "metadata", "labels").(map[string]any)
	return labels
}

// Kubernetes waits five minutes before it replaces the pods of a dead node; with one node there is nowhere to go.
func TestServicesLeaveADeadNodeAfterAMinute(t *testing.T) {
	for values, want := range map[string]string{
		hetznerValues:  "[node.kubernetes.io/not-ready:60 node.kubernetes.io/unreachable:60]",
		minikubeValues: "[]",
	} {
		objects := render(t, values)
		for _, name := range replicated {
			waits := []string{}
			tolerations, _ := get(objects.find(t, "Deployment", name).podSpec(), "tolerations").([]any)
			for _, toleration := range tolerations {
				waits = append(waits, fmt.Sprintf("%v:%v", get(toleration, "key"), get(toleration, "tolerationSeconds")))
			}
			slices.Sort(waits)
			if got := fmt.Sprint(waits); got != want {
				t.Errorf("%s: %s waits %s, want %s", values, name, got, want)
			}
		}
	}
}

// A stopping pod closes its port at once, while Traefik and kube-proxy still send to it until they heard of it.
func TestServicesKeepListeningUntilNobodyIsSentThere(t *testing.T) {
	objects := render(t, hetznerValues)
	for _, name := range replicated {
		pod := objects.find(t, "Deployment", name).podSpec()
		containers, _ := pod["containers"].([]any)
		for _, container := range containers {
			if wait, _ := get(container, "lifecycle", "preStop", "sleep", "seconds").(int); wait != 5 {
				t.Errorf("%s: container %s closes its port %d seconds after it is told to stop, want 5", name, str(container, "name"), wait)
			}
		}
		// Spring takes up to 30 seconds to finish its requests.
		if grace, _ := pod["terminationGracePeriodSeconds"].(int); grace < 40 {
			t.Errorf("%s is killed after %d seconds, which its wait shortens", name, grace)
		}
	}
}
