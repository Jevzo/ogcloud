package templateparts

import (
	"bytes"
	"errors"
	"io"
	"math/rand/v2"
	"strings"
	"testing"

	"github.com/jevzo/ogcloud/data-plane/pkg/templateobjects"
)

func noise(size int) []byte {
	random := rand.New(rand.NewPCG(7, 7)) //nolint:gosec // G404: the same bytes in every run.
	content := make([]byte, size)
	for i := range content {
		content[i] = byte(random.Uint32())
	}
	return content
}

func TestPartsComeBackAsTheyWere(t *testing.T) {
	buffer := make([]byte, templateobjects.PartBytes)
	for name, content := range map[string][]byte{
		"a full part nothing compresses": noise(templateobjects.PartBytes),
		"zeros":                          make([]byte, templateobjects.PartBytes),
		"one byte":                       {1},
	} {
		t.Run(name, func(t *testing.T) {
			var stored bytes.Buffer
			if err := Pack(content, &stored); err != nil {
				t.Fatalf("Pack: %v", err)
			}
			if stored.Len() > templateobjects.MaxStoredPartBytes {
				t.Errorf("stored as %d bytes", stored.Len())
			}
			back, err := Unpack(&stored, Part{Sum: SumOf(content), Size: int64(len(content))}, buffer)
			if err != nil || !bytes.Equal(back, content) {
				t.Errorf("Unpack: %d bytes, %v", len(back), err)
			}
		})
	}
}

func TestADownloadThatBrokeOffIsNoDamage(t *testing.T) {
	content := noise(50_000)
	var stored bytes.Buffer
	if err := Pack(content, &stored); err != nil {
		t.Fatalf("Pack: %v", err)
	}
	part := Part{Sum: SumOf(content), Size: int64(len(content))}
	buffer := make([]byte, templateobjects.PartBytes)
	damaged := bytes.Clone(stored.Bytes())
	damaged[len(damaged)/2] ^= 0xff
	longer, shorter := part, part
	longer.Size--
	shorter.Size++
	tests := map[string]struct {
		stored io.Reader
		part   Part
		damage bool
	}{
		"broken off":             {bytes.NewReader(stored.Bytes()[:20_000]), part, false},
		"a flipped byte":         {bytes.NewReader(damaged), part, true},
		"another part":           {bytes.NewReader(stored.Bytes()), Part{Sum: SumOf([]byte("x")), Size: part.Size}, true},
		"longer than announced":  {bytes.NewReader(stored.Bytes()), longer, true},
		"shorter than announced": {bytes.NewReader(stored.Bytes()), shorter, true},
		"an error page":          {strings.NewReader("<html>not found, and a few bytes more</html>"), part, true},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			_, err := Unpack(test.stored, test.part, buffer)
			if err == nil || errors.Is(err, ErrContent) != test.damage {
				t.Errorf("Unpack: %v, want damage %t", err, test.damage)
			}
		})
	}
}
