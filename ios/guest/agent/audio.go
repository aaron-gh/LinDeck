package main

import (
	"os"
	"sync"
	"syscall"
	"time"
)

// FIFOs of the VM's PulseAudio server (ios/guest/vm/pulse.sh), which makes them as it starts: its
// pipe sink writes the sound to audioOut, its pipe source reads audio input from audioIn.
const (
	audioOut = "/run/lindeck/audio-out"
	audioIn  = "/run/lindeck/audio-in"
)

// openFIFO waits for path to be a FIFO and opens it; O_RDWR never blocks and never ends when the other
// side closes. stale reports when path is another file than the one opened (PulseAudio restarted).
func openFIFO(path string) (f *os.File, stale func() bool) {
	for {
		var st syscall.Stat_t
		if syscall.Stat(path, &st) == nil && st.Mode&syscall.S_IFMT == syscall.S_IFIFO {
			if f, err := os.OpenFile(path, os.O_RDWR, 0); err == nil {
				ino := st.Ino
				return f, func() bool {
					var now syscall.Stat_t
					return syscall.Stat(path, &now) != nil || now.Ino != ino
				}
			}
		}
		time.Sleep(500 * time.Millisecond)
	}
}

// serveAudio copies the pipe sink's sound to the audio port, and the port's audio input to the pipe
// source. Without a reader on the app's side the sound is dropped, so PulseAudio never waits.
func serveAudio(path string) {
	var port *os.File
	for {
		var err error
		port, err = os.OpenFile(path, os.O_RDWR, 0)
		if err == nil {
			break
		}
		logf("%s: %v", path, err)
		time.Sleep(time.Second)
	}
	var mu sync.Mutex
	var in *os.File
	// Sound out.
	go func() {
		buf := make([]byte, 4096)
		for {
			out, stale := openFIFO(audioOut)
			go func() {
				for !stale() {
					time.Sleep(time.Second)
				}
				out.Close()
			}()
			for {
				n, err := out.Read(buf)
				if err != nil {
					break
				}
				port.Write(buf[:n])
			}
		}
	}()
	// Audio input: the pipe source reads it while a program records; otherwise the FIFO fills and the
	// input is dropped.
	go func() {
		for {
			f, stale := openFIFO(audioIn)
			syscall.SetNonblock(int(f.Fd()), true)
			mu.Lock()
			in = f
			mu.Unlock()
			for !stale() {
				time.Sleep(time.Second)
			}
			mu.Lock()
			in = nil
			mu.Unlock()
			f.Close()
		}
	}()
	buf := make([]byte, 4096)
	for {
		n, err := port.Read(buf)
		if err != nil {
			time.Sleep(100 * time.Millisecond)
			continue
		}
		mu.Lock()
		if in != nil {
			in.Write(buf[:n])
		}
		mu.Unlock()
	}
}
