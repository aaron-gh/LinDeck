"""The Start menu, as Windows 7's: the search box has the focus, the programs list above it (the
programs started last, then All Programs, a tree of folders), and on the right the user's folders,
Computer, Control Panel, Run and Shut down.

Keys: typing searches the programs; Down and Up go into the list; Right and Left between the
columns; Enter opens; Escape closes the menu (in All Programs, goes back first)."""

import os

from gi.repository import Gdk, Gio, GLib, Gtk, Pango

from . import apps, ui
from .ui import Atk


def _row(text, gicon, payload, fallback="application-x-executable"):
	row = Gtk.ListBoxRow()
	box = Gtk.Box(spacing=8)
	box.set_border_width(3)
	box.add(ui.icon_image(gicon, Gtk.IconSize.LARGE_TOOLBAR, fallback))
	box.add(Gtk.Label(label=text, xalign=0, ellipsize=Pango.EllipsizeMode.END))
	row.add(box)
	row.payload = payload
	ui.acc(row, name=text)
	return row


class StartMenu:
	def __init__(self, shell):
		self.shell = shell
		self.wm = shell.wm
		self.win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL, title="Start menu")
		self.win.set_decorated(False)
		self.win.set_skip_taskbar_hint(True)
		self.win.set_type_hint(Gdk.WindowTypeHint.POPUP_MENU)
		self.win.get_style_context().add_class("lindeck-startmenu")
		ui.acc(self.win, name="Start menu", role=Atk.Role.WINDOW)
		self.win.connect("key-press-event", self.on_key)
		self.win.connect("delete-event", lambda *_: self.hide() or True)
		self.recent = apps.Recent()

		outer = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL)
		self.win.add(outer)

		left = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
		left.set_border_width(6)
		outer.pack_start(left, True, True, 0)
		self.stack = Gtk.Stack()
		self.stack.set_transition_type(Gtk.StackTransitionType.NONE)
		left.pack_start(self.stack, True, True, 0)

		# The programs list: recent programs and All Programs, or the search results.
		self.list = Gtk.ListBox()
		self.list.set_selection_mode(Gtk.SelectionMode.BROWSE)
		self.list.set_activate_on_single_click(True)
		self.list.connect("row-activated", self.on_row_activated)
		self.list.connect("key-press-event", self.on_list_key)
		ui.acc(self.list, name="Programs")
		sw = Gtk.ScrolledWindow(hscrollbar_policy=Gtk.PolicyType.NEVER)
		sw.add(self.list)
		self.stack.add_named(sw, "list")

		# All Programs: a tree of folders.
		self.store = Gtk.TreeStore(str, Gio.Icon, object)  # name, GIcon, app (None for a folder or Back)
		self.tree = Gtk.TreeView(model=self.store, headers_visible=False, enable_search=False)
		col = Gtk.TreeViewColumn("All Programs")
		icon_cell = Gtk.CellRendererPixbuf()
		col.pack_start(icon_cell, False)
		col.add_attribute(icon_cell, "gicon", 1)
		text_cell = Gtk.CellRendererText()
		col.pack_start(text_cell, True)
		col.add_attribute(text_cell, "text", 0)
		self.tree.append_column(col)
		self.tree.connect("row-activated", self.on_tree_activated)
		self.tree.connect("key-press-event", self.on_tree_key)
		ui.acc(self.tree, name="All Programs")
		sw2 = Gtk.ScrolledWindow(hscrollbar_policy=Gtk.PolicyType.NEVER)
		sw2.add(self.tree)
		self.stack.add_named(sw2, "tree")

		self.search = Gtk.SearchEntry(placeholder_text="Search programs and files")
		ui.acc(self.search, name="Search programs and files")
		self.search.connect("search-changed", self.on_search_changed)
		self.search.connect("activate", self.on_search_activate)
		self.search.connect("key-press-event", self.on_search_key)
		left.pack_end(self.search, False, False, 0)

		# The right column.
		right = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
		right.set_border_width(6)
		right.get_style_context().add_class("right-column")
		outer.pack_start(right, False, False, 0)
		self.places = Gtk.ListBox()
		self.places.set_selection_mode(Gtk.SelectionMode.BROWSE)
		self.places.set_activate_on_single_click(True)
		self.places.connect("row-activated", lambda _l, row: self.open_place(row.payload))
		self.places.connect("key-press-event", self.on_places_key)
		ui.acc(self.places, name="Places")
		right.pack_start(self.places, True, True, 0)
		for text, icon, action in self.place_entries():
			self.places.add(_row(text, Gio.ThemedIcon.new(icon), action, icon))

		shut = Gtk.Box(spacing=0)
		self.shutdown_button = Gtk.Button(label="Shut down")
		self.shutdown_button.connect("clicked", lambda *_: self.shell.shut_down("shutdown"))
		self.shutdown_button.connect("key-press-event", self.on_shutdown_key)
		options = Gtk.Button.new_from_icon_name("pan-end-symbolic", Gtk.IconSize.BUTTON)
		ui.acc(options, name="Shut down options")
		options.connect("clicked", self.shutdown_options)
		self.options_button = options
		shut.add(self.shutdown_button)
		shut.add(options)
		right.pack_end(shut, False, False, 0)
		self.win.set_default_size(shell.scale(520), shell.scale(600))
		self.xid = ui.xid(self.win)
		self.wm.register_shell_window(self.xid, "popup")
		self.shell.popup_geometry[self.xid] = self.geometry

	def geometry(self, work, screen):
		ax, ay, aw, ah = work
		w = min(self.shell.scale(520), aw)
		h = min(self.shell.scale(600), ah)
		return ax, ay + ah - h, w, h

	def place_entries(self):
		home = GLib.get_home_dir()
		out = []
		for label, special, icon in (
			("Documents", GLib.UserDirectory.DIRECTORY_DOCUMENTS, "folder-documents"),
			("Pictures", GLib.UserDirectory.DIRECTORY_PICTURES, "folder-pictures"),
			("Music", GLib.UserDirectory.DIRECTORY_MUSIC, "folder-music"),
			("Videos", GLib.UserDirectory.DIRECTORY_VIDEOS, "folder-videos"),
			("Downloads", GLib.UserDirectory.DIRECTORY_DOWNLOAD, "folder-download"),
		):
			path = GLib.get_user_special_dir(special)
			if path and path != home and os.path.isdir(path):
				out.append((label, icon, ("open", path)))
		out.insert(0, (os.environ.get("USER", "Home"), "user-home", ("open", home)))
		out.append(("Computer", "computer", ("open", "computer:///")))
		if os.environ.get("LINDECK_STORAGE"):
			out.append(("Device storage", "drive-harddisk", ("open", os.environ["LINDECK_STORAGE"])))
		out.append(("Control Panel", "preferences-system", ("control-panel",)))
		out.append(("Run...", "system-run", ("run",)))
		return out

	# --- Showing and hiding -------------------------------------------------------------------

	def visible(self):
		return self.win.get_visible()

	def show(self):
		self.search.set_text("")
		self.show_main()
		self.search.grab_focus()
		self.win.show_all()
		self.shell.activate_shell_window(self.win)

	def hide(self):
		if self.win.get_visible():
			self.win.hide()

	def toggle(self):
		if self.visible():
			self.hide()
		else:
			self.show()

	def show_main(self):
		for row in self.list.get_children():
			row.destroy()
		for app in self.recent.apps():
			self.list.add(_row(app.get_display_name(), app.get_icon(), ("app", app)))
		self.list.add(_row("All Programs", Gio.ThemedIcon.new("view-list"), ("all",), "view-list"))
		self.list.show_all()
		self.stack.set_visible_child_name("list")

	def show_all_programs(self):
		self.store.clear()
		for folder, items in apps.folders():
			it = self.store.append(None, [folder, Gio.ThemedIcon.new("folder"), None])
			for app in items:
				self.store.append(it, [app.get_display_name(), app.get_icon(), app])
		self.store.append(None, ["Back", Gio.ThemedIcon.new("go-previous"), "back"])
		self.stack.set_visible_child_name("tree")
		self.tree.set_cursor(Gtk.TreePath.new_first(), None, False)
		self.tree.grab_focus()

	# --- Search -------------------------------------------------------------------------------

	def on_search_changed(self, entry):
		text = entry.get_text()
		if not text.strip():
			if self.stack.get_visible_child_name() == "list":
				self.show_main()
			return
		for row in self.list.get_children():
			row.destroy()
		found = apps.search(text)[:20]
		for app in found:
			self.list.add(_row(app.get_display_name(), app.get_icon(), ("app", app)))
		# Files and folders in the home folder whose names match.
		for path in self.find_files(text, 8):
			f = Gio.File.new_for_path(path)
			try:
				icon = f.query_info("standard::icon", 0, None).get_icon()
			except GLib.Error:
				icon = None
			self.list.add(_row(os.path.basename(path), icon, ("open", path), "text-x-generic"))
		if not self.list.get_children():
			label = Gtk.Label(label="No items match your search.", xalign=0)
			row = Gtk.ListBoxRow(selectable=False, activatable=False)
			row.add(label)
			row.payload = None
			self.list.add(row)
		self.list.show_all()
		self.stack.set_visible_child_name("list")
		first = self.list.get_row_at_index(0)
		if first is not None and first.payload:
			self.list.select_row(first)

	@staticmethod
	def find_files(text, limit):
		low = text.casefold()
		home = GLib.get_home_dir()
		out = []
		for root, dirs, files in os.walk(home):
			dirs[:] = [d for d in dirs if not d.startswith(".")]
			depth = root[len(home):].count(os.sep)
			if depth >= 3:
				dirs[:] = []
			for name in dirs + files:
				if not name.startswith(".") and low in name.casefold():
					out.append(os.path.join(root, name))
					if len(out) >= limit:
						return out
		return out

	def on_search_activate(self, entry):
		row = self.list.get_selected_row() or self.list.get_row_at_index(0)
		if row is not None and row.payload and entry.get_text().strip():
			self.activate(row.payload)

	def on_search_key(self, entry, event):
		name = Gdk.keyval_name(event.keyval)
		if name == "Down":
			if self.stack.get_visible_child_name() == "tree":
				self.tree.grab_focus()
				return True
			row = self.first_row(self.list)
			if row is not None:
				row.grab_focus()
				self.list.select_row(row)
			return True
		if name == "Up":
			rows = [r for r in self.list.get_children() if r.get_selectable()]
			if rows and self.stack.get_visible_child_name() == "list":
				rows[-1].grab_focus()
				self.list.select_row(rows[-1])
			return True
		return False

	@staticmethod
	def first_row(listbox):
		for r in listbox.get_children():
			if r.get_selectable():
				return r
		return None

	# --- Lists --------------------------------------------------------------------------------

	def on_row_activated(self, _list, row):
		if row.payload:
			self.activate(row.payload)

	def activate(self, payload):
		kind = payload[0]
		if kind == "app":
			self.shell.launch(payload[1])
			self.shell.after_launch(self.hide)
		elif kind == "all":
			self.show_all_programs()
		elif kind == "open":
			self.shell.open_location(payload[1])
			self.shell.after_launch(self.hide)

	def redirect_typing(self, event):
		"""Typing in the lists goes to the search box, as in Windows 7."""
		if ui.is_printable(event):
			self.search.grab_focus()
			self.search.set_position(-1)
			self.search.insert_text(chr(Gdk.keyval_to_unicode(event.keyval)), -1)
			self.search.set_position(-1)
			return True
		return False

	def on_list_key(self, listbox, event):
		name = Gdk.keyval_name(event.keyval)
		if name == "Right":
			row = self.first_row(self.places)
			if row:
				row.grab_focus()
				self.places.select_row(row)
			return True
		if name in ("Down", "Up"):
			rows = [r for r in listbox.get_children() if r.get_selectable()]
			focus = self.win.get_focus()
			if focus in rows:
				i = rows.index(focus)
				if name == "Down" and i == len(rows) - 1 or name == "Up" and i == 0:
					self.search.grab_focus()
					return True
		if name == "BackSpace":
			self.search.grab_focus()
			text = self.search.get_text()
			self.search.set_text(text[:-1])
			self.search.set_position(-1)
			return True
		return self.redirect_typing(event)

	def on_places_key(self, listbox, event):
		name = Gdk.keyval_name(event.keyval)
		if name == "Left":
			if self.stack.get_visible_child_name() == "tree":
				self.tree.grab_focus()
			else:
				row = self.list.get_selected_row() or self.first_row(self.list)
				if row:
					row.grab_focus()
			return True
		if name == "Down":
			rows = listbox.get_children()
			if self.win.get_focus() is rows[-1]:
				self.shutdown_button.grab_focus()
				return True
		return self.redirect_typing(event)

	def on_shutdown_key(self, button, event):
		name = Gdk.keyval_name(event.keyval)
		if name == "Up":
			self.places.get_children()[-1].grab_focus()
			return True
		if name == "Right":
			self.options_button.grab_focus()
			return True
		return self.redirect_typing(event)

	def open_place(self, payload):
		if payload[0] == "open":
			self.shell.open_location(payload[1])
		elif payload[0] == "control-panel":
			self.shell.control_panel()
		elif payload[0] == "run":
			self.hide()
			self.shell.run_dialog()
			return
		self.shell.after_launch(self.hide)

	def shutdown_options(self, button):
		menu = Gtk.Menu()
		ui.menu_item(menu, "_Restart", self.shell.shut_down, "restart")
		ui.menu_item(menu, "_Shut down", self.shell.shut_down, "shutdown")
		ui.popup_menu(menu, button)

	# --- All Programs -------------------------------------------------------------------------

	def on_tree_activated(self, tree, path, _col):
		it = self.store.get_iter(path)
		app = self.store[it][2]
		if app == "back":
			self.show_main()
			self.search.grab_focus()
		elif app is None:
			if tree.row_expanded(path):
				tree.collapse_row(path)
			else:
				tree.expand_row(path, False)
		else:
			self.shell.launch(app)
			self.shell.after_launch(self.hide)

	def on_tree_key(self, tree, event):
		name = Gdk.keyval_name(event.keyval)
		path, _ = tree.get_cursor()
		if path is None:
			return self.redirect_typing(event)
		it = self.store.get_iter(path)
		is_folder = self.store[it][2] is None and self.store.iter_has_child(it)
		if name == "Right":
			if is_folder and not tree.row_expanded(path):
				tree.expand_row(path, False)
			elif is_folder:
				child = path.copy()
				child.down()
				tree.set_cursor(child, None, False)
			else:
				row = self.first_row(self.places)
				if row:
					row.grab_focus()
			return True
		if name == "Left":
			if is_folder and tree.row_expanded(path):
				tree.collapse_row(path)
			elif path.get_depth() > 1:
				parent = path.copy()
				parent.up()
				tree.set_cursor(parent, None, False)
			return True
		return self.redirect_typing(event)

	# --- Window keys --------------------------------------------------------------------------

	def on_key(self, win, event):
		name = Gdk.keyval_name(event.keyval)
		if name == "Escape":
			if self.stack.get_visible_child_name() == "tree":
				self.show_main()
				self.search.grab_focus()
				return True
			if self.search.get_text():
				self.search.set_text("")
				self.search.grab_focus()
				return True
			# As on Windows, the focus stays on the Start button.
			self.shell.taskbar.focus_section(self.shell.taskbar.start, remember=False)
			self.hide()
			return True
		return False
