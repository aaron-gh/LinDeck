"""Applications from their desktop entries: the Start menu's lists, search and launching."""

import logging
import os
import shlex
import subprocess

from gi.repository import Gdk, Gio, GLib

log = logging.getLogger("lindeck-wm")

#: All Programs' folders, in order, by the freedesktop main categories each takes (the first that
#: matches). As MATE's Applications menu groups them.
FOLDERS = [
	("Accessories", {"Utility", "Accessibility"}),
	("Education", {"Education", "Science"}),
	("Games", {"Game"}),
	("Graphics", {"Graphics"}),
	("Internet", {"Network"}),
	("Office", {"Office"}),
	("Programming", {"Development"}),
	("Sound & Video", {"AudioVideo", "Audio", "Video"}),
	("System Tools", {"System"}),
	("Control Panel", {"Settings", "DesktopSettings", "HardwareSettings"}),
]
OTHER = "Other"

#: The Start menu's programs before the user has started any: the desktop entry IDs that are found.
DEFAULT_PINNED = [
	"firefox.desktop",
	"lindeck-explorer.desktop",
	"lindeck-notepad.desktop",
	"lindeck-cmd.desktop",
	"libreoffice-writer.desktop",
	"thunderbird.desktop",
	"vlc.desktop",
	"lindeck-calc.desktop",
]


def config_dir():
	path = os.path.join(GLib.get_user_config_dir(), "lindeck-wm")
	os.makedirs(path, exist_ok=True)
	return path


def all_apps():
	apps = [a for a in Gio.AppInfo.get_all() if isinstance(a, Gio.DesktopAppInfo) and a.should_show()]
	apps.sort(key=lambda a: a.get_display_name().casefold())
	return apps


def app_by_id(app_id):
	try:
		return Gio.DesktopAppInfo.new(app_id)
	except TypeError:
		return None


def folder_of(app):
	cats = set(filter(None, (app.get_categories() or "").split(";")))
	for name, wanted in FOLDERS:
		if name == "Accessories" and cats & {"Settings", "System"}:
			continue
		if cats & wanted:
			return name
	return OTHER


def folders():
	"""All Programs: [(folder name, [apps])], folders in FOLDERS' order, those with no apps left out."""
	groups = {}
	for app in all_apps():
		groups.setdefault(folder_of(app), []).append(app)
	order = [name for name, _ in FOLDERS] + [OTHER]
	return [(name, groups[name]) for name in order if name in groups]


def search(text):
	"""Programs whose name, generic name, keywords or command match, best first."""
	text = text.strip()
	if not text:
		return []
	found = []
	seen = set()
	try:
		for group in Gio.DesktopAppInfo.search(text):
			for app_id in group:
				app = app_by_id(app_id)
				if app and app.should_show() and app_id not in seen:
					seen.add(app_id)
					found.append(app)
	except Exception:  # noqa: BLE001
		log.exception("search")
	low = text.casefold()
	for app in all_apps():
		if app.get_id() not in seen and low in app.get_display_name().casefold():
			seen.add(app.get_id())
			found.append(app)
	return found


class Recent:
	"""The programs started from the shell, most recent first: the Start menu's left column."""

	def __init__(self):
		self.path = os.path.join(config_dir(), "recent-programs")
		try:
			with open(self.path, encoding="utf-8") as f:
				self.ids = [line.strip() for line in f if line.strip()]
		except OSError:
			self.ids = []

	def add(self, app_id):
		if not app_id:
			return
		if app_id in self.ids:
			self.ids.remove(app_id)
		self.ids.insert(0, app_id)
		del self.ids[20:]
		try:
			with open(self.path + ".tmp", "w", encoding="utf-8") as f:
				f.write("\n".join(self.ids) + "\n")
			os.replace(self.path + ".tmp", self.path)
		except OSError:
			pass

	def apps(self, count=10):
		out, seen = [], set()
		for app_id in self.ids + DEFAULT_PINNED:
			if app_id in seen:
				continue
			seen.add(app_id)
			app = app_by_id(app_id)
			if app and app.should_show():
				out.append(app)
			if len(out) >= count:
				break
		return out


def launch(app, uris=None):
	"""Starts a program from its desktop entry, with startup notification."""
	try:
		ctx = Gdk.Display.get_default().get_app_launch_context()
		ctx.set_timestamp(Gdk.CURRENT_TIME)
		# GLib starts the program through an intermediate process: it isn't a child of the shell.
		app.launch_uris_as_manager(uris or [], ctx, GLib.SpawnFlags.SEARCH_PATH, None, None, None, None)
		return True
	except (GLib.Error, TypeError) as e:
		log.warning("Cannot start %s: %s", app.get_id(), getattr(e, "message", e))
		return False


def open_location(location):
	"""Opens a file, folder or address with its default program, as the Run dialog and the desktop do."""
	if "://" in location or location.startswith(("trash:", "computer:")):
		uri = location
	else:
		uri = Gio.File.new_for_path(os.path.expanduser(location)).get_uri()
	try:
		Gio.AppInfo.launch_default_for_uri(uri, Gdk.Display.get_default().get_app_launch_context())
		return True
	except GLib.Error:
		pass
	# Folders in Caja; xdg-open for the rest.
	if location.startswith(("trash:", "computer:")) or os.path.isdir(os.path.expanduser(location)):
		return run_argv(["caja", "--no-desktop", uri])
	return run_argv(["xdg-open", uri])


def run_argv(argv):
	try:
		p = subprocess.Popen(argv, start_new_session=True, stdin=subprocess.DEVNULL, close_fds=True)
		GLib.child_watch_add(GLib.PRIORITY_DEFAULT, p.pid, lambda *_: None)
		return True
	except OSError as e:
		log.warning("Cannot start %s: %s", argv[0], e)
		return False


def run_command(text):
	"""The Run dialog: a program, with arguments, else a file, folder or Internet address.
	Returns False when there is nothing by that name."""
	text = text.strip()
	if not text:
		return False
	path = os.path.expanduser(text)
	if "://" in text or text.startswith(("www.", "trash:", "computer:")):
		return open_location(text if "://" in text or ":" in text.split(".")[0] else "https://" + text)
	if os.path.exists(path) and not (os.path.isfile(path) and os.access(path, os.X_OK)):
		return open_location(path)
	try:
		argv = shlex.split(text)
	except ValueError:
		return False
	if not argv:
		return False
	exe = os.path.expanduser(argv[0])
	if os.sep in exe:
		if not (os.path.isfile(exe) and os.access(exe, os.X_OK)):
			return False
	elif GLib.find_program_in_path(exe) is None:
		# A program's name as the menu shows it.
		found = search(text)
		if found and found[0].get_display_name().casefold() == text.casefold():
			return launch(found[0])
		return False
	argv[0] = exe
	return run_argv(argv)


def icon_for_class(wm_class):
	"""A window's icon: that of the desktop entry for its WM_CLASS."""
	for name in wm_class or ():
		if not name:
			continue
		for candidate in (name, name.lower(), name.lower().replace(" ", "-")):
			app = app_by_id(candidate + ".desktop")
			if app and app.get_icon():
				return app.get_icon()
	for app in all_apps():
		wmc = app.get_startup_wm_class()
		if wmc and wmc in (wm_class or ()):
			return app.get_icon()
	return None


def app_for_class(wm_class):
	for name in wm_class or ():
		if not name:
			continue
		for candidate in (name, name.lower(), name.lower().replace(" ", "-")):
			app = app_by_id(candidate + ".desktop")
			if app:
				return app
	for app in all_apps():
		wmc = app.get_startup_wm_class()
		if wmc and wmc in (wm_class or ()):
			return app
	return None
