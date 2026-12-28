// Command notices writes the list of what an image, a package or a website carries of others, with their licence texts and
// notices (D-0360), and fails when one is missing:
//
//	notices [flags] <file>
//
// Every flag names something to read and may be given more than once.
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
	var components []notices.Component
	var software []notices.Software
	add := func(more []notices.Component, err error) error {
		components = append(components, more...)
		return err
	}
	flags := flag.NewFlagSet("notices", flag.ContinueOnError)
	servers := flags.Bool("servers", false, "admit the licences of game servers")
	jars := flags.String("jars", "", "a folder of jars, below libraries/ laid out like a Maven repository")
	flags.Func("software", "a program that came as jars, name|version|licence|source|jar,jar", func(value string) error {
		c, jars, err := parse(value)
		software = append(software, notices.Software{Component: c, Jars: strings.Split(jars, ",")})
		return err
	})
	flags.Func("other", "whatever else came along, name|version|licence|source|file with its licence or nothing", func(value string) error {
		c, file, err := parse(value)
		if err == nil && file != "" {
			var text []byte
			text, err = os.ReadFile(file) //nolint:gosec // G304: the caller names what to read.
			c.Texts = []string{string(text)}
		}
		return add([]notices.Component{c}, err)
	})
	one := func(read func(string) (notices.Component, error)) func(string) error {
		return func(dir string) error {
			c, err := read(dir)
			return add([]notices.Component{c}, err)
		}
	}
	flags.Func("goroot", "`folder` of the Go that built the binaries", one(notices.GoRoot))
	flags.Func("npm", "`folder` of an npm package that is no code", one(notices.NpmPackage))
	flags.Func("go", "`file` with the output of go list -deps -json", reading(func(in io.Reader) error {
		return add(notices.GoPackages(in))
	}))
	flags.Func("go-modules", "`file` with the output of go mod download -json", reading(func(in io.Reader) error {
		return add(notices.GoModules(in))
	}))
	flags.Func("gradle", "`file` that the Gradle task writeLicenses wrote", reading(func(in io.Reader) error {
		return add(notices.GradleLibraries(in))
	}))
	flags.Func("vite", "`file` that Vite's build.license wrote", reading(func(in io.Reader) error {
		return add(notices.ViteLicenses(in))
	}))
	flags.Func("cargo", "`file` with the output of cargo metadata", reading(func(in io.Reader) error {
		return add(notices.CargoCrates(in))
	}))
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("read the flags: %w", err)
	}
	if flags.NArg() != 1 {
		return errors.New("usage: notices [flags] <file>")
	}
	if *jars != "" {
		if err := add(notices.JarFolder(*jars, software)); err != nil {
			return err
		}
	}
	known, err := notices.Load(*servers)
	if err != nil {
		return err
	}
	return write(flags.Arg(0), known, components)
}

func parse(value string) (c notices.Component, rest string, err error) {
	fields := strings.Split(value, "|")
	if len(fields) != 5 {
		return c, "", errors.New("not five fields with | between them")
	}
	return notices.Component{Name: fields[0], Version: fields[1], Licenses: []string{fields[2]}, Source: fields[3]}, fields[4], nil
}

func reading(read func(io.Reader) error) func(string) error {
	return func(name string) (err error) {
		file, err := os.Open(name) //nolint:gosec // G304: the caller names what to read.
		if err != nil {
			return fmt.Errorf("open a list: %w", err)
		}
		defer func() { err = errors.Join(err, file.Close()) }()
		return read(file)
	}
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
