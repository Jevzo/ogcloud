package gateway

import (
	"errors"
	"regexp"
	"sync"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/livechannels"
	"github.com/jevzo/ogcloud/data-plane/pkg/nodeerrors"
	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

// Live-channel limits (D-0116) come from contracts/live-channels.yaml, shared with the node integrations.
const (
	maxLiveSubscriptions = livechannels.MaxSubscriptions
	maxLivePayloadBytes  = livechannels.MaxPayloadBytes
	maxLiveTypeIDLength  = livechannels.MaxTypeIdLength
)

var livePublishes = tokenbucket.Limits{Burst: livechannels.PublishesPerSecond, PerSecond: livechannels.PublishesPerSecond}

var liveChannelName = regexp.MustCompile(livechannels.ChannelPattern)

var (
	errLiveChannelName  = errors.New("invalid_channel")
	errLiveSubscribers  = errors.New("too_many_subscriptions")
	errLivePayload      = errors.New("payload_too_large")
	errLiveTypeID       = errors.New("invalid_type_id")
	errLivePublishLimit = errors.New(nodeerrors.RateLimited)
)

// liveChannels are a session's subscriptions and its publish budget.
type liveChannels struct {
	mu         sync.Mutex
	subscribed map[string]struct{}
	publishes  tokenbucket.Bucket
}

func (l *liveChannels) subscribe(channel string, on bool) error {
	if !liveChannelName.MatchString(channel) {
		return errLiveChannelName
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if !on {
		delete(l.subscribed, channel)
		return nil
	}
	if l.subscribed == nil {
		l.subscribed = map[string]struct{}{}
	}
	if _, ok := l.subscribed[channel]; !ok && len(l.subscribed) >= maxLiveSubscriptions {
		return errLiveSubscribers
	}
	l.subscribed[channel] = struct{}{}
	return nil
}

func (l *liveChannels) has(channel string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	_, ok := l.subscribed[channel]
	return ok
}

// admit checks a publish against the limits and spends one token.
func (l *liveChannels) admit(channel, typeID string, payload []byte, now time.Time) error {
	switch {
	case !liveChannelName.MatchString(channel):
		return errLiveChannelName
	case typeID == "" || len(typeID) > maxLiveTypeIDLength:
		return errLiveTypeID
	case len(payload) > maxLivePayloadBytes:
		return errLivePayload
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.publishes.Take(livePublishes, now) {
		return errLivePublishLimit
	}
	return nil
}
