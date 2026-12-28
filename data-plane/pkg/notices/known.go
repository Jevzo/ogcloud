package notices

import (
	"embed"
	"errors"
	"fmt"
	"path"
	"slices"
	"strings"

	"github.com/jevzo/ogcloud/data-plane/pkg/strictyaml"
)

//go:embed known.yaml texts
var files embed.FS

// Known is what known.yaml says: the licences OgCloud may hand out, best liked first, and the components that bring too
// little themselves.
type Known struct {
	Licenses   []License      `yaml:"licenses"`
	Components []KnownPart    `yaml:"components"`
	Packages   []KnownPackage `yaml:"packages"`
	// Separate admits the licences of software beside OgCloud's own, such as game servers, which ours may not contain.
	Separate bool `yaml:"-"`

	texts map[string]string
}

// License is one licence that may come along.
type License struct {
	ID string `yaml:"id"`
	// Names are how makers write it when they use no SPDX id, in small letters.
	Names []string `yaml:"names"`
	// Marks are phrases that this licence's text holds together, and Without ones it lacks, which tell it from its like.
	// They name the licence of software that brings nothing but its text.
	Marks   []string `yaml:"marks"`
	Without []string `yaml:"without"`
	// Text is the licence itself where it reads the same for everybody. Others name their makers, so each needs its own.
	Text string `yaml:"text"`
	// Copyleft marks one that asks to say where the source is.
	Copyleft bool `yaml:"copyleft"`
	// Separate marks one that only software beside OgCloud's own may have.
	Separate bool `yaml:"separate"`
}

// KnownPart completes components whose name matches, "*" standing for any rest.
type KnownPart struct {
	Match   string `yaml:"match"`
	License string `yaml:"license"`
	// Instead is what the maker declares where License says something else on purpose.
	Instead string   `yaml:"instead"`
	Source  string   `yaml:"source"`
	Texts   []string `yaml:"texts"`
}

// KnownPackage says whose the classes and native files below a path in a jar are.
type KnownPackage struct {
	Path string `yaml:"path"`
	// Of is the component's name, "*" standing for any rest; empty for what is always the jar's own.
	Of string `yaml:"of"`
}

// Load reads what is known.
func Load() (Known, error) {
	data, err := files.ReadFile("known.yaml")
	if err != nil {
		return Known{}, fmt.Errorf("read known.yaml: %w", err)
	}
	return parse(data, func(name string) (string, error) {
		text, err := files.ReadFile(path.Join("texts", name))
		if err != nil {
			return "", fmt.Errorf("read a text: %w", err)
		}
		return string(text), nil
	})
}

func parse(data []byte, read func(name string) (string, error)) (Known, error) {
	known := Known{}
	if err := strictyaml.Decode(data, &known); err != nil {
		return Known{}, fmt.Errorf("known.yaml: %w", err)
	}
	known.texts = map[string]string{}
	var names []string
	for _, license := range known.Licenses {
		if len(license.Marks) == 0 {
			return Known{}, fmt.Errorf("known.yaml: nothing tells the text of %s from others", license.ID)
		}
		if license.Text != "" {
			names = append(names, license.Text)
		}
	}
	for _, part := range known.Components {
		names = append(names, part.Texts...)
	}
	for _, name := range names {
		text, err := read(name)
		if err != nil {
			return Known{}, err
		}
		if strings.TrimSpace(text) == "" {
			return Known{}, fmt.Errorf("%s is empty", name)
		}
		known.texts[name] = text
	}
	return known, nil
}

// fill completes c or says what nobody knows about it.
func (k Known) fill(c Component) (Component, error) {
	if part, ok := k.part(c.Name); ok {
		if err := k.agree(part, c.Licenses); err != nil {
			return c, err
		}
		if part.License != "" {
			c.Licenses = []string{part.License}
		}
		if part.Source != "" {
			c.Source = part.Source
		}
		for _, name := range part.Texts {
			c.Texts = append(c.Texts, k.texts[name])
		}
	}
	if len(c.Licenses) == 0 {
		c.Licenses = k.recognise(c.Texts)
	}
	if len(c.Licenses) == 0 {
		return c, errors.New("no licence known; name it in known.yaml")
	}
	chosen, err := k.choose(c.Licenses, c.Texts)
	if err != nil {
		return c, err
	}
	for _, license := range chosen {
		if license.Copyleft && c.Source == "" {
			return c, fmt.Errorf("%s asks where its source is; name that in known.yaml", license.ID)
		}
		if !license.isInOne(c.Texts) {
			if license.Text == "" {
				return c, fmt.Errorf("brings no text of its %s; add its maker's to known.yaml", license.ID)
			}
			c.Texts = append(c.Texts, k.texts[license.Text])
		}
	}
	return c, nil
}

// agree makes sure that known.yaml hides no licence a maker declares, also not one that comes with a later version.
func (k Known) agree(part KnownPart, declared []string) error {
	says := strings.Join(declared, " OR ")
	if part.License == "" || says == "" || says == part.Instead {
		return nil
	}
	admitted := k.ids(says)
	for _, id := range k.ids(part.License) {
		if !slices.Contains(admitted, id) {
			return fmt.Errorf("its maker says %q, known.yaml %q; name the first there as `instead` if that is right", says, part.License)
		}
	}
	return nil
}

// part is the entry that names the component most exactly.
func (k Known) part(name string) (KnownPart, bool) {
	var best KnownPart
	found := false
	for _, part := range k.Components {
		if matches(part.Match, name) && (!found || len(part.Match) > len(best.Match)) {
			best, found = part, true
		}
	}
	return best, found
}

func matches(pattern, name string) bool {
	start, open := strings.CutSuffix(pattern, "*")
	return pattern == name || open && strings.HasPrefix(name, start)
}

// recognise names the licences that the texts are; all of them apply.
func (k Known) recognise(texts []string) []string {
	var ids []string
	for _, text := range texts {
		text = plain(text)
		found := false
		for _, license := range k.Licenses {
			if license.isIn(text) {
				found = true
				if !slices.Contains(ids, license.ID) {
					ids = append(ids, license.ID)
				}
			}
		}
		if !found {
			return nil
		}
	}
	if len(ids) == 0 {
		return nil
	}
	return []string{strings.Join(ids, " AND ")}
}

// isInOne tells whether one of the texts is this licence, or holds it.
func (l License) isInOne(texts []string) bool {
	return slices.ContainsFunc(texts, func(text string) bool { return l.isIn(plain(text)) })
}

// plain is a text as phrases are looked for in it: small letters on one line, without what makes it a comment.
func plain(text string) string {
	var words []string
	for line := range strings.Lines(text) {
		words = append(words, strings.Fields(strings.TrimLeft(line, "/*# \t"))...)
	}
	return strings.ToLower(strings.Join(words, " "))
}

// isIn tells whether the plain text is this licence, or holds it.
func (l License) isIn(text string) bool {
	has := func(phrase string) bool { return strings.Contains(text, phrase) }
	return !slices.ContainsFunc(l.Marks, func(mark string) bool { return !has(mark) }) &&
		!slices.ContainsFunc(l.Without, has)
}
