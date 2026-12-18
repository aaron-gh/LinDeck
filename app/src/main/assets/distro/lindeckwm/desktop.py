"""The desktop: a list of Computer, Documents, the Recycle Bin and the files of the Desktop folder,
below every window. Windows+D, Windows+M and closing the last window take the focus to it.

Keys as on Windows' desktop: Enter opens, F2 renames, Delete sends to the Recycle Bin (Shift+Delete
deletes), Ctrl+C, Ctrl+X and Ctrl+V copy, cut and paste, Ctrl+A selects all, F5 refreshes, the
Applications key or Shift+F10 opens the context menu, typing a name moves to it."""

import logging
import os
import time

from gi.repository import Gdk, Gio, GLib, Gtk, Pango

from . import apps, fileops, ui, xclip
from .explorer import Options, shown_name, with_extension

log = logging.getLogger("lindeck-wm")

SPECIAL = [
	("Computer", "computer", "computer:///"),
	("Documents", "folder-documents", None),
	("Recycle Bin", "user-trash", "trash:///"),
]


class Item:
	def __init__(self, name, gicon, uri, special=False, app=None, is_dir=False):
		self.name = name
		self.gicon = gicon
		self.uri = uri
		self.special = special
		self.app = app
		self.is_dir = is_dir

	@property
	def file(self):
		return Gio.File.new_for_uri(self.uri)


class Desktop:
	def __init__(self, shell):
		self.shell = shell
		self.wm = shell.wm
		self.win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL, title="Desktop")
		self.win.set_type_hint(Gdk.WindowTypeHint.DESKTOP)
		self.win.set_decorated(False)
		self.win.set_skip_taskbar_hint(True)
		self.win.get_style_context().add_class("lindeck-desktop")
		self.win.connect("delete-event", lambda *_: True)
		ui.acc(self.win, name="Desktop")
		self.list = Gtk.ListBox()
		self.list.set_selection_mode(Gtk.SelectionMode.MULTIPLE)
		self.list.set_activate_on_single_click(False)
		self.list.connect("row-activated", lambda _l, row: self.open([row]))
		self.list.connect("key-press-event", self.on_key)
		self.list.connect("button-press-event", self.on_button)
		self.list.connect("popup-menu", lambda *_: self.context_menu() or True)
		ui.acc(self.list, name="Desktop")
		# Files dropped on the desktop, on a folder or on the Recycle Bin.
		self.list.drag_dest_set(Gtk.DestDefaults.ALL, [], Gdk.DragAction.COPY | Gdk.DragAction.MOVE)
		self.list.drag_dest_add_uri_targets()
		self.list.connect("drag-data-received", self.on_drop)
		# Dragged from: the item under the press, with the other selected items (a list row has no
		# window of its own to start a drag from).
		self.list.drag_source_set(Gdk.ModifierType.BUTTON1_MASK, [], Gdk.DragAction.COPY | Gdk.DragAction.MOVE)
		self.list.drag_source_add_uri_targets()
		self.list.connect("drag-data-get", self.on_drag_get)
		self.press_y = 0
		self.list.connect("button-press-event", self.on_press_y)
		sw = Gtk.ScrolledWindow(hscrollbar_policy=Gtk.PolicyType.NEVER)
		sw.add(self.list)
		box = Gtk.Box()
		box.set_border_width(12)
		box.pack_start(sw, False, False, 0)
		sw.set_size_request(shell.scale(360), -1)
		self.win.add(box)
		self.dir = Gio.File.new_for_path(self.desktop_path())
		self.monitor = None
		self.typed = ""
		self.typed_at = 0
		self.refresh_id = 0
		self.renaming = None
		self.xid = ui.xid(self.win)
		self.wm.register_shell_window(self.xid, "desktop")
		self.shell.popup_geometry[self.xid] = lambda work, screen: (0, 0, screen[0], max(1, screen[1] - self.shell.taskbar.height))
		self.watch()
		self.refresh()

	@staticmethod
	def desktop_path():
		path = GLib.get_user_special_dir(GLib.UserDirectory.DIRECTORY_DESKTOP) or os.path.join(GLib.get_home_dir(), "Desktop")
		os.makedirs(path, exist_ok=True)
		return path

	def watch(self):
		try:
			self.monitor = self.dir.monitor_directory(Gio.FileMonitorFlags.WATCH_MOVES, None)
			self.monitor.connect("changed", lambda *_: self.queue_refresh())
		except GLib.Error:
			self.monitor = None

	def queue_refresh(self):
		if self.refresh_id:
			GLib.source_remove(self.refresh_id)
		self.refresh_id = GLib.timeout_add(250, self._refresh_timeout)

	def _refresh_timeout(self):
		self.refresh_id = 0
		self.refresh()
		return False

	# --- Items --------------------------------------------------------------------------------

	def items(self):
		out = []
		for name, icon, uri in SPECIAL:
			if uri is None:
				path = GLib.get_user_special_dir(GLib.UserDirectory.DIRECTORY_DOCUMENTS) or GLib.get_home_dir()
				uri = Gio.File.new_for_path(path).get_uri()
			if name == "Recycle Bin" and self.trash_full():
				icon = "user-trash-full"
			out.append(Item(name, Gio.ThemedIcon.new(icon), uri, special=True, is_dir=True))
		files = []
		try:
			for info in self.dir.enumerate_children(fileops.ATTRS, Gio.FileQueryInfoFlags.NONE, None):
				if info.get_is_hidden() or info.get_is_backup():
					continue
				child = self.dir.get_child(info.get_name())
				name = info.get_display_name()
				app = None
				if name.endswith(".desktop"):
					try:
						app = Gio.DesktopAppInfo.new_from_filename(child.get_path())
					except TypeError:
						app = None
					if app is not None:
						name = app.get_display_name()
				is_dir = info.get_file_type() == Gio.FileType.DIRECTORY
				if app is None:
					name = shown_name(name, info, Options().hide_extensions)
				icon = app.get_icon() if app and app.get_icon() else info.get_icon()
				files.append(Item(name, icon, child.get_uri(), app=app, is_dir=is_dir))
		except GLib.Error:
			pass
		files.sort(key=lambda i: (not i.is_dir, i.name.casefold()))
		return out + files

	@staticmethod
	def trash_full():
		try:
			info = Gio.File.new_for_uri("trash:///").query_info("trash::item-count", 0, None)
			return info.get_attribute_uint32("trash::item-count") > 0
		except GLib.Error:
			return False

	def refresh(self, select_uri=None):
		focused = self.win.get_focus()
		keep = select_uri or (focused.item.uri if isinstance(focused, Gtk.ListBoxRow) and hasattr(focused, "item") else None)
		selected = {r.item.uri for r in self.list.get_selected_rows()}
		for row in self.list.get_children():
			row.destroy()
		target = None
		for item in self.items():
			row = Gtk.ListBoxRow()
			box = Gtk.Box(spacing=8)
			box.set_border_width(4)
			box.add(ui.icon_image(item.gicon, Gtk.IconSize.DND, "text-x-generic"))
			label = Gtk.Label(label=item.name, xalign=0, ellipsize=Pango.EllipsizeMode.END)
			box.add(label)
			row.add(box)
			row.item = item
			row.box = box
			row.label = label
			ui.acc(row, name=item.name)
			self.list.add(row)
			if item.uri in selected:
				self.list.select_row(row)
			if item.uri == keep:
				target = row
		self.list.show_all()
		if target is None:
			target = self.list.get_row_at_index(0)
		if target is not None:
			if not self.list.get_selected_rows() or select_uri:
				self.list.unselect_all()
				self.list.select_row(target)
			if focused is not None or select_uri:
				target.grab_focus()

	def focus(self):
		"""Windows+D and the like: the focus on the desktop's selected item."""
		rows = self.list.get_selected_rows()
		row = rows[0] if rows else self.list.get_row_at_index(0)
		if row is not None:
			if not rows:
				self.list.select_row(row)
			row.grab_focus()

	def selected(self):
		rows = self.list.get_selected_rows()
		focus = self.win.get_focus()
		if not rows and isinstance(focus, Gtk.ListBoxRow):
			rows = [focus]
		return rows

	# --- Actions ------------------------------------------------------------------------------

	def open(self, rows):
		for row in rows:
			item = row.item
			if item.app is not None:
				self.shell.launch(item.app)
			else:
				self.shell.open_location(item.uri)

	def files_of(self, rows):
		return [r.item.file for r in rows if not r.item.special]

	def copy(self, cut):
		uris = [r.item.uri for r in self.selected() if not r.item.special]
		if uris:
			xclip.get().set_files(cut, uris)

	def paste(self):
		def got(cut, uris):
			if not uris:
				return

			def done(created):
				if cut:
					xclip.get().clear()
				self.refresh(created[-1].get_uri() if created else None)

			fileops.copy_files(self.win, uris, self.dir, move=cut, done=done)

		xclip.request_files(got)

	def delete(self, permanent=False):
		rows = self.selected()
		files = self.files_of(rows)
		if not files:
			return
		if fileops.delete_files(self.win, files, permanent):
			self.refresh()

	def new_folder(self):
		f = fileops.new_folder(self.win, self.dir)
		if f is not None:
			self.refresh(f.get_uri())
			GLib.idle_add(self.start_rename)

	def start_rename(self):
		rows = self.selected()
		if len(rows) != 1 or rows[0].item.special:
			return False
		row = rows[0]
		entry = Gtk.Entry(text=row.item.name)
		ui.acc(entry, name="Rename")
		row.label.hide()
		row.box.add(entry)
		entry.show()
		entry.grab_focus()
		name = entry.get_text()
		stem = os.path.splitext(name)[0] if not row.item.is_dir and "." in name[1:] else name
		entry.select_region(0, len(stem))
		self.renaming = (row, entry)
		entry.connect("activate", lambda e: self.finish_rename(True))
		entry.connect("key-press-event", self.on_rename_key)
		entry.connect("focus-out-event", lambda *_: GLib.idle_add(self.finish_rename, True) and False)
		return False

	def on_rename_key(self, entry, event):
		if Gdk.keyval_name(event.keyval) == "Escape":
			self.finish_rename(False)
			return True
		return False

	def finish_rename(self, keep):
		if self.renaming is None:
			return False
		row, entry = self.renaming
		self.renaming = None
		text = entry.get_text()
		entry.destroy()
		row.label.show()
		row.grab_focus()
		if keep:
			text = with_extension(text, row.item.file, row.item.name, row.item.is_dir)
			new = fileops.rename(self.win, row.item.file, text)
			if new is not None:
				self.refresh(new.get_uri())
		return False

	def properties(self):
		files = self.files_of(self.selected())
		if files:
			fileops.properties(self.win, files)
			self.refresh()

	# --- Drag and drop -------------------------------------------------------------------------

	def on_press_y(self, _list, event):
		self.press_y = int(event.y)
		return False

	def on_drag_get(self, listbox, ctx, data, info, time_):
		row = listbox.get_row_at_y(self.press_y)
		if row is None:
			return
		rows = listbox.get_selected_rows()
		if row not in rows:
			rows = [row]
		data.set_uris([r.item.uri for r in rows if not r.item.special])
		log.debug("desktop drag: %s", [r.item.uri for r in rows])

	def on_drop(self, listbox, ctx, x, y, data, info, time_):
		uris = data.get_uris() or []
		row = listbox.get_row_at_y(y)
		log.debug("desktop drop at %s on %s: %s", y, row.item.uri if row else None, uris)
		dest = self.dir
		if row is not None and row.item.is_dir and row.item.uri != "computer:///":
			dest = row.item.file
		if uris:
			fileops.drop(self.win, uris, dest, done=lambda _c: self.refresh())

	def undo(self):
		if fileops.UNDO.undo(self.win):
			self.refresh()

	# --- Input --------------------------------------------------------------------------------

	def on_key(self, listbox, event):
		if self.renaming is not None:
			return False
		name = Gdk.keyval_name(event.keyval)
		ctrl = bool(event.state & Gdk.ModifierType.CONTROL_MASK)
		shift = bool(event.state & Gdk.ModifierType.SHIFT_MASK)
		alt = bool(event.state & Gdk.ModifierType.MOD1_MASK)
		if name in ("Tab", "ISO_Left_Tab") and not ctrl:
			tb = self.shell.taskbar
			back = shift or name == "ISO_Left_Tab"
			sections = [s for s in tb.sections if s.buttons()]
			if sections:
				tb.focus_section(sections[-1] if back else sections[0])
			return True
		if name in ("Return", "KP_Enter"):
			if alt:
				self.properties()
			else:
				self.open(self.selected())
			return True
		if name == "F2":
			self.start_rename()
			return True
		if name == "F5":
			self.refresh()
			return True
		if name in ("Delete", "KP_Delete"):
			self.delete(permanent=shift)
			return True
		if ctrl and name in ("c", "C"):
			self.copy(False)
			return True
		if ctrl and name in ("x", "X"):
			self.copy(True)
			return True
		if ctrl and name in ("v", "V"):
			self.paste()
			return True
		if ctrl and shift and name in ("n", "N"):
			self.new_folder()
			return True
		if ctrl and name in ("z", "Z"):
			self.undo()
			return True
		if name == "Menu" or (shift and name == "F10"):
			self.context_menu()
			return True
		if ui.is_printable(event):
			self.type_ahead(chr(Gdk.keyval_to_unicode(event.keyval)))
			return True
		return False

	def type_ahead(self, ch):
		"""Typing a name moves to the first item that starts with it; the same letter again, the next."""
		now = time.monotonic()
		self.typed = self.typed + ch if now - self.typed_at < 1.0 else ch
		self.typed_at = now
		rows = self.list.get_children()
		if not rows:
			return
		focus = self.win.get_focus()
		start = rows.index(focus) if focus in rows else -1
		text = self.typed.casefold()
		same = len(set(text)) == 1
		if same:
			text = text[0]
		order = rows[start + 1:] + rows[:start + 1] if same or start < 0 else rows[start:] + rows[:start]
		for row in order:
			if row.item.name.casefold().startswith(text):
				self.list.unselect_all()
				self.list.select_row(row)
				row.grab_focus()
				return

	def on_button(self, listbox, event):
		if event.button == 3:
			row = listbox.get_row_at_y(int(event.y))
			if row is not None and row not in listbox.get_selected_rows():
				listbox.unselect_all()
				listbox.select_row(row)
				row.grab_focus()
			self.context_menu(row is None)
			return True
		return False

	def context_menu(self, background=False):
		rows = [] if background else self.selected()
		menu = Gtk.Menu()
		if rows:
			ui.menu_item(menu, "_Open", self.open, rows)
			specials = [r for r in rows if r.item.special]
			if len(rows) == 1 and rows[0].item.uri == "trash:///":
				ui.menu_item(menu, "Empty Recycle _Bin", self.empty_trash)
			menu.append(Gtk.SeparatorMenuItem())
			ui.menu_item(menu, "Cu_t", self.copy, True, sensitive=not specials)
			ui.menu_item(menu, "_Copy", self.copy, False, sensitive=not specials)
			menu.append(Gtk.SeparatorMenuItem())
			ui.menu_item(menu, "_Delete", self.delete, sensitive=not specials)
			ui.menu_item(menu, "Rena_me", self.start_rename, sensitive=len(rows) == 1 and not specials)
			menu.append(Gtk.SeparatorMenuItem())
			ui.menu_item(menu, "P_roperties", self.properties, sensitive=not specials)
		else:
			ui.menu_item(menu, "R_efresh", self.refresh)
			ui.menu_item(menu, "_Paste", self.paste)
			ui.menu_item(menu, fileops.UNDO.label(), self.undo, sensitive=bool(fileops.UNDO.stack))
			new = Gtk.MenuItem.new_with_mnemonic("Ne_w")
			sub = Gtk.Menu()
			ui.menu_item(sub, "_Folder", self.new_folder)
			ui.menu_item(sub, "_Text Document", self.new_document)
			new.set_submenu(sub)
			menu.append(new)
		anchor = self.win.get_focus() if rows else self.list
		ui.popup_menu(menu, anchor)

	def new_document(self):
		f = fileops.new_text_document(self.win, self.dir)
		if f is not None:
			self.refresh(f.get_uri())
			GLib.idle_add(self.start_rename)

	def empty_trash(self):
		fileops.empty_trash(self.win)
		self.refresh()
