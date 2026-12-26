package telemetry

import (
	"bytes"
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"

	"go.opentelemetry.io/otel"
)

func TestTheRegistryCarriesRuntimeMetrics(t *testing.T) {
	families, err := NewRegistry().Gather()
	if err != nil {
		t.Fatalf("Gather: %v", err)
	}
	found := false
	for _, family := range families {
		if family.GetName() == "go_goroutines" {
			found = true
		}
	}
	if !found {
		t.Error("go_goroutines is missing")
	}
}

func TestTracingStaysOffWithoutAnEndpoint(t *testing.T) {
	shutdown, err := StartTracing(context.Background(), "gateway", "")
	if err != nil {
		t.Fatalf("StartTracing: %v", err)
	}
	if err := shutdown(context.Background()); err != nil {
		t.Errorf("shutdown: %v", err)
	}
}

// The dashboard picks traces by the name the service has in Kubernetes, like the Spring services'.
func TestSpansCarryTheServicesName(t *testing.T) {
	received := make(chan []byte, 1)
	collector := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, request *http.Request) {
		body, _ := io.ReadAll(request.Body)
		received <- body
	}))
	t.Cleanup(collector.Close)
	before := otel.GetTracerProvider()
	t.Cleanup(func() { otel.SetTracerProvider(before) })
	shutdown, err := StartTracing(context.Background(), "gateway", collector.URL)
	if err != nil {
		t.Fatalf("StartTracing: %v", err)
	}
	_, span := otel.Tracer("test").Start(context.Background(), "login")
	span.End()
	if err := shutdown(context.Background()); err != nil {
		t.Fatalf("shutdown: %v", err)
	}
	if body := <-received; !bytes.Contains(body, []byte("ogcloud-gateway")) || !bytes.Contains(body, []byte("login")) {
		t.Errorf("the collector got %q", body)
	}
}
