// Command notices writes the list of what an image, a package or a website carries of others, with their licence texts and
// notices, and fails when one is missing (D-0360). Every flag names something to read and may come more than once.
package main

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"strings"

	"github.com/jevzo/ogcloud/data-plane/pkg/notices"
)

func main() {
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "notices:", err)
		os.Exit(1)
	}
}

func run(args []string) error {
	known, err := notices.Load()
	if err != nil {
		return err
	}
	var components []notices.Component
	var software []notices.Software
	add := func(more []notices.Component, err error) error {
		if err == nil && len(more) == 0 {
			return errors.New("there is nothing in it")
		}
		components = append(components, more...)
		return err
	}
	one := func(read func(string) (notices.Component, error)) func(string) error {
		return func(value string) error {
			c, err := read(value)
			return add([]notices.Component{c}, err)
		}
	}
	list := func(read func(io.Reader) ([]notices.Component, error)) func(string) error {
		return func(name string) (err error) {
			file, err := os.Open(name) //nolint:gosec // G304: the caller names what to read.
			if err != nil {
				return fmt.Errorf("open a list: %w", err)
			}
			defer func() { err = errors.Join(err, file.Close()) }()
			return add(read(file))
		}
	}
	flags := flag.NewFlagSet("notices", flag.ContinueOnError)
	flags.BoolVar(&known.Separate, "separate", false, "admit the licences of software beside OgCloud's own, such as game servers")
	jars := flags.String("jars", "", "a `folder` of jars, below libraries/ laid out like a Maven repository")
	flags.Func("software", "a program that came as jars, `name|version|licence|source|jar,jar`", func(value string) error {
		c, jars, err := parse(value)
		software = append(software, notices.Software{Component: c, Jars: strings.Split(jars, ",")})
		return err
	})
	flags.Func("other", "whatever else came along, `name|version|licence|source|file` with its licence or nothing", one(other))
	flags.Func("goroot", "`folder` of the Go that built the binaries", one(notices.GoRoot))
	flags.Func("npm", "`folder` of an npm package that is no code", one(notices.NpmPackage))
	flags.Func("go", "`file` with the output of go list -deps -json", list(notices.GoPackages))
	flags.Func("gradle", "`file` that the Gradle task writeLicenses wrote", list(known.GradleLibraries))
	flags.Func("vite", "`file` that Vite's build.license wrote", list(notices.ViteLicenses))
	flags.Func("cargo", "`file` with the output of cargo metadata", list(notices.CargoCrates))
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("read the flags: %w", err)
	}
	if flags.NArg() != 1 {
		return errors.New("usage: notices [flags] <file>")
	}
	if *jars != "" {
		if err := add(known.JarFolder(*jars, software)); err != nil {
			return err
		}
	}
	return write(flags.Arg(0), known, components)
}

func other(value string) (notices.Component, error) {
	c, file, err := parse(value)
	if err != nil || file == "" {
		return c, err
	}
	text, err := os.ReadFile(file) //nolint:gosec // G304: the caller names what to read.
	if err != nil {
		return c, fmt.Errorf("read a licence: %w", err)
	}
	c.Texts = []string{string(text)}
	return c, nil
}

func parse(value string) (c notices.Component, rest string, err error) {
	fields := strings.Split(value, "|")
	if len(fields) != 5 {
		return c, "", errors.New("not five fields with | between them")
	}
	if fields[0] == "" || fields[1] == "" || fields[2] == "" {
		return c, "", errors.New("it needs a name, a version and a licence")
	}
	return notices.Component{Name: fields[0], Version: fields[1], Licenses: []string{fields[2]}, Source: fields[3]}, fields[4], nil
}

func write(name string, known notices.Known, components []notices.Component) error {
	var list strings.Builder
	if err := known.Write(&list, components); err != nil {
		return err
	}
	if err := os.WriteFile(name, []byte(list.String()), 0o644); err != nil { //nolint:gosec // G306: everybody may read it.
		return fmt.Errorf("write the list: %w", err)
	}
	return nil
}
