// Package kafka connects the data plane to Kafka with franz-go (D-0109): SCRAM-SHA-512 over TLS like the
// control plane (D-0041), an idempotent producer for events, and broadcast consumers that let every
// replica see every record from its start on.
package kafka

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"log/slog"
	"time"

	"github.com/twmb/franz-go/pkg/kgo"
	"github.com/twmb/franz-go/pkg/sasl/scram"
	"google.golang.org/protobuf/proto"
)

const (
	lingerTime = 5 * time.Millisecond
	// A publish fails after this instead of retrying forever, so a Kafka outage never blocks a caller (D-0121).
	publishTimeout = 5 * time.Second
	// What waits for the brokers at most; whoever sends more waits too, instead of filling the memory.
	maxBufferedBytes = 32 << 20
)

// Settings reach the cluster as one service.
type Settings struct {
	Brokers  []string
	ClientID string
	// Empty for clusters without SASL, e.g. in tests.
	Username string
	Password string
	// Nil for plaintext.
	TLS *tls.Config
	// Receives franz-go's warnings and errors, e.g. refused logins or missing ACLs; nil drops them.
	Logger *slog.Logger
}

func (s Settings) options() []kgo.Opt {
	opts := []kgo.Opt{kgo.SeedBrokers(s.Brokers...), kgo.ClientID(s.ClientID)}
	if s.Logger != nil {
		opts = append(opts, kgo.WithLogger(clientLogger{s.Logger.With("component", "franz-go")}))
	}
	if s.Username != "" {
		opts = append(opts, kgo.SASL(scram.Auth{User: s.Username, Pass: s.Password}.AsSha512Mechanism()))
	}
	if s.TLS != nil {
		opts = append(opts, kgo.DialTLSConfig(s.TLS))
	}
	return opts
}

// Producer publishes Protobuf events; franz-go produces idempotently with acknowledgements from every
// in-sync replica.
type Producer struct {
	client *kgo.Client
}

// NewProducer connects lazily; the first publish reaches the brokers.
func NewProducer(s Settings) (*Producer, error) {
	client, err := kgo.NewClient(append(s.options(),
		kgo.ProducerLinger(lingerTime),
		kgo.RecordDeliveryTimeout(publishTimeout),
		kgo.MaxBufferedBytes(maxBufferedBytes),
		// Without it a record that may have reached a broker is waited for without limit. One that arrived after all is
		// a duplicate, which consumers drop by its event id.
		kgo.AllowIdempotentProduceCancellation(),
	)...)
	if err != nil {
		return nil, fmt.Errorf("kafka producer: %w", err)
	}
	return &Producer{client: client}, nil
}

// Publish sends event to topic under key and waits until the brokers stored it, at most publishTimeout.
func (p *Producer) Publish(ctx context.Context, topic, key string, event proto.Message) error {
	stored := make(chan error, 1)
	p.produce(ctx, topic, key, event, func(err error) { stored <- err })
	return <-stored
}

// Send publishes event without waiting, also when ctx ends meanwhile: events of one topic and key are stored in the order
// they were sent. lost hears of one that was not stored within publishTimeout; it must not block.
func (p *Producer) Send(ctx context.Context, topic, key string, event proto.Message, lost func(error)) {
	p.produce(context.WithoutCancel(ctx), topic, key, event, func(err error) {
		if err != nil {
			lost(err)
		}
	})
}

func (p *Producer) produce(ctx context.Context, topic, key string, event proto.Message, done func(error)) {
	name := event.ProtoReflect().Descriptor().FullName()
	value, err := proto.Marshal(event)
	if err != nil {
		done(fmt.Errorf("encode %s for %s: %w", name, topic, err))
		return
	}
	ctx, cancel := context.WithTimeout(ctx, publishTimeout)
	p.client.Produce(ctx, &kgo.Record{Topic: topic, Key: []byte(key), Value: value}, func(_ *kgo.Record, err error) {
		cancel()
		if err != nil {
			err = fmt.Errorf("publish %s with key %s to %s: %w", name, key, topic, err)
		}
		done(err)
	})
}

// Close stores what is still on its way, for at most publishTimeout, and disconnects.
func (p *Producer) Close() {
	ctx, cancel := context.WithTimeout(context.Background(), publishTimeout)
	defer cancel()
	// What is not stored by then was reported to its sender.
	_ = p.client.Flush(ctx)
	p.client.Close()
}

// Broadcast reads every partition of its topics, without a consumer group: joining one takes seconds, and one lost
// during an outage starts again at the end, so records would go unheard. The position is only kept in memory.
type Broadcast struct {
	client *kgo.Client
	logger *slog.Logger
}

// NewBroadcast consumes topics from now on, whenever the brokers first answer.
func NewBroadcast(s Settings, logger *slog.Logger, now func() time.Time, topics ...string) (*Broadcast, error) {
	client, err := kgo.NewClient(append(s.options(),
		kgo.ConsumeTopics(topics...),
		kgo.ConsumeStartOffset(kgo.NewOffset().AfterMilli(now().UnixMilli())),
		// Only after Kafka lost records; the default would hand over a minute of commands and moves again.
		kgo.ConsumeResetOffset(kgo.NewOffset().AtEnd()),
	)...)
	if err != nil {
		return nil, fmt.Errorf("kafka broadcast: %w", err)
	}
	return &Broadcast{client: client, logger: logger}, nil
}

// Run hands every record to handle until ctx ends. Fetch errors are logged and retried by franz-go.
func (b *Broadcast) Run(ctx context.Context, handle func(context.Context, *kgo.Record)) error {
	defer b.client.Close()
	for {
		fetches := b.client.PollFetches(ctx)
		if ctx.Err() != nil {
			return nil
		}
		if fetches.IsClientClosed() {
			return errors.New("kafka broadcast: client closed")
		}
		fetches.EachError(func(topic string, partition int32, err error) {
			b.logger.Warn("fetch failed", "topic", topic, "partition", partition, "error", err)
		})
		fetches.EachRecord(func(record *kgo.Record) { handle(ctx, record) })
	}
}

// clientLogger hands franz-go's warnings and errors to slog.
type clientLogger struct{ logger *slog.Logger }

func (l clientLogger) Level() kgo.LogLevel { return kgo.LogLevelWarn }

func (l clientLogger) Log(level kgo.LogLevel, message string, keyvals ...any) {
	severity := slog.LevelWarn
	switch level {
	case kgo.LogLevelError:
		severity = slog.LevelError
	case kgo.LogLevelInfo:
		severity = slog.LevelInfo
	case kgo.LogLevelDebug:
		severity = slog.LevelDebug
	}
	l.logger.Log(context.Background(), severity, message, keyvals...)
}
