package backup

import (
	"bytes"
	"context"
	"errors"
	"fmt"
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
)

// copier copies versions from one bucket to the other.
type copier struct {
	from, to *Bucket
	// The parts that `to` holds of the group at hand; versions come group by group.
	group string
	held  map[templateparts.Sum]bool
}

// copyAll returns how many of the sorted keys it copied. It goes on past one that cannot be copied, so that one never
// keeps the others from being backed up.
func copyAll(ctx context.Context, keys []string, from, to *Bucket) (int, error) {
	versions := copier{from: from, to: to}
	copied := 0
	var failures []error
	for _, key := range keys {
		if ctx.Err() != nil {
			failures = append(failures, ctx.Err())
			break
		}
		done, err := versions.copy(ctx, key)
		if err != nil {
			failures = append(failures, err)
			continue
		}
		if done {
			copied++
		}
	}
	if len(failures) == 0 {
		return copied, nil
	}
	reasons := errors.Join(failures[:min(len(failures), namedFailures)]...)
	return copied, fmt.Errorf("%d of %d template versions copied: %w", copied, len(keys), reasons)
}

// copy returns whether key was still there.
func (c *copier) copy(ctx context.Context, key string) (bool, error) {
	if !isList(key) {
		return true, c.from.copyTo(ctx, key, c.to)
	}
	content, err := c.from.read(ctx, key, templateobjects.MaxManifestBytes)
	if errors.Is(err, errNotStored) {
		// A background save goes once the next one is there, so one that was listed may be gone by its turn.
		return false, nil
	}
	if err != nil {
		return false, err
	}
	version, err := templateparts.Read(bytes.NewReader(content))
	if err != nil {
		return false, fmt.Errorf("read %s: %w", key, err)
	}
	if err := c.copyParts(ctx, groupOf(key), version); err != nil {
		return false, fmt.Errorf("copy the parts of %s: %w", key, err)
	}
	return true, c.to.put(ctx, key, content)
}

func (c *copier) copyParts(ctx context.Context, group string, version templateparts.Version) error {
	if c.held == nil || c.group != group {
		held, err := partsOf(ctx, c.to, group)
		if err != nil {
			return err
		}
		c.group, c.held = group, held
	}
	missing := map[templateparts.Sum]bool{}
	for _, part := range version.Parts {
		if !c.held[part.Sum] {
			missing[part.Sum] = true
		}
	}
	sums := slices.Collect(maps.Keys(missing))
	err := parallel.Each(ctx, partsAtOnce, len(sums), func(ctx context.Context, i int) error {
		return c.from.copyTo(ctx, templateparts.Key(group, sums[i]), c.to)
	})
	if err != nil {
		return err //nolint:wrapcheck // it names the part; the caller names the version.
	}
	maps.Copy(c.held, missing)
	return nil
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
func backgroundSaves(ctx context.Context, target *Bucket, source, copies []Object) (map[string]bool, error) {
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
		version, err := readList(ctx, target, copied.Key)
		if err != nil {
			return nil, err
		}
		if version.Background {
			background[copied.Key] = true
		}
	}
	return background, nil
}

// pruneParts deletes the parts that no list of theirs names any more, in the groups that just lost a version and in
// those that have none left.
func pruneParts(ctx context.Context, target *Bucket, pruned []string) error {
	left, err := target.List(ctx, templateobjects.Prefix)
	if err != nil {
		return err
	}
	lists := map[string][]string{}
	for _, copied := range left {
		if isList(copied.Key) {
			lists[groupOf(copied.Key)] = append(lists[groupOf(copied.Key)], copied.Key)
		}
	}
	groups, err := target.folders(ctx, templateobjects.PartsPrefix)
	if err != nil {
		return err
	}
	for _, group := range groups {
		lost := slices.ContainsFunc(pruned, func(key string) bool { return groupOf(key) == group })
		if !lost && len(lists[group]) > 0 {
			continue
		}
		if err := prunePartsOf(ctx, target, group, lists[group]); err != nil {
			return err
		}
	}
	return nil
}

func prunePartsOf(ctx context.Context, target *Bucket, group string, lists []string) error {
	unnamed, err := partsOf(ctx, target, group)
	if err != nil {
		return err
	}
	for _, list := range lists {
		version, err := readList(ctx, target, list)
		if err != nil {
			return err
		}
		for _, part := range version.Parts {
			delete(unnamed, part.Sum)
		}
	}
	keys := make([]string, 0, len(unnamed))
	for sum := range unnamed {
		keys = append(keys, templateparts.Key(group, sum))
	}
	return target.delete(ctx, keys)
}

func readList(ctx context.Context, bucket *Bucket, key string) (templateparts.Version, error) {
	content, err := bucket.read(ctx, key, templateobjects.MaxManifestBytes)
	if err != nil {
		return templateparts.Version{}, err
	}
	version, err := templateparts.Read(bytes.NewReader(content))
	if err != nil {
		return templateparts.Version{}, fmt.Errorf("read %s: %w", key, err)
	}
	return version, nil
}

func isList(key string) bool { return strings.HasSuffix(key, templateobjects.ManifestSuffix) }
