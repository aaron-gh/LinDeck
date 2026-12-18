"""The Control Panel's settings applied, by the window manager, which watches settings.py's file:

- XSettings, which GTK and Firefox read at once: theme (High Contrast too), font, double-click and
  cursor blink times. The window manager is the XSettings manager, as a settings daemon is elsewhere.
- XKB through libX11: character repeat, StickyKeys, FilterKeys (slow keys), MouseKeys and the
  AccessX shortcuts (Shift five times, Right Shift held).
- The pointer: speed and the primary button.
- ToggleKeys: a high tone as Caps Lock, Num Lock or Scroll Lock turns on, a low one as it turns off."""

import ctypes
import logging
import math
import os
import struct
import subprocess
import wave

from gi.repository import Gio, GLib
from Xlib import X, error
from Xlib.protocol import event as xevent

from . import settings

log = logging.getLogger("lindeck-wm")

XKB_USE_CORE_KBD = 0x100
SLOW_KEYS, STICKY_KEYS, MOUSE_KEYS, MOUSE_KEYS_ACCEL, ACCESSX_KEYS = 1 << 1, 1 << 3, 1 << 4, 1 << 5, 1 << 6
CONTROLS = SLOW_KEYS | STICKY_KEYS | MOUSE_KEYS | MOUSE_KEYS_ACCEL | ACCESSX_KEYS


class XSettings:
	def __init__(self, wm):
		self.wm = wm
		self.serial = 0
		dpy = wm.dpy
		self.atom = dpy.intern_atom(f"_XSETTINGS_S{dpy.get_default_screen()}")
		self.prop = dpy.intern_atom("_XSETTINGS_SETTINGS")
		self.win = wm.root.create_window(-1, -1, 1, 1, 0, X.CopyFromParent, override_redirect=True)
		self.win.set_selection_owner(self.atom, X.CurrentTime)
		self.owned = dpy.get_selection_owner(self.atom).id == self.win.id
		if not self.owned:
			log.warning("Another XSettings manager runs")
			return
		ev = xevent.ClientMessage(window=wm.root, client_type=wm.atoms["MANAGER"],
								  data=(32, [X.CurrentTime, self.atom, self.win.id, 0, 0]))
		wm.root.send_event(ev, event_mask=X.StructureNotifyMask)

	def publish(self, values):
		if not self.owned:
			return
		self.serial += 1
		out = bytearray(struct.pack("<B3xII", 0, self.serial, len(values)))

		def pad(n):
			return b"\0" * ((4 - n % 4) % 4)

		for name, value in values.items():
			nb = name.encode()
			kind = 0 if isinstance(value, int) else 1
			out += struct.pack("<BxH", kind, len(nb)) + nb + pad(len(nb)) + struct.pack("<I", self.serial)
			if kind == 0:
				out += struct.pack("<i", value)
			else:
				vb = value.encode()
				out += struct.pack("<I", len(vb)) + vb + pad(len(vb))
		self.win.change_property(self.prop, self.prop, 8, bytes(out))
		self.wm.dpy.flush()


class Xkb:
	"""XKB's controls through libX11, on a connection of its own."""

	def __init__(self):
		self.x11 = None
		try:
			self.x11 = ctypes.CDLL("libX11.so.6")
			self.x11.XOpenDisplay.restype = ctypes.c_void_p
			self.x11.XOpenDisplay.argtypes = [ctypes.c_char_p]
			self.dpy = self.x11.XOpenDisplay(None)
			for name in ("XkbChangeEnabledControls", "XkbSetAutoRepeatRate", "XFlush"):
				getattr(self.x11, name).argtypes = None
			if not self.dpy:
				self.x11 = None
		except OSError:
			self.x11 = None

	def apply(self, enabled, delay, interval):
		if self.x11 is None:
			return
		d = ctypes.c_void_p(self.dpy)
		self.x11.XkbChangeEnabledControls(d, ctypes.c_uint(XKB_USE_CORE_KBD), ctypes.c_uint(CONTROLS),
										  ctypes.c_uint(enabled))
		self.x11.XkbSetAutoRepeatRate(d, ctypes.c_uint(XKB_USE_CORE_KBD), ctypes.c_uint(delay), ctypes.c_uint(interval))
		self.x11.XFlush(d)


def tone(path, freq):
	"""A short tone as a WAV file, made once."""
	if os.path.exists(path):
		return path
	rate, length = 22050, 0.12
	frames = bytearray()
	for i in range(int(rate * length)):
		envelope = min(1.0, i / 300, (rate * length - i) / 300)
		frames += struct.pack("<h", int(12000 * envelope * math.sin(2 * math.pi * freq * i / rate)))
	with wave.open(path, "wb") as w:
		w.setnchannels(1)
		w.setsampwidth(2)
		w.setframerate(rate)
		w.writeframes(bytes(frames))
	return path


class Appearance:
	def __init__(self, wm, shell):
		self.wm = wm
		self.shell = shell
		self.xsettings = XSettings(wm)
		self.xkb = Xkb()
		self.cfg = settings.load()
		cache = os.path.join(GLib.get_user_cache_dir(), "lindeck-wm")
		os.makedirs(cache, exist_ok=True)
		self.tone_on = tone(os.path.join(cache, "toggle-on.wav"), 1200)
		self.tone_off = tone(os.path.join(cache, "toggle-off.wav"), 500)
		self.lock_codes = set()
		for name in ("Caps_Lock", "Num_Lock", "Scroll_Lock"):
			self.lock_codes.update(wm.keycodes(name))
		folder = Gio.File.new_for_path(os.path.dirname(settings.path()))
		self.monitor = folder.monitor_directory(Gio.FileMonitorFlags.NONE, None)
		self.monitor.connect("changed", self.on_changed)
		self.pending = 0
		self.apply()

	def on_changed(self, _m, f, _other, event):
		if f.get_basename() != "settings.ini":
			return
		if self.pending:
			GLib.source_remove(self.pending)
		self.pending = GLib.timeout_add(200, self.reload)

	def reload(self):
		self.pending = 0
		self.cfg = settings.load()
		self.apply()
		return False

	def apply(self):
		c = self.cfg
		b = lambda s, k: settings.get_bool(c, s, k)  # noqa: E731
		i = lambda s, k: settings.get_int(c, s, k)  # noqa: E731
		theme = "HighContrast" if b("accessibility", "high_contrast") else c.get("display", "theme")
		blink = i("keyboard", "cursor_blink_time")
		self.xsettings.publish({
			"Net/ThemeName": theme,
			"Net/IconThemeName": "Adwaita",
			"Gtk/CursorThemeName": "Adwaita",
			"Gtk/FontName": f"Sans {i('display', 'font_size')}",
			"Gtk/MonospaceFontName": f"Monospace {i('display', 'font_size')}",
			"Xft/Antialias": 1,
			"Xft/Hinting": 1,
			"Xft/HintStyle": "hintslight",
			"Xft/RGBA": "none",
			"Net/DoubleClickTime": i("mouse", "double_click_time"),
			"Net/CursorBlink": 1 if blink else 0,
			"Net/CursorBlinkTime": blink or 1200,
			"Net/EnableEventSounds": 0,
			"Net/EnableInputFeedbackSounds": 0,
			# Rendering is in software: no animations.
			"Gtk/EnableAnimations": 0,
			"Gtk/ShowInputMethodMenu": 0,
			"Gtk/ShowUnicodeMenu": 0,
		})
		enabled = 0
		if b("accessibility", "sticky_keys"):
			enabled |= STICKY_KEYS
		if b("accessibility", "filter_keys"):
			enabled |= SLOW_KEYS
		if b("accessibility", "mouse_keys"):
			enabled |= MOUSE_KEYS | MOUSE_KEYS_ACCEL
		if b("accessibility", "shortcuts"):
			enabled |= ACCESSX_KEYS
		self.xkb.apply(enabled, i("keyboard", "repeat_delay"), max(10, i("keyboard", "repeat_interval")))
		self.apply_pointer(i("mouse", "speed"), b("mouse", "left_handed"))
		self.shell.on_settings_changed(c)

	def apply_pointer(self, speed, left_handed):
		accel = {1: (1, 2), 2: (1, 1), 3: (3, 2), 4: (2, 1), 5: (3, 1)}.get(speed, (1, 1))
		try:
			self.wm.dpy.change_pointer_control(accel=accel, threshold=4)
			mapping = list(self.wm.dpy.get_pointer_mapping())
			if len(mapping) >= 3:
				mapping[0], mapping[2] = (3, 1) if left_handed else (1, 3)
				self.wm.dpy.set_pointer_mapping(mapping)
			self.wm.dpy.flush()
		except error.XError:
			pass

	def on_raw_key(self, code, up):
		"""ToggleKeys: after Caps Lock, Num Lock or Scroll Lock, the tone of its new state."""
		if up or code not in self.lock_codes or not settings.get_bool(self.cfg, "accessibility", "toggle_keys"):
			return
		GLib.timeout_add(60, self.play_lock_tone, code)

	def play_lock_tone(self, code):
		try:
			leds = self.wm.dpy.get_keyboard_control().led_mask
		except error.XError:
			return False
		bit = {"Caps_Lock": 1, "Num_Lock": 2, "Scroll_Lock": 4}
		name = next((n for n in bit if code in self.wm.keycodes(n)), None)
		on = bool(leds & bit.get(name, 0))
		for player in ("paplay", "aplay"):
			if GLib.find_program_in_path(player):
				subprocess.Popen([player, self.tone_on if on else self.tone_off], stdout=subprocess.DEVNULL,
								 stderr=subprocess.DEVNULL, start_new_session=True)
				break
		return False
