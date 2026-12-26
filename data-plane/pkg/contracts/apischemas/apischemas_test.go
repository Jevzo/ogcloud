package apischemas

import (
	"strings"
	"testing"
)

const contract = `
openapi: 3.1.0
components:
  schemas:
    Overview:
      type: object
      properties:
        players: {type: integer, format: int32}
        states: {type: object, additionalProperties: {type: integer, format: int32}}
        problems: {type: array, items: {$ref: "#/components/schemas/Problem"}}
        unread: {type: boolean}
      required: [players, problems, unread]
    Problem:
      type: object
      properties:
        kind: {type: string, enum: [NO_LEADER]}
        since: {type: [string, "null"], format: date-time}
`

const cutOut = `{
  "$schema": "http://json-schema.org/draft-07/schema#",
  "definitions": {
    "Overview": {
      "properties": {
        "players": {
          "format": "int32",
          "type": "integer"
        },
        "problems": {
          "items": {
            "$ref": "#/definitions/Problem"
          },
          "type": "array"
        },
        "states": {
          "additionalProperties": {
            "format": "int32",
            "type": "integer"
          },
          "type": "object"
        }
      },
      "required": [
        "players",
        "problems"
      ],
      "type": "object"
    },
    "Problem": {
      "properties": {
        "kind": {
          "type": "string"
        },
        "since": {
          "type": [
            "string",
            "null"
          ]
        }
      },
      "type": "object"
    }
  }
}
`

func picks(t *testing.T, texts ...string) []Pick {
	t.Helper()
	var parsed []Pick
	for _, text := range texts {
		pick, err := ParsePick(text)
		if err != nil {
			t.Fatalf("ParsePick(%q): %v", text, err)
		}
		parsed = append(parsed, pick)
	}
	return parsed
}

func TestRenderKeepsOnlyWhatIsReadAndLeavesStringsOpen(t *testing.T) {
	got, err := Render([]byte(contract), picks(t, "Overview:players,states,problems", "Problem:kind,since"))
	if err != nil {
		t.Fatalf("Render: %v", err)
	}
	if string(got) != cutOut {
		t.Errorf("got\n%s", got)
	}
}

func TestRenderRefusesWhatTheContractDoesNotHold(t *testing.T) {
	for want, texts := range map[string][]string{
		"no schema Gone":                 {"Gone:x"},
		"Overview: it has no property x": {"Overview:x"},
		"Problem has to be picked too":   {"Overview:problems"},
	} {
		if _, err := Render([]byte(contract), picks(t, texts...)); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("%v: got %v, want %q", texts, err, want)
		}
	}
}

func TestParsePickNeedsASchemaAndProperties(t *testing.T) {
	for _, text := range []string{"", "Overview", "Overview:", ":players"} {
		if _, err := ParsePick(text); err == nil {
			t.Errorf("%q was taken", text)
		}
	}
}
