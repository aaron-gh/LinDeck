package main

import (
	"os"
	"sync"
	"syscall"
	"time"
)

// The file systems an installation's programs expect beside what the initramfs mounted (/dev, /proc,
// /sys, /run, /run/lindeck/distro).
func initSystem() {
	mounts := []struct {
		source, target, fstype, data string
		flags                        uintptr
	}{
		{"devpts", "/dev/pts", "devpts", "gid=5,mode=620,ptmxmode=666", syscall.MS_NOSUID | syscall.MS_NOEXEC},
		{"tmpfs", "/dev/shm", "tmpfs", "mode=1777", syscall.MS_NOSUID | syscall.MS_NODEV},
		{"mqueue", "/dev/mqueue", "mqueue", "", syscall.MS_NOSUID | syscall.MS_NODEV | syscall.MS_NOEXEC},
		{"cgroup2", "/sys/fs/cgroup", "cgroup2", "nsdelegate", syscall.MS_NOSUID | syscall.MS_NODEV | syscall.MS_NOEXEC},
		{"binfmt_misc", "/proc/sys/fs/binfmt_misc", "binfmt_misc", "", syscall.MS_NOSUID | syscall.MS_NODEV | syscall.MS_NOEXEC},
		{"fusectl", "/sys/fs/fuse/connections", "fusectl", "", 0},
	}
	for _, m := range mounts {
		os.MkdirAll(m.target, 0755)
		if err := syscall.Mount(m.source, m.target, m.fstype, m.flags, m.data); err != nil && err != syscall.EBUSY {
			logf("mount %s: %v", m.target, err)
		}
	}
	for _, link := range [][2]string{{"/proc/self/fd", "/dev/fd"}, {"/proc/self/fd/0", "/dev/stdin"},
		{"/proc/self/fd/1", "/dev/stdout"}, {"/proc/self/fd/2", "/dev/stderr"}} {
		os.Symlink(link[0], link[1])
	}
	// LinDeck's sockets and FIFOs, made by root and by the Linux user, as in the app's run folder on Android.
	os.MkdirAll("/run/lindeck", 01777)
	os.Chmod("/run/lindeck", 01777)
	os.MkdirAll("/run/user", 0755)
	os.MkdirAll("/tmp", 01777)
	os.Chmod("/tmp", 01777)
	syscall.Sethostname([]byte("lindeck"))
	os.Setenv("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
}

// Exit statuses of children, by process ID, for the commands that wait for them. Init adopts every
// orphan; those are reaped and forgotten.
var (
	childMu    sync.Mutex
	childWait  = map[int]chan syscall.WaitStatus{}
	childEarly = map[int]syscall.WaitStatus{}
)

// waitChild returns a channel for the exit status of pid, which this program started.
func waitChild(pid int) chan syscall.WaitStatus {
	ch := make(chan syscall.WaitStatus, 1)
	childMu.Lock()
	if st, ok := childEarly[pid]; ok {
		delete(childEarly, pid)
		ch <- st
	} else {
		childWait[pid] = ch
	}
	childMu.Unlock()
	return ch
}

// started records pid as a child whose status is wanted, before the reaper can see it end.
func started(pid int) {
	childMu.Lock()
	if _, ok := childWait[pid]; !ok {
		childWait[pid] = nil
	}
	childMu.Unlock()
}

func reapChildren() {
	for {
		var st syscall.WaitStatus
		pid, err := syscall.Wait4(-1, &st, 0, nil)
		if err == syscall.ECHILD {
			time.Sleep(200 * time.Millisecond)
			continue
		}
		if err != nil || pid <= 0 {
			continue
		}
		childMu.Lock()
		ch, known := childWait[pid]
		if known {
			delete(childWait, pid)
			if ch != nil {
				ch <- st
			} else {
				childEarly[pid] = st
			}
		}
		childMu.Unlock()
	}
}

// powerOff ends every process, writes the disk and powers the VM off; QEMU pauses until the app
// powers it on again. Under systemd (the agent is a service) the same: systemd is left, unharmed.
func powerOff() {
	logf("powering off")
	syscall.Kill(-1, syscall.SIGTERM)
	time.Sleep(2 * time.Second)
	syscall.Kill(-1, syscall.SIGKILL)
	syscall.Sync()
	syscall.Mount("", "/", "", syscall.MS_REMOUNT|syscall.MS_RDONLY, "")
	syscall.Sync()
	syscall.Reboot(syscall.LINUX_REBOOT_CMD_POWER_OFF)
	os.Exit(0)
}
