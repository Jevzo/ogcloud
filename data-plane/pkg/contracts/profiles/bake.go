package profiles

import (
	"encoding/json"
	"fmt"
	"strings"
)

// Bake variables the image build sets; the tags follow the controller's image names (PodSpecBuilder).
const (
	bakeRegistry   = "REGISTRY"
	bakeVersion    = "VERSION"
	bakeDefault    = "default"
	bakeContext    = "images/server"
	bakeArtifacts  = "build/images"
	defaultImageNS = "ghcr.io/jevzo/ogcloud"
	devVersion     = "dev"
)

type bakeFile struct {
	Variable map[string]bakeVariable `json:"variable"`
	Group    map[string]bakeGroup    `json:"group"`
	Target   map[string]bakeTarget   `json:"target"`
}

type bakeVariable struct {
	Default string `json:"default"`
}

type bakeGroup struct {
	Targets []string `json:"targets"`
}

type bakeTarget struct {
	Context  string            `json:"context"`
	Contexts map[string]string `json:"contexts"`
	Target   string            `json:"target"`
	Args     map[string]string `json:"args"`
	Tags     []string          `json:"tags"`
}

// RenderBake writes a docker buildx bake file with one server image per profile (D-0139): the Dockerfile's stage
// for the platform, the pinned jar and the platform's JVM flags as build args. Geyser's image follows them (D-0286); its
// tag names no version, since the chart, which starts it, knows only the platform's.
func RenderBake(c Catalog) ([]byte, error) {
	file := bakeFile{
		Variable: map[string]bakeVariable{bakeRegistry: {defaultImageNS}, bakeVersion: {devVersion}},
		Group:    map[string]bakeGroup{bakeDefault: {}},
		Target:   map[string]bakeTarget{},
	}
	// What `mise run images:stage` builds for the images to copy.
	contexts := map[string]string{"artifacts": bakeArtifacts}
	targets := make([]string, 0, len(c.Profiles))
	for _, p := range c.Profiles {
		name := BakeTarget(p.ID)
		targets = append(targets, name)
		info, _ := c.platform(p.Platform)
		args := map[string]string{
			"SERVER_URL":     p.Server.URL,
			"SERVER_SHA256":  p.Server.SHA256,
			"SERVER_SOURCE":  p.Server.Source,
			"SERVER_LICENSE": info.License,
			"SERVER_NAME":    info.Name,
			"JVM_FLAGS":      strings.Join(c.JVMFlags[p.Platform], " "),
		}
		if !info.Installer {
			args["SERVER_VERSION"] = p.Version
		} else {
			// The installer's stage installs this loader for this Minecraft version.
			args["LOADER_VERSION"] = p.Server.Loader
			args["MINECRAFT_VERSION"] = p.Version
		}
		if m := p.Server.Minecraft; m != nil {
			args["MINECRAFT_SERVER_URL"] = m.URL
			args["MINECRAFT_SERVER_SHA256"] = m.SHA256
		}
		file.Target[name] = bakeTarget{
			Context:  bakeContext,
			Contexts: contexts,
			Target:   info.Stage,
			Args:     args,
			Tags:     []string{fmt.Sprintf("${%s}/%s:%s-${%s}", bakeRegistry, p.Platform, p.Version, bakeVersion)},
		}
	}
	// Validate made sure there is one.
	geyser, _ := c.bedrock(geyserID)
	targets = append(targets, geyserID)
	file.Target[geyserID] = bakeTarget{
		Context:  bakeContext,
		Contexts: contexts,
		Target:   geyserID,
		Args: map[string]string{
			"SERVER_URL":     geyser.URL,
			"SERVER_SHA256":  geyser.SHA256,
			"SERVER_SOURCE":  geyser.Source,
			"SERVER_LICENSE": geyserLicense,
			"SERVER_NAME":    geyserName,
			"SERVER_VERSION": geyser.Version,
		},
		Tags: []string{fmt.Sprintf("${%s}/%s:${%s}", bakeRegistry, geyserID, bakeVersion)},
	}
	file.Group[bakeDefault] = bakeGroup{Targets: targets}
	encoded, err := json.MarshalIndent(file, "", "  ")
	if err != nil {
		return nil, fmt.Errorf("encode bake file: %w", err)
	}
	return append(encoded, '\n'), nil
}

// BakeTarget is a profile's target name; bake names allow no dots.
func BakeTarget(profileID string) string {
	return strings.ReplaceAll(profileID, ".", "_")
}
