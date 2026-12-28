package notices

import (
	"errors"
	"fmt"
	"io"
	"io/fs"
	"path"
	"regexp"
	"strings"
)

// Texts are found by name, whatever ending they have; code such as license.go is none.
var (
	textName   = regexp.MustCompile(`(?i)^((un)?licen[cs]es?|copying|copyright|ofl)([-_. ].*)?$`)
	noticeName = regexp.MustCompile(`(?i)^(third[-_ ]?party[-_ ]?)?notices?([-_. ].*)?$`)
	codeName   = regexp.MustCompile(`(?i)\.(class|go|rs|js|cjs|mjs|ts|java|kt|py|sh|h|html|json|toml|ya?ml|spdx)$`)
)

// maxText is far above any licence; a longer file is something else.
const maxText = 1 << 20

// addTexts puts the licence and NOTICE files that lie directly in files into c.
func (c *Component) addTexts(files fs.FS) error {
	entries, err := fs.ReadDir(files, ".")
	if err != nil {
		return fmt.Errorf("list the files: %w", err)
	}
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		if err := c.addText(files, entry.Name()); err != nil {
			return err
		}
	}
	return nil
}

// addText puts the file into c if its name says that it is a licence or a NOTICE.
func (c *Component) addText(files fs.FS, name string) error {
	base := path.Base(name)
	isText, isNotice := textName.MatchString(base), noticeName.MatchString(base)
	if codeName.MatchString(base) || !isText && !isNotice {
		return nil
	}
	text, err := readText(files, name)
	if err != nil {
		return err
	}
	switch {
	case strings.TrimSpace(text) == "":
	case isText:
		c.Texts = append(c.Texts, text)
	default:
		c.Notices = append(c.Notices, text)
	}
	return nil
}

func readText(files fs.FS, name string) (string, error) {
	file, err := files.Open(name)
	if err != nil {
		return "", fmt.Errorf("open a text: %w", err)
	}
	data, err := io.ReadAll(io.LimitReader(file, maxText+1))
	if err := errors.Join(err, file.Close()); err != nil {
		return "", fmt.Errorf("read %s: %w", name, err)
	}
	if len(data) > maxText {
		return "", fmt.Errorf("%s is too long for a licence", name)
	}
	return string(data), nil
}
