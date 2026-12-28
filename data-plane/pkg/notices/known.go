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
	Licenses   []License   `yaml:"licenses"`
	Components []KnownPart `yaml:"components"`
	// Servers admits the licences of game servers, which no software of OgCloud's own may contain.
	Servers bool `yaml:"-"`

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
	// Servers marks one that only game server images may hold.
	Servers bool `yaml:"servers"`
}

// KnownPart completes components whose name matches, "*" standing for any rest.
type KnownPart struct {
	Match   string   `yaml:"match"`
	License string   `yaml:"license"`
	Source  string   `yaml:"source"`
	Texts   []string `yaml:"texts"`
}

// Load reads what is known, for game server images with their licences too.
func Load(servers bool) (Known, error) {
	data, err := files.ReadFile("known.yaml")
	if err != nil {
		return Known{}, fmt.Errorf("read known.yaml: %w", err)
	}
	return parse(data, servers, func(name string) (string, error) {
		text, err := files.ReadFile(path.Join("texts", name))
		if err != nil {
			return "", fmt.Errorf("read a text: %w", err)
		}
		return string(text), nil
	})
}

func parse(data []byte, servers bool, read func(name string) (string, error)) (Known, error) {
	known := Known{}
	if err := strictyaml.Decode(data, &known); err != nil {
		return Known{}, fmt.Errorf("known.yaml: %w", err)
	}
	known.Servers = servers
	known.texts = map[string]string{}
	var names []string
	for _, license := range known.Licenses {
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
	chosen, err := k.choose(c.Licenses)
	if err != nil {
		return c, err
	}
	for _, license := range chosen {
		if license.Copyleft && c.Source == "" {
			return c, fmt.Errorf("%s asks where its source is; name that in known.yaml", license.ID)
		}
	}
	for _, license := range chosen {
		switch {
		case slices.ContainsFunc(c.Texts, func(text string) bool { return license.isIn(plain(text)) }):
		case license.Text != "":
			c.Texts = append(c.Texts, k.texts[license.Text])
		case len(c.Texts) == 0:
			return c, fmt.Errorf("brings no text of its %s; add its maker's to known.yaml", license.ID)
		}
	}
	return c, nil
}

// part is the entry that names the component most exactly.
func (k Known) part(name string) (KnownPart, bool) {
	var best KnownPart
	found := false
	for _, part := range k.Components {
		start, open := strings.CutSuffix(part.Match, "*")
		matches := part.Match == name || open && strings.HasPrefix(name, start)
		if matches && (!found || len(part.Match) > len(best.Match)) {
			best, found = part, true
		}
	}
	return best, found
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

// plain is a text as phrases are looked for in it: small letters on one line.
func plain(text string) string {
	return strings.ToLower(strings.Join(strings.Fields(text), " "))
}

// isIn tells whether the plain text is this licence, or holds it.
func (l License) isIn(text string) bool {
	has := func(phrase string) bool { return strings.Contains(text, phrase) }
	return len(l.Marks) > 0 && !slices.ContainsFunc(l.Marks, func(mark string) bool { return !has(mark) }) &&
		!slices.ContainsFunc(l.Without, has)
}
