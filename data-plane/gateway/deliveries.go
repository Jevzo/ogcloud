package gateway

import (
	"maps"
	"slices"
	"sync"
	"time"
)

// deliveryKind names what a delivery asks of a node, for metrics and logs.
type deliveryKind string

const (
	deliveryTransfer     deliveryKind = "transfer"
	deliveryCommand      deliveryKind = "command"
	deliveryLinkCode     deliveryKind = "link_code"
	deliveryPushTemplate deliveryKind = "push_template"
	deliveryAdminOutcome deliveryKind = "admin_outcome"
)

type pendingDelivery struct {
	id       string
	kind     deliveryKind
	deadline time.Time
}

// pendingDeliveries are the deliveries a node has not answered yet.
type pendingDeliveries struct {
	mu     sync.Mutex
	byID   map[string]pendingDelivery
	closed bool
}

// add is false once the session ended: nobody will answer.
func (p *pendingDeliveries) add(delivery pendingDelivery) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.closed {
		return false
	}
	if p.byID == nil {
		p.byID = map[string]pendingDelivery{}
	}
	p.byID[delivery.id] = delivery
	return true
}

// close returns what stayed unanswered; nothing more is added.
func (p *pendingDeliveries) close() []pendingDelivery {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.closed = true
	unanswered := slices.Collect(maps.Values(p.byID))
	p.byID = nil
	return unanswered
}

// take removes and returns the delivery a result answers.
func (p *pendingDeliveries) take(id string) (pendingDelivery, bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delivery, ok := p.byID[id]
	delete(p.byID, id)
	return delivery, ok
}

// expire removes and returns the deliveries whose deadline passed before now.
func (p *pendingDeliveries) expire(now time.Time) []pendingDelivery {
	p.mu.Lock()
	defer p.mu.Unlock()
	var expired []pendingDelivery
	for id, delivery := range p.byID {
		if delivery.deadline.Before(now) {
			expired = append(expired, delivery)
			delete(p.byID, id)
		}
	}
	return expired
}
