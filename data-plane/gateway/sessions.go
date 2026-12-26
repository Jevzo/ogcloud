package gateway

import (
	"context"
	"errors"
	"sync"

	eventsv1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/events/v1"
	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
)

var (
	// ErrSlowNode ends a session whose node reads too slowly; it would otherwise hold up the others.
	ErrSlowNode = errors.New("the node fell too far behind")
	// ErrReplaced ends a session when the same node connects again.
	ErrReplaced = errors.New("replaced by a newer session")
	// ErrStopping ends every session of a gateway that stops, so its nodes move to another replica at once.
	ErrStopping = errors.New("the gateway is stopping")
)

// Session is one node's open stream. Messages for it are queued and sent by the stream's own goroutine.
type Session struct {
	Peer     Peer
	NodeType eventsv1.NodeType

	out        chan *nodev1.SessionResponse
	cancel     context.CancelCauseFunc
	live       liveChannels
	deliveries pendingDeliveries
	// Holds a slot for each move that waits for its player to show on this backend.
	arrivals chan struct{}
}

func newSession(peer Peer, hello *nodev1.Hello, queueSize int, cancel context.CancelCauseFunc) *Session {
	return &Session{
		Peer:     peer,
		NodeType: hello.GetNodeType(),
		out:      make(chan *nodev1.SessionResponse, queueSize),
		cancel:   cancel,
		arrivals: make(chan struct{}, maxArrivals),
	}
}

// Send queues message without blocking; a full queue disconnects the node instead.
func (s *Session) Send(message *nodev1.SessionResponse) bool {
	select {
	case s.out <- message:
		return true
	default:
		s.cancel(ErrSlowNode)
		return false
	}
}

// offer is Send for what may get lost: it leaves half of the queue to everything else, whose loss ends the session.
func (s *Session) offer(message *nodev1.SessionResponse) bool {
	return len(s.out) < cap(s.out)/2 && s.Send(message)
}

// isNode is true for proxies and backends, the sessions that run game code.
func (s *Session) isNode() bool {
	return s.NodeType == eventsv1.NodeType_NODE_TYPE_PROXY || s.NodeType == eventsv1.NodeType_NODE_TYPE_BACKEND
}

func (s *Session) gameLabels() []string {
	return []string{s.Peer.ServerID, s.Peer.GroupID, nodeTypeLabel(s.NodeType)}
}

type sessionKey struct {
	serverID string
	nodeType eventsv1.NodeType
}

// Registry holds the sessions this replica serves, one per server and node type.
type Registry struct {
	mu       sync.RWMutex
	sessions map[sessionKey]*Session
	closed   bool
}

// NewRegistry returns an empty registry.
func NewRegistry() *Registry {
	return &Registry{sessions: map[sessionKey]*Session{}}
}

// Add registers session and ends the one it replaces, e.g. after a reconnect.
func (r *Registry) Add(session *Session) {
	key := sessionKey{session.Peer.ServerID, session.NodeType}
	r.mu.Lock()
	previous := r.sessions[key]
	r.sessions[key] = session
	closed := r.closed
	r.mu.Unlock()
	if previous != nil {
		previous.cancel(ErrReplaced)
	}
	if closed {
		session.cancel(ErrStopping)
	}
}

// Close ends every session, and each one added later, with ErrStopping.
func (r *Registry) Close() {
	r.mu.Lock()
	r.closed = true
	r.mu.Unlock()
	for _, session := range r.All() {
		session.cancel(ErrStopping)
	}
}

// Remove forgets session unless a newer one replaced it, and reports whether it did.
func (r *Registry) Remove(session *Session) bool {
	key := sessionKey{session.Peer.ServerID, session.NodeType}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.sessions[key] != session {
		return false
	}
	delete(r.sessions, key)
	return true
}

// WhileCurrent runs act if session is the current one for its server and node type; Remove waits until it is done.
func (r *Registry) WhileCurrent(session *Session, act func()) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if r.sessions[sessionKey{session.Peer.ServerID, session.NodeType}] == session {
		act()
	}
}

// Get returns the session of a server's node type.
func (r *Registry) Get(serverID string, nodeType eventsv1.NodeType) (*Session, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	session, ok := r.sessions[sessionKey{serverID, nodeType}]
	return session, ok
}

// All returns the current sessions.
func (r *Registry) All() []*Session {
	return r.Select(func(*Session) bool { return true })
}

// Select returns the current sessions that match.
func (r *Registry) Select(match func(*Session) bool) []*Session {
	r.mu.RLock()
	defer r.mu.RUnlock()
	var sessions []*Session
	for _, session := range r.sessions {
		if match(session) {
			sessions = append(sessions, session)
		}
	}
	return sessions
}
