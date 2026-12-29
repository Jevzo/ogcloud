package notices

import (
	"errors"
	"fmt"
	"slices"
	"strings"
)

// choose picks the licences a component is handed out under: of several and of an OR one whose text is there, and of those
// the one OgCloud likes best; of an AND all.
func (k Known) choose(declared, texts []string) ([]License, error) {
	var best choice
	for i, one := range declared {
		if chosen := k.parse(one, texts); i == 0 || chosen.better(best) {
			best = chosen
		}
	}
	if best.unknown != "" {
		return nil, fmt.Errorf("%s is not a licence known.yaml admits", best.unknown)
	}
	return best.licenses, nil
}

// ids names every licence that a declaration mentions.
func (k Known) ids(declared string) []string {
	parser := &expressionParser{known: k, words: words(declared)}
	if known, ok := parser.named(declared); ok {
		return []string{known.licenses[0].ID}
	}
	var ids []string
	for _, word := range parser.words {
		if known, ok := parser.named(word); ok {
			ids = append(ids, known.licenses[0].ID)
		}
	}
	return ids
}

// parse reads one licence, by whatever name its maker gives it, or an SPDX expression.
func (k Known) parse(declared string, texts []string) choice {
	parser := &expressionParser{known: k, texts: texts, words: words(declared)}
	if known, ok := parser.named(declared); ok {
		return known
	}
	chosen, err := parser.or()
	if err != nil || len(parser.words) > 0 {
		// No expression, so a name nobody knows.
		return unknown(declared)
	}
	return chosen
}

// words splits an SPDX expression; makers of older crates write "MIT/Apache-2.0".
func words(declared string) []string {
	return strings.Fields(strings.NewReplacer("(", " ( ", ")", " ) ", "/", " OR ").Replace(declared))
}

type choice struct {
	licenses []License
	// rank is the place of the least liked licence in the list.
	rank int
	// textless is one of which nobody has the text.
	textless bool
	unknown  string
}

func unknown(name string) choice {
	return choice{unknown: fmt.Sprintf("%q", name)}
}

func (c choice) better(than choice) bool {
	if c.unknown == "" != (than.unknown == "") {
		return c.unknown == ""
	}
	if c.textless != than.textless {
		return than.textless
	}
	return c.rank < than.rank
}

type expressionParser struct {
	known Known
	texts []string
	words []string
}

// named finds a licence by its id or by a name makers use for it.
func (p *expressionParser) named(name string) (choice, bool) {
	plain := strings.ToLower(strings.TrimSpace(name))
	for i, license := range p.known.Licenses {
		if license.Separate && !p.known.Separate {
			continue
		}
		if strings.EqualFold(license.ID, plain) || slices.Contains(license.Names, plain) {
			return choice{licenses: []License{license}, rank: i, textless: license.Text == "" && !license.isInOne(p.texts)}, true
		}
	}
	return choice{}, false
}

func (p *expressionParser) or() (choice, error) {
	best, err := p.and()
	for err == nil && p.take("OR") {
		var other choice
		if other, err = p.and(); err == nil && other.better(best) {
			best = other
		}
	}
	return best, err
}

func (p *expressionParser) and() (choice, error) {
	all, err := p.one()
	for err == nil && p.take("AND") {
		var other choice
		if other, err = p.one(); err == nil {
			all.licenses = append(all.licenses, other.licenses...)
			all.rank = max(all.rank, other.rank)
			all.textless = all.textless || other.textless
			all.unknown = strings.TrimSpace(all.unknown + " " + other.unknown)
		}
	}
	return all, err
}

func (p *expressionParser) one() (choice, error) {
	if p.take("(") {
		inner, err := p.or()
		if err == nil && !p.take(")") {
			err = errors.New("a bracket stays open")
		}
		return inner, err
	}
	if len(p.words) == 0 {
		return choice{}, errors.New("a licence is missing")
	}
	id := p.words[0]
	p.words = p.words[1:]
	if p.take("WITH") && len(p.words) > 0 {
		id += " WITH " + p.words[0]
		p.words = p.words[1:]
	}
	if known, ok := p.named(id); ok {
		return known, nil
	}
	return unknown(id), nil
}

func (p *expressionParser) take(word string) bool {
	if len(p.words) == 0 || !strings.EqualFold(p.words[0], word) {
		return false
	}
	p.words = p.words[1:]
	return true
}
