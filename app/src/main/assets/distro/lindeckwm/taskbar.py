"""The taskbar: Start button, Quick Launch, the running applications, the notification area and
Show desktop. Windows+T and Windows+B take the focus to it; the arrow keys move within a toolbar,
Tab and Shift+Tab between toolbars, Escape back to the window that had the focus."""

import os
import time

from gi.repository import Gdk, GLib, Gtk, Pango

from . import apps, ui
from .ui import Atk

DEFAULT_QUICK_LAUNCH = ["firefox.desktop", "lindeck-explorer.desktop", "lindeck-cmd.desktop"]


class Section:
	def __init__(self, name, role=Atk.Role.TOOL_BAR):
		self.box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
		if name:
			ui.acc(self.box, name=name, role=role)
		self.name = name

	def buttons(self):
		return [b for b in self.box.get_children() if b.get_visible() and b.get_can_focus()]


class Taskbar:
	def __init__(self, shell):
		self.shell = shell
		self.wm = shell.wm
		self.height = shell.scale(44)
		self.win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL, title="Taskbar")
		self.win.set_type_hint(Gdk.WindowTypeHint.DOCK)
		self.win.set_decorated(False)
		self.win.set_skip_taskbar_hint(True)
		self.win.set_skip_pager_hint(True)
		self.win.set_accept_focus(True)
		self.win.get_style_context().add_class("lindeck-taskbar")
		# An unnamed panel, not a frame: a screen reader that finds the foreground among this program's
		# frames (LINDA, from _NET_ACTIVE_WINDOW) passes over it, and Windows+T reads the toolbar and the
		# button, as NVDA does on Windows.
		ui.acc(self.win, name="", role=Atk.Role.PANEL)
		outer = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
		outer.set_border_width(2)
		self.win.add(outer)

		self.start = Section(None)
		self.start_button = Gtk.Button(label="Start")
		self.start_button.get_style_context().add_class("lindeck-start-button")
		ui.acc(self.start_button, name="Start")
		self.start_button.connect("clicked", lambda *_: shell.toggle_start_menu())
		self.start.box.add(self.start_button)

		self.quick = Section("Quick Launch")
		self.running = Section("Running applications")
		self.tray = Section("Notification area")
		self.show_desk = Section(None)
		desk = Gtk.Button(label="Show desktop")
		desk.set_tooltip_text("Show desktop")
		desk.connect("clicked", lambda *_: self.wm.toggle_desktop())
		self.show_desk.box.add(desk)
		self.sections = [self.start, self.quick, self.running, self.tray, self.show_desk]

		outer.pack_start(self.start.box, False, False, 0)
		outer.pack_start(self.quick.box, False, False, 0)
		scroller = Gtk.Box()
		scroller.pack_start(self.running.box, True, True, 0)
		outer.pack_start(scroller, True, True, 0)
		outer.pack_end(self.show_desk.box, False, False, 0)
		outer.pack_end(self.tray.box, False, False, 0)

		self.win.connect("key-press-event", self.on_key)
		self.buttons = {}  # client id -> button
		self.quick_ids = self.load_quick_launch()
		self.build_quick_launch()
		self.last_window = None
		self.win_t_index = -1

	# --- Quick Launch -------------------------------------------------------------------------

	def load_quick_launch(self):
		path = os.path.join(apps.config_dir(), "quick-launch")
		try:
			with open(path, encoding="utf-8") as f:
				return [line.strip() for line in f if line.strip()]
		except OSError:
			return list(DEFAULT_QUICK_LAUNCH)

	def save_quick_launch(self):
		path = os.path.join(apps.config_dir(), "quick-launch")
		with open(path, "w", encoding="utf-8") as f:
			f.write("\n".join(self.quick_ids) + "\n")

	def build_quick_launch(self):
		for child in self.quick.box.get_children():
			child.destroy()
		self.quick_apps = []
		for app_id in self.quick_ids:
			app = apps.app_by_id(app_id)
			if app is None:
				continue
			self.quick_apps.append(app)
			b = Gtk.Button()
			b.set_image(ui.icon_image(app.get_icon()))
			b.set_tooltip_text(app.get_display_name())
			ui.acc(b, name=app.get_display_name())
			b.connect("clicked", lambda _b, a=app: self.shell.launch(a))
			b.connect("button-press-event", self.on_quick_button_press, app)
			b.connect("popup-menu", lambda _b, a=app: self.quick_menu(_b, a) or True)
			self.quick.box.add(b)
		self.quick.box.show_all()

	def on_quick_button_press(self, button, event, app):
		if event.button == 3:
			self.quick_menu(button, app)
			return True
		return False

	def quick_menu(self, button, app):
		menu = Gtk.Menu()
		ui.menu_item(menu, "_Open", self.shell.launch, app)
		ui.menu_item(menu, "_Delete from Quick Launch", self.remove_quick, app.get_id())
		ui.popup_menu(menu, button)

	def add_quick(self, app_id):
		if app_id and app_id not in self.quick_ids:
			self.quick_ids.append(app_id)
			self.save_quick_launch()
			self.build_quick_launch()

	def remove_quick(self, app_id):
		if app_id in self.quick_ids:
			self.quick_ids.remove(app_id)
			self.save_quick_launch()
			self.build_quick_launch()

	# --- Running applications -----------------------------------------------------------------

	def update_clients(self):
		clients = self.wm.taskbar_clients()
		ids = {c.id for c in clients}
		for cid in list(self.buttons):
			if cid not in ids:
				self.buttons.pop(cid).destroy()
		for c in clients:
			if c.id not in self.buttons:
				self.buttons[c.id] = self.make_button(c)
				self.running.box.add(self.buttons[c.id])
			self.update_button(c)
		# Taskbar order: the order the windows opened in.
		for i, c in enumerate(clients):
			self.running.box.reorder_child(self.buttons[c.id], i)
		self.running.box.show_all()

	def make_button(self, c):
		b = Gtk.Button()
		box = Gtk.Box(spacing=4)
		box.add(ui.icon_image(apps.icon_for_class(c.wm_class), Gtk.IconSize.SMALL_TOOLBAR))
		label = Gtk.Label(ellipsize=Pango.EllipsizeMode.END, max_width_chars=18, xalign=0)
		box.add(label)
		b.add(box)
		b.label = label
		b.client = c
		b.connect("clicked", lambda _b: self.on_window_button(_b.client))
		b.connect("button-press-event", self.on_window_button_press)
		b.connect("popup-menu", lambda _b: self.shell.window_menu(_b.client, _b) or True)
		return b

	def update_button(self, c):
		b = self.buttons.get(c.id)
		if b is None:
			return
		b.label.set_text(c.name)
		b.set_tooltip_text(c.name)
		ui.acc(b, name=c.name)
		ctx = b.get_style_context()
		for cls, on in (("active-window", c is self.wm.active or c is self.last_window),
						("attention", c.attention)):
			if on:
				ctx.add_class(cls)
			else:
				ctx.remove_class(cls)

	def on_window_button(self, c):
		"""A window's button: the window activated; the button of the window that was active
		minimizes it, as on Windows."""
		if c.id not in self.wm.clients:
			return
		if c is self.wm.active and not c.minimized and Gtk.get_current_event() is not None and \
				Gtk.get_current_event().type == Gdk.EventType.BUTTON_RELEASE:
			self.wm.minimize(c)
			return
		self.wm.activate(c)

	def on_window_button_press(self, button, event):
		if event.button == 3:
			self.shell.window_menu(button.client, button)
			return True
		if event.button == 2:
			self.wm.close(button.client)
			return True
		return False

	# --- Notification area --------------------------------------------------------------------

	def add_tray(self, widget):
		"""Volume and the clock at the end; other programs' icons before them, as on Windows."""
		self.tray.box.add(widget)
		if getattr(self.shell, "tray_icons", None) is not None:
			self.tray.box.reorder_child(widget, len(self.tray.box.get_children()) - 3)
		widget.show_all()

	# --- Keys ---------------------------------------------------------------------------------

	def focus_section(self, section, index=0, remember=True):
		buttons = section.buttons()
		if not buttons:
			return False
		if remember:
			self.remember_window()
		buttons[max(0, min(index, len(buttons) - 1))].grab_focus()
		self.shell.activate_shell_window(self.win)
		return True

	def remember_window(self):
		a = self.wm.active
		if a is not None and a.role is None:
			self.last_window = a

	def focus_running(self, back=False):
		"""Windows+T: the next running application's button (Shift: the previous); the first press the
		first button."""
		buttons = self.running.buttons()
		if not buttons:
			self.focus_section(self.start)
			return
		focused = self.win.get_focus() if self.win_has_focus() else None
		if focused in buttons:
			i = buttons.index(focused) + (-1 if back else 1)
		else:
			i = len(buttons) - 1 if back else 0
		self.focus_section(self.running, i % len(buttons))

	def focus_tray(self):
		self.focus_section(self.tray)

	def win_has_focus(self):
		return self.wm.active is not None and self.wm.active.role == "taskbar"

	def on_key(self, win, event):
		name = Gdk.keyval_name(event.keyval)
		focus = win.get_focus()
		section = next((s for s in self.sections if focus in s.box.get_children()), None)
		if name == "Escape":
			self.leave()
			return True
		if name in ("Tab", "ISO_Left_Tab"):
			back = name == "ISO_Left_Tab" or bool(event.state & Gdk.ModifierType.SHIFT_MASK)
			order = [s for s in self.sections if s.buttons()] + [None]
			i = order.index(section) if section in order else -1
			nxt = order[(i + (-1 if back else 1)) % len(order)]
			if nxt is None:
				# After the taskbar's toolbars, the desktop, then the Start button again.
				self.wm.focus_desktop()
			else:
				nxt.buttons()[0].grab_focus()
			return True
		if section is not None and name in ("Left", "Right", "Up", "Down", "Home", "End"):
			buttons = section.buttons()
			if focus not in buttons:
				return False
			i = buttons.index(focus)
			if name in ("Left", "Up"):
				i = (i - 1) % len(buttons)
			elif name in ("Right", "Down"):
				i = (i + 1) % len(buttons)
			elif name == "Home":
				i = 0
			else:
				i = len(buttons) - 1
			buttons[i].grab_focus()
			return True
		return False

	def leave(self):
		"""Escape: back to the window that had the focus before the taskbar."""
		c = self.last_window
		if c is not None and c.id in self.wm.clients and not c.minimized:
			self.wm.activate(c)
		else:
			self.wm.focus_fallback()

	# --- Windows+number -----------------------------------------------------------------------

	def groups(self):
		"""Windows 7's taskbar items for Windows+1 to 9 and 0: the Quick Launch programs, then the
		programs of the other windows, each with its windows."""
		groups = []
		used = set()
		clients = self.wm.taskbar_clients()
		by_app = {}
		loose = []
		for c in clients:
			app = apps.app_for_class(c.wm_class)
			if app is not None:
				by_app.setdefault(app.get_id(), []).append(c)
			else:
				loose.append([c])
		for app in self.quick_apps:
			groups.append((app, by_app.get(app.get_id(), [])))
			used.add(app.get_id())
		for c in clients:
			app = apps.app_for_class(c.wm_class)
			if app is not None and app.get_id() not in used:
				used.add(app.get_id())
				groups.append((app, by_app[app.get_id()]))
		for g in loose:
			groups.append((None, g))
		return groups

	def number(self, n, shift=False, ctrl=False):
		groups = self.groups()
		if n < 1 or n > len(groups):
			return
		app, wins = groups[n - 1]
		if shift or not wins:
			if app is not None:
				self.shell.launch(app)
			return
		active = self.wm.active.owner() if self.wm.active else None
		ordered = [c for c in self.wm.mru if c in wins] + [c for c in wins if c not in self.wm.mru]
		if active in wins:
			if len(wins) == 1 and not ctrl:
				self.wm.minimize(active)
				return
			# Again: the group's next window.
			i = ordered.index(active)
			self.wm.activate(ordered[(i + 1) % len(ordered)])
			return
		self.wm.activate(ordered[0])
