package gateway

import (
	"testing"

	nodev1 "github.com/jevzo/ogcloud/data-plane/pkg/gen/proto/ogcloud/node/v1"
)

// The same rule as GrantedNodesTest's in contracts/text (D-0326).
func TestARankGrantsItsNodes(t *testing.T) {
	for _, test := range []struct {
		held, asked string
		want        bool
	}{
		{"ogcloud.admin.npc", "ogcloud.admin.npc", true},
		{"OgCloud.Admin.NPC", "ogcloud.admin.npc", true},
		{"ogcloud.admin.*", "ogcloud.admin.npc", true},
		{"ogcloud.*", "ogcloud.admin.npc", true},
		{"*", "ogcloud.admin.npc", true},
		{"ogcloud.admin", "ogcloud.admin.npc", false},
		{"ogcloud.admin.npc.*", "ogcloud.admin.npc", false},
		{"ogcloud.adm.*", "ogcloud.admin.npc", false},
		{"ogcloud.admin.command", "ogcloud.admin.npc", false},
	} {
		if got := grants(&nodev1.PermissionGroup{Permissions: []string{"lobby.fly", test.held}}, test.asked); got != test.want {
			t.Errorf("%s grants %s: %v", test.held, test.asked, got)
		}
	}
}
