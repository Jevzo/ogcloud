package gateway

import (
	"testing"

	"go.opentelemetry.io/otel"
	sdktrace "go.opentelemetry.io/otel/sdk/trace"
	"go.opentelemetry.io/otel/sdk/trace/tracetest"
	"google.golang.org/grpc/metadata"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
)

// A login is traced from the proxy's call on (D-0335); a session lasts as long as its server and would never end.
func TestLoginsAreTracedAndSessionsAreNot(t *testing.T) {
	spans := tracetest.NewSpanRecorder()
	before := otel.GetTracerProvider()
	otel.SetTracerProvider(sdktrace.NewTracerProvider(sdktrace.WithSpanProcessor(spans)))
	t.Cleanup(func() { otel.SetTracerProvider(before) })
	h := start(t, patience)

	stream := h.open(t, lobbyToken, hello(eventsv1.NodeType_NODE_TYPE_BACKEND))
	if _, err := stream.Recv(); err != nil {
		t.Fatalf("Welcome: %v", err)
	}
	// A plugin's own trace must not decide what the platform samples.
	ctx := metadata.AppendToOutgoingContext(as(t, proxyToken), "traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01")
	if _, err := h.client.ResolveLogin(ctx, &nodev1.ResolveLoginRequest{PlayerUuid: visitorUUID, PlayerName: "Jevzo", Protocol: 47}); err != nil {
		t.Fatalf("ResolveLogin: %v", err)
	}
	h.server.Stop()

	ended := spans.Ended()
	if len(ended) != 1 || ended[0].Name() != "ogcloud.node.v1.GatewayService/ResolveLogin" {
		t.Fatalf("spans %v, want the login's only", ended)
	}
	if ended[0].Parent().IsValid() {
		t.Errorf("the login's trace belongs to the pod's: %v", ended[0].Parent())
	}
	if started := spans.Started(); len(started) != 1 {
		t.Errorf("%d spans were started, want the login's only", len(started))
	}
}
