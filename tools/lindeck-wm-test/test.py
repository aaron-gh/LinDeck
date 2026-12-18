"""lindeck-wm in an X server: keys through xdotool, results from the X server's properties and from
AT-SPI focus events (what a screen reader is told). Each test starts the window manager afresh."""
import os
import subprocess
import sys
import time
import traceback

DISTRO = "/run/lindeck/distro"
LOG = "/tmp/atspi.log"
env = dict(os.environ, LINDECK_WM_DEBUG="1")


def sh(*argv, check=False):
	return subprocess.run(argv, capture_output=True, text=True, env=env, check=check).stdout


def key(*keys, delay=0.4, clear=True):
	for k in keys:
		sh("xdotool", "key", *(["--clearmodifiers"] if clear else []), k)
		time.sleep(delay)


def keydown(k):
	sh("xdotool", "keydown", k)
	time.sleep(0.3)


def keyup(k):
	sh("xdotool", "keyup", k)
	time.sleep(0.5)


def typed(text):
	sh("xdotool", "type", "--delay", "40", text)
	time.sleep(0.5)


def active_title():
	out = sh("xprop", "-root", "_NET_ACTIVE_WINDOW")
	wid = out.strip().split()[-1]
	if wid in ("0x0", "found."):
		return None
	name = sh("xprop", "-id", wid, "_NET_WM_NAME", "WM_NAME")
	for line in name.splitlines():
		if "=" in line:
			return line.split("=", 1)[1].strip().strip('"')
	return ""


def events():
	try:
		with open(LOG) as f:
			return [l.rstrip("\n").split("|") for l in f]
	except OSError:
		return []


class Session:
	def __init__(self):
		open(LOG, "w").close()
		# Each test with Explorer's and the shell's defaults.
		sh("rm", "-rf", os.path.expanduser("~/.config/lindeck-wm"))
		self.procs = []
		self.listener = subprocess.Popen([sys.executable, "/test/listen.py", LOG], env=env)
		time.sleep(1)
		self.wm = subprocess.Popen([sys.executable, f"{DISTRO}/lindeck-wm.py", "--no-autostart"], env=env,
								   stderr=open("/tmp/wm.log", "a"))
		time.sleep(3)
		self.mark()

	def mark(self):
		self.seen = len(events())

	def new_events(self):
		return events()[self.seen:]

	def last_focus(self, timeout=3.0):
		end = time.time() + timeout
		while time.time() < end:
			f = [e for e in self.new_events() if e[0] == "focus"]
			if f:
				return f[-1]
			time.sleep(0.1)
		return None

	def app(self, *argv, wait_title=None):
		p = subprocess.Popen(list(argv), env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
		self.procs.append(p)
		end = time.time() + 15
		while time.time() < end:
			t = active_title()
			if wait_title is None or (t and wait_title in t):
				break
			time.sleep(0.2)
		time.sleep(1)
		return p

	def close(self):
		for p in self.procs:
			p.kill()
		sh("pkill", "-f", "xterm|python3 -c|lindeck-explorer|lindeck-taskmgr|lindeck-notepad|lindeck-calc|lindeck-cmd|lindeck-pictures|lindeck-control|sni_item|status_icon|bash -i")
		self.wm.terminate()
		try:
			self.wm.wait(5)
		except subprocess.TimeoutExpired:
			self.wm.kill()
		self.listener.kill()
		time.sleep(0.5)


def gtk_window(title):
	"""A small GTK window with a text field, titled title."""
	code = f"""
import gi; gi.require_version('Gtk','3.0'); from gi.repository import Gtk
w=Gtk.Window(title={title!r}); e=Gtk.Entry(); w.add(e); w.connect('destroy', Gtk.main_quit); w.show_all(); Gtk.main()
"""
	return [sys.executable, "-c", code]


def expect(cond, msg):
	if not cond:
		raise AssertionError(msg)


# --- Tests ------------------------------------------------------------------------------------

def test_new_window_gets_focus(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	expect(active_title() == "Alpha", f"active {active_title()!r}")


def test_alt_tab_quick(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.app(*gtk_window("Beta"), wait_title="Beta")
	key("alt+Tab", delay=1.5)
	expect(active_title() == "Alpha", f"after Alt+Tab {active_title()!r}")
	key("alt+Tab", delay=1.5)
	expect(active_title() == "Beta", f"after second Alt+Tab {active_title()!r}")


def test_alt_tab_held_reads_titles(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.app(*gtk_window("Beta"), wait_title="Beta")
	s.app(*gtk_window("Gamma"), wait_title="Gamma")
	s.mark()
	keydown("alt")
	key("Tab", delay=0.8, clear=False)
	f1 = s.last_focus()
	s.mark()
	key("Tab", delay=0.8, clear=False)
	f2 = s.last_focus()
	keyup("alt")
	time.sleep(1)
	expect(f1 and f1[2] == "Beta", f"first Tab read {f1}")
	expect(f2 and f2[2] == "Alpha", f"second Tab read {f2}")
	expect(active_title() == "Alpha", f"active {active_title()!r}")


def test_close_returns_focus(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.app(*gtk_window("Beta"), wait_title="Beta")
	key("alt+F4", delay=1.5)
	expect(active_title() == "Alpha", f"after closing Beta {active_title()!r}")
	key("alt+F4", delay=1.5)
	expect(active_title() == "Desktop", f"after closing all {active_title()!r}")


def test_start_menu(s):
	s.mark()
	key("super", delay=1.5)
	expect(active_title() == "Start menu", f"active {active_title()!r}")
	f = s.last_focus()
	expect(f and f[2] == "Search programs and files", f"focus {f}")
	key("Escape", delay=1.0)
	expect(active_title() == "Taskbar", f"after Escape {active_title()!r}")


def test_start_menu_search_launch(s):
	key("super", delay=1.5)
	typed("notepad")
	s.mark()
	key("Return", delay=4)
	t = active_title() or ""
	expect(t == "Untitled - Notepad", f"active {t!r}")
	# From the Start menu straight to Notepad, without the desktop in between.
	expect(not any(e[2] == "Desktop" for e in s.new_events()), f"events {s.new_events()}")


def test_win_d_toggle(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.mark()
	key("super+d", delay=1.5)
	expect(active_title() == "Desktop", f"after Win+D {active_title()!r}")
	# Nothing but the desktop: no window or the taskbar in between.
	spoken = [e[2] for e in s.new_events() if e[0] in ("focus", "activate")]
	expect("Taskbar" not in spoken, f"Win+D events {s.new_events()}")
	f = s.last_focus()
	expect(f and f[1] == "list item", f"desktop focus {f}")
	key("super+d", delay=1.5)
	expect(active_title() == "Alpha", f"after second Win+D {active_title()!r}")


def test_win_t_taskbar(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.app(*gtk_window("Beta"), wait_title="Beta")
	s.mark()
	key("super+t", delay=1.5)
	f = s.last_focus()
	expect(f and f[2] == "Alpha" and f[1] in ("push button", "button"), f"Win+T focus {f}")
	key("Right", delay=0.8)
	f = s.last_focus()
	expect(f and f[2] == "Beta", f"Right focus {f}")
	key("Return", delay=1.0)
	expect(active_title() == "Beta", f"Enter on button {active_title()!r}")


def test_win_m_and_shift(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	key("super+m", delay=1.2)
	expect(active_title() == "Desktop", f"after Win+M {active_title()!r}")
	key("super+shift+m", delay=1.2)
	expect(active_title() == "Alpha", f"after Win+Shift+M {active_title()!r}")


def test_run_dialog(s):
	key("super+r", delay=1.5)
	expect(active_title() == "Run", f"active {active_title()!r}")
	typed("xterm")
	key("Return", delay=3)
	wid = sh("xprop", "-root", "_NET_ACTIVE_WINDOW").split()[-1]
	expect("xterm" in sh("xprop", "-id", wid, "WM_CLASS").lower(), f"active {active_title()!r}")


def test_alt_f4_desktop_shutdown_dialog(s):
	key("super+d", delay=1.2)
	key("alt+F4", delay=1.5)
	expect(active_title() == "Shut Down", f"active {active_title()!r}")
	key("Escape", delay=1)


def test_window_menu(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.mark()
	key("alt+space", delay=1.2)
	f = s.last_focus()
	expect(f and f[1] == "menu item", f"menu focus {f}")
	key("n", delay=1.2)
	expect(active_title() == "Desktop", f"after Minimize {active_title()!r}")


def files(*names):
	import shutil
	base = "/root/Documents"
	shutil.rmtree(base, ignore_errors=True)
	os.makedirs(base)
	for n in names:
		p = os.path.join(base, n)
		if n.endswith("/"):
			os.makedirs(p)
		else:
			open(p, "w").write("x" * 3000)
	return base


def test_explorer_win_e(s):
	s.mark()
	key("super+e", delay=4)
	expect(active_title() == "My Computer", f"active {active_title()!r}")
	f = s.last_focus()
	expect(f and f[1] == "table cell" and f[2] == "Desktop", f"focus {f} events {s.new_events()}")


def test_explorer_navigate(s):
	base = files("Letters/", "notes.txt", "report.txt")
	s.app("lindeck-explorer", base, wait_title="Documents")
	s.mark()
	key("Return", delay=1.5)  # the first item, the Letters folder
	expect(active_title() == "Letters", f"after Enter {active_title()!r}")
	s.mark()
	key("BackSpace", delay=1.5)
	expect(active_title() == "Documents", f"after Backspace {active_title()!r}")
	f = s.last_focus()
	expect(f and f[2] == "Letters", f"focus after Backspace {f}")
	s.mark()
	key("r", delay=1.0)
	f = s.last_focus()
	# Extensions of known types are hidden, as in Windows XP.
	expect(f and f[2].startswith("report") and ".txt" not in f[2], f"type-ahead {f}")
	key("alt+Left", delay=1.5)
	expect(active_title() == "Letters", f"after Alt+Left {active_title()!r}")


def test_explorer_copy_paste_rename_delete(s):
	base = files("notes.txt")
	s.app("lindeck-explorer", base, wait_title="Documents")
	key("ctrl+c", "ctrl+v", delay=1.5)
	expect(os.path.exists(f"{base}/Copy of notes.txt"), f"files {os.listdir(base)}")
	key("F2", delay=1.0)
	key("ctrl+a", delay=0.3)
	typed("renamed.txt")
	key("Return", delay=1.5)
	expect(os.path.exists(f"{base}/renamed.txt"), f"after rename {os.listdir(base)}")
	key("Delete", delay=1.5)
	expect(active_title() and "Delete" in active_title(), f"confirm {active_title()!r}")
	key("Return", delay=1.5)
	expect(not os.path.exists(f"{base}/renamed.txt"), f"after delete {os.listdir(base)}")


def test_task_manager(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.mark()
	key("ctrl+shift+Escape", delay=4)
	expect(active_title() == "Task Manager", f"active {active_title()!r}")
	f = s.last_focus()
	expect(f is not None, "no focus event")
	key("Delete", delay=2)
	expect("Alpha" not in sh("xprop", "-root", "_NET_CLIENT_LIST") and not any(
		"Alpha" in (sh("xprop", "-id", w.strip(","), "WM_NAME")) for w in sh("xprop", "-root", "_NET_CLIENT_LIST").split()[4:]),
		"Alpha still open")


def test_restart_closes_windows(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	key("super+d", delay=1.2)
	key("alt+F4", delay=1.5)
	expect(active_title() == "Shut Down", f"active {active_title()!r}")
	key("Down", delay=0.5)  # Restart
	key("Return", delay=4)
	expect(s.wm.poll() == 3, f"window manager status {s.wm.poll()}")
	expect("Alpha" not in sh("xwininfo", "-root", "-tree"), "Alpha still open")


def test_notification_area(s):
	s.mark()
	key("super+b", delay=1.5)
	f = s.last_focus()
	expect(f and f[2] == "Volume", f"Win+B focus {f}")
	s.mark()
	key("Right", delay=0.8)
	f = s.last_focus()
	expect(f and f[2].startswith("Clock"), f"Right focus {f}")
	key("Return", delay=1.5)
	expect(active_title() == "Date and Time", f"clock popup {active_title()!r}")
	key("Escape", delay=1.0)
	expect(active_title() == "Desktop", f"after Escape {active_title()!r}")


def test_sticky_switcher(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.app(*gtk_window("Beta"), wait_title="Beta")
	key("ctrl+alt+Tab", delay=1.5)
	expect(active_title() == "Task Switching", f"switcher {active_title()!r}")
	key("Return", delay=1.2)
	expect(active_title() == "Alpha", f"after Enter {active_title()!r}")


def screenshot(name):
	"""The X screen as PNG, printed as base64 between markers (run.sh --shots saves it)."""
	import base64
	sh(sys.executable, "/test/shot.py", f"/tmp/{name}.png")
	data = base64.b64encode(open(f"/tmp/{name}.png", "rb").read()).decode()
	print(f"SHOT {name} {data}", flush=True)


def window_ids(title):
	return sh("xdotool", "search", "--name", f"^{title}$").split()


def test_title_bar(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	wid = window_ids("Alpha")[0]
	ext = sh("xprop", "-id", wid, "_NET_FRAME_EXTENTS")
	expect("0, 0, 26, 0" in ext, f"frame extents {ext!r}")
	# Maximized: the frame spans the screen above the taskbar. Double-click the title: restored.
	sh("xdotool", "mousemove", "300", "10", "click", "--repeat", "2", "--delay", "100", "1")
	time.sleep(1)
	state = sh("xprop", "-id", wid, "_NET_WM_STATE")
	expect("MAXIMIZED" not in state, f"after double-click {state!r}")
	if os.environ.get("SHOTS"):
		screenshot("title-bar")
	geo = sh("xdotool", "getwindowgeometry", wid)
	# The Minimize button: the third from the right of the frame (client width, x from xwininfo).
	info = sh("xwininfo", "-id", wid)
	ax = int([l for l in info.splitlines() if "Absolute upper-left X" in l][0].split(":")[1])
	ay = int([l for l in info.splitlines() if "Absolute upper-left Y" in l][0].split(":")[1])
	w = int([l for l in info.splitlines() if "Width" in l][0].split(":")[1])
	sh("xdotool", "mousemove", str(ax + w - 26 * 2 - 13), str(ay - 13), "click", "1")
	time.sleep(1)
	expect(active_title() == "Desktop", f"after Minimize {active_title()!r} {geo}")
	key("super+shift+m", delay=1.2)
	sh("xdotool", "mousemove", str(ax + w - 13), str(ay - 13), "click", "1")
	time.sleep(1.5)
	expect(not window_ids("Alpha"), "Alpha not closed by Close")


def test_lock(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.mark()
	key("super+l", delay=2)
	expect(active_title() == "Computer Locked", f"after Win+L {active_title()!r}")
	f = s.last_focus()
	expect(f and f[2] == "Unlock", f"focus {f}")
	key("alt+Tab", delay=1.2)
	expect(active_title() == "Computer Locked", f"Alt+Tab while locked {active_title()!r}")
	key("Return", delay=1.5)
	expect(active_title() == "Alpha", f"after unlock {active_title()!r}")


def test_ctrl_alt_delete(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	key("ctrl+alt+Delete", delay=2)
	expect(active_title() == "LinDeck Security", f"security {active_title()!r}")
	key("alt+l", delay=2)
	expect(active_title() == "Computer Locked", f"Lock Computer {active_title()!r}")
	key("Return", delay=1.5)
	key("ctrl+alt+Delete", delay=2)
	key("alt+t", delay=4)
	expect(active_title() == "Task Manager", f"Task Manager {active_title()!r}")


def test_lock_password(s):
	subprocess.run(["chpasswd"], input=b"root:secret\n", check=True)
	try:
		key("super+l", delay=2)
		f = s.last_focus()
		typed("wrong")
		key("Return", delay=2)
		expect(active_title() == "Computer Locked", f"wrong password unlocked {active_title()!r}")
		typed("secret")
		key("Return", delay=2)
		expect(active_title() == "Desktop", f"after the password {active_title()!r}")
	finally:
		subprocess.run(["passwd", "-d", "root"], capture_output=True)


def test_tray_sni(s):
	out = "/tmp/sni.out"
	open(out, "w").close()
	s.procs.append(subprocess.Popen([sys.executable, "/test/sni_item.py", out], env=env))
	time.sleep(3)
	s.mark()
	key("super+b", delay=1.5)
	f = s.last_focus()
	expect(f and f[2] == "Test Item", f"Win+B focus {f} {s.new_events()}")
	key("Return", delay=1.5)
	key("Menu", delay=1.5)
	calls = open(out).read().split()
	expect(calls == ["Activate", "ContextMenu"], f"calls {calls}")


def test_tray_xembed(s):
	out = "/tmp/status.out"
	open(out, "w").close()
	s.procs.append(subprocess.Popen([sys.executable, "/test/status_icon.py", out], env=env))
	time.sleep(4)
	if os.environ.get("SHOTS"):
		screenshot("tray")
	s.mark()
	key("super+b", delay=1.5)
	f = s.last_focus()
	expect(f and f[2] == "Status Test", f"Win+B focus {f}")
	key("Return", delay=1.5)
	calls = open(out).read().split()
	expect("activate" in calls, f"calls {calls}")


def drag(src, dst):
	sh("xdotool", "mousemove", str(src[0]), str(src[1]))
	time.sleep(0.3)
	sh("xdotool", "mousedown", "1")
	time.sleep(0.3)
	for i in range(1, 21):
		sh("xdotool", "mousemove", str(src[0] + (dst[0] - src[0]) * i // 20 + (5 if i < 3 else 0)),
		   str(src[1] + (dst[1] - src[1]) * i // 20))
		time.sleep(0.05)
	time.sleep(0.5)
	sh("xdotool", "mouseup", "1")
	time.sleep(2)


def extents(app_part, name):
	"""Screen coordinates of the middle of an accessible named name, in the application app_part."""
	import pyatspi
	for app in pyatspi.Registry.getDesktop(0):
		if app is None or app_part not in (app.name or ""):
			continue
		found = pyatspi.findDescendant(app, lambda a: a is not None and a.name == name and a.getRoleName() in ("table cell", "icon", "list item"))
		if found is not None:
			e = found.queryComponent().getExtents(pyatspi.DESKTOP_COORDS)
			return e.x + e.width // 2, e.y + e.height // 2
	return None


def test_explorer_views(s):
	base = files("Letters/", "notes.txt")
	s.app("lindeck-explorer", base, wait_title="Documents")
	s.mark()
	key("alt+v", delay=0.8)
	key("n", delay=1.5)  # Icons
	key("Home", delay=0.8)
	f = s.last_focus()
	expect(f and f[1] == "icon" and f[2] == "Letters", f"Icons view focus {f} {s.new_events()}")
	if os.environ.get("SHOTS"):
		screenshot("icons-view")
	key("Return", delay=1.5)
	expect(active_title() == "Letters", f"Enter in Icons view {active_title()!r}")
	key("alt+v", delay=0.8)
	key("d", delay=1.0)  # back to Details, which the next tests expect


def test_explorer_undo(s):
	base = files("notes.txt")
	s.app("lindeck-explorer", base, wait_title="Documents")
	key("F2", delay=1.0)
	key("ctrl+a", delay=0.3)
	typed("letter")
	key("Return", delay=1.5)
	expect(os.listdir(base) == ["letter.txt"], f"after rename {os.listdir(base)}")
	key("ctrl+z", delay=1.5)
	expect(os.listdir(base) == ["notes.txt"], f"after Undo Rename {os.listdir(base)}")
	key("Delete", delay=1.5)
	key("Return", delay=1.5)
	expect(os.listdir(base) == [], f"after Delete {os.listdir(base)}")
	key("ctrl+z", delay=2)
	expect(os.listdir(base) == ["notes.txt"], f"after Undo Delete {os.listdir(base)}")


def test_explorer_drag_drop(s):
	base = files("Letters/", "notes.txt")
	s.app("lindeck-explorer", base, wait_title="Documents")
	time.sleep(1)
	src = extents("explorer", "notes")
	dst = extents("explorer", "Letters")
	expect(src and dst, f"items {src} {dst} {s.new_events()}")
	drag(src, dst)
	expect(os.path.exists(f"{base}/Letters/notes.txt") and not os.path.exists(f"{base}/notes.txt"),
		   f"after the drop {os.listdir(base)} {os.listdir(base + '/Letters')}")


def test_desktop_drop_on_recycle_bin_and_undo(s):
	path = "/root/Desktop/plan.txt"
	open(path, "w").write("x")
	time.sleep(1.5)
	key("super+d", delay=1.2)
	src = extents("lindeck-wm", "plan")
	dst = extents("lindeck-wm", "Recycle Bin")
	expect(src and dst, f"desktop items {src} {dst}")
	if os.environ.get("SHOTS"):
		screenshot("desktop-drag")
	drag(src, dst)
	key("Return", delay=1.5)  # Yes in the question
	expect(not os.path.exists(path), "plan.txt still on the desktop")
	key("super+d", delay=1.2)
	key("ctrl+z", delay=2)
	expect(os.path.exists(path), "Undo Delete did not restore plan.txt")
	os.remove(path)


def entry_text(app_title):
	import pyatspi
	for app in pyatspi.Registry.getDesktop(0):
		if app is None:
			continue
		frame = pyatspi.findDescendant(app, lambda a: a is not None and a.getRoleName() == "frame" and a.name == app_title)
		if frame is not None:
			t = pyatspi.findDescendant(frame, lambda a: a is not None and a.getRoleName() == "text")
			text = t.queryText()
			return text.getText(0, -1)
	return None


def test_windows_key_quiet_and_not_typed(s):
	s.app(*gtk_window("Alpha"), wait_title="Alpha")
	s.mark()
	key("super+r", delay=2)
	expect(active_title() == "Run", f"Win+R {active_title()!r}")
	key("Escape", delay=1.5)
	expect(active_title() == "Alpha", f"after Escape {active_title()!r}")
	text = entry_text("Alpha")
	expect(text == "", f"Alpha's text field has {text!r}")


def accessible(app_part, pred):
	import pyatspi
	for app in pyatspi.Registry.getDesktop(0):
		if app is not None and app_part in (app.name or ""):
			found = pyatspi.findDescendant(app, lambda a: a is not None and pred(a))
			if found is not None:
				return found
	return None


def test_notepad(s):
	base = files()
	s.app("lindeck-notepad", wait_title="Untitled - Notepad")
	typed("Hello from Notepad")
	key("ctrl+s", delay=2)
	expect(active_title() == "Save As", f"Save As {active_title()!r}")
	key("ctrl+a", delay=0.3)
	typed(f"{base}/note")
	key("Return", delay=2)
	expect(open(f"{base}/note.txt").read() == "Hello from Notepad", f"saved {os.listdir(base)}")
	expect(active_title() == "note.txt - Notepad", f"title {active_title()!r}")
	typed(" again")
	key("alt+F4", delay=1.5)
	expect(active_title() == "Notepad", f"question {active_title()!r}")
	key("alt+n", delay=1.5)
	expect(open(f"{base}/note.txt").read() == "Hello from Notepad", "No saved the change")


def test_calculator(s):
	s.app("lindeck-calc", wait_title="Calculator")
	typed("12+30*2=")
	time.sleep(1)
	display = accessible("lindeck-calc", lambda a: a.getRoleName() == "label" and a.getState().contains(__import__("pyatspi").STATE_FOCUSABLE))
	expect(display is not None and display.name == "84", f"Standard view 12+30*2= {display and display.name!r}")
	key("Escape", "alt+v", "s", delay=0.8)  # Scientific
	typed("12+30*2=")
	time.sleep(1)
	display = accessible("lindeck-calc", lambda a: a.getRoleName() == "label" and a.getState().contains(__import__("pyatspi").STATE_FOCUSABLE))
	expect(display is not None and display.name == "72", f"Scientific view {display and display.name!r}")


def make_archives(base):
	import tarfile, zipfile
	os.makedirs(f"{base}/src/Letters", exist_ok=True)
	open(f"{base}/src/readme.txt", "w").write("readme")
	open(f"{base}/src/Letters/one.txt", "w").write("one")
	with zipfile.ZipFile(f"{base}/test.zip", "w") as z:
		z.write(f"{base}/src/readme.txt", "readme.txt")
		z.write(f"{base}/src/Letters/one.txt", "Letters/one.txt")
	with tarfile.open(f"{base}/test.tar.xz", "w:xz") as t:
		t.add(f"{base}/src", arcname="src")
	subprocess.run(["7z", "a", f"{base}/test.7z", f"{base}/src/readme.txt"], capture_output=True)
	import gzip
	with gzip.open(f"{base}/single.txt.gz", "wb") as g:
		g.write(b"single")


def test_archive_backend(s):
	sys.path.insert(0, "/run/lindeck/distro")
	from lindeckwm import archive
	base = files()
	make_archives(base)
	for name, expected in (("test.zip", {"readme.txt", "Letters", "Letters/one.txt"}),
						   ("test.tar.xz", {"src", "src/readme.txt", "src/Letters", "src/Letters/one.txt"}),
						   ("test.7z", {"readme.txt"}), ("single.txt.gz", {"single.txt"})):
		names = {k for folder, items in archive.tree(archive.list_entries(f"{base}/{name}")).items()
				 for k in [("/".join(filter(None, [folder, n]))) for n in items]}
		expect(expected <= names, f"{name} lists {names}")
		dest = f"{base}/out-{name}"
		archive.extract(f"{base}/{name}", dest)
		expect(os.listdir(dest), f"{name} extracted nothing")
	expect(open(f"{base}/out-single.txt.gz/single.txt").read() == "single", "gzip")


def test_compressed_folder(s):
	base = files()
	make_archives(base)
	s.app("lindeck-explorer", f"{base}/test.zip", wait_title="test.zip")
	s.mark()
	key("End", delay=1)
	f = s.last_focus()
	expect(f and f[2].startswith("readme"), f"zip item {f}")
	key("Home", "Return", delay=1.5)
	expect(active_title() == "Letters", f"folder in zip {active_title()!r}")
	key("BackSpace", "BackSpace", delay=1.5)
	expect(active_title() == "Documents", f"up from the zip {active_title()!r}")
	key("alt+f", "a", delay=2)  # Extract All
	expect(active_title() == "Extraction Wizard", f"wizard {active_title()!r}")
	key("Return", delay=1.5)
	key("Return", delay=4)
	key("alt+s", delay=0.5)  # Show extracted files off
	key("Return", delay=2)
	# The ZIP file was selected: its folder is test.
	expect(os.path.exists(f"{base}/test/Letters/one.txt"), f"extracted {os.listdir(base)}")


def test_send_to_zip(s):
	base = files("notes.txt")
	s.app("lindeck-explorer", base, wait_title="Documents")
	key("alt+f", "n", "c", delay=2)
	expect(os.path.exists(f"{base}/notes.zip"), f"files {os.listdir(base)}")


def test_control_panel(s):
	s.mark()
	s.app("lindeck-control", wait_title="Control Panel")
	f = s.last_focus()
	expect(f and f[2].startswith("Accessibility Options"), f"first item {f} {s.new_events()}")
	key("Return", delay=2)
	expect(active_title() == "Accessibility Options", f"applet {active_title()!r}")
	key("alt+s", delay=0.5)  # Use StickyKeys
	key("Return", delay=2)  # OK
	import configparser
	cp = configparser.ConfigParser()
	cp.read(os.path.expanduser("~/.config/lindeck-wm/settings.ini"))
	expect(cp.get("accessibility", "sticky_keys", fallback="") == "true", "StickyKeys not saved")


def test_xsettings(s):
	from Xlib import display
	d = display.Display()
	owner = d.get_selection_owner(d.intern_atom("_XSETTINGS_S0"))
	expect(owner.id != 0, "no XSettings manager")
	path = os.path.expanduser("~/.config/lindeck-wm/settings.ini")
	open(path, "w").write("[display]\nfont_size = 15\ntheme = HighContrast\n")
	time.sleep(1.5)
	prop = owner.get_full_property(d.intern_atom("_XSETTINGS_SETTINGS"), 0)
	data = bytes(prop.value)
	expect(b"Sans 15" in data and b"HighContrast" in data, f"XSettings {data[:200]!r}")


def test_command_prompt(s):
	s.app("lindeck-cmd", wait_title="Command Prompt")
	time.sleep(1.5)
	typed("echo hi > /tmp/cmdtest")
	key("Return", delay=1.5)
	expect(os.path.exists("/tmp/cmdtest"), "command did not run")
	term = accessible("lindeck-cmd", lambda a: a.getRoleName() == "terminal")
	expect(term is not None, "no accessible terminal")


def write_png(path, w, h):
	import struct, zlib
	raw = b"".join(b"\0" + b"\xff\x00\x00" * w for _ in range(h))
	def chunk(t, b):
		return struct.pack(">I", len(b)) + t + b + struct.pack(">I", zlib.crc32(t + b) & 0xffffffff)
	open(path, "wb").write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
						   + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def test_picture_viewer(s):
	base = files()
	write_png(f"{base}/a.png", 40, 30)
	write_png(f"{base}/b.png", 20, 10)
	s.app("lindeck-pictures", f"{base}/a.png", wait_title="a.png - Picture Viewer")
	pic = accessible("lindeck-pictures", lambda a: (a.name or "").startswith("a.png") and a.getRoleName() != "frame")
	expect(pic is not None and pic.name == "a.png, 40 by 30 pixels, 1 of 2", f"picture {pic and pic.name!r}")
	key("Right", delay=1.5)
	expect(active_title() == "b.png - Picture Viewer", f"next {active_title()!r}")


def test_notification(s):
	subprocess.run(["gdbus", "call", "--session", "--dest", "org.freedesktop.Notifications", "--object-path",
					"/org/freedesktop/Notifications", "--method", "org.freedesktop.Notifications.Notify", "test", "0", "",
					"Download complete", "notes.txt", "[]", "{}", "5000"], capture_output=True, env=env)
	time.sleep(1.5)
	n = accessible("lindeck-wm", lambda a: a.getRoleName() == "notification")
	expect(n is not None and n.name == "Download complete", f"notification {n and n.name!r}")


def test_all_applets(s):
	titles = {"accessibility": "Accessibility Options", "addremove": "Add or Remove Programs",
			  "datetime": "Date and Time Properties", "defaults": "Default Programs", "display": "Display Properties",
			  "folders": "Folder Options", "keyboard": "Keyboard Properties", "mouse": "Mouse Properties",
			  "sound": "Sounds and Audio Devices Properties", "system": "System Properties",
			  "taskbar": "Taskbar and Start Menu Properties", "users": "User Accounts"}
	wrong = []
	for applet, title in titles.items():
		p = subprocess.Popen(["lindeck-control", applet], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True)
		end = time.time() + 10
		while time.time() < end and active_title() != title:
			time.sleep(0.3)
		if active_title() != title:
			wrong.append((applet, active_title(), p.poll() is not None and p.stderr.read()[-300:]))
		if applet == "display" and os.environ.get("SHOTS"):
			screenshot("display-properties")
		p.kill()
		time.sleep(0.5)
	expect(not wrong, f"applets {wrong}")


def test_control_panel_shot(s):
	s.app("lindeck-control", wait_title="Control Panel")
	if os.environ.get("SHOTS"):
		screenshot("control-panel")


def main():
	names = [n for n in globals() if n.startswith("test_")]
	if len(sys.argv) > 1:
		names = [n for n in names if any(a in n for a in sys.argv[1:])]
	failed = 0
	for n in names:
		s = Session()
		try:
			globals()[n](s)
			print(f"PASS {n}", flush=True)
		except Exception as e:  # noqa: BLE001
			failed += 1
			print(f"FAIL {n}: {e}", flush=True)
			if not isinstance(e, AssertionError):
				traceback.print_exc()
		finally:
			s.close()
	if failed:
		lines = [l for l in open("/tmp/wm.log").read().splitlines() if "X error" not in l]
		print("\n".join(lines[-80:]), flush=True)
	print(f"{len(names) - failed}/{len(names)} passed")
	sys.exit(1 if failed else 0)


if __name__ == "__main__":
	main()
