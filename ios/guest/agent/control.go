package main

import (
	"encoding/json"
	"os"
	"sync"
	"syscall"
	"time"
)

// A stream's side in the agent: what it does with the app's frames.
type stream interface {
	data(p []byte)
	eof()
	close()
}

type control struct {
	out     *frameWriter
	mu      sync.Mutex
	streams map[uint32]stream
	nextID  uint32
}

// request is the JSON payload of an OPEN frame from the app.
type request struct {
	Op string `json:"op"`
	// exec
	Argv []string          `json:"argv,omitempty"`
	Env  map[string]string `json:"env,omitempty"`
	User string            `json:"user,omitempty"`
	Cwd  string            `json:"cwd,omitempty"`
	// connect, listen
	Path string `json:"path,omitempty"`
	// connect: how long to retry while the socket isn't there yet
	WaitMs int `json:"waitMs,omitempty"`
	// listen: the socket's mode and owner
	Mode uint32 `json:"mode,omitempty"`
	// signal: the exec stream and the signal
	Stream uint32 `json:"stream,omitempty"`
	Signal int    `json:"signal,omitempty"`
	// accepted (agent to app): the listen stream
	Listen uint32 `json:"listen,omitempty"`
}

func serveControl(path string) {
	for {
		f, err := os.OpenFile(path, os.O_RDWR, 0)
		if err != nil {
			logf("%s: %v", path, err)
			time.Sleep(time.Second)
			continue
		}
		c := &control{out: &frameWriter{w: f}, streams: map[uint32]stream{}, nextID: 2}
		c.run(f)
		f.Close()
		time.Sleep(200 * time.Millisecond)
	}
}

func (c *control) run(f *os.File) {
	for {
		fr, err := readFrame(f)
		if err != nil {
			// The app disconnected: its streams end.
			c.mu.Lock()
			for id, s := range c.streams {
				delete(c.streams, id)
				go s.close()
			}
			c.mu.Unlock()
			return
		}
		c.mu.Lock()
		s := c.streams[fr.stream]
		c.mu.Unlock()
		switch fr.kind {
		case frameOpen:
			var req request
			if err := json.Unmarshal(fr.payload, &req); err != nil {
				c.out.send(fr.stream, frameData, []byte("lindeck-agent: bad request: "+err.Error()+"\n"))
				c.out.closeStream(fr.stream, 2)
				continue
			}
			c.open(fr.stream, req)
		case frameData:
			if s != nil {
				s.data(fr.payload)
			}
		case frameEOF:
			if s != nil {
				s.eof()
			}
		case frameClose:
			c.mu.Lock()
			delete(c.streams, fr.stream)
			c.mu.Unlock()
			if s != nil {
				s.close()
			}
		}
	}
}

func (c *control) add(id uint32, s stream) {
	c.mu.Lock()
	c.streams[id] = s
	c.mu.Unlock()
}

// finish ends a stream from the agent's side.
func (c *control) finish(id uint32, status uint32) {
	c.mu.Lock()
	_, open := c.streams[id]
	delete(c.streams, id)
	c.mu.Unlock()
	if open {
		c.out.closeStream(id, status)
	}
}

// newStream opens a stream from the agent's side.
func (c *control) newStream(req request, s stream) uint32 {
	c.mu.Lock()
	id := c.nextID
	c.nextID += 2
	c.streams[id] = s
	c.mu.Unlock()
	payload, _ := json.Marshal(req)
	c.out.send(id, frameOpen, payload)
	return id
}

func (c *control) fail(id uint32, msg string) {
	c.out.send(id, frameData, []byte("lindeck-agent: "+msg+"\n"))
	c.out.closeStream(id, 1)
}

func (c *control) open(id uint32, req request) {
	switch req.Op {
	case "exec":
		startCommand(c, id, req)
	case "connect":
		go connectSocket(c, id, req)
	case "listen":
		listenSocket(c, id, req)
	case "signal":
		c.mu.Lock()
		target, _ := c.streams[req.Stream].(*command)
		c.mu.Unlock()
		if target != nil {
			syscall.Kill(-target.pid, syscall.Signal(req.Signal))
		}
		c.out.closeStream(id, 0)
	case "uinput":
		kb, err := newUinputKeyboard()
		if err != nil {
			c.fail(id, "/dev/uinput: "+err.Error())
			return
		}
		c.add(id, kb)
	case "gamepad":
		pad, err := newGamepad()
		if err != nil {
			c.fail(id, "/dev/uinput: "+err.Error())
			return
		}
		c.add(id, pad)
	case "poweroff":
		c.out.closeStream(id, 0)
		go powerOff()
	case "ping":
		c.out.closeStream(id, 0)
	default:
		c.fail(id, "unknown request "+req.Op)
	}
}
