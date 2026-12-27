// Command release prints what the release workflow publishes (D-0197). About the images, with `docker buildx bake --print`
// on stdin:
//
//	release push-args                     the bake arguments that push every target by digest, one per line
//	release repositories                  every target's repository, one per line
//	release manifests <metadata.json>...  one line per manifest list: tag, repository, each architecture's image
//
// About the desktop app:
//
//	release updates [-partial] <version> <url> <folder> <config.json>
//
// prints what tells the app of this version, whose packages lie in folder, each with its .sig, and get published below
// url. The app's Tauri config names the key they have to be signed with. -partial takes the packages of some systems only.
package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"

	"github.com/jevzo/ogcloud/data-plane/pkg/release"
)

const (
	usage = "usage: release push-args | repositories | manifests <metadata.json>... (bake --print on stdin) | " +
		"updates [-partial] <version> <url> <folder> <config.json>"
	signatureSuffix = ".sig"
)

func main() {
	if err := run(os.Args[1:], os.Stdin, os.Stdout); err != nil {
		fmt.Fprintln(os.Stderr, "release:", err)
		os.Exit(1)
	}
}

func run(args []string, stdin io.Reader, stdout io.Writer) error {
	if len(args) == 0 {
		return errors.New(usage)
	}
	if args[0] == "updates" {
		return writeUpdates(args[1:], stdout)
	}
	var bake release.Bake
	if err := json.NewDecoder(stdin).Decode(&bake); err != nil {
		return fmt.Errorf("read bake --print: %w", err)
	}
	var lines []string
	switch args[0] {
	case "push-args":
		if len(args) != 1 {
			return errors.New(usage)
		}
		pushArgs, err := release.PushArgs(bake)
		if err != nil {
			return err
		}
		lines = pushArgs
	case "repositories":
		if len(args) != 1 {
			return errors.New(usage)
		}
		repositories, err := release.Repositories(bake)
		if err != nil {
			return err
		}
		lines = repositories
	case "manifests":
		architectures, err := readMetadata(args[1:])
		if err != nil {
			return err
		}
		manifests, err := release.Manifests(bake, architectures)
		if err != nil {
			return err
		}
		for _, manifest := range manifests {
			lines = append(lines, strings.Join(append([]string{manifest.Tag, manifest.Repository}, manifest.Sources...), " "))
		}
	default:
		return errors.New(usage)
	}
	for _, line := range lines {
		if _, err := fmt.Fprintln(stdout, line); err != nil {
			return fmt.Errorf("write: %w", err)
		}
	}
	return nil
}

func readMetadata(paths []string) ([]release.Metadata, error) {
	architectures := make([]release.Metadata, 0, len(paths))
	for _, path := range paths {
		data, err := os.ReadFile(path) //nolint:gosec // G304: the workflow passes the metadata files its builds wrote.
		if err != nil {
			return nil, fmt.Errorf("read %s: %w", path, err)
		}
		var metadata release.Metadata
		if err := json.Unmarshal(data, &metadata); err != nil {
			return nil, fmt.Errorf("parse %s: %w", path, err)
		}
		architectures = append(architectures, metadata)
	}
	return architectures, nil
}

func writeUpdates(args []string, stdout io.Writer) error {
	partial := len(args) > 0 && args[0] == "-partial"
	if partial {
		args = args[1:]
	}
	if len(args) != 4 {
		return errors.New(usage)
	}
	version, url, folder := args[0], args[1], args[2]
	publicKey, err := readUpdateKey(args[3])
	if err != nil {
		return err
	}
	signatures, err := readSignatures(folder)
	if err != nil {
		return err
	}
	updates, err := release.DesktopUpdates(version, url, publicKey, signatures)
	if err != nil {
		return err
	}
	if missing := updates.Missing(); len(missing) > 0 && !partial {
		return fmt.Errorf("%s has no signed %s", folder, strings.Join(missing, ", "))
	}
	encoder := json.NewEncoder(stdout)
	encoder.SetIndent("", "  ")
	if err := encoder.Encode(updates); err != nil {
		return fmt.Errorf("write: %w", err)
	}
	return nil
}

// readUpdateKey returns the public key that the app checks its updates with.
func readUpdateKey(path string) (string, error) {
	data, err := os.ReadFile(path) //nolint:gosec // G304: the workflow names the app's own config.
	if err != nil {
		return "", fmt.Errorf("read the app's config: %w", err)
	}
	var config struct {
		Plugins struct {
			Updater struct {
				PubKey string `json:"pubkey"`
			} `json:"updater"`
		} `json:"plugins"`
	}
	if err := json.Unmarshal(data, &config); err != nil {
		return "", fmt.Errorf("parse %s: %w", path, err)
	}
	return config.Plugins.Updater.PubKey, nil
}

// readSignatures returns what the .sig files in folder hold, by the package each belongs to.
func readSignatures(folder string) (map[string]string, error) {
	paths, err := filepath.Glob(filepath.Join(folder, "*"+signatureSuffix))
	if err != nil {
		return nil, fmt.Errorf("list %s: %w", folder, err)
	}
	signatures := make(map[string]string, len(paths))
	for _, path := range paths {
		data, err := os.ReadFile(path) //nolint:gosec // G304: the workflow names the folder its own packages lie in.
		if err != nil {
			return nil, fmt.Errorf("read %s: %w", path, err)
		}
		signatures[strings.TrimSuffix(filepath.Base(path), signatureSuffix)] = strings.TrimSpace(string(data))
	}
	return signatures, nil
}
