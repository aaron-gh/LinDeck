#!/usr/bin/python3
"""Reads key events from LinDeck's key socket and sends them to the X display through XTEST.

Records:
  key:  u8 action (1 press, 0 release), u8 0, u16 LE Linux evdev key code. X key code = evdev + 8.
  text: u8 2, u8 0, u16 LE byte length, UTF-8 text. Each character is typed through the key that
        has its keysym, with Shift when it is on the second level; a character no key has is put
        on a spare key code first, as xdotool does.
"""

import os
import socket
import struct
import sys
import time

from Xlib import X, XK, display
from Xlib.ext import xtest

SOCKET_PATH = "/run/lindeck/keys.sock"
#: While this file exists, each key press is logged with CLOCK_MONOTONIC times (ms), the clock of
#: Android's SystemClock.uptimeMillis, to TIMING_LOG.
TIMING_FLAG = "/run/lindeck/key-timing"
TIMING_LOG = "/run/lindeck/key-timing.log"
HEADER = struct.Struct("<BBH")
SHIFT = 50  # Left Shift: evdev 42 + 8
#: While this file exists, Super pressed and released without another key opens the main menu, as
#: the Windows key does: the menu's shortcut (Alt+F1, Marco's panel-main-menu) follows the release.
#: Super with other keys stays Super for their shortcuts. LinDeck's Arch Linux ARM image has it.
SUPER_MENU_FLAG = "/etc/lindeck/super-opens-menu"
SUPER = (133, 134)  # Left and Right Super: evdev 125 and 126 + 8
MENU_KEYS = (64, 67)  # Left Alt (evdev 56 + 8), F1 (evdev 59 + 8)
NOSYMBOL = 0


def keysym_for(ch: str) -> int:
	if ch == "\n":
		return XK.XK_Return
	if ch == "\t":
		return XK.XK_Tab
	if ch == "\b":
		return XK.XK_BackSpace
	cp = ord(ch)
	if 0x20 <= cp <= 0x7E or 0xA0 <= cp <= 0xFF:
		return cp
	return 0x01000000 | cp


class Injector:
	def __init__(self, dpy: display.Display) -> None:
		self.dpy = dpy
		self.pressed: set[int] = set()
		self.spare: int | None = None
		self.spare_sym = NOSYMBOL
		# lindeck-wm takes the Windows key itself (desktop.sh: LINDECK_DESKTOP_ID).
		self.super_menu = os.path.exists(SUPER_MENU_FLAG) and os.environ.get("LINDECK_DESKTOP_ID") != "lindeck"
		#: The Super key pressed with no other key down, until another key is pressed.
		self.super_alone: int | None = None

	def key(self, down: bool, keycode: int) -> None:
		if down:
			self.super_alone = keycode if keycode in SUPER and not self.pressed else None
			self.pressed.add(keycode)
			xtest.fake_input(self.dpy, X.KeyPress, keycode)
		elif keycode in self.pressed:
			self.pressed.discard(keycode)
			xtest.fake_input(self.dpy, X.KeyRelease, keycode)
			if self.super_menu and keycode == self.super_alone:
				self.super_alone = None
				for code in MENU_KEYS:
					xtest.fake_input(self.dpy, X.KeyPress, code)
				for code in reversed(MENU_KEYS):
					xtest.fake_input(self.dpy, X.KeyRelease, code)

	def find_spare(self) -> int | None:
		first = self.dpy.display.info.min_keycode
		last = self.dpy.display.info.max_keycode
		mapping = self.dpy.get_keyboard_mapping(first, last - first + 1)
		for i in range(len(mapping) - 1, -1, -1):
			if all(sym == NOSYMBOL for sym in mapping[i]):
				return first + i
		return None

	def text(self, text: str) -> None:
		self.super_alone = None
		modifiers = self.dpy.get_modifier_mapping()
		mod_codes = {code for row in modifiers for code in row if code}
		lifted = [k for k in self.pressed if k in mod_codes]
		for k in lifted:
			xtest.fake_input(self.dpy, X.KeyRelease, k)
		for ch in text:
			sym = keysym_for(ch)
			found = [(code, index) for code, index in self.dpy.keysym_to_keycodes(sym) if index in (0, 1)]
			if found:
				code, index = min(found, key=lambda f: f[1])
				shift = index == 1
			else:
				if self.spare is None:
					self.spare = self.find_spare()
					if self.spare is None:
						continue
				if self.spare_sym != sym:
					self.dpy.change_keyboard_mapping(self.spare, [(sym, sym)])
					self.dpy.sync()
					self.spare_sym = sym
				code, shift = self.spare, False
			if shift:
				xtest.fake_input(self.dpy, X.KeyPress, SHIFT)
			xtest.fake_input(self.dpy, X.KeyPress, code)
			xtest.fake_input(self.dpy, X.KeyRelease, code)
			if shift:
				xtest.fake_input(self.dpy, X.KeyRelease, SHIFT)
			self.dpy.sync()
		for k in lifted:
			xtest.fake_input(self.dpy, X.KeyPress, k)

	def release_all(self) -> None:
		for keycode in list(self.pressed):
			xtest.fake_input(self.dpy, X.KeyRelease, keycode)
		self.pressed.clear()
		self.dpy.flush()


def serve(injector: Injector, conn: socket.socket) -> None:
	buf = b""
	try:
		while True:
			data = conn.recv(65536)
			if not data:
				return
			buf += data
			while len(buf) >= HEADER.size:
				kind, _reserved, value = HEADER.unpack_from(buf)
				if kind == 2:
					if len(buf) < HEADER.size + value:
						break
					text = buf[HEADER.size:HEADER.size + value].decode("utf-8", "replace")
					buf = buf[HEADER.size + value:]
					injector.text(text)
					continue
				buf = buf[HEADER.size:]
				keycode = value + 8
				if keycode <= 255:
					received = time.monotonic()
					injector.key(kind == 1, keycode)
					if kind == 1 and os.path.exists(TIMING_FLAG):
						injector.dpy.flush()
						with open(TIMING_LOG, "a") as log:
							log.write(f"key {value} received {received * 1000:.1f} injected {time.monotonic() * 1000:.1f}\n")
			injector.dpy.flush()
	finally:
		injector.release_all()


def main() -> None:
	dpy = display.Display()
	if not dpy.has_extension("XTEST"):
		sys.exit("XTEST is not available")
	injector = Injector(dpy)
	while True:
		try:
			conn = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
			conn.connect(SOCKET_PATH)
		except OSError:
			time.sleep(1)
			continue
		with conn:
			serve(injector, conn)


if __name__ == "__main__":
	main()
