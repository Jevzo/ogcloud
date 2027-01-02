package templateloader

import (
	"io/fs"
	"syscall"
)

// inodeOf is as on Linux, for the tests on a Mac.
func inodeOf(info fs.FileInfo) (changed int64, alone bool) {
	inode, known := info.Sys().(*syscall.Stat_t)
	if !known {
		return 0, false
	}
	return inode.Ctimespec.Nano(), inode.Nlink == 1
}
