package release

import (
	"encoding/json"
	"strings"
	"testing"
)

const packages = "https://example.com/packages/v2.0.0-alpha.14"

func signed(names ...string) map[string]string {
	signatures := map[string]string{}
	for _, name := range names {
		signatures["ogcloud-desktop-2.0.0-alpha.14-"+name] = "signature of " + name
	}
	return signatures
}

func TestDesktopUpdates(t *testing.T) {
	updates, err := DesktopUpdates("2.0.0-alpha.14", packages+"/", signed("macos.app.tar.gz", "linux-arm64.deb"))
	if err != nil {
		t.Fatalf("DesktopUpdates() error = %v", err)
	}
	got, err := json.MarshalIndent(updates, "", "  ")
	if err != nil {
		t.Fatal(err)
	}
	want := `{
  "version": "2.0.0-alpha.14",
  "platforms": {
    "darwin-aarch64": {
      "url": "https://example.com/packages/v2.0.0-alpha.14/ogcloud-desktop-2.0.0-alpha.14-macos.app.tar.gz",
      "signature": "signature of macos.app.tar.gz"
    },
    "darwin-x86_64": {
      "url": "https://example.com/packages/v2.0.0-alpha.14/ogcloud-desktop-2.0.0-alpha.14-macos.app.tar.gz",
      "signature": "signature of macos.app.tar.gz"
    },
    "linux-aarch64-deb": {
      "url": "https://example.com/packages/v2.0.0-alpha.14/ogcloud-desktop-2.0.0-alpha.14-linux-arm64.deb",
      "signature": "signature of linux-arm64.deb"
    }
  }
}`
	if string(got) != want {
		t.Errorf("DesktopUpdates() =\n%s\nwant\n%s", got, want)
	}
	if missing := updates.Missing(); len(missing) != len(desktopPackages())-2 {
		t.Errorf("Missing() = %q", missing)
	}
}

func TestDesktopUpdatesOfAWholeRelease(t *testing.T) {
	var names []string
	for _, desktop := range desktopPackages() {
		names = append(names, desktop.suffix)
	}
	updates, err := DesktopUpdates("2.0.0-alpha.14", packages, signed(names...))
	if err != nil {
		t.Fatalf("DesktopUpdates() error = %v", err)
	}
	if missing := updates.Missing(); len(missing) != 0 {
		t.Errorf("Missing() = %q, want none", missing)
	}
}

func TestDesktopUpdatesRefusals(t *testing.T) {
	tests := []struct {
		name       string
		signatures map[string]string
		wantErr    string
	}{
		{name: "nothing signed", wantErr: "no signed package"},
		{name: "another version", signatures: map[string]string{"ogcloud-desktop-1.0.0-linux-x64.deb": "s"}, wantErr: "no signed package"},
		{name: "one nobody knows", signatures: signed("linux-x64.deb", "linux-x64.snap"), wantErr: "linux-x64.snap"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			_, err := DesktopUpdates("2.0.0-alpha.14", packages, tt.signatures)
			if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
				t.Fatalf("DesktopUpdates() error = %v, want one containing %q", err, tt.wantErr)
			}
		})
	}
}
