package templateloader

import "syscall"

// changedAt is as on Linux, for the tests on a Mac.
func changedAt(inode *syscall.Stat_t) int64 { return inode.Ctimespec.Nano() }
