package gateway

import (
	"encoding/csv"
	"os"
	"testing"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
)

// The cases are shared with contracts/text's GrantedNodes, which decides the same in game and in the API (D-0326).
func TestARankGrantsItsNodes(t *testing.T) {
	file, err := os.Open("../../contracts/testdata/granted-nodes.csv")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = file.Close() }()
	cases, err := csv.NewReader(file).ReadAll()
	if err != nil || len(cases) < 2 {
		t.Fatalf("read %d cases: %v", len(cases), err)
	}
	for _, test := range cases[1:] {
		held, asked, want := test[0], test[1], test[2] == "true"
		if got := grants(&nodev1.PermissionGroup{Permissions: []string{"lobby.fly", held}}, asked); got != want {
			t.Errorf("%s grants %s: %v", held, asked, got)
		}
	}
}
