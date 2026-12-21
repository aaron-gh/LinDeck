package main

import (
	"bufio"
	"os"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// guestPath is proot's PATH on Android (Proot.java, GUEST_PATH).
const guestPath = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

// command is an exec stream: the program's output (standard output and error together, as
// Proot.java's redirectErrorStream) goes to the app; the app's DATA is its standard input.
type command struct {
	c     *control
	id    uint32
	pid   int
	stdin *os.File
	mu    sync.Mutex
}

func (cmd *command) data(p []byte) {
	cmd.mu.Lock()
	defer cmd.mu.Unlock()
	if cmd.stdin != nil {
		cmd.stdin.Write(p)
	}
}

func (cmd *command) eof() {
	cmd.mu.Lock()
	defer cmd.mu.Unlock()
	if cmd.stdin != nil {
		cmd.stdin.Close()
		cmd.stdin = nil
	}
}

// close: the app ended the stream; the program's group is ended.
func (cmd *command) close() {
	syscall.Kill(-cmd.pid, syscall.SIGHUP)
	cmd.eof()
}

type account struct {
	uid, gid uint32
	home     string
	name     string
	groups   []uint32
}

// lookupUser reads /etc/passwd and /etc/group for name or a numeric ID. "" is root.
func lookupUser(name string) (account, bool) {
	if name == "" || name == "root" || name == "0" {
		return account{0, 0, "/root", "root", nil}, true
	}
	f, err := os.Open("/etc/passwd")
	if err != nil {
		return account{}, false
	}
	defer f.Close()
	var a account
	found := false
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		fields := strings.Split(sc.Text(), ":")
		if len(fields) < 7 || (fields[0] != name && fields[2] != name) {
			continue
		}
		uid, err1 := strconv.Atoi(fields[2])
		gid, err2 := strconv.Atoi(fields[3])
		if err1 != nil || err2 != nil {
			continue
		}
		a = account{uint32(uid), uint32(gid), fields[5], fields[0], nil}
		found = true
		break
	}
	if !found {
		return account{}, false
	}
	if g, err := os.Open("/etc/group"); err == nil {
		defer g.Close()
		sc := bufio.NewScanner(g)
		for sc.Scan() {
			fields := strings.Split(sc.Text(), ":")
			if len(fields) < 4 {
				continue
			}
			for _, member := range strings.Split(fields[3], ",") {
				if member == a.name {
					if gid, err := strconv.Atoi(fields[2]); err == nil {
						a.groups = append(a.groups, uint32(gid))
					}
				}
			}
		}
	}
	return a, true
}

func startCommand(c *control, id uint32, req request) {
	if len(req.Argv) == 0 {
		c.fail(id, "exec without argv")
		return
	}
	acct, ok := lookupUser(req.User)
	if !ok {
		c.fail(id, "no user "+req.User)
		return
	}
	env := map[string]string{
		"PATH":    guestPath,
		"HOME":    acct.home,
		"USER":    acct.name,
		"LOGNAME": acct.name,
		"TERM":    "xterm-256color",
		"LANG":    "C.UTF-8",
		"TMPDIR":  "/tmp",
	}
	for k, v := range req.Env {
		env[k] = v
	}
	envList := make([]string, 0, len(env))
	for k, v := range env {
		envList = append(envList, k+"="+v)
	}
	argv0 := req.Argv[0]
	if !strings.Contains(argv0, "/") {
		for _, dir := range strings.Split(env["PATH"], ":") {
			if st, err := os.Stat(dir + "/" + argv0); err == nil && !st.IsDir() {
				argv0 = dir + "/" + argv0
				break
			}
		}
	}
	cwd := req.Cwd
	if cwd == "" {
		cwd = "/"
		if st, err := os.Stat(acct.home); err == nil && st.IsDir() {
			cwd = acct.home
		}
	}
	inR, inW, err := os.Pipe()
	if err != nil {
		c.fail(id, err.Error())
		return
	}
	outR, outW, err := os.Pipe()
	if err != nil {
		inR.Close()
		inW.Close()
		c.fail(id, err.Error())
		return
	}
	attr := &syscall.ProcAttr{
		Dir:   cwd,
		Env:   envList,
		Files: []uintptr{inR.Fd(), outW.Fd(), outW.Fd()},
		Sys: &syscall.SysProcAttr{
			Setsid: true,
		},
	}
	if acct.uid != 0 {
		attr.Sys.Credential = &syscall.Credential{Uid: acct.uid, Gid: acct.gid, Groups: acct.groups}
	}
	// The reaper must not take the exit status before it is registered: the lock is held from the
	// fork to the registration.
	childMu.Lock()
	pid, err := syscall.ForkExec(argv0, req.Argv, attr)
	if err == nil {
		childWait[pid] = nil
	}
	childMu.Unlock()
	inR.Close()
	outW.Close()
	if err != nil {
		inW.Close()
		outR.Close()
		c.fail(id, req.Argv[0]+": "+err.Error())
		return
	}
	cmd := &command{c: c, id: id, pid: pid, stdin: inW}
	c.add(id, cmd)
	done := waitChild(pid)
	// Programs the command starts in the background (session.sh's Xvnc) keep the output open after it
	// exits: the stream ends when the command exits, and their output is read and dropped after that.
	outEnded := make(chan struct{})
	var ended sync.Once
	finished := false
	var finishMu sync.Mutex
	go func() {
		buf := make([]byte, 32*1024)
		for {
			n, err := outR.Read(buf)
			if n > 0 {
				finishMu.Lock()
				if !finished {
					c.out.send(id, frameData, buf[:n])
				}
				finishMu.Unlock()
			}
			if err != nil {
				break
			}
		}
		outR.Close()
		ended.Do(func() { close(outEnded) })
	}()
	go func() {
		st := <-done
		status := uint32(st.ExitStatus())
		if st.Signaled() {
			status = 128 + uint32(st.Signal())
		}
		select {
		case <-outEnded:
		case <-time.After(300 * time.Millisecond):
		}
		finishMu.Lock()
		finished = true
		finishMu.Unlock()
		cmd.eof()
		c.finish(id, status)
	}()
}
