"""Small helpers for the shell's GTK windows."""

import gi

gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
gi.require_version("GdkX11", "3.0")
gi.require_version("Atk", "1.0")
from gi.repository import Atk, Gdk, GdkX11, Gtk  # noqa: E402,F401


def _message_dialog_set_title(dialog, title):
	"""A message dialog's accessible name is its title ("Notepad", "Confirm File Delete"), as Windows'
	message boxes are named, not its kind ("Warning", "Question"), which GTK gives it. (A Python
	override: PyGObject's emission hooks corrupt the widgets made after them.)"""
	Gtk.Window.set_title(dialog, title)
	dialog.get_accessible().set_name(title)


Gtk.MessageDialog.set_title = _message_dialog_set_title


def name_dialogs():
	"""Kept for the programs' start: the override above is installed as this module loads."""


CSS = b"""
.lindeck-taskbar { background: #1c3a5e; color: #ffffff; }
.lindeck-taskbar button { color: #ffffff; background: transparent; border: 1px solid transparent;
  border-radius: 3px; padding: 2px 8px; box-shadow: none; text-shadow: none; }
.lindeck-taskbar button:hover { background: rgba(255,255,255,0.15); }
.lindeck-taskbar button:focus { border: 1px solid #ffffff; }
.lindeck-taskbar button.active-window { background: rgba(255,255,255,0.28); }
.lindeck-taskbar button.attention { background: #d98a1c; }
.lindeck-taskbar label { color: #ffffff; }
.lindeck-start-button { background: #2e7d32; font-weight: bold; }
.lindeck-desktop, .lindeck-desktop list, .lindeck-desktop row { background: #2a5d8f; color: #ffffff; }
.lindeck-desktop label { color: #ffffff; }
.lindeck-desktop row:selected label { color: #ffffff; }
.lindeck-desktop row:selected { background: rgba(255,255,255,0.3); }
.lindeck-desktop row:focus { outline: 1px dotted #ffffff; }
.lindeck-startmenu { background: #f2f2f2; border: 1px solid #1c3a5e; }
.lindeck-startmenu .right-column { background: #dfe8f2; }
.lindeck-switcher { background: #f2f2f2; border: 2px solid #1c3a5e; }
"""


def setup_css():
	name_dialogs()
	provider = Gtk.CssProvider()
	provider.load_from_data(CSS)
	Gtk.StyleContext.add_provider_for_screen(
		Gdk.Screen.get_default(), provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION
	)


def acc(widget, name=None, role=None, description=None):
	a = widget.get_accessible()
	if a is None:
		return widget
	if name is not None:
		a.set_name(name)
	if role is not None:
		a.set_role(role)
	if description is not None:
		a.set_description(description)
	return widget


def xid(window):
	window.realize()
	return window.get_window().get_xid()


def icon_image(gicon, size=Gtk.IconSize.LARGE_TOOLBAR, fallback="application-x-executable"):
	if gicon is not None:
		return Gtk.Image.new_from_gicon(gicon, size)
	return Gtk.Image.new_from_icon_name(fallback, size)


def is_printable(event):
	if event.state & (Gdk.ModifierType.CONTROL_MASK | Gdk.ModifierType.MOD1_MASK | Gdk.ModifierType.MOD4_MASK):
		return False
	ch = Gdk.keyval_to_unicode(event.keyval)
	return ch >= 32 and ch != 127


def popup_menu(menu, widget=None):
	"""Shows a menu below widget, or at the pointer, for keys as for clicks."""
	menu.show_all()
	if widget is not None and widget.get_window() is not None:
		menu.popup_at_widget(widget, Gdk.Gravity.SOUTH_WEST, Gdk.Gravity.NORTH_WEST, None)
	else:
		menu.popup(None, None, None, None, 0, Gtk.get_current_event_time())
	if menu.get_children():
		menu.select_first(False)


def menu_item(menu, label, callback, *args, sensitive=True):
	item = Gtk.MenuItem.new_with_mnemonic(label)
	item.set_sensitive(sensitive)
	item.connect("activate", lambda *_: callback(*args))
	menu.append(item)
	return item
