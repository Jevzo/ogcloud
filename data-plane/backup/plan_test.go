package backup

import (
	"reflect"
	"slices"
	"testing"
	"time"
)

func TestMissingAreTheVersionsNotCopiedYet(t *testing.T) {
	for _, test := range []struct {
		name     string
		from, to []Object
		want     []string
	}{
		{"an empty target lacks everything", []Object{{Key: "templates/b", Size: 2}, {Key: "templates/a", Size: 1}}, nil,
			[]string{"templates/a", "templates/b"}},
		{"a copy is not made twice", []Object{{Key: "templates/a", Size: 1}, {Key: "templates/b", Size: 1}},
			[]Object{{Key: "templates/a", Size: 1}, {Key: "templates/c", Size: 1}}, []string{"templates/b"}},
		{"a copy of another size is made again", []Object{{Key: "templates/a", Size: 2}}, []Object{{Key: "templates/a", Size: 1}},
			[]string{"templates/a"}},
	} {
		t.Run(test.name, func(t *testing.T) {
			if got := Missing(test.from, test.to); !slices.Equal(got, test.want) {
				t.Errorf("Missing = %v, want %v", got, test.want)
			}
		})
	}
}

func TestPlanPrune(t *testing.T) {
	now := time.Date(2026, 11, 9, 3, 30, 0, 0, time.UTC)
	retention := 14 * 24 * time.Hour
	old := now.Add(-15 * 24 * time.Hour)
	recent := now.Add(-time.Hour)
	const a, b, c, z = "templates/smp/a", "templates/smp/b", "templates/smp/c", "templates/smp/z"
	const other = "templates/lobby/a"
	at := func(modified time.Time, keys ...string) []Object {
		objects := make([]Object, 0, len(keys))
		for _, key := range keys {
			objects = append(objects, Object{key, 1, modified})
		}
		return objects
	}
	for _, test := range []struct {
		name                  string
		source, target, marks []Object
		background            []string
		want                  Plan
	}{
		{"copies with a source are left alone", at(recent, a), at(old, a), nil, nil, Plan{}},
		{"an old copy whose source just went is marked, not pruned", at(recent, a), at(old, a, b), nil, nil,
			Plan{Mark: []string{b}}},
		{"a copy stays while its mark is within retention", at(recent, a), at(old, a, b), at(recent, b), nil, Plan{}},
		{"a copy goes once its mark is past retention", at(recent, a), at(old, a, c, b), at(old, c, b), nil,
			Plan{Prune: []string{b, c}}},
		{"a mark is dropped when its source comes back", at(recent, a), at(old, a), at(old, a), nil,
			Plan{Unmark: []string{a}}},
		{"a mark without its copy is dropped", at(recent, a), at(old, a), at(old, z), nil, Plan{Unmark: []string{z}}},
		{"a background save goes as soon as a newer one is copied", at(recent, c), at(recent, a, b, c), at(recent, a),
			[]string{a, c}, Plan{Mark: []string{b}, Prune: []string{a}}},
		{"a group's last background save stays for the retention", at(recent, c), at(recent, a, b, c, other), nil,
			[]string{a, b, other}, Plan{Mark: []string{other, b}, Prune: []string{a}}},
	} {
		t.Run(test.name, func(t *testing.T) {
			got := PlanPrune(test.source, test.target, test.marks, setOf(test.background), now, retention)
			if !reflect.DeepEqual(got, test.want) {
				t.Errorf("PlanPrune = %+v, want %+v", got, test.want)
			}
		})
	}
}

// An emptied or lost data bucket is what backups exist for, so it must never prune them (D-0186).
func TestASourceIsLostWithoutAnyCopiedVersion(t *testing.T) {
	objects := func(keys ...string) []Object {
		var listed []Object
		for _, key := range keys {
			listed = append(listed, Object{Key: key})
		}
		return listed
	}
	for _, test := range []struct {
		name           string
		source, copies []Object
		background     []string
		want           bool
	}{
		{"nothing copied yet", nil, nil, nil, false},
		{"one of the copies has its source", objects("a", "c"), objects("a", "b"), nil, false},
		{"an empty source", nil, objects("a", "b"), nil, true},
		// Every template may have been replaced between two runs, and nobody can tell (D-0298).
		{"only other versions", objects("c"), objects("a", "b"), nil, true},
		{"an empty source of background saves", nil, objects("a"), []string{"a"}, true},
		{"a background save replaced by the next one", objects("c"), objects("a", "b"), []string{"a", "b"}, false},
		{"a stop's save gone with the background ones", objects("c"), objects("a", "b"), []string{"b"}, true},
	} {
		t.Run(test.name, func(t *testing.T) {
			if got := sourceLost(test.source, test.copies, setOf(test.background)); got != test.want {
				t.Errorf("sourceLost = %v, want %v", got, test.want)
			}
		})
	}
}

func setOf(keys []string) map[string]bool {
	set := map[string]bool{}
	for _, key := range keys {
		set[key] = true
	}
	return set
}
