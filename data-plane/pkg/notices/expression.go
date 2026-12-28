package notices

import (
	"errors"
	"fmt"
	"slices"
	"strings"
)

// choose picks the licences a component is handed out under: of several and of an OR the one OgCloud likes best, of an AND
// all.
func (k Known) choose(declared []string) ([]License, error) {
	best := choice{rank: len(k.Licenses) + 1}
	for _, one := range declared {
		if chosen := k.parse(one); chosen.rank < best.rank {
			best = chosen
		}
	}
	if best.unknown != "" {
		return nil, fmt.Errorf("%s is not a licence known.yaml admits", best.unknown)
	}
	return best.licenses, nil
}

// parse reads one licence, by whatever name its maker gives it, or an SPDX expression.
func (k Known) parse(declared string) choice {
	if known, ok := k.named(declared); ok {
		return known
	}
	// Makers of older crates write "MIT/Apache-2.0".
	spaced := strings.NewReplacer("(", " ( ", ")", " ) ", "/", " OR ").Replace(declared)
	parser := &expressionParser{known: k, words: strings.Fields(spaced)}
	chosen, err := parser.or()
	if err != nil || len(parser.words) > 0 {
		// No expression, so a name nobody knows.
		return k.unknown(declared)
	}
	return chosen
}

// named finds a licence by its id or by a name makers use for it.
func (k Known) named(name string) (choice, bool) {
	plain := strings.ToLower(strings.TrimSpace(name))
	for i, license := range k.Licenses {
		if !license.Servers || k.Servers {
			if strings.EqualFold(license.ID, plain) || slices.Contains(license.Names, plain) {
				return choice{licenses: []License{license}, rank: i}, true
			}
		}
	}
	return choice{}, false
}

func (k Known) unknown(name string) choice {
	return choice{rank: len(k.Licenses), unknown: fmt.Sprintf("%q", name)}
}

type choice struct {
	licenses []License
	// rank is the place of the least liked licence in the list; unknown ones rank behind all.
	rank    int
	unknown string
}

type expressionParser struct {
	known Known
	words []string
}

func (p *expressionParser) or() (choice, error) {
	best, err := p.and()
	for err == nil && p.take("OR") {
		var other choice
		if other, err = p.and(); err == nil && other.rank < best.rank {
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
	if known, ok := p.known.named(id); ok {
		return known, nil
	}
	return p.known.unknown(id), nil
}

func (p *expressionParser) take(word string) bool {
	if len(p.words) == 0 || !strings.EqualFold(p.words[0], word) {
		return false
	}
	p.words = p.words[1:]
	return true
}
