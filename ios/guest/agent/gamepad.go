package main

import (
	"encoding/binary"
	"os"
	"sync"
	"syscall"
)

// Game controllers: each is a uinput device that is an Xbox 360 controller (vendor 045e, product
// 028e), as Gamepads.java makes them on Android, for SDL, Wine and other programs. The app sends
// 8-byte records: u16 LE type (1 key, 3 absolute axis, 0 sync), u16 LE code, i32 LE value.
const (
	uiSetAbsBit = 0x40045567
	evAbs       = 3
)

type gamepad struct {
	mu      sync.Mutex
	f       *os.File
	pending []byte
}

func newGamepad() (*gamepad, error) {
	f, err := os.OpenFile("/dev/uinput", os.O_WRONLY|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, err
	}
	fd := f.Fd()
	for _, ev := range []uintptr{evSyn, evKey, evAbs} {
		ioctl(fd, uiSetEvBit, ev)
	}
	// BTN_A, B, X, Y, TL, TR, SELECT, START, MODE, THUMBL, THUMBR.
	for _, b := range []uintptr{0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13a, 0x13b, 0x13c, 0x13d, 0x13e} {
		ioctl(fd, uiSetKeyBit, b)
	}
	dev := make([]byte, 80+8+4+4*64*4)
	copy(dev, "Microsoft X-Box 360 pad")
	binary.LittleEndian.PutUint16(dev[80:], 0x03) // BUS_USB
	binary.LittleEndian.PutUint16(dev[82:], 0x045e)
	binary.LittleEndian.PutUint16(dev[84:], 0x028e)
	binary.LittleEndian.PutUint16(dev[86:], 0x0114)
	absmax, absmin, absfuzz, absflat := 92, 92+256, 92+512, 92+768
	axis := func(code, min, max, fuzz, flat int32) {
		ioctl(fd, uiSetAbsBit, uintptr(code))
		binary.LittleEndian.PutUint32(dev[absmax+4*int(code):], uint32(max))
		binary.LittleEndian.PutUint32(dev[absmin+4*int(code):], uint32(min))
		binary.LittleEndian.PutUint32(dev[absfuzz+4*int(code):], uint32(fuzz))
		binary.LittleEndian.PutUint32(dev[absflat+4*int(code):], uint32(flat))
	}
	for _, stick := range []int32{0, 1, 3, 4} { // ABS_X, Y, RX, RY
		axis(stick, -32768, 32767, 16, 128)
	}
	axis(2, 0, 255, 0, 0) // ABS_Z: left trigger
	axis(5, 0, 255, 0, 0) // ABS_RZ: right trigger
	axis(0x10, -1, 1, 0, 0)
	axis(0x11, -1, 1, 0, 0)
	if _, err := f.Write(dev); err != nil {
		f.Close()
		return nil, err
	}
	if err := ioctl(fd, uiDevCreate, 0); err != nil {
		f.Close()
		return nil, err
	}
	return &gamepad{f: f}, nil
}

func (g *gamepad) data(p []byte) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.pending = append(g.pending, p...)
	k := uinputKeyboard{f: g.f}
	for len(g.pending) >= 8 {
		typ := binary.LittleEndian.Uint16(g.pending[0:])
		code := binary.LittleEndian.Uint16(g.pending[2:])
		value := int32(binary.LittleEndian.Uint32(g.pending[4:]))
		k.emit(typ, code, value)
		g.pending = g.pending[8:]
	}
}

func (g *gamepad) eof() {}

func (g *gamepad) close() {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.f != nil {
		ioctl(g.f.Fd(), uiDevDestroy, 0)
		g.f.Close()
		g.f = nil
	}
}
