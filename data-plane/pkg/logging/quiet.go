package logging

import (
	"log/slog"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/tokenbucket"
)

// quietRate lets a warning through once a minute.
var quietRate = tokenbucket.Limits{Burst: 1, PerSecond: 1 / time.Minute.Seconds()}

// Quiet warns about the same thing at most once a minute, since Loki takes 100 lines a second of a pod (D-0287) and one
// client's flood would push out everybody else's. The metrics count every time.
type Quiet struct {
	logger *slog.Logger
	lines  *tokenbucket.Buckets[string]
	now    func() time.Time
}

// NewQuiet logs to logger.
func NewQuiet(logger *slog.Logger, now func() time.Time) *Quiet {
	return &Quiet{logger: logger, lines: tokenbucket.NewBuckets[string](quietRate), now: now}
}

// Warn logs message unless it did so about subject within the last minute.
func (q *Quiet) Warn(subject, message string, args ...any) {
	if q.lines.Take(message+"\x00"+subject, q.now()) {
		q.logger.Warn(message, args...)
	}
}
