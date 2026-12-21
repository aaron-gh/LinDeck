package main

import (
	"net"
	"os"
	"sync"
	"syscall"
	"time"
)

// conn is a stream joined to a Unix socket connection in the guest.
type conn struct {
	c    *control
	id   uint32
	sock *net.UnixConn
	once sync.Once
}

func (s *conn) data(p []byte) { s.sock.Write(p) }
func (s *conn) eof()          { s.sock.CloseWrite() }
func (s *conn) close()        { s.once.Do(func() { s.sock.Close() }) }

// pump sends what the guest's side writes to the app, and ends the stream when it closes.
func (s *conn) pump() {
	buf := make([]byte, 64*1024)
	for {
		n, err := s.sock.Read(buf)
		if n > 0 {
			s.c.out.send(s.id, frameData, buf[:n])
		}
		if err != nil {
			break
		}
	}
	s.close()
	s.c.finish(s.id, 0)
}

// connectSocket: the app connects to a socket in the guest (Xvnc's vnc.sock), waiting up to WaitMs
// for it to appear.
func connectSocket(c *control, id uint32, req request) {
	deadline := time.Now().Add(time.Duration(req.WaitMs) * time.Millisecond)
	for {
		u, err := net.DialUnix("unix", nil, &net.UnixAddr{Name: req.Path, Net: "unix"})
		if err == nil {
			s := &conn{c: c, id: id, sock: u}
			c.add(id, s)
			s.pump()
			return
		}
		if time.Now().After(deadline) {
			c.fail(id, req.Path+": "+err.Error())
			return
		}
		time.Sleep(100 * time.Millisecond)
	}
}

// listener is a listen stream: a socket in the guest whose connections go to the app, each as a
// stream the agent opens ("accepted", with the listen stream's ID). The app is the server of the
// socket, as LinDeck on Android is of keys.sock (KeyBridge.java).
type listener struct {
	c  *control
	id uint32
	l  *net.UnixListener
}

func (l *listener) data([]byte) {}
func (l *listener) eof()        {}
func (l *listener) close() {
	l.l.Close()
}

func listenSocket(c *control, id uint32, req request) {
	os.Remove(req.Path)
	l, err := net.ListenUnix("unix", &net.UnixAddr{Name: req.Path, Net: "unix"})
	if err != nil {
		c.fail(id, req.Path+": "+err.Error())
		return
	}
	l.SetUnlinkOnClose(true)
	mode := os.FileMode(0666)
	if req.Mode != 0 {
		mode = os.FileMode(req.Mode)
	}
	os.Chmod(req.Path, mode)
	if req.User != "" {
		if acct, ok := lookupUser(req.User); ok {
			syscall.Chown(req.Path, int(acct.uid), int(acct.gid))
		}
	}
	ls := &listener{c: c, id: id, l: l}
	c.add(id, ls)
	go func() {
		for {
			u, err := l.AcceptUnix()
			if err != nil {
				break
			}
			s := &conn{c: c, sock: u}
			s.id = c.newStream(request{Op: "accepted", Listen: id, Path: req.Path}, s)
			go s.pump()
		}
		c.finish(id, 0)
	}()
}
