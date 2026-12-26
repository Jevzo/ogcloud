package logging

import (
	"bytes"
	"log/slog"
	"strings"
	"testing"
	"time"
)

func TestAQuietLogRepeatsItselfOnceAMinute(t *testing.T) {
	var out bytes.Buffer
	now := time.Date(2026, 12, 25, 12, 0, 0, 0, time.UTC)
	quiet := NewQuiet(slog.New(slog.NewTextHandler(&out, nil)), func() time.Time { return now })

	for range 100 {
		quiet.Warn("s-1", "dropped")
	}
	quiet.Warn("s-2", "dropped")
	quiet.Warn("s-1", "refused")
	now = now.Add(time.Minute)
	quiet.Warn("s-1", "dropped")

	if got := strings.Count(out.String(), "\n"); got != 4 {
		t.Errorf("%d lines, want 4:\n%s", got, out.String())
	}
}
