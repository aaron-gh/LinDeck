// lindeck-agent: PID 1 of LinDeck's VM on iOS. The initramfs (../initramfs/init) mounts the
// installation's disk, the app's distro scripts (/run/lindeck/distro) and the network, and starts
// this program in the installation as init.
//
// It does for the iOS app what proot does for the Android app: it runs LinDeck's scripts in the
// installation (setup.sh, session.sh, screenreader.sh and the others) with the environment the app
// gives, as root or as the Linux user, and connects the Unix sockets of /run/lindeck with the app:
// keys.sock (keyinject.py), vnc.sock (Xvnc), clipboard.sock, and the others.
//
// Ports (virtio-serial, /dev/virtio-ports):
//   - lindeck.control: streams multiplexed in frames (see frame.go): commands, socket connections.
//   - lindeck.audio: raw PCM, s16le 48000 Hz stereo. From the guest: PulseAudio's pipe sink
//     (/run/lindeck/audio-out); to the guest: audio input, for its pipe source (/run/lindeck/audio-in).
package main

import (
	"fmt"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"
)

const (
	controlPort = "lindeck.control"
	audioPort   = "lindeck.audio"
)

// portPath finds a virtio-serial port's device by its name (/sys/class/virtio-ports/vportNpM/name):
// without udev there is no /dev/virtio-ports.
func portPath(name string) string {
	for {
		entries, _ := os.ReadDir("/sys/class/virtio-ports")
		for _, e := range entries {
			b, err := os.ReadFile("/sys/class/virtio-ports/" + e.Name() + "/name")
			if err == nil && strings.TrimSpace(string(b)) == name {
				return "/dev/" + e.Name()
			}
		}
		if _, err := os.Stat("/dev/virtio-ports/" + name); err == nil {
			return "/dev/virtio-ports/" + name
		}
		time.Sleep(200 * time.Millisecond)
	}
}

func logf(format string, args ...any) {
	fmt.Fprintf(os.Stderr, "lindeck-agent: "+format+"\n", args...)
}

func main() {
	if os.Getpid() == 1 {
		initSystem()
	}
	// Signals: as init, SIGTERM and SIGINT power off; as systemd's service, the agent ends.
	sigs := make(chan os.Signal, 1)
	signal.Notify(sigs, syscall.SIGTERM, syscall.SIGINT)
	go func() {
		<-sigs
		if os.Getpid() == 1 {
			powerOff()
		}
		os.Exit(0)
	}()
	go reapChildren()
	go serveAudio(portPath(audioPort))
	serveControl(portPath(controlPort))
}
