package main

import (
	"encoding/binary"
	"os"
	"strings"
	"sync"
	"syscall"
	"time"
)

// The keyboard of Wayland desktops: a uinput device, "LinDeck Keyboard", whose keys come from the
// app as keys.sock's records (KeyBridge.java): u8 action (1 press, 0 release), u8 0, u16 LE evdev
// code; text records (u8 2, u8 0, u16 LE length, UTF-8) are typed with a US layout's keys, as
// VirtualSeat.type on Android. The compositor (libinput, through udev) takes it as the seat's
// keyboard, and linda-keyd grabs it for LINDA.
const (
	uiSetEvBit   = 0x40045564
	uiSetKeyBit  = 0x40045565
	uiDevCreate  = 0x5501
	uiDevDestroy = 0x5502
	evSyn        = 0
	evKey        = 1
	evRep        = 0x14
	keyLeftShift = 42
)

var (
	usUnshifted = "1234567890-=qwertyuiop[]asdfghjkl;'`\\zxcvbnm,./ \n\t"
	usShifted   = "!@#$%^&*()_+QWERTYUIOP{}ASDFGHJKL:\"~|ZXCVBNM<>?"
	usCodes     = []uint16{2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25,
		26, 27, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52, 53, 57, 28, 15}
)

type uinputKeyboard struct {
	mu      sync.Mutex
	f       *os.File
	pending []byte
}

func ioctl(fd uintptr, req, arg uintptr) error {
	if _, _, e := syscall.Syscall(syscall.SYS_IOCTL, fd, req, arg); e != 0 {
		return e
	}
	return nil
}

func newUinputKeyboard() (*uinputKeyboard, error) {
	f, err := os.OpenFile("/dev/uinput", os.O_WRONLY|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, err
	}
	fd := f.Fd()
	for _, ev := range []uintptr{evSyn, evKey, evRep} {
		if err := ioctl(fd, uiSetEvBit, ev); err != nil {
			f.Close()
			return nil, err
		}
	}
	// Every key and button code below BTN_MISC, and the keys after it (KEY_OK and up).
	for code := uintptr(1); code < 0x2ff; code++ {
		if code >= 0x100 && code < 0x160 {
			continue
		}
		ioctl(fd, uiSetKeyBit, code)
	}
	// struct uinput_user_dev: name[80], input_id (bustype, vendor, product, version), ff_effects_max,
	// absmax[64], absmin[64], absfuzz[64], absflat[64].
	dev := make([]byte, 80+8+4+4*64*4)
	copy(dev, "LinDeck Keyboard")
	binary.LittleEndian.PutUint16(dev[80:], 0x06) // BUS_VIRTUAL
	binary.LittleEndian.PutUint16(dev[82:], 0x1209)
	binary.LittleEndian.PutUint16(dev[84:], 0x4c44)
	binary.LittleEndian.PutUint16(dev[86:], 1)
	if _, err := f.Write(dev); err != nil {
		f.Close()
		return nil, err
	}
	if err := ioctl(fd, uiDevCreate, 0); err != nil {
		f.Close()
		return nil, err
	}
	return &uinputKeyboard{f: f}, nil
}

func (k *uinputKeyboard) emit(typ, code uint16, value int32) {
	// struct input_event on arm64: timeval (16 bytes), type, code, value.
	var ev [24]byte
	now := time.Now()
	binary.LittleEndian.PutUint64(ev[0:], uint64(now.Unix()))
	binary.LittleEndian.PutUint64(ev[8:], uint64(now.Nanosecond()/1000))
	binary.LittleEndian.PutUint16(ev[16:], typ)
	binary.LittleEndian.PutUint16(ev[18:], code)
	binary.LittleEndian.PutUint32(ev[20:], uint32(value))
	k.f.Write(ev[:])
}

func (k *uinputKeyboard) key(code uint16, down bool) {
	v := int32(0)
	if down {
		v = 1
	}
	k.emit(evKey, code, v)
	k.emit(evSyn, 0, 0)
}

func (k *uinputKeyboard) typeText(text string) {
	for _, r := range text {
		if i := strings.IndexRune(usUnshifted, r); i >= 0 {
			k.key(usCodes[i], true)
			k.key(usCodes[i], false)
		} else if i := strings.IndexRune(usShifted, r); i >= 0 {
			k.key(keyLeftShift, true)
			k.key(usCodes[i], true)
			k.key(usCodes[i], false)
			k.key(keyLeftShift, false)
		}
	}
}

// data takes keys.sock records, which may arrive split across frames.
func (k *uinputKeyboard) data(p []byte) {
	k.mu.Lock()
	defer k.mu.Unlock()
	k.pending = append(k.pending, p...)
	for len(k.pending) >= 4 {
		kind := k.pending[0]
		n := int(binary.LittleEndian.Uint16(k.pending[2:4]))
		if kind == 2 {
			if len(k.pending) < 4+n {
				return
			}
			k.typeText(string(k.pending[4 : 4+n]))
			k.pending = k.pending[4+n:]
			continue
		}
		k.key(uint16(n), kind == 1)
		k.pending = k.pending[4:]
	}
}

func (k *uinputKeyboard) eof() {}

func (k *uinputKeyboard) close() {
	k.mu.Lock()
	defer k.mu.Unlock()
	if k.f != nil {
		ioctl(k.f.Fd(), uiDevDestroy, 0)
		k.f.Close()
		k.f = nil
	}
}
