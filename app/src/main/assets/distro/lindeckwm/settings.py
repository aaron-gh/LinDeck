"""LinDeck Classic's settings, in ~/.config/lindeck-wm/settings.ini: the Control Panel writes them, the
window manager (appearance.py) watches the file and applies them at once."""

import configparser
import os

from gi.repository import GLib

DEFAULTS = {
	"general": {"maximize_new_windows": "true", "scale": "0"},
	"taskbar": {"show_quick_launch": "true", "show_clock": "true", "show_volume": "true"},
	"display": {"theme": "Adwaita", "font_size": "10", "desktop_color": "#2a5d8f"},
	"keyboard": {"repeat_delay": "500", "repeat_interval": "33", "cursor_blink_time": "1200"},
	"mouse": {"double_click_time": "400", "speed": "2", "left_handed": "false"},
	"accessibility": {"sticky_keys": "false", "filter_keys": "false", "toggle_keys": "false",
					  "mouse_keys": "false", "shortcuts": "true", "high_contrast": "false"},
}

THEMES = [("Adwaita", "LinDeck Standard"), ("Adwaita-dark", "LinDeck Dark"), ("HighContrast", "High Contrast"),
		  ("HighContrastInverse", "High Contrast Black")]


def path():
	folder = os.path.join(GLib.get_user_config_dir(), "lindeck-wm")
	os.makedirs(folder, exist_ok=True)
	return os.path.join(folder, "settings.ini")


def load():
	cp = configparser.ConfigParser()
	cp.read_dict(DEFAULTS)
	cp.read(path())
	return cp


def save(cp):
	tmp = path() + ".tmp"
	with open(tmp, "w", encoding="utf-8") as f:
		cp.write(f)
	os.replace(tmp, path())


def get_bool(cp, section, key):
	return cp.get(section, key, fallback=DEFAULTS[section][key]).lower() == "true"


def get_int(cp, section, key):
	try:
		return int(float(cp.get(section, key, fallback=DEFAULTS[section][key])))
	except ValueError:
		return int(DEFAULTS[section][key])


def set_value(cp, section, key, value):
	if not cp.has_section(section):
		cp.add_section(section)
	if isinstance(value, bool):
		value = "true" if value else "false"
	cp.set(section, key, str(value))
