package templateloader

import (
	"io/fs"
	"syscall"
)

// inodeOf is what the kernel knows of a file: when it last changed in any way, which no program can set, and whether it
// has no second name.
func inodeOf(info fs.FileInfo) (changed int64, alone bool) {
	inode, known := info.Sys().(*syscall.Stat_t)
	if !known {
		return 0, false
	}
	return inode.Ctim.Nano(), inode.Nlink == 1
}
