// Command codegen renders generated sources from the contract files in contracts/ (D-0057).
//
//	codegen topics -in contracts/kafka/topics.yaml -go-out … -kotlin-out … -strimzi-out …
//	codegen profiles -in contracts/runtime-profiles.yaml -go-out … -kotlin-out … -bake-out …
//	codegen livestate -in contracts/livestate/keys.yaml -go-out … -kotlin-out … -kotlin-kinds-out …
//	codegen constants -in contracts/pod-labels.yaml -go-package … -go-out … -kotlin-package … -kotlin-out … [-ts-out …]
//	codegen schemas -in contracts/openapi/openapi.yaml -out … Schema:property,property …
//	codegen plugins -in contracts/runtime-profiles.yaml   (bumps the bundle plugin pins, D-0082)
//	codegen servers -in contracts/runtime-profiles.yaml   (bumps the server jar pins, D-0139)
//	codegen bedrock -in contracts/runtime-profiles.yaml   (bumps the Geyser and Floodgate pins, D-0284)
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"github.com/jevzo/ogcloud/data-plane/pkg/contracts/apischemas"
	"github.com/jevzo/ogcloud/data-plane/pkg/contracts/constants"
	"github.com/jevzo/ogcloud/data-plane/pkg/contracts/livestate"
	"github.com/jevzo/ogcloud/data-plane/pkg/contracts/profiles"
	"github.com/jevzo/ogcloud/data-plane/pkg/contracts/topics"
)

const (
	generatedFileMode = 0o644
	generatedDirMode  = 0o750
	lookupTimeout     = time.Minute
	// How long a release has to be out before a bump takes it, as in renovate.json (D-0339).
	minimumAge = 3 * 24 * time.Hour
)

func main() {
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "codegen:", err)
		os.Exit(1)
	}
}

func run(args []string) error {
	if len(args) == 0 {
		return errors.New("usage: codegen <topics|profiles|livestate|constants|schemas|plugins|servers|bedrock> [flags]")
	}
	switch args[0] {
	case "topics":
		return runTopics(args[1:])
	case "profiles":
		return runProfiles(args[1:])
	case "livestate":
		return runLivestate(args[1:])
	case "constants":
		return runConstants(args[1:])
	case "schemas":
		return runSchemas(args[1:])
	case "plugins":
		return runPlugins(args[1:])
	case "servers":
		return runServers(args[1:])
	case "bedrock":
		return runBedrock(args[1:])
	default:
		return fmt.Errorf("unknown generator %q", args[0])
	}
}

func runTopics(args []string) error {
	flags := flag.NewFlagSet("topics", flag.ContinueOnError)
	in := flags.String("in", "", "path to topics.yaml")
	goOut := flags.String("go-out", "", "Go output file (optional)")
	goPackage := flags.String("go-package", "topics", "Go package name")
	kotlinOut := flags.String("kotlin-out", "", "Kotlin output file (optional)")
	kotlinPackage := flags.String("kotlin-package", "io.ogwars.cloud.messaging", "Kotlin package name")
	strimziOut := flags.String("strimzi-out", "", "Strimzi Helm template output file (optional)")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	if *in == "" {
		return errors.New("topics: -in is required")
	}

	catalog, err := load(*in, topics.Parse)
	if err != nil {
		return err
	}
	resolved := catalog.Resolve()

	if *goOut != "" {
		source, err := topics.RenderGo(*goPackage, resolved)
		if err != nil {
			return err
		}
		if err := write(*goOut, source); err != nil {
			return err
		}
	}
	if *kotlinOut != "" {
		if err := write(*kotlinOut, topics.RenderKotlin(*kotlinPackage, resolved)); err != nil {
			return err
		}
	}
	if *strimziOut != "" {
		if err := write(*strimziOut, topics.RenderStrimzi(resolved, catalog.ConsumerGroups)); err != nil {
			return err
		}
	}
	return nil
}

func runProfiles(args []string) error {
	flags := flag.NewFlagSet("profiles", flag.ContinueOnError)
	in := flags.String("in", "", "path to runtime-profiles.yaml")
	goOut := flags.String("go-out", "", "Go output file (optional)")
	kotlinOut := flags.String("kotlin-out", "", "Kotlin output file (optional)")
	kotlinPackage := flags.String("kotlin-package", "io.ogwars.cloud.domain.runtime", "Kotlin package name")
	bakeOut := flags.String("bake-out", "", "docker buildx bake file for the server images (optional)")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	if *in == "" {
		return errors.New("profiles: -in is required")
	}
	catalog, err := load(*in, profiles.Parse)
	if err != nil {
		return err
	}
	if *goOut != "" {
		source, err := profiles.RenderGo(catalog)
		if err != nil {
			return err
		}
		if err := write(*goOut, source); err != nil {
			return err
		}
	}
	if *kotlinOut != "" {
		if err := write(*kotlinOut, profiles.RenderKotlin(*kotlinPackage, catalog)); err != nil {
			return err
		}
	}
	if *bakeOut != "" {
		bake, err := profiles.RenderBake(catalog)
		if err != nil {
			return err
		}
		return write(*bakeOut, bake)
	}
	return nil
}

func runLivestate(args []string) error {
	flags := flag.NewFlagSet("livestate", flag.ContinueOnError)
	in := flags.String("in", "", "path to keys.yaml")
	goOut := flags.String("go-out", "", "Go output file (optional)")
	goPackage := flags.String("go-package", "valkeykeys", "Go package name")
	kotlinOut := flags.String("kotlin-out", "", "Kotlin ValkeyKeys output file (optional)")
	kotlinPackage := flags.String("kotlin-package", "io.ogwars.cloud.livestate", "Kotlin package of ValkeyKeys")
	kindsOut := flags.String("kotlin-kinds-out", "", "Kotlin kind enums output file (optional)")
	kindsPackage := flags.String("kotlin-kinds-package", "io.ogwars.cloud.domain.store", "Kotlin package of the kind enums")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	if *in == "" {
		return errors.New("livestate: -in is required")
	}
	catalog, err := load(*in, livestate.Parse)
	if err != nil {
		return err
	}
	if *goOut != "" {
		source, err := livestate.RenderGo(*goPackage, catalog)
		if err != nil {
			return err
		}
		if err := write(*goOut, source); err != nil {
			return err
		}
	}
	if *kotlinOut != "" {
		source, err := livestate.RenderKotlin(*kotlinPackage, catalog)
		if err != nil {
			return err
		}
		if err := write(*kotlinOut, source); err != nil {
			return err
		}
	}
	if *kindsOut != "" {
		return write(*kindsOut, livestate.RenderKotlinKinds(*kindsPackage, catalog))
	}
	return nil
}

func runConstants(args []string) error {
	flags := flag.NewFlagSet("constants", flag.ContinueOnError)
	in := flags.String("in", "", "path to the constants contract")
	goOut := flags.String("go-out", "", "Go output file")
	goPackage := flags.String("go-package", "", "Go package name")
	kotlinOut := flags.String("kotlin-out", "", "Kotlin output file")
	kotlinPackage := flags.String("kotlin-package", "", "Kotlin package name")
	tsOut := flags.String("ts-out", "", "TypeScript output file for constants people read in the dashboard (optional)")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	if *in == "" || *goOut == "" || *goPackage == "" || *kotlinOut == "" || *kotlinPackage == "" {
		return errors.New("constants: -in, -go-out, -go-package, -kotlin-out and -kotlin-package are required")
	}
	catalog, err := load(*in, constants.Parse)
	if err != nil {
		return err
	}
	source, err := constants.RenderGo(*goPackage, *in, catalog)
	if err != nil {
		return err
	}
	if err := write(*goOut, source); err != nil {
		return err
	}
	if *tsOut != "" {
		script, err := constants.RenderTypeScript(*in, catalog)
		if err != nil {
			return fmt.Errorf("%s: %w", *in, err)
		}
		if err := write(*tsOut, script); err != nil {
			return err
		}
	}
	return write(*kotlinOut, constants.RenderKotlin(*kotlinPackage, *in, catalog))
}

// runSchemas cuts the schemas the desktop app reads out of the API's contract.
func runSchemas(args []string) error {
	flags := flag.NewFlagSet("schemas", flag.ContinueOnError)
	in := flags.String("in", "", "path to openapi.yaml")
	out := flags.String("out", "", "JSON Schema output file")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	if *in == "" || *out == "" || flags.NArg() == 0 {
		return errors.New("schemas: -in, -out and at least one Schema:property,property are required")
	}
	picks := make([]apischemas.Pick, 0, flags.NArg())
	for _, text := range flags.Args() {
		pick, err := apischemas.ParsePick(text)
		if err != nil {
			return fmt.Errorf("schemas: %w", err)
		}
		picks = append(picks, pick)
	}
	//nolint:gosec // G304: the contract's path comes from the developer's own codegen invocation.
	contract, err := os.ReadFile(*in)
	if err != nil {
		return fmt.Errorf("read %s: %w", *in, err)
	}
	schemas, err := apischemas.Render(contract, picks)
	if err != nil {
		return fmt.Errorf("%s: %w", *in, err)
	}
	return write(*out, schemas)
}

// load reads a contract file, then parses and validates it.
func load[T interface{ Validate() error }](path string, parse func([]byte) (T, error)) (T, error) {
	var zero T
	//nolint:gosec // G304: contract paths come from the developer's own codegen invocation.
	data, err := os.ReadFile(path)
	if err != nil {
		return zero, fmt.Errorf("read %s: %w", path, err)
	}
	catalog, err := parse(data)
	if err != nil {
		return zero, fmt.Errorf("%s: %w", path, err)
	}
	if err := catalog.Validate(); err != nil {
		return zero, fmt.Errorf("%s: %w", path, err)
	}
	return catalog, nil
}

func write(path string, content []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), generatedDirMode); err != nil {
		return fmt.Errorf("create directory for %s: %w", path, err)
	}
	//nolint:gosec // G703: output paths come from the developer's own codegen invocation.
	if err := os.WriteFile(path, content, generatedFileMode); err != nil {
		return fmt.Errorf("write %s: %w", path, err)
	}
	return nil
}

// runPlugins moves the bundle plugin pins to their newest stable Modrinth releases and prints one line per bump.
func runPlugins(args []string) error {
	flags := flag.NewFlagSet("plugins", flag.ContinueOnError)
	in := flags.String("in", "", "path to runtime-profiles.yaml")
	api := flags.String("api", "https://api.modrinth.com", "Modrinth API base URL")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	source := profiles.ModrinthReleases{Lookup: lookup(*api)}
	return bumpPins("plugins", *in, func(ctx context.Context, data []byte) ([]byte, []profiles.Bump, error) {
		return profiles.UpdatePlugins(ctx, data, source)
	})
}

// runServers moves the server jar pins to the newest stable build of each profile's version (D-0139).
func runServers(args []string) error {
	flags := flag.NewFlagSet("servers", flag.ContinueOnError)
	in := flags.String("in", "", "path to runtime-profiles.yaml")
	fill := flags.String("fill-api", "https://fill.papermc.io", "PaperMC Fill API base URL")
	hpfxd := flags.String("hpfxd-api", "https://downloads.hpfxd.com", "hpfxd downloads API base URL")
	fabric := flags.String("fabric-api", "https://meta.fabricmc.net", "Fabric meta API base URL")
	neoforge := flags.String("neoforge-maven", "https://maven.neoforged.net", "NeoForged Maven base URL")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	sources := map[string]profiles.ServerSource{
		"paper":       profiles.FillBuilds{Lookup: lookup(*fill), Project: "paper", Repository: "PaperMC/Paper"},
		"velocity":    profiles.FillBuilds{Lookup: lookup(*fill), Project: "velocity", Repository: "PaperMC/Velocity"},
		"folia":       profiles.FillBuilds{Lookup: lookup(*fill), Project: "folia", Repository: "PaperMC/Folia"},
		"pandaspigot": profiles.BibliothekBuilds{Lookup: lookup(*hpfxd), Project: "pandaspigot", Download: "paperclip", Repository: "hpfxd/PandaSpigot"},
		"fabric":      profiles.FabricBuilds{Lookup: lookup(*fabric)},
		"neoforge":    profiles.NeoForgeBuilds{Lookup: lookup(*neoforge)},
	}
	return bumpPins("servers", *in, func(ctx context.Context, data []byte) ([]byte, []profiles.Bump, error) {
		return profiles.UpdateServers(ctx, data, sources)
	})
}

// runBedrock moves the Geyser and Floodgate pins to GeyserMC's newest builds (D-0284).
func runBedrock(args []string) error {
	flags := flag.NewFlagSet("bedrock", flag.ContinueOnError)
	in := flags.String("in", "", "path to runtime-profiles.yaml")
	geysermc := flags.String("geysermc-api", "https://download.geysermc.org", "GeyserMC downloads API base URL")
	if err := flags.Parse(args); err != nil {
		return fmt.Errorf("parse flags: %w", err)
	}
	sources := map[string]profiles.BedrockSource{
		"geyser":    profiles.BibliothekBuilds{Lookup: lookup(*geysermc), Project: "geyser", Download: "standalone", Repository: "GeyserMC/Geyser"},
		"floodgate": profiles.BibliothekBuilds{Lookup: lookup(*geysermc), Project: "floodgate", Download: "velocity", Repository: "GeyserMC/Floodgate"},
	}
	return bumpPins("bedrock", *in, func(ctx context.Context, data []byte) ([]byte, []profiles.Bump, error) {
		return profiles.UpdateBedrock(ctx, data, sources)
	})
}

func lookup(baseURL string) profiles.Lookup {
	return profiles.Lookup{Client: &http.Client{Timeout: lookupTimeout}, BaseURL: baseURL, Until: time.Now().Add(-minimumAge)}
}

// bumpPins rewrites runtime-profiles.yaml with update's pins, if they still validate, and prints one line per bump.
func bumpPins(name, in string, update func(context.Context, []byte) ([]byte, []profiles.Bump, error)) error {
	if in == "" {
		return fmt.Errorf("%s: -in is required", name)
	}
	//nolint:gosec // G304: the catalog path comes from the developer's own codegen invocation.
	data, err := os.ReadFile(in)
	if err != nil {
		return fmt.Errorf("read %s: %w", in, err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), lookupTimeout)
	defer cancel()
	updated, bumps, err := update(ctx, data)
	if err != nil {
		return err
	}
	if len(bumps) == 0 {
		return nil
	}
	catalog, err := profiles.Parse(updated)
	if err != nil {
		return err
	}
	if err := catalog.Validate(); err != nil {
		return fmt.Errorf("bumped catalog is invalid: %w", err)
	}
	if err := write(in, updated); err != nil {
		return err
	}
	for _, bump := range bumps {
		fmt.Printf("%s %s -> %s\n", bump.ID, bump.From, bump.To)
	}
	return nil
}
