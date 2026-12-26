package kafka

import (
	"bytes"
	"context"
	"log/slog"
	"strings"
	"testing"
	"time"

	"github.com/twmb/franz-go/pkg/kgo"
	"google.golang.org/protobuf/proto"
)

func TestPublishesGiveUpWhenNoBrokerAnswers(t *testing.T) {
	// Port 1 is closed; without a deadline franz-go would retry for as long as ctx lives (D-0121).
	producer, err := NewProducer(Settings{Brokers: []string{"127.0.0.1:1"}, ClientID: "gateway"})
	if err != nil {
		t.Fatal(err)
	}
	defer producer.Close()
	started := time.Now()

	err = producer.Publish(context.Background(), "ogcloud.test", "k", command("lost"))

	if err == nil || time.Since(started) > 2*publishTimeout {
		t.Errorf("Publish = %v after %v", err, time.Since(started))
	}
}

func TestSendingDoesNotWaitForKafka(t *testing.T) {
	producer, err := NewProducer(Settings{Brokers: []string{"127.0.0.1:1"}, ClientID: "gateway"})
	if err != nil {
		t.Fatal(err)
	}
	defer producer.Close()
	started := time.Now()
	lost := make(chan error, 1)

	producer.Send(context.Background(), "ogcloud.test", "k", command("lost"), func(err error) { lost <- err })

	if took := time.Since(started); took > publishTimeout/2 {
		t.Errorf("Send held its caller for %v", took)
	}
	select {
	case err := <-lost:
		if err == nil {
			t.Error("a lost event was reported without an error")
		}
	case <-time.After(2 * publishTimeout):
		t.Error("nobody heard that the event was lost")
	}
}

// During an outage every service's events would pile up in its memory until the kernel ends it.
func TestSendersWaitOnceTooMuchIsOnItsWay(t *testing.T) {
	producer, err := NewProducer(Settings{Brokers: []string{"127.0.0.1:1"}, ClientID: "gateway"})
	if err != nil {
		t.Fatal(err)
	}
	defer producer.Close()
	big := command(strings.Repeat("x", 900<<10))
	sentAll := make(chan struct{})

	go func() {
		defer close(sentAll)
		for range 2 * maxBufferedBytes / proto.Size(big) {
			producer.Send(context.Background(), "ogcloud.test", "k", big, func(error) {})
		}
	}()

	select {
	case <-sentAll:
		t.Error("twice the limit was taken at once")
	case <-time.After(publishTimeout / 2):
	}
	// The event whose sender waits counts too.
	if waiting := producer.client.BufferedProduceBytes(); waiting > maxBufferedBytes+int64(proto.Size(big)) {
		t.Errorf("%d bytes are waiting, the limit is %d", waiting, maxBufferedBytes)
	}
	<-sentAll
}

func TestClientLogsReachSlogAtTheirSeverity(t *testing.T) {
	var out bytes.Buffer
	logger := clientLogger{slog.New(slog.NewTextHandler(&out, &slog.HandlerOptions{Level: slog.LevelDebug}))}

	logger.Log(kgo.LogLevelError, "SASL refused", "broker", "b-1")
	logger.Log(kgo.LogLevelWarn, "metadata stale")

	if !strings.Contains(out.String(), `level=ERROR msg="SASL refused" broker=b-1`) || !strings.Contains(out.String(), "level=WARN") {
		t.Errorf("logged %q", out.String())
	}
	if logger.Level() != kgo.LogLevelWarn {
		t.Error("franz-go's chatty info logs should stay off")
	}
}
