package main

import (
	"encoding/binary"
	"io"
	"sync"
)

// The control port carries streams in frames: u32 LE stream ID, u8 type, u32 LE payload length,
// payload. The app's streams have odd IDs, the agent's even IDs.
//
//	OPEN  payload: a JSON request (request.go)
//	DATA  payload: bytes of the stream
//	EOF   no more DATA from the sender
//	CLOSE payload: u32 LE status (commands: the wait status's exit code, or 128 + signal); the
//	      stream ends in both directions
const (
	frameOpen  = 1
	frameData  = 2
	frameEOF   = 3
	frameClose = 4

	maxPayload = 1 << 20
)

type frame struct {
	stream  uint32
	kind    byte
	payload []byte
}

func readFrame(r io.Reader) (frame, error) {
	var h [9]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return frame{}, err
	}
	f := frame{stream: binary.LittleEndian.Uint32(h[0:4]), kind: h[4]}
	n := binary.LittleEndian.Uint32(h[5:9])
	if n > maxPayload {
		return frame{}, io.ErrUnexpectedEOF
	}
	f.payload = make([]byte, n)
	_, err := io.ReadFull(r, f.payload)
	return f, err
}

// frameWriter writes whole frames to the port, from any goroutine.
type frameWriter struct {
	mu sync.Mutex
	w  io.Writer
}

func (fw *frameWriter) send(stream uint32, kind byte, payload []byte) error {
	for {
		n := len(payload)
		if n > maxPayload {
			n = maxPayload
		}
		buf := make([]byte, 9+n)
		binary.LittleEndian.PutUint32(buf[0:4], stream)
		buf[4] = kind
		binary.LittleEndian.PutUint32(buf[5:9], uint32(n))
		copy(buf[9:], payload[:n])
		fw.mu.Lock()
		_, err := fw.w.Write(buf)
		fw.mu.Unlock()
		if err != nil {
			return err
		}
		payload = payload[n:]
		if len(payload) == 0 {
			return nil
		}
	}
}

func (fw *frameWriter) closeStream(stream uint32, status uint32) {
	var b [4]byte
	binary.LittleEndian.PutUint32(b[:], status)
	fw.send(stream, frameClose, b[:])
}
