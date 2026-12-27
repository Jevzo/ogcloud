package release

import (
	"bytes"
	"crypto/ed25519"
	"encoding/base64"
	"encoding/json"
	"slices"
	"strings"
	"testing"
)

const (
	packages = "https://example.com/packages/v2.0.0-alpha.14"
	version  = "2.0.0-alpha.14"
)

// signer signs as `tauri signer sign` does, except that nothing is read of the package.
type signer struct {
	id      string
	private ed25519.PrivateKey
}

func newSigner(id string, seed byte) signer {
	return signer{id: id, private: ed25519.NewKeyFromSeed(bytes.Repeat([]byte{seed}, ed25519.SeedSize))}
}

func (s signer) publicKey() string {
	public, _ := s.private.Public().(ed25519.PublicKey)
	return wrap("untrusted comment: minisign public key", s.field(public))
}

func (s signer) sign(comment string) string {
	signature := ed25519.Sign(s.private, []byte("a package's hash"))
	whole := ed25519.Sign(s.private, slices.Concat(signature, []byte(comment)))
	return wrap("untrusted comment: signature from tauri secret key", s.field(signature),
		trustedPrefix+comment, base64.StdEncoding.EncodeToString(whole))
}

func (s signer) field(value []byte) string {
	return base64.StdEncoding.EncodeToString(slices.Concat([]byte("Ed"), []byte(s.id), value))
}

func wrap(lines ...string) string {
	return base64.StdEncoding.EncodeToString([]byte(strings.Join(lines, "\n") + "\n"))
}

func (s signer) signAll(suffixes ...string) map[string]string {
	signatures := map[string]string{}
	for _, suffix := range suffixes {
		name := "ogcloud-desktop-" + version + "-" + suffix
		signatures[name] = s.sign("timestamp:1798322695\tfile:" + name + "\tversion:" + version)
	}
	return signatures
}

func TestDesktopUpdates(t *testing.T) {
	ours := newSigner("ours----", 1)
	signatures := ours.signAll("macos.app.tar.gz", "linux-arm64.deb")
	updates, err := DesktopUpdates(version, packages+"/", ours.publicKey(), signatures)
	if err != nil {
		t.Fatalf("DesktopUpdates() error = %v", err)
	}
	got, err := json.MarshalIndent(updates, "", "  ")
	if err != nil {
		t.Fatal(err)
	}
	mac, deb := "ogcloud-desktop-2.0.0-alpha.14-macos.app.tar.gz", "ogcloud-desktop-2.0.0-alpha.14-linux-arm64.deb"
	want := `{
  "version": "2.0.0-alpha.14",
  "platforms": {
    "darwin-aarch64": {
      "url": "https://example.com/packages/v2.0.0-alpha.14/` + mac + `",
      "signature": "` + signatures[mac] + `"
    },
    "darwin-x86_64": {
      "url": "https://example.com/packages/v2.0.0-alpha.14/` + mac + `",
      "signature": "` + signatures[mac] + `"
    },
    "linux-aarch64-deb": {
      "url": "https://example.com/packages/v2.0.0-alpha.14/` + deb + `",
      "signature": "` + signatures[deb] + `"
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
	ours := newSigner("ours----", 1)
	updates, err := DesktopUpdates(version, packages, ours.publicKey(), ours.signAll(names...))
	if err != nil {
		t.Fatalf("DesktopUpdates() error = %v", err)
	}
	if missing := updates.Missing(); len(missing) != 0 {
		t.Errorf("Missing() = %q, want none", missing)
	}
}

func TestDesktopUpdatesRefusals(t *testing.T) {
	ours := newSigner("ours----", 1)
	deb := "ogcloud-desktop-" + version + "-linux-x64.deb"
	one := func(signature string) map[string]string { return map[string]string{deb: signature} }
	tests := []struct {
		name       string
		publicKey  string
		signatures map[string]string
		wantErr    string
	}{
		{name: "nothing signed", wantErr: "no signed package"},
		{name: "another version", signatures: map[string]string{"ogcloud-desktop-1.0.0-linux-x64.deb": "s"}, wantErr: "no signed package"},
		{name: "one nobody knows", signatures: ours.signAll("linux-x64.deb", "linux-x64.snap"), wantErr: "linux-x64.snap"},
		{name: "no key", publicKey: "no key!", wantErr: "public key: decode"},
		{name: "half a key", publicKey: wrap("untrusted comment", "AAAA"), wantErr: "public key: 3 bytes instead of 42"},
		{name: "another key", signatures: newSigner("theirs--", 2).signAll("linux-x64.deb"), wantErr: "made with key"},
		{name: "another key under our id", signatures: newSigner("ours----", 2).signAll("linux-x64.deb"), wantErr: "not made with the app's key"},
		{name: "another file", signatures: one(ours.sign("file:other.deb\tversion:" + version)), wantErr: `no "file:`},
		{name: "signed as another version", signatures: one(ours.sign("file:" + deb + "\tversion:1.0.0")), wantErr: `no "version:`},
		{name: "signed as no version", signatures: one(ours.sign("file:" + deb)), wantErr: `no "version:`},
		{name: "no signature", signatures: one(wrap("untrusted comment", "AAAA")), wantErr: "2 lines instead of 4"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			publicKey := ours.publicKey()
			if tt.publicKey != "" {
				publicKey = tt.publicKey
			}
			_, err := DesktopUpdates(version, packages, publicKey, tt.signatures)
			if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
				t.Fatalf("DesktopUpdates() error = %v, want one containing %q", err, tt.wantErr)
			}
		})
	}
}
