// Package notices lists the software an image, a package or a website carries, with the licence texts and notices that
// have to come along with it (D-0360).
package notices

import (
	"cmp"
	"errors"
	"fmt"
	"io"
	"slices"
	"strings"
)

// Component is one piece of software somebody else made.
type Component struct {
	Name    string
	Version string
	// Licenses are what its maker declares, SPDX expressions or names, to choose from; empty when only the text says it.
	Licenses []string
	Source   string
	// Texts are its licence files, Notices its NOTICE files, as they come with it.
	Texts   []string
	Notices []string
}

func (c Component) String() string {
	return strings.TrimSpace(c.Name + " " + c.Version)
}

const rule = "================================================================================"

// Write lists components, then each distinct text once with whom it belongs to. It fails on every component whose
// licence or text nobody knows, or whose licence is not one OgCloud may hand out.
func (k Known) Write(out io.Writer, components []Component) error {
	complete, err := k.complete(components)
	if err != nil {
		return err
	}
	texts := &numbered{}
	var list strings.Builder
	for _, c := range complete {
		fmt.Fprintf(&list, "%s\n  Licence: %s\n", c, strings.Join(c.Licenses, " OR "))
		if c.Source != "" {
			fmt.Fprintf(&list, "  Source: %s\n", c.Source)
		}
		fmt.Fprintf(&list, "  Texts: %s\n\n", strings.Join(texts.of(c, slices.Concat(c.Texts, c.Notices)), ", "))
	}
	if _, err := fmt.Fprintf(out, "Software of others that comes along (%d), each part under its own licence.\n"+
		"The numbers lead to the texts below.\n\n%s", len(complete), list.String()); err != nil {
		return fmt.Errorf("write the list: %w", err)
	}
	for i, text := range texts.all {
		if _, err := fmt.Fprintf(out, "%s\n[%d] %s\n%s\n\n%s\n\n", rule, i+1, strings.Join(text.users, ", "), rule, text.body); err != nil {
			return fmt.Errorf("write the texts: %w", err)
		}
	}
	return nil
}

// complete fills in what [Known] knows about components that bring less, sorted by name and each once.
func (k Known) complete(components []Component) ([]Component, error) {
	var problems []error
	byName := map[string]Component{}
	for _, c := range components {
		done, err := k.fill(c)
		if err != nil {
			problems = append(problems, fmt.Errorf("%s: %w", c, err))
			continue
		}
		key := c.String()
		if before, ok := byName[key]; ok {
			if !slices.Equal(before.Licenses, done.Licenses) {
				problems = append(problems, fmt.Errorf("%s: comes twice, once under %q and once under %q", c, before.Licenses, done.Licenses))
			}
			done.Texts = union(before.Texts, done.Texts)
			done.Notices = union(before.Notices, done.Notices)
		}
		byName[key] = done
	}
	if err := errors.Join(problems...); err != nil {
		return nil, err
	}
	complete := make([]Component, 0, len(byName))
	for _, c := range byName {
		complete = append(complete, c)
	}
	slices.SortFunc(complete, func(a, b Component) int { return cmp.Compare(a.String(), b.String()) })
	return complete, nil
}

func union(a, b []string) []string {
	all := slices.Clone(a)
	for _, text := range b {
		if !slices.Contains(all, text) {
			all = append(all, text)
		}
	}
	return all
}

// numbered gives each distinct text one number, whoever brings it.
type numbered struct {
	all    []numberedText
	places map[string]int
}

type numberedText struct {
	body  string
	users []string
}

func (n *numbered) of(c Component, texts []string) []string {
	if n.places == nil {
		n.places = map[string]int{}
	}
	numbers := make([]string, 0, len(texts))
	for _, text := range texts {
		body := tidy(text)
		// Makers wrap and indent the same licence differently.
		same := strings.Join(strings.Fields(body), " ")
		place, ok := n.places[same]
		if !ok {
			place = len(n.all)
			n.places[same] = place
			n.all = append(n.all, numberedText{body: body})
		}
		number := fmt.Sprintf("[%d]", place+1)
		if slices.Contains(numbers, number) {
			continue
		}
		numbers = append(numbers, number)
		n.all[place].users = append(n.all[place].users, c.String())
	}
	return numbers
}

// tidy leaves out what editors differ in: line ends, spaces behind them, empty lines around the text.
func tidy(text string) string {
	lines := strings.Split(strings.ReplaceAll(strings.TrimPrefix(text, "\ufeff"), "\r\n", "\n"), "\n")
	for i, line := range lines {
		lines[i] = strings.TrimRight(line, " \t\f")
	}
	return strings.Trim(strings.Join(lines, "\n"), "\n")
}
