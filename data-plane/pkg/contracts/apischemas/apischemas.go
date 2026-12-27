// Package apischemas cuts the few schemas an app reads out of the OpenAPI contract, as a JSON Schema its own language's
// generator turns into types.
package apischemas

import (
	"encoding/json"
	"fmt"
	"maps"
	"slices"
	"strings"

	"go.yaml.in/yaml/v3"
)

const (
	contractRef = "#/components/schemas/"
	schemaRef   = "#/definitions/"
)

// Pick names a schema and those of its properties that are read. What nobody reads stays out, since an app and a network
// of different versions meet: a field that is missing on one side may not fail the other.
type Pick struct {
	Schema     string
	Properties []string
}

// ParsePick reads "Schema:property,property".
func ParsePick(text string) (Pick, error) {
	schema, properties, found := strings.Cut(text, ":")
	if !found || schema == "" || properties == "" {
		return Pick{}, fmt.Errorf("%q is not Schema:property,property", text)
	}
	return Pick{Schema: schema, Properties: strings.Split(properties, ",")}, nil
}

type document struct {
	Components struct {
		Schemas map[string]object `yaml:"schemas"`
	} `yaml:"components"`
}

type object = map[string]any

// Render gives the picked schemas of an OpenAPI document.
func Render(contract []byte, picks []Pick) ([]byte, error) {
	var parsed document
	if err := yaml.Unmarshal(contract, &parsed); err != nil {
		return nil, fmt.Errorf("parse the contract: %w", err)
	}
	definitions := object{}
	for _, pick := range picks {
		definitions[pick.Schema] = nil
	}
	for _, pick := range picks {
		schema, known := parsed.Components.Schemas[pick.Schema]
		if !known {
			return nil, fmt.Errorf("the contract has no schema %s", pick.Schema)
		}
		definition, err := cut(schema, pick.Properties, definitions)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", pick.Schema, err)
		}
		definitions[pick.Schema] = definition
	}
	rendered, err := json.MarshalIndent(object{
		"$schema":     "http://json-schema.org/draft-07/schema#",
		"definitions": definitions,
	}, "", "  ")
	if err != nil {
		return nil, fmt.Errorf("render the schemas: %w", err)
	}
	return append(rendered, '\n'), nil
}

func cut(schema object, names []string, definitions object) (object, error) {
	all, _ := schema["properties"].(object)
	properties := object{}
	for _, name := range names {
		property, known := all[name].(object)
		if !known {
			return nil, fmt.Errorf("it has no property %s", name)
		}
		opened, err := open(property, definitions)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", name, err)
		}
		properties[name] = opened
	}
	result := object{"type": "object", "properties": properties}
	required, _ := schema["required"].([]any)
	required = slices.DeleteFunc(slices.Clone(required), func(name any) bool {
		text, _ := name.(string)
		return !slices.Contains(names, text)
	})
	if len(required) > 0 {
		result["required"] = required
	}
	return result, nil
}

// open lets a string be any string: a newer network may send values this contract does not name yet.
func open(schema, definitions object) (object, error) {
	if ref, isRef := schema["$ref"].(string); isRef {
		name := strings.TrimPrefix(ref, contractRef)
		if _, picked := definitions[name]; !picked {
			return nil, fmt.Errorf("%s has to be picked too", name)
		}
		return object{"$ref": schemaRef + name}, nil
	}
	opened := maps.Clone(schema)
	if isString(schema["type"]) {
		delete(opened, "enum")
		delete(opened, "format")
	}
	for _, key := range []string{"items", "additionalProperties"} {
		nested, exists := schema[key].(object)
		if !exists {
			continue
		}
		inner, err := open(nested, definitions)
		if err != nil {
			return nil, err
		}
		opened[key] = inner
	}
	return opened, nil
}

// isString also knows a string that may be null, whose type is a list.
func isString(kind any) bool {
	if kinds, isList := kind.([]any); isList {
		return slices.Contains(kinds, any("string"))
	}
	return kind == "string"
}
