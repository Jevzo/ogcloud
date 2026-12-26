package templateloader

import (
	"context"
	"errors"
	"io/fs"
	"strconv"
	"strings"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/savehold"
)

// holdPoll is how often the agent looks for the server's answer.
const holdPoll = 200 * time.Millisecond

// hold has the server beside the agent stop saving its worlds, written out first if asked, until the returned function is
// called. A server that does not answer, since it is still loading or lost its plugin, is read as it is.
func (a *Agent) hold(ctx context.Context, writeFirst bool) func() {
	id := strconv.FormatInt(time.Now().UnixNano(), 36)
	request := id
	if writeFirst {
		request += " " + savehold.WriteFirst
	}
	if err := writeState(a.Data, savehold.RequestFile, request); err != nil {
		a.Logger.Warn("the server cannot be asked to hold its saving back", "error", err)
		return func() {}
	}
	for range savehold.AnswerSeconds * int(time.Second/holdPoll) {
		answer, err := a.Data.ReadFile(savehold.AnswerFile)
		if err == nil && strings.TrimSpace(string(answer)) == id {
			return a.release
		}
		if a.Pause(ctx, holdPoll) != nil {
			return a.release
		}
	}
	a.Logger.Warn("the server did not hold its saving back; it is saved only if it leaves its files alone for long enough")
	return a.release
}

// release lets the server save again.
func (a *Agent) release() {
	if err := a.Data.Remove(savehold.RequestFile); err != nil && !errors.Is(err, fs.ErrNotExist) {
		a.Logger.Warn("the server holds its saving back for longer than it has to", "error", err)
	}
}
