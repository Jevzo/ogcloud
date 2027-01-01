//go:build !linux && !darwin

package templateloader

import "io/fs"

// inodeOf knows nothing here, so that the package builds and is tested on Windows too; it only ever runs on Linux.
func inodeOf(fs.FileInfo) (changed int64, alone bool) { return 0, false }
