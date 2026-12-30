// Package naming turns contract names such as serverId into Go (ServerId) and Kotlin (SERVER_ID)
// identifiers, and an object's name into a TypeScript one, the same way for every generator.
package naming

import (
	"strings"
	"unicode"
)

// Pascal capitalises the first letter: serverId becomes ServerId.
func Pascal(name string) string {
	return withFirst(name, unicode.ToUpper)
}

// Camel lowers the first letter: PodLabels becomes podLabels.
func Camel(name string) string {
	return withFirst(name, unicode.ToLower)
}

func withFirst(name string, change func(rune) rune) string {
	if name == "" {
		return ""
	}
	runes := []rune(name)
	runes[0] = change(runes[0])
	return string(runes)
}

// UpperSnake splits at capitals: serverId becomes SERVER_ID.
func UpperSnake(name string) string {
	var b strings.Builder
	for i, r := range name {
		if unicode.IsUpper(r) && i > 0 {
			b.WriteByte('_')
		}
		b.WriteRune(unicode.ToUpper(r))
	}
	return b.String()
}
