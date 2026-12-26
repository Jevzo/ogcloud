package templateloader

import "syscall"

// changedAt is when the kernel last saw a file change in any way, which no program can set.
func changedAt(inode *syscall.Stat_t) int64 { return inode.Ctim.Nano() }
