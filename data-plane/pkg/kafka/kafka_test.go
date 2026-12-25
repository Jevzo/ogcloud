package kafka

import (
	"context"
	"fmt"
	"io"
	"log/slog"
	"strconv"
	"testing"
	"time"

	"github.com/twmb/franz-go/pkg/kgo"
	"google.golang.org/protobuf/proto"

	"github.com/jevzo/ogcloud/data-plane/internal/testdocker"
	"github.com/jevzo/ogcloud/data-plane/internal/testkafka"
	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
)

const (
	user     = "ogcloud-test"
	password = "s3cret-password"
	wait     = 30 * time.Second
	refusal  = 5 * time.Second
)

func TestEveryBroadcastHearsAllRecordsFromItsStartOnAndNoOldOnes(t *testing.T) {
	ctx := context.Background()
	// Kafka's own default, which the test broker shortens: a consumer group would hear nothing for its first 3 s.
	broker := testkafka.Start(t, map[string]string{"KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS": "3000"})
	settings := Settings{Brokers: broker.Addresses, ClientID: "gateway"}
	producer, err := NewProducer(settings)
	if err != nil {
		t.Fatalf("NewProducer: %v", err)
	}
	defer producer.Close()
	topic := "ogcloud.test.broadcast"
	broker.CreateTopic(t, topic)
	if err := producer.Publish(ctx, topic, "old", command("old")); err != nil {
		t.Fatalf("Publish: %v", err)
	}

	replicas := []chan string{listen(t, settings, topic), listen(t, settings, topic)}
	if err := producer.Publish(ctx, topic, "new", command("new")); err != nil {
		t.Fatalf("Publish: %v", err)
	}

	for i, replica := range replicas {
		select {
		case got := <-replica:
			if got != "new" {
				t.Errorf("replica %d heard %q first, want new", i, got)
			}
		case <-time.After(wait):
			t.Errorf("replica %d never heard the record published after its start", i)
		}
	}
}

func TestSentEventsArriveInOrderAlsoFromACallerThatIsGone(t *testing.T) {
	broker := testkafka.Start(t, nil)
	settings := Settings{Brokers: broker.Addresses, ClientID: "gateway"}
	producer, err := NewProducer(settings)
	if err != nil {
		t.Fatalf("NewProducer: %v", err)
	}
	topic := "ogcloud.test.sent"
	broker.CreateTopic(t, topic)
	heard := listen(t, settings, topic)
	ctx, cancel := context.WithCancel(context.Background())

	const events = 200
	for i := range events {
		producer.Send(ctx, topic, "player", command(strconv.Itoa(i)), func(err error) { t.Errorf("event %d: %v", i, err) })
	}
	// The session that sent them ended, and the gateway stops.
	cancel()
	producer.Close()

	for i := range events {
		select {
		case got := <-heard:
			if got != strconv.Itoa(i) {
				t.Fatalf("heard %q at place %d", got, i)
			}
		case <-time.After(wait):
			t.Fatalf("event %d never arrived", i)
		}
	}
}

func TestAPublishGivesUpOnABrokerThatStoppedAnswering(t *testing.T) {
	broker := testkafka.Start(t, nil)
	producer, err := NewProducer(Settings{Brokers: broker.Addresses, ClientID: "gateway"})
	if err != nil {
		t.Fatalf("NewProducer: %v", err)
	}
	defer producer.Close()
	topic := "ogcloud.test.frozen"
	broker.CreateTopic(t, topic)
	if err := producer.Publish(context.Background(), topic, "k", command("before")); err != nil {
		t.Fatalf("Publish: %v", err)
	}
	testdocker.Freeze(t, broker.Container)
	started := time.Now()

	err = producer.Publish(context.Background(), topic, "k", command("lost"))

	if took := time.Since(started); err == nil || took > 2*publishTimeout {
		t.Errorf("Publish = %v after %v", err, took)
	}
}

func TestScramCredentialsAreRequired(t *testing.T) {
	// The host-facing listener speaks SASL with SCRAM; the broker and controller listeners stay internal.
	broker := testkafka.Start(t, map[string]string{
		"KAFKA_LISTENER_SECURITY_PROTOCOL_MAP":                             "BROKER:PLAINTEXT,PLAINTEXT:SASL_PLAINTEXT,CONTROLLER:PLAINTEXT",
		"KAFKA_SASL_ENABLED_MECHANISMS":                                    "SCRAM-SHA-512",
		"KAFKA_LISTENER_NAME_PLAINTEXT_SCRAM___SHA___512_SASL_JAAS_CONFIG": "org.apache.kafka.common.security.scram.ScramLoginModule required;",
	})
	// Created over the internal listener, as Strimzi's user operator would.
	broker.Exec(t, "kafka-configs.sh", "--alter", "--add-config", fmt.Sprintf("SCRAM-SHA-512=[password=%s]", password),
		"--entity-type", "users", "--entity-name", user)
	broker.CreateTopic(t, "ogcloud.test.scram")

	for _, tt := range []struct {
		password string
		ok       bool
	}{{password, true}, {"wrong", false}} {
		producer, err := NewProducer(Settings{Brokers: broker.Addresses, ClientID: "gateway", Username: user, Password: tt.password})
		if err != nil {
			t.Fatalf("NewProducer: %v", err)
		}
		// A refused login is retried until the deadline, so the wrong password gets a short one.
		timeout := wait
		if !tt.ok {
			timeout = refusal
		}
		ctx, cancel := context.WithTimeout(context.Background(), timeout)
		err = producer.Publish(ctx, "ogcloud.test.scram", "k", command("k"))
		cancel()
		producer.Close()
		if (err == nil) != tt.ok {
			t.Errorf("password %q: publish error %v", tt.password, err)
		}
	}
}

// listen starts a broadcast and returns the server ids of the commands it receives.
func listen(t *testing.T, settings Settings, topic string) chan string {
	t.Helper()
	broadcast, err := NewBroadcast(settings, quiet(), time.Now, topic)
	if err != nil {
		t.Fatalf("NewBroadcast: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	heard := make(chan string, 100)
	done := make(chan error, 1)
	go func() {
		done <- broadcast.Run(ctx, func(_ context.Context, record *kgo.Record) {
			received := &eventsv1.ServerCommand{}
			if err := proto.Unmarshal(record.Value, received); err != nil {
				t.Errorf("decode: %v", err)
			}
			heard <- received.GetServerId()
		})
	}()
	t.Cleanup(func() {
		cancel()
		if err := <-done; err != nil {
			t.Errorf("Run: %v", err)
		}
	})
	return heard
}

func command(serverID string) proto.Message {
	return &eventsv1.ServerCommand{ServerId: serverID}
}

func quiet() *slog.Logger { return slog.New(slog.NewTextHandler(io.Discard, nil)) }
