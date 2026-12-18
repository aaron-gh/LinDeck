"""The Control Panel, as Windows XP's in Classic View: a folder in Explorer (control:///) whose items open
property sheets with OK, Cancel and Apply. Settings of the desktop go to settings.py's file, which the
window manager applies at once (appearance.py)."""

import json
import os
import platform
import re
import subprocess
import sys
import threading

from . import ui  # noqa: I001  (GTK 3, before anything imports Gtk)
from gi.repository import Gdk, Gio, GLib, Gtk, Pango  # noqa: E402

from . import apps, settings  # noqa: E402

SOFTWARE = "/run/lindeck/distro/software.py"


class Applet:
	def __init__(self, applet_id, name, icon, comment, run):
		self.id = applet_id
		self.name = name
		self.icon = icon
		self.comment = comment
		self.run = run


class ControlRef:
	"""A Control Panel item in Explorer's list, where folders have a Gio.File."""

	def __init__(self, applet_id):
		self.applet_id = applet_id

	def get_uri(self):
		return f"control:///{self.applet_id}"

	def get_uri_scheme(self):
		return "control"

	def get_basename(self):
		return self.applet_id

	def get_path(self):
		return None

	def get_parent(self):
		return None

	def equal(self, other):
		return isinstance(other, ControlRef) and other.applet_id == self.applet_id


def applets():
	return [
		Applet("accessibility", "Accessibility Options", "preferences-desktop-accessibility",
			   "StickyKeys, FilterKeys, ToggleKeys, MouseKeys and High Contrast.", accessibility),
		Applet("addremove", "Add or Remove Programs", "system-software-install",
			   "Install or remove programs.", add_remove),
		Applet("datetime", "Date and Time", "preferences-system-time", "Date, time and time zone.", date_time),
		Applet("defaults", "Default Programs", "preferences-desktop-default-applications",
			   "The programs that open web pages, e-mail, documents, pictures, music and video.", default_programs),
		Applet("display", "Display", "preferences-desktop-display",
			   "Colours, font size and the desktop's background.", display),
		Applet("folders", "Folder Options", "folder", "How Explorer opens and shows files and folders.",
			   folder_options),
		Applet("fonts", "Fonts", "preferences-desktop-font", "The fonts installed on this computer.", fonts),
		Applet("keyboard", "Keyboard", "input-keyboard", "Character repeat and cursor blink rate.", keyboard),
		Applet("mouse", "Mouse", "input-mouse", "Buttons, double-click speed and pointer speed.", mouse),
		Applet("sound", "Sounds and Audio Devices", "audio-card",
			   "Volume, and the devices for playback and recording.", sound),
		Applet("system", "System", "computer", "The computer's system, processor and memory.", system),
		Applet("taskbar", "Taskbar and Start Menu", "preferences-system-windows",
			   "What the taskbar and the Start menu show.", taskbar),
		Applet("users", "User Accounts", "system-users", "The account's password.", user_accounts),
	]


def open_applet(parent, applet_id):
	for a in applets():
		if a.id == applet_id:
			a.run(parent)
			return True
	return False


# --- Property sheets ----------------------------------------------------------------------------


class PropertySheet:
	"""A dialog with tabs and OK, Cancel and Apply; apply() is called by OK and Apply."""

	def __init__(self, parent, title, apply=None, buttons=True):
		self.d = Gtk.Dialog(title=title, transient_for=parent, modal=True)
		self.d.set_default_size(460, -1)
		self.apply = apply
		if buttons:
			self.d.add_button("OK", Gtk.ResponseType.OK)
			self.d.add_button("Cancel", Gtk.ResponseType.CANCEL)
			if apply is not None:
				self.d.add_button("_Apply", Gtk.ResponseType.APPLY)
			self.d.set_default_response(Gtk.ResponseType.OK)
		else:
			self.d.add_button("Close", Gtk.ResponseType.CLOSE)
		self.nb = Gtk.Notebook()
		self.nb.set_border_width(6)
		self.d.get_content_area().add(self.nb)

	def tab(self, title):
		box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8, border_width=12)
		self.nb.append_page(box, Gtk.Label.new_with_mnemonic(title))
		return box

	def run(self):
		self.d.show_all()
		while True:
			r = self.d.run()
			if r in (Gtk.ResponseType.OK, Gtk.ResponseType.APPLY) and self.apply is not None:
				self.apply()
			if r != Gtk.ResponseType.APPLY:
				break
		self.d.destroy()
		return r


def frame(box, title):
	"""A group of controls with a heading, as XP's group boxes."""
	f = Gtk.Frame(label=title)
	inner = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, border_width=8)
	f.add(inner)
	box.add(f)
	return inner


def check(box, label, active):
	c = Gtk.CheckButton(label=label, use_underline=True, active=active)
	box.add(c)
	return c


def combo(box, label, choices, current):
	"""A labelled combo box of (value, text) choices."""
	row = Gtk.Box(spacing=8)
	cb = Gtk.ComboBoxText()
	for value, text in choices:
		cb.append(str(value), text)
	if not cb.set_active_id(str(current)):
		cb.set_active(0)
	row.add(Gtk.Label(label=label, use_underline=True, mnemonic_widget=cb, xalign=0))
	row.pack_start(cb, True, True, 0)
	box.add(row)
	return cb


def slider(box, label, low_text, high_text, lo, hi, value, step=1):
	"""A slider with its ends named, as XP's ("Slow" to "Fast")."""
	box.add(Gtk.Label(label=label, use_underline=True, xalign=0))
	row = Gtk.Box(spacing=8)
	s = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, lo, hi, step)
	s.set_value(value)
	s.set_draw_value(False)
	ui.acc(s, name=label.replace("_", ""))
	row.add(Gtk.Label(label=low_text))
	row.pack_start(s, True, True, 0)
	row.add(Gtk.Label(label=high_text))
	box.add(row)
	box.get_children()[-2].set_mnemonic_widget(s)
	return s


def info_label(box, text):
	lab = Gtk.Label(label=text, xalign=0, wrap=True, max_width_chars=60, selectable=True)
	lab.set_can_focus(True)
	box.add(lab)
	return lab


def message(parent, text, kind=Gtk.MessageType.INFO, title=None):
	d = Gtk.MessageDialog(transient_for=parent, modal=True, message_type=kind, buttons=Gtk.ButtonsType.OK, text=text)
	if title:
		d.set_title(title)
	d.run()
	d.destroy()


def run_root(argv):
	"""A command as root (LinDeck's user has sudo without a password); (ok, output)."""
	try:
		r = subprocess.run(["sudo", "-n", *argv], capture_output=True, text=True, timeout=1800)
	except (OSError, subprocess.SubprocessError) as e:
		return False, str(e)
	return r.returncode == 0, (r.stdout + r.stderr).strip()


# --- The applets --------------------------------------------------------------------------------


def accessibility(parent):
	cp = settings.load()
	b = lambda k: settings.get_bool(cp, "accessibility", k)  # noqa: E731
	sheet = PropertySheet(parent, "Accessibility Options", lambda: save())
	kb = sheet.tab("_Keyboard")
	f = frame(kb, "StickyKeys")
	info_label(f, "Shift, Ctrl, Alt and the Windows key stay pressed after you release them, until the next key.")
	sticky = check(f, "Use _StickyKeys", b("sticky_keys"))
	f = frame(kb, "FilterKeys")
	info_label(f, "Brief or repeated keystrokes are ignored, and the repeat rate slowed.")
	filt = check(f, "Use _FilterKeys", b("filter_keys"))
	f = frame(kb, "ToggleKeys")
	info_label(f, "A tone sounds as Caps Lock, Num Lock and Scroll Lock are turned on (high) and off (low).")
	toggle = check(f, "Use _ToggleKeys", b("toggle_keys"))
	disp = sheet.tab("_Display")
	f = frame(disp, "High Contrast")
	info_label(f, "Colours and fonts designed for easy reading.")
	contrast = check(f, "Use _High Contrast", b("high_contrast"))
	ms = sheet.tab("_Mouse")
	f = frame(ms, "MouseKeys")
	info_label(f, "The numeric keypad moves the pointer and clicks.")
	mousekeys = check(f, "Use _MouseKeys", b("mouse_keys"))
	gen = sheet.tab("_General")
	f = frame(gen, "Shortcuts")
	info_label(f, "Shift pressed five times turns StickyKeys on or off; Right Shift held for eight seconds, "
				  "FilterKeys.")
	shortcuts = check(f, "Use _shortcuts", b("shortcuts"))

	def save():
		c = settings.load()
		for key, w in (("sticky_keys", sticky), ("filter_keys", filt), ("toggle_keys", toggle),
					   ("high_contrast", contrast), ("mouse_keys", mousekeys), ("shortcuts", shortcuts)):
			settings.set_value(c, "accessibility", key, w.get_active())
		settings.save(c)

	sheet.run()


def display(parent):
	cp = settings.load()
	sheet = PropertySheet(parent, "Display Properties", lambda: save())
	app = sheet.tab("_Appearance")
	theme = combo(app, "_Windows and buttons:", settings.THEMES, cp.get("display", "theme"))
	size = combo(app, "_Font size:", [(10, "Normal"), (12, "Large Fonts"), (15, "Extra Large Fonts")],
				 settings.get_int(cp, "display", "font_size"))
	desk = sheet.tab("_Desktop")
	colours = [("#2a5d8f", "Blue"), ("#3a6ea5", "Light Blue"), ("#2f6f6f", "Teal"), ("#3d6b35", "Green"),
			   ("#5a5a5a", "Grey"), ("#000000", "Black")]
	colour = combo(desk, "_Background colour:", colours, cp.get("display", "desktop_color"))
	sett = sheet.tab("_Settings")
	screen = Gdk.Screen.get_default()
	info_label(sett, f"Screen resolution: {screen.get_width()} by {screen.get_height()} pixels.\n"
					 "LinDeck sets the resolution: Settings in LinDeck, Desktop View size.")

	def save():
		c = settings.load()
		settings.set_value(c, "display", "theme", theme.get_active_id())
		settings.set_value(c, "display", "font_size", size.get_active_id())
		settings.set_value(c, "display", "desktop_color", colour.get_active_id())
		settings.save(c)

	sheet.run()


def keyboard(parent):
	cp = settings.load()
	sheet = PropertySheet(parent, "Keyboard Properties", lambda: save())
	sp = sheet.tab("_Speed")
	f = frame(sp, "Character repeat")
	delay = slider(f, "Repeat _delay:", "Long", "Short", 0, 800, 1000 - settings.get_int(cp, "keyboard", "repeat_delay"), 50)
	rate = slider(f, "Repeat _rate:", "Slow", "Fast", 0, 90, 100 - settings.get_int(cp, "keyboard", "repeat_interval"), 5)
	test = Gtk.Entry()
	f.add(Gtk.Label(label="_Click here and hold down a key to test repeat rate:", use_underline=True,
					mnemonic_widget=test, xalign=0))
	f.add(test)
	f = frame(sp, "Cursor blink rate")
	blink = slider(f, "Cursor _blink rate:", "None", "Fast", 0, 2000,
				   0 if settings.get_int(cp, "keyboard", "cursor_blink_time") == 0
				   else 2200 - settings.get_int(cp, "keyboard", "cursor_blink_time"), 100)
	sp.add(Gtk.Label(label="The keyboard layout is LinDeck's setting: Settings in LinDeck, Keyboard layout.",
					 xalign=0, wrap=True))

	def save():
		c = settings.load()
		settings.set_value(c, "keyboard", "repeat_delay", 1000 - int(delay.get_value()))
		settings.set_value(c, "keyboard", "repeat_interval", max(10, 100 - int(rate.get_value())))
		b = int(blink.get_value())
		settings.set_value(c, "keyboard", "cursor_blink_time", 0 if b == 0 else 2200 - b)
		settings.save(c)

	sheet.run()


def mouse(parent):
	cp = settings.load()
	sheet = PropertySheet(parent, "Mouse Properties", lambda: save())
	bt = sheet.tab("_Buttons")
	f = frame(bt, "Button configuration")
	swap = check(f, "_Switch primary and secondary buttons", settings.get_bool(cp, "mouse", "left_handed"))
	f = frame(bt, "Double-click speed")
	dbl = slider(f, "Double-click _speed:", "Slow", "Fast", 0, 700, 900 - settings.get_int(cp, "mouse", "double_click_time"), 50)
	po = sheet.tab("_Pointer Options")
	f = frame(po, "Motion")
	speed = slider(f, "Pointer s_peed:", "Slow", "Fast", 1, 5, settings.get_int(cp, "mouse", "speed"), 1)

	def save():
		c = settings.load()
		settings.set_value(c, "mouse", "left_handed", swap.get_active())
		settings.set_value(c, "mouse", "double_click_time", 900 - int(dbl.get_value()))
		settings.set_value(c, "mouse", "speed", int(speed.get_value()))
		settings.save(c)

	sheet.run()


def taskbar(parent):
	cp = settings.load()
	sheet = PropertySheet(parent, "Taskbar and Start Menu Properties", lambda: save())
	tb = sheet.tab("_Taskbar")
	f = frame(tb, "Taskbar appearance")
	ql = check(f, "Show _Quick Launch", settings.get_bool(cp, "taskbar", "show_quick_launch"))
	f = frame(tb, "Notification area")
	clock = check(f, "Show the _clock", settings.get_bool(cp, "taskbar", "show_clock"))
	vol = check(f, "Show the _volume icon", settings.get_bool(cp, "taskbar", "show_volume"))
	sm = sheet.tab("_Start Menu")
	f = frame(sm, "Programs")
	info_label(f, "The Start menu lists the programs you started last.")
	clear = Gtk.Button(label="_Clear List", use_underline=True)
	clear.set_halign(Gtk.Align.START)

	def clear_list(*_):
		try:
			os.remove(os.path.join(apps.config_dir(), "recent-programs"))
		except OSError:
			pass
		clear.set_sensitive(False)

	clear.connect("clicked", clear_list)
	f.add(clear)
	f = frame(sm, "Windows")
	maxi = check(f, "Open new program windows _maximized", settings.get_bool(cp, "general", "maximize_new_windows"))

	def save():
		c = settings.load()
		settings.set_value(c, "taskbar", "show_quick_launch", ql.get_active())
		settings.set_value(c, "taskbar", "show_clock", clock.get_active())
		settings.set_value(c, "taskbar", "show_volume", vol.get_active())
		settings.set_value(c, "general", "maximize_new_windows", maxi.get_active())
		settings.save(c)

	sheet.run()


def folder_options(parent):
	from .explorer import Options

	opts = Options()
	sheet = PropertySheet(parent, "Folder Options", lambda: save())
	gen = sheet.tab("_General")
	f = frame(gen, "Browse folders")
	same = Gtk.RadioButton.new_with_mnemonic(None, "Open each folder in the _same window")
	own = Gtk.RadioButton.new_with_mnemonic_from_widget(same, "Open each folder in its _own window")
	(own if opts.own_window else same).set_active(True)
	f.add(same)
	f.add(own)
	view = sheet.tab("_View")
	f = frame(view, "Advanced settings")
	hidden = check(f, "Show _hidden files and folders", opts.show_hidden)
	ext = check(f, "Hide _extensions for known file types", opts.hide_extensions)

	def save():
		o = Options()
		o.own_window = own.get_active()
		o.show_hidden = hidden.get_active()
		o.hide_extensions = ext.get_active()
		o.save()

	sheet.run()


def fonts(parent):
	apps.run_argv(["lindeck-explorer", "/usr/share/fonts"])


def system(parent):
	sheet = PropertySheet(parent, "System Properties", None, buttons=False)
	gen = sheet.tab("_General")
	osr = {}
	try:
		with open("/etc/os-release", encoding="utf-8") as f:
			for line in f:
				k, _, v = line.strip().partition("=")
				osr[k] = v.strip('"')
	except OSError:
		pass
	image = ""
	try:
		with open("/etc/lindeck-image.json", encoding="utf-8") as f:
			image = f"LinDeck image of {json.load(f).get('built', '')}"
	except (OSError, ValueError):
		pass
	cpu = ""
	cores = os.cpu_count() or 1
	try:
		with open("/proc/cpuinfo", encoding="utf-8") as f:
			text = f.read()
		m = re.search(r"^(model name|Hardware|Processor)\s*:\s*(.+)$", text, re.M)
		cpu = m.group(2).strip() if m else platform.machine()
	except OSError:
		cpu = platform.machine()
	mem = 0
	try:
		with open("/proc/meminfo", encoding="utf-8") as f:
			mem = int(f.readline().split()[1]) // 1024
	except (OSError, ValueError, IndexError):
		pass
	f = frame(gen, "System")
	info_label(f, "\n".join(filter(None, [osr.get("PRETTY_NAME", "Linux"), image, f"Linux {platform.release()}"])))
	f = frame(gen, "Registered to")
	info_label(f, os.environ.get("USER", "user"))
	f = frame(gen, "Computer")
	info_label(f, f"{cpu}, {cores} processors, {platform.machine()}\n{mem:,} MB of RAM")
	name = sheet.tab("Computer _Name")
	info_label(name, f"Full computer name: {platform.node()}")
	sheet.run()


def date_time(parent):
	sheet = PropertySheet(parent, "Date and Time Properties", lambda: save())
	dt = sheet.tab("_Date & Time")
	cal = Gtk.Calendar()
	ui.acc(cal, name="Date")
	dt.add(cal)
	now = GLib.DateTime.new_now_local()
	clock = info_label(dt, now.format("%X") + "\n" + now.format("%A, %B %e, %Y"))
	info_label(dt, "LinDeck takes the date and time from Android.")
	tz = sheet.tab("_Time Zone")
	zones = []
	try:
		with open("/usr/share/zoneinfo/zone1970.tab", encoding="utf-8") as f:
			zones = sorted({line.split("\t")[2].strip() for line in f if line and not line.startswith("#")})
	except (OSError, IndexError):
		zones = ["UTC"]
	zones = ["UTC"] + [z for z in zones if z != "UTC"]
	current = "UTC"
	try:
		current = os.path.realpath("/etc/localtime").split("/zoneinfo/", 1)[1]
	except IndexError:
		pass
	zone = combo(tz, "_Time zone:", [(z, z.replace("_", " ")) for z in zones], current)

	def save():
		chosen = zone.get_active_id()
		if chosen and chosen != current:
			ok, out = run_root(["ln", "-sf", f"/usr/share/zoneinfo/{chosen}", "/etc/localtime"])
			if not ok:
				message(sheet.d, f"The time zone could not be changed: {out}", Gtk.MessageType.ERROR)
			else:
				os.environ["TZ"] = chosen
				n = GLib.DateTime.new_now(GLib.TimeZone.new(chosen))
				clock.set_text(n.format("%X") + "\n" + n.format("%A, %B %e, %Y"))

	sheet.run()


def user_accounts(parent):
	from .security import change_password_dialog, has_password, user_name

	sheet = PropertySheet(parent, "User Accounts", None, buttons=False)
	users = sheet.tab("_Users")
	name = user_name()
	info_label(users, f"Account: {name}\nPassword: {'set' if has_password(name) else 'none'}\n"
					  "Without a password, Windows+L locks the computer and Enter unlocks it.")
	b = Gtk.Button(label="_Change Password...", use_underline=True)
	b.set_halign(Gtk.Align.START)
	b.connect("clicked", lambda *_: change_password_dialog(sheet.d))
	users.add(b)
	sheet.run()


# --- Sounds and Audio Devices ---------------------------------------------------------------------


def pactl(*args):
	try:
		return subprocess.run(["pactl", *args], capture_output=True, text=True, timeout=5).stdout
	except (OSError, subprocess.SubprocessError):
		return ""


def devices(kind):
	"""[(name, description)] of the sinks or sources, monitors left out."""
	out = []
	try:
		for d in json.loads(pactl("-f", "json", "list", kind) or "[]"):
			if d.get("name", "").endswith(".monitor"):
				continue
			out.append((d["name"], d.get("description") or d["name"]))
	except ValueError:
		for line in pactl("list", "short", kind).splitlines():
			parts = line.split("\t")
			if len(parts) > 1 and not parts[1].endswith(".monitor"):
				out.append((parts[1], parts[1]))
	return out


def sound(parent):
	cp = settings.load()
	sheet = PropertySheet(parent, "Sounds and Audio Devices Properties", lambda: save())
	vol = sheet.tab("_Volume")
	f = frame(vol, "Device volume")
	m = re.search(r"(\d+)%", pactl("get-sink-volume", "@DEFAULT_SINK@"))
	level = slider(f, "_Volume:", "Low", "High", 0, 100, int(m.group(1)) if m else 50, 2)
	mute = check(f, "_Mute", "yes" in pactl("get-sink-mute", "@DEFAULT_SINK@"))
	icon = check(f, "_Place volume icon in the taskbar", settings.get_bool(cp, "taskbar", "show_volume"))
	audio = sheet.tab("_Audio")
	sinks = devices("sinks")
	sources = devices("sources")
	f = frame(audio, "Sound playback")
	out = combo(f, "_Default device:", sinks or [("", "No device")], pactl("get-default-sink").strip())
	f = frame(audio, "Sound recording")
	inp = combo(f, "D_efault device:", sources or [("", "No device")], pactl("get-default-source").strip())
	if GLib.find_program_in_path("pavucontrol"):
		adv = Gtk.Button(label="Ad_vanced...", use_underline=True)
		adv.set_halign(Gtk.Align.START)
		adv.connect("clicked", lambda *_: apps.run_argv(["pavucontrol"]))
		audio.add(adv)

	def save():
		pactl("set-sink-volume", "@DEFAULT_SINK@", f"{int(level.get_value())}%")
		pactl("set-sink-mute", "@DEFAULT_SINK@", "1" if mute.get_active() else "0")
		if out.get_active_id():
			pactl("set-default-sink", out.get_active_id())
		if inp.get_active_id():
			pactl("set-default-source", inp.get_active_id())
		c = settings.load()
		settings.set_value(c, "taskbar", "show_volume", icon.get_active())
		settings.save(c)

	sheet.run()


# --- Default Programs -----------------------------------------------------------------------------

CATEGORIES = [
	("Web browser", ["x-scheme-handler/http", "x-scheme-handler/https", "text/html"]),
	("E-mail program", ["x-scheme-handler/mailto"]),
	("Text documents", ["text/plain"]),
	("Pictures", ["image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp"]),
	("Music", ["audio/mpeg", "audio/ogg", "audio/flac", "audio/x-wav", "audio/mp4"]),
	("Video", ["video/mp4", "video/x-matroska", "video/webm", "video/x-msvideo"]),
	("PDF documents", ["application/pdf"]),
]


def default_programs(parent):
	sheet = PropertySheet(parent, "Default Programs", lambda: save())
	tab = sheet.tab("_Default Programs")
	info_label(tab, "The program that opens each kind of file or link.")
	grid = Gtk.Grid(column_spacing=12, row_spacing=8)
	tab.add(grid)
	combos = []
	for i, (label, types) in enumerate(CATEGORIES):
		cb = Gtk.ComboBoxText()
		ids = []
		for a in Gio.AppInfo.get_all_for_type(types[0]):
			if a.get_id() not in ids:
				ids.append(a.get_id())
				cb.append(a.get_id(), a.get_display_name())
		current = Gio.AppInfo.get_default_for_type(types[0], False)
		if not (current and cb.set_active_id(current.get_id())):
			cb.set_active(0)
		grid.attach(Gtk.Label(label=label + ":", xalign=0, mnemonic_widget=cb), 0, i, 1, 1)
		grid.attach(cb, 1, i, 1, 1)
		combos.append((types, cb))

	def save():
		for types, cb in combos:
			app_id = cb.get_active_id()
			if not app_id:
				continue
			app = apps.app_by_id(app_id)
			if app is None:
				continue
			for t in types:
				try:
					app.set_as_default_for_type(t)
				except GLib.Error:
					pass

	sheet.run()


# --- Add or Remove Programs -----------------------------------------------------------------------


class Progress:
	"""A command's progress: a window with a moving bar and the command's output."""

	def __init__(self, parent, title, text):
		self.d = Gtk.Dialog(title=title, transient_for=parent, modal=True)
		self.d.set_default_size(480, 300)
		box = self.d.get_content_area()
		box.set_border_width(12)
		box.set_spacing(8)
		self.label = Gtk.Label(label=text, xalign=0, wrap=True)
		self.bar = Gtk.ProgressBar()
		self.buffer = Gtk.TextBuffer()
		view = Gtk.TextView(buffer=self.buffer, editable=False, wrap_mode=Gtk.WrapMode.WORD_CHAR, monospace=True)
		ui.acc(view, name="Details")
		sw = Gtk.ScrolledWindow(vexpand=True)
		sw.add(view)
		box.add(self.label)
		box.add(self.bar)
		box.pack_start(sw, True, True, 0)
		self.close = self.d.add_button("Close", Gtk.ResponseType.CLOSE)
		self.close.set_sensitive(False)
		self.d.show_all()

	def run(self, argv, done):
		self.timer = GLib.timeout_add(150, lambda: (self.bar.pulse(), True)[1])

		def work():
			try:
				p = subprocess.Popen(argv, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
				for line in p.stdout:
					GLib.idle_add(self.append, line)
				ok = p.wait() == 0
			except OSError as e:
				GLib.idle_add(self.append, str(e) + "\n")
				ok = False
			GLib.idle_add(self.finish, ok, done)

		threading.Thread(target=work, daemon=True).start()
		self.d.run()
		self.d.destroy()

	def append(self, line):
		self.buffer.insert(self.buffer.get_end_iter(), line)
		return False

	def finish(self, ok, done):
		GLib.source_remove(self.timer)
		self.bar.set_fraction(1.0 if ok else 0.0)
		self.label.set_text(done(ok))
		ui.acc(self.label, name=self.label.get_text())
		self.close.set_sensitive(True)
		self.close.grab_focus()
		return False


def add_remove(parent):
	sheet = PropertySheet(parent, "Add or Remove Programs", None, buttons=False)
	sheet.d.set_default_size(640, 480)

	# Change or Remove Programs: the programs in the menu.
	rm = sheet.tab("_Change or Remove Programs")
	store = Gtk.ListStore(str, str, str)  # name, desktop file, comment
	view = Gtk.TreeView(model=store, enable_search=False)
	ui.acc(view, name="Currently installed programs")
	view.append_column(Gtk.TreeViewColumn("Name", Gtk.CellRendererText(ellipsize=Pango.EllipsizeMode.END), text=0))
	view.append_column(Gtk.TreeViewColumn("Description", Gtk.CellRendererText(ellipsize=Pango.EllipsizeMode.END), text=2))
	view.get_column(0).set_expand(True)

	def fill():
		store.clear()
		for a in apps.all_apps():
			store.append([a.get_display_name(), a.get_filename() or "", a.get_description() or ""])
		if len(store):
			view.set_cursor(Gtk.TreePath.new_first(), None, False)

	fill()
	sw = Gtk.ScrolledWindow(vexpand=True)
	sw.add(view)
	rm.pack_start(sw, True, True, 0)
	remove = Gtk.Button(label="_Remove", use_underline=True)
	remove.set_halign(Gtk.Align.END)
	rm.add(remove)

	def do_remove(*_):
		path, _c = view.get_cursor()
		if path is None:
			return
		name, desktop_file, _comment = store[path]
		r = subprocess.run([sys.executable, SOFTWARE, "owner", desktop_file], capture_output=True, text=True)
		pkg = r.stdout.strip()
		if not pkg:
			message(sheet.d, f"'{name}' was not installed from a package; it cannot be removed here.",
					Gtk.MessageType.ERROR, "Add or Remove Programs")
			return
		q = Gtk.MessageDialog(transient_for=sheet.d, modal=True, message_type=Gtk.MessageType.QUESTION,
							  buttons=Gtk.ButtonsType.YES_NO,
							  text=f"Are you sure you want to remove {name} ({pkg}) from your computer?")
		q.set_title("Add or Remove Programs")
		q.set_default_response(Gtk.ResponseType.YES)
		ans = q.run()
		q.destroy()
		if ans != Gtk.ResponseType.YES:
			return
		Progress(sheet.d, "Add or Remove Programs", f"Removing {name}...").run(
			["sudo", "-n", sys.executable, SOFTWARE, "remove", pkg],
			lambda ok: f"{name} was removed." if ok else f"{name} could not be removed.")
		fill()

	remove.connect("clicked", do_remove)
	view.connect("row-activated", do_remove)

	# Add New Programs: packages found by name.
	add = sheet.tab("_Add New Programs")
	row = Gtk.Box(spacing=8)
	query = Gtk.SearchEntry()
	row.add(Gtk.Label(label="_Find:", use_underline=True, mnemonic_widget=query))
	row.pack_start(query, True, True, 0)
	go = Gtk.Button(label="_Search", use_underline=True)
	row.add(go)
	add.add(row)
	found = Gtk.ListStore(str, str, str)  # package, status, description
	fview = Gtk.TreeView(model=found, enable_search=False)
	ui.acc(fview, name="Programs found")
	for title, col in (("Package", 0), ("Status", 1), ("Description", 2)):
		fview.append_column(Gtk.TreeViewColumn(title, Gtk.CellRendererText(ellipsize=Pango.EllipsizeMode.END), text=col))
	fview.get_column(2).set_expand(True)
	sw = Gtk.ScrolledWindow(vexpand=True)
	sw.add(fview)
	add.pack_start(sw, True, True, 0)
	install = Gtk.Button(label="_Install", use_underline=True)
	install.set_halign(Gtk.Align.END)
	add.add(install)

	def search(*_):
		text = query.get_text().strip()
		if not text:
			return
		found.clear()
		r = subprocess.run([sys.executable, SOFTWARE, "search", text], capture_output=True, text=True)
		for line in r.stdout.splitlines()[:300]:
			parts = line.split("\t")
			if len(parts) >= 3:
				found.append([parts[0], "Installed" if parts[1] == "1" else "", parts[2]])
		if len(found):
			fview.set_cursor(Gtk.TreePath.new_first(), None, False)
			fview.grab_focus()
		else:
			message(sheet.d, f"No programs match '{text}'.", title="Add or Remove Programs")

	def do_install(*_):
		path, _c = fview.get_cursor()
		if path is None:
			return
		pkg = found[path][0]
		Progress(sheet.d, "Add or Remove Programs", f"Installing {pkg}...").run(
			["sudo", "-n", sys.executable, SOFTWARE, "install", pkg],
			lambda ok: f"{pkg} was installed. It is in the Start menu." if ok else f"{pkg} could not be installed.")
		fill()
		found[path][1] = "Installed"

	query.connect("activate", search)
	go.connect("clicked", search)
	install.connect("clicked", do_install)
	fview.connect("row-activated", do_install)
	sheet.run()


def main():
	"""lindeck-control: the Control Panel in Explorer, or lindeck-control APPLET for one item."""
	GLib.set_prgname("lindeck-control")
	if len(sys.argv) > 1:
		ui.setup_css()
		Gtk.Window.set_default_icon_name("preferences-system")
		return 0 if open_applet(None, sys.argv[1]) else 2
	os.execvp("lindeck-explorer", ["lindeck-explorer", "control:///"])
