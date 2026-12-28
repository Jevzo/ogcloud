package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func file(t *testing.T, content string) string {
	t.Helper()
	name := filepath.Join(t.TempDir(), "file")
	if err := os.WriteFile(name, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	return name
}

func TestRunWritesWhatEveryFlagBrings(t *testing.T) {
	out := filepath.Join(t.TempDir(), "THIRD-PARTY.txt")
	licence := file(t, "Permission is hereby granted, free of charge, to any person obtaining a copy. The above copyright notice stays.")
	page := file(t, `[{"name": "page", "version": "3", "identifier": "Apache-2.0"}]`)

	err := run([]string{
		"-separate", "-other", "tool|1|MIT|https://example.com/tool|" + licence, "-other", "server|2|LGPL-2.1|https://example.com/server|",
		"-vite", page, out,
	})
	if err != nil {
		t.Fatal(err)
	}

	list, err := os.ReadFile(out) //nolint:gosec // G304: the test's own file.
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"tool 1\n  Licence: MIT\n  Source: https://example.com/tool\n", "server 2\n  Licence: LGPL-2.1\n", "page 3\n"} {
		if !strings.Contains(string(list), want) {
			t.Errorf("no %q in\n%s", want, list)
		}
	}
}

func TestRunRefuses(t *testing.T) {
	out := filepath.Join(t.TempDir(), "THIRD-PARTY.txt")
	for name, test := range map[string]struct {
		args []string
		want string
	}{
		"no file to write":          {nil, "usage"},
		"a missing field":           {[]string{"-other", "a|1|MIT", out}, "not five fields"},
		"no version":                {[]string{"-other", "a||MIT||", out}, "needs a name, a version and a licence"},
		"a list that is not there":  {[]string{"-go", "gone.json", out}, "open a list"},
		"a list without anything":   {[]string{"-vite", file(t, "[]"), out}, "nothing in it"},
		"a folder without jars":     {[]string{"-jars", t.TempDir(), out}, "nothing in it"},
		"a game server's licence":   {[]string{"-other", "a|1|LGPL-2.1|here|", out}, "not a licence known.yaml admits"},
		"a text that is not there":  {[]string{"-other", "a|1|MIT||gone.txt", out}, "gone.txt"},
		"software without its jars": {[]string{"-jars", t.TempDir(), "-software", "a|1|MIT||a.jar", out}, "no a.jar"},
	} {
		t.Run(name, func(t *testing.T) {
			if err := run(test.args); err == nil || !strings.Contains(err.Error(), test.want) {
				t.Errorf("got %v, want %q", err, test.want)
			}
			if _, err := os.Stat(out); err == nil {
				t.Error("a list that lacks something must not be written")
			}
		})
	}
}
