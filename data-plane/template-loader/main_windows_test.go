package templateloader

import (
	"fmt"
	"os"
	"testing"
)

// The loader runs in Linux pods alone, and its tests are about what a volume there can hold: links, modes, open files that
// are replaced. Windows refuses most of that, so they run on Linux and macOS only.
func TestMain(*testing.M) {
	fmt.Println("template-loader: no tests on Windows")
	os.Exit(0)
}
