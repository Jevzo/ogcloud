package notices

import (
	"path"
	"strings"
	"testing"
)

const mitText = "Copyright (c) 2020 Ada\n\nPermission is hereby granted, free of charge, to any person obtaining a copy of " +
	"this software. The above copyright notice shall be included."

const testKnown = `
licenses:
  - {id: Apache-2.0, names: ["apache license, version 2.0"], marks: ["apache license version 2.0"], text: apache}
  - {id: MIT, marks: ["permission is hereby granted, free of charge"], without: ["no notice"]}
  - {id: BSD-3-Clause, marks: ["redistribution"]}
  - {id: MPL-2.0, marks: ["mozilla"], text: mpl, copyleft: true}
  - {id: GPL-3.0, marks: ["gnu general public license"], text: gpl, copyleft: true, separate: true}
components:
  - {match: "io.netty:*", license: Apache-2.0}
  - {match: "io.netty:netty-odd", license: MIT, texts: [odd]}
  - {match: "sourced", source: "https://example.com/sourced"}
  - {match: "relicensed", license: MIT, instead: SSPL-1.0, texts: [odd]}
packages:
  - {path: org/asm, of: "org.asm:asm"}
  - {path: org/asm/ours}
  - {path: io/netty, of: "io.netty:*"}
  - {path: native/zip.so, of: zip}
  - {path: server}
`

func known(t *testing.T, separate bool) Known {
	t.Helper()
	k, err := parse([]byte(testKnown), func(name string) (string, error) {
		if name == "odd" {
			return mitText, nil
		}
		return "the text of " + name, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	k.Separate = separate
	return k
}

func TestWriteListsEveryComponentAndEachTextOnce(t *testing.T) {
	var out strings.Builder
	err := known(t, false).Write(&out, []Component{
		{Name: "zeta", Version: "2", Licenses: []string{"MIT"}, Source: "https://example.com/zeta", Texts: []string{mitText}},
		{Name: "alpha", Version: "1", Licenses: []string{"Apache License, Version 2.0"}, Notices: []string{"Alpha\r\nby Ada  \r\n"}},
		// The same text, wrapped in another way.
		{Name: "beta", Version: "1", Texts: []string{strings.ReplaceAll(mitText, " of ", "\n   of ")}},
		{Name: "zeta", Version: "2", Licenses: []string{"MIT"}, Source: "https://example.com/zeta", Texts: []string{mitText}},
	})
	if err != nil {
		t.Fatal(err)
	}
	want := `Software of others that comes along (3), each part under its own licence.
The numbers lead to the texts below.

alpha 1
  Licence: Apache License, Version 2.0
  Texts: [1], [2]

beta 1
  Licence: MIT
  Texts: [3]

zeta 2
  Licence: MIT
  Source: https://example.com/zeta
  Texts: [3]

` + rule + `
[1] alpha 1
` + rule + `

the text of apache

` + rule + `
[2] alpha 1
` + rule + `

Alpha
by Ada

` + rule + `
[3] beta 1, zeta 2
` + rule + `

` + strings.ReplaceAll(mitText, " of ", "\n   of ") + "\n\n"
	if got := out.String(); got != want {
		t.Errorf("got:\n%s\nwant:\n%s", got, want)
	}
}

func TestWriteRefusesWhatNobodyKnows(t *testing.T) {
	tests := map[string]struct {
		component Component
		separate  bool
		want      string
	}{
		"no licence":               {Component{Name: "a"}, false, "no licence known"},
		"a text nobody knows":      {Component{Name: "a", Texts: []string{"Do what you want."}}, false, "no licence known"},
		"one text of two unknown":  {Component{Name: "a", Texts: []string{mitText, "And pay me."}}, false, "no licence known"},
		"a licence not admitted":   {Component{Name: "a", Licenses: []string{"SSPL-1.0"}}, false, `"SSPL-1.0" is not a licence`},
		"a name nobody knows":      {Component{Name: "a", Licenses: []string{"My (own licence"}}, false, `"My (own licence" is not a licence`},
		"one of an AND unknown":    {Component{Name: "a", Licenses: []string{"MIT AND SSPL-1.0"}}, false, `"SSPL-1.0" is not a licence`},
		"no text of its maker's":   {Component{Name: "a", Licenses: []string{"MIT"}}, false, "brings no text of its MIT"},
		"another text":             {Component{Name: "a", Licenses: []string{"MIT"}, Texts: []string{"127.0.0.1 localhost"}}, false, "brings no text of its MIT"},
		"a maker's new licence":    {Component{Name: "io.netty:a", Licenses: []string{"SSPL-1.0"}}, false, `its maker says "SSPL-1.0"`},
		"a server's licence":       {Component{Name: "a", Licenses: []string{"GPL-3.0"}}, false, `"GPL-3.0" is not a licence`},
		"a server's text in ours":  {Component{Name: "a", Texts: []string{mitText + " GNU General Public License"}}, false, `"GPL-3.0" is not a licence`},
		"copyleft without address": {Component{Name: "a", Licenses: []string{"MPL-2.0"}}, false, "where its source is"},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			err := known(t, test.separate).Write(&strings.Builder{}, []Component{test.component})
			if err == nil || !strings.Contains(err.Error(), test.want) {
				t.Errorf("got %v, want %q", err, test.want)
			}
		})
	}
}

func TestEveryProblemIsNamedAtOnce(t *testing.T) {
	err := known(t, false).Write(&strings.Builder{}, []Component{{Name: "a"}, {Name: "b"}})
	if err == nil || !strings.Contains(err.Error(), "a: no") || !strings.Contains(err.Error(), "b: no") {
		t.Errorf("got %v", err)
	}
}

func TestOneComponentUnderTwoLicencesIsNoOne(t *testing.T) {
	err := known(t, false).Write(&strings.Builder{}, []Component{
		{Name: "a", Version: "1", Licenses: []string{"MIT"}, Texts: []string{mitText}}, {Name: "a", Version: "1", Licenses: []string{"Apache-2.0"}},
	})
	if err == nil || !strings.Contains(err.Error(), "a 1: comes twice") {
		t.Errorf("got %v", err)
	}
}

func TestChoose(t *testing.T) {
	tests := map[string]struct {
		declared []string
		want     string
	}{
		"one whose text is there":       {[]string{"BSD-3-Clause OR MIT"}, "BSD-3-Clause"},
		"an id in any case":             {[]string{"mit"}, "MIT"},
		"a name":                        {[]string{"Apache License, Version 2.0"}, "Apache-2.0"},
		"the best of an OR":             {[]string{"MIT OR Apache-2.0"}, "Apache-2.0"},
		"an older crate's way":          {[]string{"MIT/Apache-2.0"}, "Apache-2.0"},
		"all of an AND":                 {[]string{"MIT AND BSD-3-Clause"}, "MIT BSD-3-Clause"},
		"brackets":                      {[]string{"(MIT OR Apache-2.0) AND BSD-3-Clause"}, "Apache-2.0 BSD-3-Clause"},
		"AND before OR":                 {[]string{"MIT AND BSD-3-Clause OR Apache-2.0"}, "Apache-2.0"},
		"a known one beside unknown":    {[]string{"LGPL-2.1-or-later OR MIT"}, "MIT"},
		"an exception makes it another": {[]string{"Apache-2.0 WITH LLVM-exception OR MIT"}, "MIT"},
		"several to choose from":        {[]string{"GPL2 w/ CPE", "MIT"}, "MIT"},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			licenses, err := known(t, false).choose(test.declared, []string{"Redistribution"})
			if err != nil {
				t.Fatal(err)
			}
			ids := make([]string, len(licenses))
			for i, license := range licenses {
				ids[i] = license.ID
			}
			if got := strings.Join(ids, " "); got != test.want {
				t.Errorf("got %s, want %s", got, test.want)
			}
		})
	}
}

func TestFillTakesWhatIsKnown(t *testing.T) {
	k := known(t, true)
	netty, err := k.fill(Component{Name: "io.netty:netty-buffer"})
	if err != nil || netty.Licenses[0] != "Apache-2.0" || netty.Texts[0] != "the text of apache" {
		t.Errorf("got %+v, %v", netty, err)
	}
	odd, err := k.fill(Component{Name: "io.netty:netty-odd"})
	if err != nil || odd.Licenses[0] != "MIT" || odd.Texts[0] != mitText {
		t.Errorf("the longest match has to win: %+v, %v", odd, err)
	}
	sourced, err := k.fill(Component{Name: "sourced", Licenses: []string{"GPL-3.0"}})
	if err != nil || sourced.Source != "https://example.com/sourced" {
		t.Errorf("got %+v, %v", sourced, err)
	}
	relicensed, err := k.fill(Component{Name: "relicensed", Licenses: []string{"SSPL-1.0"}})
	if err != nil || relicensed.Licenses[0] != "MIT" {
		t.Errorf("got %+v, %v", relicensed, err)
	}
}

func TestFillAddsTheLicenceToOtherTexts(t *testing.T) {
	c, err := known(t, true).fill(Component{Name: "a", Licenses: []string{"GPL-3.0"}, Source: "here", Texts: []string{mitText}})
	if err != nil || len(c.Texts) != 2 || c.Texts[1] != "the text of gpl" {
		t.Errorf("got %+v, %v", c, err)
	}
}

func TestParseRefusesAnEmptyTextAndALicenceWithoutMarks(t *testing.T) {
	_, err := parse([]byte(testKnown), func(string) (string, error) { return "\n", nil })
	if err == nil || !strings.Contains(err.Error(), "is empty") {
		t.Errorf("got %v", err)
	}
	_, err = parse([]byte("licenses: [{id: Zlib}]"), nil)
	if err == nil || !strings.Contains(err.Error(), "the text of Zlib") {
		t.Errorf("got %v", err)
	}
}

func TestTheRealListReadsAndUsesEveryText(t *testing.T) {
	k, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	entries, err := files.ReadDir("texts")
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if _, ok := k.texts[entry.Name()]; !ok {
			t.Errorf("nothing in known.yaml uses %s", path.Join("texts", entry.Name()))
		}
	}
	for _, license := range k.Licenses {
		if license.Text == "" {
			continue
		}
		if got := k.recognise([]string{k.texts[license.Text]}); len(got) != 1 || got[0] != license.ID {
			t.Errorf("the text of %s is recognised as %v", license.ID, got)
		}
	}
}

func TestRecognisesRealTexts(t *testing.T) {
	k, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	for text, want := range map[string]string{
		"joml.txt": "MIT", "asm.txt": "BSD-3-Clause", "zstd-jni.txt": "BSD-2-Clause", "reactive-streams.txt": "MIT-0",
	} {
		if got := k.recognise([]string{k.texts[text]}); len(got) != 1 || got[0] != want {
			t.Errorf("%s is recognised as %v, not %s", text, got, want)
		}
	}
	comment := "// " + strings.ReplaceAll(k.texts["asm.txt"], "\n", "\n// ")
	if got := k.recognise([]string{comment}); len(got) != 1 || got[0] != "BSD-3-Clause" {
		t.Errorf("a text in a comment is recognised as %v", got)
	}
	both := k.texts["Apache-2.0.txt"] + k.texts["asm.txt"]
	if got := k.recognise([]string{both}); len(got) != 1 || got[0] != "Apache-2.0 AND BSD-3-Clause" {
		t.Errorf("two licences in one file are %v", got)
	}
}
