package release

import (
	"bytes"
	"crypto/ed25519"
	"encoding/base64"
	"errors"
	"fmt"
	"slices"
	"strings"
)

const (
	algorithmSize = 2
	keyIDSize     = 8
	trustedPrefix = "trusted comment: "
)

// updateKey is the public half of the key that signs updates: minisign's, whose files Tauri wraps in base64 once more.
type updateKey struct {
	id  []byte
	key ed25519.PublicKey
}

func parseUpdateKey(text string) (updateKey, error) {
	lines, err := minisignLines(text, 2)
	if err != nil {
		return updateKey{}, fmt.Errorf("public key: %w", err)
	}
	id, key, err := minisignField(lines[1], ed25519.PublicKeySize)
	if err != nil {
		return updateKey{}, fmt.Errorf("public key: %w", err)
	}
	return updateKey{id: id, key: key}, nil
}

// check tells whether the signature is this key's and names that file and version. It does not read the file, which was
// signed moments ago; a wrong key is what would keep every installed app from updating.
func (k updateKey) check(text, file, version string) error {
	lines, err := minisignLines(text, 4)
	if err != nil {
		return err
	}
	id, signature, err := minisignField(lines[1], ed25519.SignatureSize)
	if err != nil {
		return err
	}
	if !bytes.Equal(id, k.id) {
		return fmt.Errorf("made with key %x instead of %x", id, k.id)
	}
	comment, ok := strings.CutPrefix(lines[2], trustedPrefix)
	if !ok {
		return errors.New("no trusted comment")
	}
	whole, err := base64.StdEncoding.DecodeString(lines[3])
	if err != nil {
		return fmt.Errorf("decode: %w", err)
	}
	if !ed25519.Verify(k.key, slices.Concat(signature, []byte(comment)), whole) {
		return errors.New("not made with the app's key")
	}
	signed := strings.Split(comment, "\t")
	for _, want := range []string{"file:" + file, "version:" + version} {
		if !slices.Contains(signed, want) {
			return fmt.Errorf("no %q in %q", want, comment)
		}
	}
	return nil
}

func minisignLines(text string, count int) ([]string, error) {
	data, err := base64.StdEncoding.DecodeString(strings.TrimSpace(text))
	if err != nil {
		return nil, fmt.Errorf("decode: %w", err)
	}
	lines := strings.Split(strings.TrimSpace(string(data)), "\n")
	if len(lines) != count {
		return nil, fmt.Errorf("%d lines instead of %d", len(lines), count)
	}
	return lines, nil
}

// minisignField splits what follows a comment: the algorithm, the key's id and the key or signature itself.
func minisignField(line string, size int) (id, value []byte, err error) {
	data, err := base64.StdEncoding.DecodeString(line)
	if err != nil {
		return nil, nil, fmt.Errorf("decode: %w", err)
	}
	if len(data) != algorithmSize+keyIDSize+size {
		return nil, nil, fmt.Errorf("%d bytes instead of %d", len(data), algorithmSize+keyIDSize+size)
	}
	return data[algorithmSize : algorithmSize+keyIDSize], data[algorithmSize+keyIDSize:], nil
}
