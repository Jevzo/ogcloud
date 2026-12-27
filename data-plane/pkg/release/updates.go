package release

import (
	"fmt"
	"slices"
	"strings"
)

// Updates is what the desktop app asks for to find a newer version of itself, in the form Tauri's updater reads.
type Updates struct {
	Version string `json:"version"`
	// Platforms are named "<system>-<architecture>", with "-<kind of package>" where a system has several.
	Platforms map[string]Update `json:"platforms"`
}

// Update is the package that one platform updates with.
type Update struct {
	URL string `json:"url"`
	// Signature is the content of the package's .sig file.
	Signature string `json:"signature"`
}

// desktopPackage is one that apps/desktop/package.sh builds, by the end of its name.
type desktopPackage struct {
	suffix    string
	platforms []string
}

func desktopPackages() []desktopPackage {
	return []desktopPackage{
		{"macos.app.tar.gz", []string{"darwin-aarch64", "darwin-x86_64"}},
		{"windows-x64.exe", []string{"windows-x86_64"}},
		{"windows-arm64.exe", []string{"windows-aarch64"}},
		{"linux-x64.deb", []string{"linux-x86_64-deb"}},
		{"linux-x64.rpm", []string{"linux-x86_64-rpm"}},
		{"linux-x64.AppImage", []string{"linux-x86_64-appimage"}},
		{"linux-arm64.deb", []string{"linux-aarch64-deb"}},
		{"linux-arm64.rpm", []string{"linux-aarch64-rpm"}},
		{"linux-arm64.AppImage", []string{"linux-aarch64-appimage"}},
	}
}

// DesktopUpdates names the package every platform updates with, all of them below url. Signatures are by package, and
// each has to be one that apps with publicKey take for that version.
func DesktopUpdates(version, url, publicKey string, signatures map[string]string) (Updates, error) {
	key, err := parseUpdateKey(publicKey)
	if err != nil {
		return Updates{}, err
	}
	updates := Updates{Version: version, Platforms: map[string]Update{}}
	known := 0
	for _, desktop := range desktopPackages() {
		name := "ogcloud-desktop-" + version + "-" + desktop.suffix
		signature, ok := signatures[name]
		if !ok {
			continue
		}
		if err := key.check(signature, name, version); err != nil {
			return Updates{}, fmt.Errorf("signature of %s: %w", name, err)
		}
		known++
		for _, platform := range desktop.platforms {
			updates.Platforms[platform] = Update{URL: strings.TrimSuffix(url, "/") + "/" + name, Signature: signature}
		}
	}
	if known == 0 {
		return Updates{}, fmt.Errorf("no signed package of %s", version)
	}
	if known != len(signatures) {
		names := make([]string, 0, len(signatures))
		for name := range signatures {
			names = append(names, name)
		}
		slices.Sort(names)
		return Updates{}, fmt.Errorf("not every signed package is one of %s: %s", version, strings.Join(names, ", "))
	}
	return updates, nil
}

// Missing lists the packages a release needs that updates does not name.
func (u Updates) Missing() []string {
	var missing []string
	for _, desktop := range desktopPackages() {
		if _, ok := u.Platforms[desktop.platforms[0]]; !ok {
			missing = append(missing, desktop.suffix)
		}
	}
	return missing
}
