package bootstrap

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
)

const (
	// 16 random bytes is the floor for anything secret.
	minBytes   = 16
	minRSABits = 2048
	alphabet   = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
)

// Make returns the generator's value, drawing randomness from random. Values are never overwritten, so a
// generator that would make a weak or empty one is refused here as well as in Validate.
func (g Generator) Make(random io.Reader) (string, error) {
	if err := g.Validate(); err != nil {
		return "", err
	}
	if g.Generate == "" {
		return g.Value, nil
	}
	switch g.Generate {
	case "rsa":
		return rsaKey(random, g.Bits)
	case "ec-p384":
		return ecKey(random)
	case "alnum":
		return alnum(random, g.Length)
	}
	raw := make([]byte, g.Bytes)
	if _, err := io.ReadFull(random, raw); err != nil {
		return "", fmt.Errorf("random bytes: %w", err)
	}
	switch g.Generate {
	case "hex":
		return hex.EncodeToString(raw), nil
	case "base64":
		return base64.StdEncoding.EncodeToString(raw), nil
	default:
		return base64.RawURLEncoding.EncodeToString(raw), nil
	}
}

func alnum(random io.Reader, length int) (string, error) {
	out := make([]byte, length)
	limit := big.NewInt(int64(len(alphabet)))
	for i := range out {
		n, err := rand.Int(random, limit)
		if err != nil {
			return "", fmt.Errorf("random index: %w", err)
		}
		out[i] = alphabet[n.Int64()]
	}
	return string(out), nil
}

// rsaKey returns a PKCS#8 PEM private key, as the API reads its signing keys (D-0090).
func rsaKey(random io.Reader, bits int) (string, error) {
	key, err := rsa.GenerateKey(random, bits)
	if err != nil {
		return "", fmt.Errorf("generate RSA key: %w", err)
	}
	der, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return "", fmt.Errorf("encode RSA key: %w", err)
	}
	return string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der})), nil
}

// ecKey returns a P-384 private key as openssl writes it, with its public key: Geyser's identity (D-0286).
func ecKey(random io.Reader) (string, error) {
	key, err := ecdsa.GenerateKey(elliptic.P384(), random)
	if err != nil {
		return "", fmt.Errorf("generate EC key: %w", err)
	}
	der, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		return "", fmt.Errorf("encode EC key: %w", err)
	}
	return string(pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: der})), nil
}
