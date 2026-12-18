"""XDG autostart, as a session manager does it: the entries of ~/.config/autostart and
/etc/xdg/autostart for this desktop (XDG_CURRENT_DESKTOP), without the screen readers, which LinDeck
starts itself."""

import logging
import os

from gi.repository import Gio, GLib

from . import apps

log = logging.getLogger("lindeck-wm")

#: Started by LinDeck (screenreader.sh) or replaced by this shell.
SKIP = {
	"orca-autostart.desktop",
	"linda.desktop",
	"io.github.mudb0y.linda.desktop",
	"mate-screensaver.desktop",
	"caja-autostart.desktop",
	"mate-panel.desktop",
	# The taskbar's own Volume.
	"mate-volume-control-status-icon.desktop",
}


def entries():
	dirs = [GLib.get_user_config_dir()] + list(GLib.get_system_config_dirs())
	found = {}
	for d in dirs:
		path = os.path.join(d, "autostart")
		try:
			names = sorted(os.listdir(path))
		except OSError:
			continue
		for name in names:
			if name.endswith(".desktop") and name not in found:
				found[name] = os.path.join(path, name)
	return found


def condition_ok(app):
	cond = app.get_string("AutostartCondition") if app.has_key("AutostartCondition") else None
	if not cond:
		return True
	parts = cond.split()
	kind = parts[0].lower()
	if kind == "gsettings" and len(parts) >= 3:
		source = Gio.SettingsSchemaSource.get_default()
		schema = source.lookup(parts[1], True) if source else None
		if schema is None or not schema.has_key(parts[2]):
			return False
		return bool(Gio.Settings.new(parts[1]).get_boolean(parts[2]))
	if kind in ("if-exists", "unless-exists") and len(parts) >= 2:
		exists = os.path.exists(os.path.join(GLib.get_user_config_dir(), parts[1]))
		return exists if kind == "if-exists" else not exists
	return True


def run():
	for name, path in entries().items():
		if name in SKIP:
			continue
		try:
			app = Gio.DesktopAppInfo.new_from_filename(path)
		except TypeError:
			app = None
		if app is None or app.get_is_hidden() or not app.get_show_in(None):
			continue
		if app.has_key("X-GNOME-Autostart-enabled") and not app.get_boolean("X-GNOME-Autostart-enabled"):
			continue
		if app.has_key("X-MATE-Autostart-enabled") and not app.get_boolean("X-MATE-Autostart-enabled"):
			continue
		try:
			if not condition_ok(app):
				continue
		except Exception:  # noqa: BLE001
			log.exception("autostart condition of %s", name)
			continue
		log.info("Autostart %s", name)
		apps.launch(app)
