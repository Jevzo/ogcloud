// Package backup copies template versions into the backup target and back (D-0166). Versions are immutable (D-0042), so a
// key that exists with the same size is already copied. One is an archive, or a list of parts (D-0323), whose parts are
// copied before it, so a list that is there is complete.
package backup

import (
	"errors"
	"path"
	"slices"
	"sort"
	"time"
)

// ErrSourceLost fails a run whose data bucket holds none of the copied versions: an emptied or wrongly configured
// bucket must not prune the copies a restore would need (D-0186). Versions it does hold are still copied (D-0298).
var ErrSourceLost = errors.New("the data bucket lists none of the copied template versions; no copy was marked or deleted")

// Object is one stored version.
type Object struct {
	Key      string
	Size     int64
	Modified time.Time
}

// Plan is what one run does with the copies: mark those whose source just went with the time, delete others with
// their marks, and drop marks because their source came back or their copy is gone.
type Plan struct {
	Mark   []string
	Prune  []string
	Unmark []string
}

// PlanPrune prunes a copy once its source has been gone for longer than retention, timed from the mark the first run
// without the source left (D-0043, D-0186), and a background save's once its group has a newer one's, or a backup every
// hour would keep two weeks of a busy world's changes (D-0323). marks are keyed by the copy they mark, and background
// has the copies of background saves.
func PlanPrune(source, target, marks []Object, background map[string]bool, now time.Time, retention time.Duration) Plan {
	var plan Plan
	kept, copies, marked := byKey(source), byKey(target), byKey(marks)
	newest := newestByGroup(target, background)
	for _, copied := range target {
		if _, ok := kept[copied.Key]; ok {
			continue
		}
		mark, ok := marked[copied.Key]
		switch {
		case background[copied.Key] && copied.Key != newest[groupOf(copied.Key)]:
			plan.Prune = append(plan.Prune, copied.Key)
		case !ok:
			plan.Mark = append(plan.Mark, copied.Key)
		case now.Sub(mark.Modified) > retention:
			plan.Prune = append(plan.Prune, copied.Key)
		}
	}
	for _, mark := range marks {
		_, back := kept[mark.Key]
		_, copied := copies[mark.Key]
		if back || !copied {
			plan.Unmark = append(plan.Unmark, mark.Key)
		}
	}
	sort.Strings(plan.Mark)
	sort.Strings(plan.Prune)
	sort.Strings(plan.Unmark)
	return plan
}

// newestByGroup names each group's newest background save: ids sort by when they were made (D-0064).
func newestByGroup(target []Object, background map[string]bool) map[string]string {
	newest := map[string]string{}
	for _, copied := range target {
		if group := groupOf(copied.Key); background[copied.Key] && copied.Key > newest[group] {
			newest[group] = copied.Key
		}
	}
	return newest
}

// sourceLost tells whether source looks like a bucket that lost what copies came from. Background saves replace each
// other, so theirs may all have gone while the server that makes them is well.
func sourceLost(source, copies []Object, background map[string]bool) bool {
	if len(copies) == 0 || anyIn(copies, byKey(source)) {
		return false
	}
	return len(source) == 0 || slices.ContainsFunc(copies, func(copied Object) bool { return !background[copied.Key] })
}

// Missing are the keys of from that to lacks.
func Missing(from, to []Object) []string {
	present := byKey(to)
	var keys []string
	for _, object := range from {
		if copied, ok := present[object.Key]; !ok || copied.Size != object.Size {
			keys = append(keys, object.Key)
		}
	}
	sort.Strings(keys)
	return keys
}

// groupOf is the group whose version key is.
func groupOf(key string) string { return path.Base(path.Dir(key)) }

func anyIn(objects []Object, index map[string]Object) bool {
	return slices.ContainsFunc(objects, func(object Object) bool {
		_, ok := index[object.Key]
		return ok
	})
}

func byKey(objects []Object) map[string]Object {
	index := make(map[string]Object, len(objects))
	for _, object := range objects {
		index[object.Key] = object
	}
	return index
}
