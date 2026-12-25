// Package testdocker does to test containers what Testcontainers has no call for.
package testdocker

import (
	"context"
	"testing"

	"github.com/moby/moby/client"
	"github.com/testcontainers/testcontainers-go"
)

// Freeze suspends container until the test ends: its connections stay open and nothing answers on them, as when a
// machine dies.
func Freeze(t *testing.T, container testcontainers.Container) {
	t.Helper()
	docker, err := testcontainers.NewDockerClientWithOpts(context.Background())
	if err != nil {
		t.Fatalf("docker: %v", err)
	}
	t.Cleanup(func() { _ = docker.Close() })
	if _, err := docker.ContainerPause(context.Background(), container.GetContainerID(), client.ContainerPauseOptions{}); err != nil {
		t.Fatalf("pause: %v", err)
	}
	t.Cleanup(func() {
		if _, err := docker.ContainerUnpause(context.Background(), container.GetContainerID(), client.ContainerUnpauseOptions{}); err != nil {
			t.Errorf("unpause: %v", err)
		}
	})
}
