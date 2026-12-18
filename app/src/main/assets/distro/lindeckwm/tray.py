"""The notification area: Volume and the clock, each a button that opens a small window."""

import datetime
import re
import subprocess

from gi.repository import Gdk, GLib, Gtk

from . import apps, ui
from .ui import Atk


class Popup:
	"""A small window above the notification area that closes with Escape or when another window
	takes the focus."""

	def __init__(self, shell, title):
		self.shell = shell
		self.win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL, title=title)
		self.win.set_decorated(False)
		self.win.set_skip_taskbar_hint(True)
		self.win.set_type_hint(Gdk.WindowTypeHint.DIALOG)
		self.win.get_style_context().add_class("lindeck-startmenu")
		ui.acc(self.win, name=title, role=Atk.Role.WINDOW)
		self.win.connect("key-press-event", self.on_key)
		self.win.connect("delete-event", lambda *_: self.hide() or True)
		self.box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
		self.box.set_border_width(12)
		self.win.add(self.box)
		self.xid = None

	def register(self):
		self.xid = ui.xid(self.win)
		self.shell.wm.register_shell_window(self.xid, "popup")
		self.shell.popup_geometry[self.xid] = self.geometry

	def geometry(self, work, screen):
		ax, ay, aw, ah = work
		_m, nat = self.win.get_preferred_size()
		w, h = min(nat.width, aw), min(nat.height, ah)
		return ax + aw - w, ay + ah - h, w, h

	def on_key(self, win, event):
		if Gdk.keyval_name(event.keyval) == "Escape":
			self.hide()
			self.shell.taskbar.leave()
			return True
		return False

	def visible(self):
		return self.win.get_visible()

	def hide(self):
		self.win.hide()

	def present(self):
		self.win.show_all()
		self.shell.activate_shell_window(self.win)


def pactl(*args):
	try:
		return subprocess.run(["pactl", *args], capture_output=True, text=True, timeout=3).stdout
	except (OSError, subprocess.SubprocessError):
		return ""


class Volume(Popup):
	def __init__(self, shell):
		super().__init__(shell, "Volume")
		self.scale = Gtk.Scale.new_with_range(Gtk.Orientation.VERTICAL, 0, 100, 2)
		self.scale.set_inverted(True)
		self.scale.set_size_request(-1, shell.scale(180))
		self.scale.set_digits(0)
		ui.acc(self.scale, name="Volume")
		self.mute = Gtk.CheckButton(label="_Mute", use_underline=True)
		mixer = Gtk.Button(label="Mi_xer", use_underline=True)
		mixer.connect("clicked", self.open_mixer)
		self.box.add(Gtk.Label(label="Speakers"))
		self.box.pack_start(self.scale, True, True, 0)
		self.box.add(self.mute)
		self.box.add(mixer)
		self.updating = False
		self.scale.connect("value-changed", self.on_volume)
		self.mute.connect("toggled", self.on_mute)
		self.button = Gtk.Button(label="Volume")
		ui.acc(self.button, name="Volume")
		self.button.set_image(Gtk.Image.new_from_icon_name("audio-volume-high", Gtk.IconSize.SMALL_TOOLBAR))
		self.button.set_always_show_image(True)
		self.button.connect("clicked", lambda *_: self.toggle())
		self.register()

	def toggle(self):
		if self.visible():
			self.hide()
			return
		self.read()
		self.present()
		self.scale.grab_focus()

	def read(self):
		self.updating = True
		m = re.search(r"(\d+)%", pactl("get-sink-volume", "@DEFAULT_SINK@"))
		if m:
			self.scale.set_value(int(m.group(1)))
		self.mute.set_active("yes" in pactl("get-sink-mute", "@DEFAULT_SINK@"))
		self.updating = False

	def on_volume(self, scale):
		if not self.updating:
			pactl("set-sink-volume", "@DEFAULT_SINK@", f"{int(scale.get_value())}%")

	def on_mute(self, check):
		if not self.updating:
			pactl("set-sink-mute", "@DEFAULT_SINK@", "1" if check.get_active() else "0")

	def open_mixer(self, *_):
		self.hide()
		for argv in (["pavucontrol"], ["lindeck-control", "sound"]):
			if GLib.find_program_in_path(argv[0]):
				apps.run_argv(argv)
				return


class Clock(Popup):
	def __init__(self, shell):
		super().__init__(shell, "Date and Time")
		self.long = Gtk.Label(xalign=0)
		self.long.set_can_focus(True)
		self.long.set_selectable(True)
		self.calendar = Gtk.Calendar()
		ui.acc(self.calendar, name="Calendar")
		self.box.add(self.long)
		self.box.add(self.calendar)
		self.button = Gtk.Button()
		self.button.connect("clicked", lambda *_: self.toggle())
		self.update()
		GLib.timeout_add_seconds(15, self.update)
		self.register()

	@staticmethod
	def time_text(now):
		return now.strftime("%I:%M %p").lstrip("0")

	def update(self):
		now = datetime.datetime.now()
		t = self.time_text(now)
		self.button.set_label(t)
		date = now.strftime("%A, %B ") + str(now.day) + now.strftime(", %Y")
		self.button.set_tooltip_text(date)
		ui.acc(self.button, name=f"Clock {t} {now.strftime('%x')}")
		self.long.set_text(f"{t}\n{date}")
		ui.acc(self.long, name=f"{t} {date}")
		return True

	def toggle(self):
		if self.visible():
			self.hide()
			return
		self.update()
		now = datetime.date.today()
		self.calendar.select_month(now.month - 1, now.year)
		self.calendar.select_day(now.day)
		self.present()
		self.long.grab_focus()
