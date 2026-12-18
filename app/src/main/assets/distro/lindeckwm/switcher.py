"""Alt+Tab's task switcher: the windows, most recently used first, and the desktop last. It takes
the focus, so that the screen reader reads each window's title as Tab moves to it. Releasing the key
held (Alt, or the Windows key for Windows+Tab) activates the chosen window; Escape cancels.
Ctrl+Alt+Tab keeps it open after Alt is released, until Enter."""

import logging

from gi.repository import Gdk, GLib, Gtk, Pango

from . import apps, ui
from .ui import Atk

log = logging.getLogger("lindeck-wm")


class Switcher:
	def __init__(self, shell):
		self.shell = shell
		self.wm = shell.wm
		self.win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL, title="Task Switching")
		self.win.set_decorated(False)
		self.win.set_skip_taskbar_hint(True)
		self.win.set_type_hint(Gdk.WindowTypeHint.DIALOG)
		self.win.get_style_context().add_class("lindeck-switcher")
		ui.acc(self.win, name="Task Switching", role=Atk.Role.WINDOW)
		self.list = Gtk.ListBox()
		self.list.set_selection_mode(Gtk.SelectionMode.BROWSE)
		self.list.set_activate_on_single_click(True)
		self.list.connect("row-activated", lambda _l, row: self.commit(row))
		# A panel with no name: the screen reader says the window's titles alone, without "list".
		ui.acc(self.list, name="", role=Atk.Role.PANEL)
		box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
		box.set_border_width(8)
		box.add(self.list)
		self.win.add(box)
		self.win.connect("key-press-event", self.on_key)
		self.win.connect("key-release-event", self.on_key_release)
		self.win.connect("focus-in-event", self.on_focus_in)
		self.hold = None
		self.active = False
		self.pending_steps = 0
		self.xid = ui.xid(self.win)
		self.wm.register_shell_window(self.xid, "popup")
		self.shell.popup_geometry[self.xid] = self.geometry

	def geometry(self, work, screen):
		ax, ay, aw, ah = work
		_min, nat = self.win.get_preferred_size()
		w = min(max(nat.width, self.shell.scale(420)), aw)
		h = min(nat.height, ah)
		return ax + (aw - w) // 2, ay + (ah - h) // 2, w, h

	def begin(self, back=False, hold="alt"):
		"""Alt+Tab (hold "alt"), Windows+Tab ("super") or Ctrl+Alt+Tab (None: stays open)."""
		if self.active:
			self.step(-1 if back else 1)
			return
		clients = self.wm.switch_list()
		if not clients:
			return
		if hold == "alt" and not self.wm.alt_held():
			# Alt was released before the key was handled: a quick Alt+Tab, straight to the window.
			target = clients[1] if len(clients) > 1 and not back else clients[-1]
			self.choose(target)
			return
		self.hold = hold
		self.active = True
		for row in self.list.get_children():
			row.destroy()
		for c in clients:
			row = Gtk.ListBoxRow()
			b = Gtk.Box(spacing=8)
			b.set_border_width(4)
			if c.role == "desktop":
				b.add(Gtk.Image.new_from_icon_name("user-desktop", Gtk.IconSize.DND))
				name = "Desktop"
			else:
				b.add(ui.icon_image(apps.icon_for_class(c.wm_class), Gtk.IconSize.DND))
				name = c.name
			b.add(Gtk.Label(label=name, xalign=0, ellipsize=Pango.EllipsizeMode.END, max_width_chars=50))
			row.add(b)
			row.client = c
			ui.acc(row, name=name)
			self.list.add(row)
		self.list.show_all()
		rows = self.list.get_children()
		start = (len(rows) - 1 if back else 1) if len(rows) > 1 else 0
		self.select(rows[start])
		self.win.show_all()
		self.shell.activate_shell_window(self.win)
		# The held key's release can reach another window before the switcher has the focus: its
		# state is checked until the switcher closes.
		if self.hold is not None:
			GLib.timeout_add(100, self.poll_released)

	def poll_released(self):
		if not self.active:
			return False
		self.check_released()
		return self.active

	def select(self, row):
		self.list.select_row(row)
		row.grab_focus()

	def step(self, delta):
		rows = self.list.get_children()
		if not rows:
			return
		cur = self.list.get_selected_row()
		i = rows.index(cur) if cur in rows else 0
		self.select(rows[(i + delta) % len(rows)])

	def on_focus_in(self, *_):
		# The key held may have been released before the switcher had the focus to see it.
		GLib.idle_add(self.check_released)

	def check_released(self):
		if not self.active:
			return False
		if self.hold == "alt" and not self.wm.alt_held() or self.hold == "super" and not self.wm.super_held():
			self.commit(self.list.get_selected_row())
		return False

	def on_key(self, win, event):
		name = Gdk.keyval_name(event.keyval)
		shift = bool(event.state & Gdk.ModifierType.SHIFT_MASK)
		if name in ("Tab", "ISO_Left_Tab"):
			self.step(-1 if shift or name == "ISO_Left_Tab" else 1)
			return True
		if name in ("Right", "Down"):
			self.step(1)
			return True
		if name in ("Left", "Up"):
			self.step(-1)
			return True
		if name == "Home":
			self.select(self.list.get_children()[0])
			return True
		if name == "End":
			self.select(self.list.get_children()[-1])
			return True
		if name in ("Return", "KP_Enter", "space"):
			self.commit(self.list.get_selected_row())
			return True
		if name == "Escape":
			self.cancel()
			return True
		if name == "F4" and event.state & Gdk.ModifierType.MOD1_MASK:
			return True
		return True

	def on_key_release(self, win, event):
		name = Gdk.keyval_name(event.keyval) or ""
		if self.hold == "alt" and name in ("Alt_L", "Alt_R", "Meta_L", "Meta_R"):
			self.commit(self.list.get_selected_row())
			return True
		if self.hold == "super" and name in ("Super_L", "Super_R"):
			self.commit(self.list.get_selected_row())
			return True
		return False

	def close(self):
		self.active = False
		self.hold = None
		self.win.hide()

	def commit(self, row):
		if not self.active:
			return
		c = row.client if row is not None else None
		self.active = False
		# The chosen window takes the focus before the switcher goes, so that the focus never
		# passes through another window.
		if c is not None:
			self.choose(c)
		else:
			self.wm.focus_fallback()
		self.close()

	def choose(self, c):
		if c.id not in self.wm.clients:
			self.wm.focus_fallback()
		elif c.role == "desktop":
			self.wm.show_desktop()
		else:
			self.wm.activate(c)

	def cancel(self):
		self.active = False
		self.wm.focus_fallback()
		self.close()
