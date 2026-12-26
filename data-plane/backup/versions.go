package backup

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"maps"
	"slices"
	"strings"

	"github.com/jevzo/ogcloud/data-plane/pkg/parallel"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
	"github.com/jevzo/ogcloud/data-plane/pkg/templateparts"
)

const (
	// namedFailures is how many versions that could not be copied an error names.
	namedFailures = 5
	// partsAtOnce are copied side by side, each held in memory.
	partsAtOnce = 8
	// passes is how often a group's parts are looked through: once more after every one that copied something, since
	// a cleanup may take what no version named until then, or that failed.
	passes = 3
)

// copier copies versions from one bucket to the other.
type copier struct {
	from, to *Bucket
	logger   *slog.Logger
	// bringsBack is set where from is the backup: what it lacks of a version nobody has, so waiting brings nothing.
	bringsBack bool
}

// copyAll copies what `to` lacks of the versions in `from` and returns how many versions that were. It goes on past one
// that cannot be copied, so that one never keeps the others from being backed up.
func (c copier) copyAll(ctx context.Context, versions, present []Object) (int, error) {
	missing := map[string]bool{}
	for _, key := range Missing(versions, present) {
		missing[key] = true
	}
	copied := 0
	var failures []error
	lists := map[string][]string{}
	for _, version := range versions {
		switch {
		case isList(version.Key):
			lists[groupOf(version.Key)] = append(lists[groupOf(version.Key)], version.Key)
		case missing[version.Key]:
			if err := c.from.copyTo(ctx, version.Key, c.to); err != nil {
				failures = append(failures, err)
				continue
			}
			copied++
		}
	}
	for _, group := range slices.Sorted(maps.Keys(lists)) {
		done, failed := c.copyLists(ctx, group, lists[group], missing)
		copied += done
		failures = append(failures, failed...)
	}
	if len(failures) == 0 {
		return copied, nil
	}
	reasons := errors.Join(failures[:min(len(failures), namedFailures)]...)
	return copied, fmt.Errorf("%d of %d template versions could not be copied: %w", len(failures), len(versions), reasons)
}

// copyLists copies the parts any of a group's lists needs, also of one that is there already: a list tells what a version
// is made of, not that all of it is stored.
func (c copier) copyLists(ctx context.Context, group string, lists []string, missing map[string]bool) (int, []error) {
	copied := map[string]bool{}
	var failures []error
	for range passes {
		held, err := partsOf(ctx, c.to, group)
		if err != nil {
			return len(copied), append(failures, err)
		}
		failures = nil
		again := false
		for _, list := range lists {
			lacking := missing[list] && !copied[list]
			changed, err := c.copyList(ctx, list, held, lacking)
			if err != nil {
				failures = append(failures, err)
				// What it stored stays, so another pass has less to do.
				again = true
				continue
			}
			if changed && lacking {
				copied[list] = true
			}
			again = again || changed
		}
		if !again {
			break
		}
	}
	return len(copied), failures
}

// copyList stores the parts of list that held lacks, then the list itself where it is lacking, and returns whether there
// was anything to store.
func (c copier) copyList(ctx context.Context, list string, held map[templateparts.Sum]bool, lacking bool) (bool, error) {
	content, err := c.from.read(ctx, list, templateobjects.MaxManifestBytes)
	if errors.Is(err, errNotStored) {
		// A background save goes once the next one is there, so one that was listed may be gone by its turn.
		return false, nil
	}
	if err != nil {
		return false, err
	}
	named, _, err := templateparts.PartsIn(content)
	if err != nil {
		// No server starts from it. Anything in a server's pod may store one, which must not fail every run.
		c.logger.Warn("left out a version whose list cannot be read", slog.String("list", list), slog.Any("error", err))
		return false, nil
	}
	maps.DeleteFunc(named, func(sum templateparts.Sum, _ bool) bool { return held[sum] })
	sums := slices.Collect(maps.Keys(named))
	err = parallel.Each(ctx, partsAtOnce, len(sums), func(ctx context.Context, i int) error {
		return c.from.copyTo(ctx, templateparts.Key(groupOf(list), sums[i]), c.to)
	})
	if errors.Is(err, errNotStored) {
		if _, listErr := c.from.read(ctx, list, templateobjects.MaxManifestBytes); errors.Is(listErr, errNotStored) {
			return false, nil
		}
		if c.bringsBack {
			c.logger.Warn("left out a version that the backup has only in part", slog.String("list", list), slog.Any("error", err))
			return false, nil
		}
	}
	if err != nil {
		return false, fmt.Errorf("copy the parts of %s: %w", list, err)
	}
	maps.Copy(held, named)
	if !lacking {
		if len(sums) > 0 {
			c.logger.Warn("stored parts that a copied version lacked", slog.String("list", list), slog.Int("parts", len(sums)))
		}
		return len(sums) > 0, nil
	}
	return true, c.to.put(ctx, list, content)
}

func partsOf(ctx context.Context, bucket *Bucket, group string) (map[templateparts.Sum]bool, error) {
	parts := map[templateparts.Sum]bool{}
	err := bucket.names(ctx, templateparts.GroupPrefix(group), func(name string) {
		if sum, err := templateparts.ParseSum(name); err == nil {
			parts[sum] = true
		}
	})
	return parts, err
}

// backgroundSaves returns which copies are background saves, for the groups that have one whose source is gone; nobody
// asks about the others.
func (t Templates) backgroundSaves(ctx context.Context, source, copies []Object) (map[string]bool, error) {
	kept := byKey(source)
	groups := map[string]bool{}
	for _, copied := range copies {
		if _, ok := kept[copied.Key]; !ok {
			groups[groupOf(copied.Key)] = true
		}
	}
	background := map[string]bool{}
	for _, copied := range copies {
		if !isList(copied.Key) || !groups[groupOf(copied.Key)] {
			continue
		}
		_, inBackground, err := readList(ctx, t.Target, copied.Key)
		// One that cannot be read stays for the retention, like any other version.
		if err != nil && !errors.Is(err, templateparts.ErrManifest) {
			return nil, err
		}
		if err == nil && inBackground {
			background[copied.Key] = true
		}
	}
	return background, nil
}

// unfinishedGroups are those of which a list in source has no copy yet. Nothing names the parts copied for that one so
// far, so while it lacks, no part of the group is pruned, or the first copy of a large world would never be done.
func unfinishedGroups(source, copies []Object) map[string]bool {
	unfinished := map[string]bool{}
	for _, key := range Missing(source, copies) {
		if isList(key) {
			unfinished[groupOf(key)] = true
		}
	}
	return unfinished
}

// pruneParts deletes the parts that no list of theirs names any more, in the groups that just lost a version and in
// those that have none left, but for the unfinished ones.
func (t Templates) pruneParts(ctx context.Context, unfinished map[string]bool, pruned []string) error {
	left, err := t.Target.List(ctx, templateobjects.Prefix)
	if err != nil {
		return err
	}
	lists := map[string][]string{}
	for _, copied := range left {
		if isList(copied.Key) {
			lists[groupOf(copied.Key)] = append(lists[groupOf(copied.Key)], copied.Key)
		}
	}
	groups, err := t.Target.folders(ctx, templateobjects.PartsPrefix)
	if err != nil {
		return err
	}
	for _, group := range groups {
		lost := slices.ContainsFunc(pruned, func(key string) bool { return groupOf(key) == group })
		if unfinished[group] || !lost && len(lists[group]) > 0 {
			continue
		}
		if err := t.prunePartsOf(ctx, group, lists[group]); err != nil {
			return err
		}
	}
	return nil
}

func (t Templates) prunePartsOf(ctx context.Context, group string, lists []string) error {
	unnamed, err := partsOf(ctx, t.Target, group)
	if err != nil {
		return err
	}
	for _, list := range lists {
		named, _, err := readList(ctx, t.Target, list)
		if errors.Is(err, templateparts.ErrManifest) {
			// Its version may come from a newer OgCloud, which knows what it needs.
			t.Logger.Warn("kept every part of a group with a list that cannot be read", slog.String("list", list), slog.Any("error", err))
			return nil
		}
		if err != nil {
			return err
		}
		for sum := range named {
			delete(unnamed, sum)
		}
	}
	keys := make([]string, 0, len(unnamed))
	for sum := range unnamed {
		keys = append(keys, templateparts.Key(group, sum))
	}
	return t.Target.delete(ctx, keys)
}

// readList returns the parts a stored list names and whether it is a background save's.
func readList(ctx context.Context, bucket *Bucket, key string) (map[templateparts.Sum]bool, bool, error) {
	content, err := bucket.read(ctx, key, templateobjects.MaxManifestBytes)
	if err != nil {
		return nil, false, err
	}
	named, background, err := templateparts.PartsIn(content)
	if err != nil {
		return nil, false, fmt.Errorf("read %s: %w", key, err)
	}
	return named, background, nil
}

func isList(key string) bool { return strings.HasSuffix(key, templateobjects.ManifestSuffix) }
