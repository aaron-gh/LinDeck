"""lindeck-explorer: a file manager that works as Windows XP's Explorer does.

A folder window: menu bar (File, Edit, View, Favorites, Tools, Help), Back, Forward, Up, Search and
Folders buttons, the Address bar, the Folders tree (View > Explorer Bar > Folders), the folder's
contents in Details view (Name, Size, Type, Date Modified) and the status bar.

Keys: Enter opens, Backspace goes up one level, Alt+Left and Alt+Right go back and forward, Alt+D
or F4 the Address bar, F6 the next pane, F2 renames, F3 searches, F5 refreshes, Delete and
Shift+Delete delete, Ctrl+C, Ctrl+X and Ctrl+V copy, cut and paste, Ctrl+A selects all, Alt+Enter
shows Properties, the Applications key or Shift+F10 the context menu, Ctrl+N a new window, Ctrl+W
closes it. Typing a name moves to the item."""

import configparser
import os
import sys
import threading
import time

from . import ui  # noqa: F401  (GTK versions)
from gi.repository import Gdk, GdkPixbuf, Gio, GLib, GObject, Gtk, Pango  # noqa: E402

from . import apps, archive, compressed, fileops, xclip  # noqa: E402
from .compressed import ArchiveRef  # noqa: E402

COMPUTER = "computer:///"
TRASH = "trash:///"
SEARCH = "search:///"
CONTROL = "control:///"

# Columns of the list's model.
C_NAME, C_ICON, C_SIZE, C_TYPE, C_DATE, C_FILE, C_DIR, C_SIZE_N, C_DATE_N, C_EXTRA, C_THUMB, C_TILE = range(12)
#: View menu's views, as in Windows XP.
VIEWS = [("thumbnails", "T_humbnails"), ("tiles", "Tile_s"), ("icons", "Ico_ns"), ("list", "_List"),
		 ("details", "_Details")]
THUMB_SIZE = 96


class Options:
	def __init__(self):
		self.path = os.path.join(apps.config_dir(), "explorer.ini")
		cp = configparser.ConfigParser()
		cp.read(self.path)
		g = cp["explorer"] if cp.has_section("explorer") else {}
		self.show_hidden = str(g.get("show_hidden", "false")).lower() == "true"
		# As Windows XP: extensions of known file types are hidden.
		self.hide_extensions = str(g.get("hide_extensions", "true")).lower() == "true"
		self.view = g.get("view", "details") if g.get("view", "details") in dict(VIEWS) else "details"
		self.folders_pane = str(g.get("folders_pane", "false")).lower() == "true"
		self.status_bar = str(g.get("status_bar", "true")).lower() != "false"
		self.own_window = str(g.get("own_window", "false")).lower() == "true"

	def save(self):
		cp = configparser.ConfigParser()
		cp["explorer"] = {
			"show_hidden": str(self.show_hidden).lower(),
			"hide_extensions": str(self.hide_extensions).lower(),
			"folders_pane": str(self.folders_pane).lower(),
			"status_bar": str(self.status_bar).lower(),
			"own_window": str(self.own_window).lower(),
			"view": self.view,
		}
		with open(self.path, "w", encoding="utf-8") as f:
			cp.write(f)


def special_dir(which):
	path = GLib.get_user_special_dir(which)
	return path if path and os.path.isdir(path) else None


def computer_items():
	"""My Computer: the user's folders, the file system and the phone's storage."""
	home = GLib.get_home_dir()
	items = []
	for label, which, icon in (
		("Desktop", GLib.UserDirectory.DIRECTORY_DESKTOP, "user-desktop"),
		("Documents", GLib.UserDirectory.DIRECTORY_DOCUMENTS, "folder-documents"),
		("Downloads", GLib.UserDirectory.DIRECTORY_DOWNLOAD, "folder-download"),
		("Music", GLib.UserDirectory.DIRECTORY_MUSIC, "folder-music"),
		("Pictures", GLib.UserDirectory.DIRECTORY_PICTURES, "folder-pictures"),
		("Videos", GLib.UserDirectory.DIRECTORY_VIDEOS, "folder-videos"),
	):
		path = special_dir(which)
		if path and path != home:
			items.append((label, icon, path, "File Folder"))
	items.append(("Home Folder", "user-home", home, "File Folder"))
	storage = os.environ.get("LINDECK_STORAGE")
	if storage and os.path.isdir(storage):
		items.append(("Device storage", "drive-removable-media", storage, "Device storage"))
	items.append(("File System", "drive-harddisk", "/", "Local Disk"))
	items.append(("Recycle Bin", "user-trash", TRASH, "System Folder"))
	return items


def is_archive_uri(uri):
	return uri.startswith(compressed.SCHEME)


def location_name(uri):
	if uri == CONTROL:
		return "Control Panel"
	if is_archive_uri(uri):
		path, inner = compressed.parse(uri)
		return inner.rsplit("/", 1)[-1] if inner else os.path.basename(path)
	if uri == COMPUTER:
		return "My Computer"
	if uri == TRASH:
		return "Recycle Bin"
	if uri == SEARCH:
		return "Search Results"
	f = Gio.File.new_for_uri(uri)
	path = f.get_path()
	if path == GLib.get_home_dir():
		return "Home Folder"
	if path == "/":
		return "File System"
	return fileops.display_name(f)


def location_text(uri):
	"""What the Address bar shows: a path for local folders."""
	if uri in (COMPUTER, TRASH, SEARCH, CONTROL):
		return location_name(uri)
	if is_archive_uri(uri):
		path, inner = compressed.parse(uri)
		return os.path.join(path, inner) if inner else path
	f = Gio.File.new_for_uri(uri)
	return f.get_path() or uri


def parse_location(text):
	text = text.strip()
	if not text:
		return None
	low = text.casefold()
	if low in ("my computer", "computer", "computer:", COMPUTER):
		return COMPUTER
	if low in ("recycle bin", "trash", "trash:", TRASH):
		return TRASH
	if low in ("control panel", "control", CONTROL):
		return CONTROL
	if "://" in text or is_archive_uri(text):
		return text
	path = os.path.expanduser(text)
	if not os.path.isabs(path):
		return None
	# A file inside an archive: /path/file.zip/folder.
	probe = path
	while probe not in ("/", ""):
		if archive.is_archive(probe):
			return compressed.uri_for(probe, os.path.relpath(path, probe) if path != probe else "")
		probe = os.path.dirname(probe)
	return Gio.File.new_for_path(path).get_uri()


def virtual(uri):
	"""My Computer, Search Results, the Control Panel and Compressed Folders: no folder of the file system."""
	return uri in (COMPUTER, SEARCH, CONTROL) or is_archive_uri(uri)


def known_type(info):
	ct = info.get_content_type()
	return bool(ct) and not Gio.content_type_is_unknown(ct) and ct not in ("application/octet-stream", "text/plain")


def shown_name(name, info, hide_extensions):
	"""Windows XP's Hide extensions for known file types: "Report" for Report.odt."""
	if (hide_extensions and info.get_file_type() != Gio.FileType.DIRECTORY and "." in name[1:]
			and (known_type(info) or name.lower().endswith(".txt"))):
		return os.path.splitext(name)[0]
	return name


def with_extension(text, f, shown, is_dir):
	"""A new name typed where the extension is hidden keeps the file's extension, as in Windows."""
	real = f.get_basename() or ""
	if is_dir or shown == real or "." not in real[1:]:
		return text
	ext = os.path.splitext(real)[1]
	return text if text.lower().endswith(ext.lower()) else text + ext


class ExplorerWindow:
	def __init__(self, app, uri):
		self.app = app
		self.opts = app.opts
		self.win = Gtk.ApplicationWindow(application=app)
		self.win.explorer = self
		self.win.set_default_size(900, 600)
		self.win.connect("key-press-event", self.on_window_key)
		self.history = []
		self.future = []
		self.uri = None
		self.monitor = None
		self.typed = ""
		self.typed_at = 0
		self.refresh_id = 0
		self.search_cancel = None
		self.accel = Gtk.AccelGroup()
		self.win.add_accel_group(self.accel)

		vbox = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
		self.win.add(vbox)
		vbox.pack_start(self.build_menus(), False, False, 0)
		vbox.pack_start(self.build_toolbar(), False, False, 0)
		vbox.pack_start(self.build_address(), False, False, 0)

		self.paned = Gtk.Paned(orientation=Gtk.Orientation.HORIZONTAL)
		vbox.pack_start(self.paned, True, True, 0)
		self.folders_box = self.build_folders()
		self.paned.pack1(self.folders_box, False, True)
		self.paned.pack2(self.build_list(), True, True)
		self.paned.set_position(240)

		self.status = Gtk.Statusbar()
		vbox.pack_end(self.status, False, False, 0)
		self.win.show_all()
		self.folders_box.set_visible(self.opts.folders_pane)
		self.status.set_visible(self.opts.status_bar)
		self.set_view(self.opts.view)
		self.navigate(uri, record=False)

	# --- Building -----------------------------------------------------------------------------

	def build_menus(self):
		bar = Gtk.MenuBar()

		def menu(label):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			m = Gtk.Menu()
			m.set_accel_group(self.accel)
			item.set_submenu(m)
			bar.append(item)
			return m

		def add(m, label, cb, accel=None, *args):
			item = Gtk.MenuItem.new_with_mnemonic(label)
			item.connect("activate", lambda *_: cb(*args))
			if accel:
				key, mods = Gtk.accelerator_parse(accel)
				item.get_child().set_accel(key, mods)
			m.append(item)
			return item

		def check(m, label, active, cb):
			item = Gtk.CheckMenuItem.new_with_mnemonic(label)
			item.set_active(active)
			item.connect("toggled", lambda i: cb(i.get_active()))
			m.append(item)
			return item

		f = menu("_File")
		new = Gtk.MenuItem.new_with_mnemonic("Ne_w")
		sub = Gtk.Menu()
		add(sub, "_Folder", self.new_folder, "<Control><Shift>n")
		add(sub, "_Text Document", self.new_document)
		new.set_submenu(sub)
		f.append(new)
		f.append(Gtk.SeparatorMenuItem())
		self.m_open = add(f, "_Open", self.open_selected)
		self.m_extract = add(f, "Extract _All...", self.extract_all)
		send = Gtk.MenuItem.new_with_mnemonic("Se_nd To")
		sub = Gtk.Menu()
		add(sub, "_Compressed (zipped) Folder", self.send_to_zip)
		add(sub, "My _Documents", self.send_to_documents)
		send.set_submenu(sub)
		f.append(send)
		self.m_send = send
		self.m_restore = add(f, "R_estore", self.restore_selected)
		self.m_empty = add(f, "Empty Recycle _Bin", self.empty_trash)
		f.append(Gtk.SeparatorMenuItem())
		self.m_delete = add(f, "_Delete", self.delete, "Delete")
		self.m_rename = add(f, "Rena_me", self.start_rename, "F2")
		self.m_props = add(f, "P_roperties", self.properties, "<Alt>Return")
		f.append(Gtk.SeparatorMenuItem())
		add(f, "New _Window", self.app.new_window, "<Control>n", None)
		add(f, "_Close", self.win.close, "<Control>w")
		f.connect("show", lambda *_: self.update_menus())

		e = menu("_Edit")
		self.m_undo = add(e, "_Undo", self.undo, "<Control>z")
		e.connect("show", lambda *_: self.update_undo())
		e.append(Gtk.SeparatorMenuItem())
		add(e, "Cu_t", self.copy, "<Control>x", True)
		add(e, "_Copy", self.copy, "<Control>c", False)
		add(e, "_Paste", self.paste, "<Control>v")
		e.append(Gtk.SeparatorMenuItem())
		add(e, "Copy To _Folder...", self.copy_to, None, False)
		add(e, "Mo_ve To Folder...", self.copy_to, None, True)
		e.append(Gtk.SeparatorMenuItem())
		add(e, "Select _All", self.select_all, "<Control>a")
		add(e, "_Invert Selection", self.invert_selection)

		v = menu("_View")
		check(v, "Status _Bar", self.opts.status_bar, self.set_status_bar)
		bars = Gtk.MenuItem.new_with_mnemonic("_Explorer Bar")
		sub = Gtk.Menu()
		self.m_folders = check(sub, "_Folders", self.opts.folders_pane, self.set_folders_pane)
		bars.set_submenu(sub)
		v.append(bars)
		v.append(Gtk.SeparatorMenuItem())
		group = None
		self.view_items = {}
		for key, label in VIEWS:
			item = Gtk.RadioMenuItem.new_with_mnemonic_from_widget(group, label)
			group = item
			item.set_active(key == self.opts.view)
			item.connect("toggled", lambda i, k=key: i.get_active() and self.set_view(k))
			v.append(item)
			self.view_items[key] = item
		v.append(Gtk.SeparatorMenuItem())
		arrange = Gtk.MenuItem.new_with_mnemonic("Arrange Icons _by")
		sub = Gtk.Menu()
		for label, col in (("_Name", C_NAME), ("_Size", C_SIZE_N), ("_Type", C_TYPE), ("_Modified", C_DATE_N)):
			add(sub, label, self.sort_by, None, col)
		arrange.set_submenu(sub)
		v.append(arrange)
		v.append(Gtk.SeparatorMenuItem())
		go = Gtk.MenuItem.new_with_mnemonic("G_o To")
		sub = Gtk.Menu()
		add(sub, "_Back", self.back, "<Alt>Left")
		add(sub, "_Forward", self.forward, "<Alt>Right")
		add(sub, "_Up One Level", self.up, "BackSpace")
		add(sub, "_Home Folder", self.navigate, "<Alt>Home", Gio.File.new_for_path(GLib.get_home_dir()).get_uri())
		add(sub, "My _Computer", self.navigate, None, COMPUTER)
		go.set_submenu(sub)
		v.append(go)
		add(v, "_Refresh", self.refresh, "F5")

		self.fav_menu = menu("F_avorites")
		self.fav_menu.connect("show", lambda *_: self.build_favorites())
		self.build_favorites()

		t = menu("_Tools")
		add(t, "Folder _Options...", self.folder_options)
		add(t, "Open _Terminal Here", self.terminal_here)

		h = menu("_Help")
		add(h, "_About Explorer", self.about)
		return bar

	def build_favorites(self):
		for child in self.fav_menu.get_children():
			child.destroy()
		item = Gtk.MenuItem.new_with_mnemonic("_Add to Favorites...")
		item.connect("activate", lambda *_: self.add_favorite())
		self.fav_menu.append(item)
		self.fav_menu.append(Gtk.SeparatorMenuItem())
		for uri, name in self.bookmarks():
			mi = Gtk.MenuItem(label=name)
			mi.connect("activate", lambda _i, u=uri: self.navigate(u))
			self.fav_menu.append(mi)
		self.fav_menu.show_all()

	@staticmethod
	def bookmarks_path():
		return os.path.join(GLib.get_user_config_dir(), "gtk-3.0", "bookmarks")

	def bookmarks(self):
		out = []
		try:
			with open(self.bookmarks_path(), encoding="utf-8") as f:
				for line in f:
					parts = line.strip().split(" ", 1)
					if parts and parts[0]:
						uri = parts[0]
						name = parts[1] if len(parts) > 1 else location_name(uri)
						out.append((uri, name))
		except OSError:
			pass
		return out

	def add_favorite(self):
		if self.uri in (COMPUTER, TRASH, SEARCH):
			return
		path = self.bookmarks_path()
		os.makedirs(os.path.dirname(path), exist_ok=True)
		if any(u == self.uri for u, _ in self.bookmarks()):
			return
		with open(path, "a", encoding="utf-8") as f:
			f.write(f"{self.uri} {location_name(self.uri)}\n")

	def tool_button(self, label, icon, cb, tooltip=None):
		b = Gtk.Button(label=label, use_underline=True)
		b.set_image(Gtk.Image.new_from_icon_name(icon, Gtk.IconSize.LARGE_TOOLBAR))
		b.set_always_show_image(True)
		b.set_relief(Gtk.ReliefStyle.NONE)
		b.set_focus_on_click(False)
		if tooltip:
			b.set_tooltip_text(tooltip)
		b.connect("clicked", lambda *_: cb())
		return b

	def build_toolbar(self):
		box = Gtk.Box(spacing=2)
		ui.acc(box, name="Standard Buttons", role=ui.Atk.Role.TOOL_BAR)
		self.b_back = self.tool_button("Back", "go-previous", self.back, "Back (Alt+Left)")
		self.b_forward = self.tool_button("Forward", "go-next", self.forward, "Forward (Alt+Right)")
		self.b_up = self.tool_button("Up", "go-up", self.up, "Up (Backspace)")
		for b in (self.b_back, self.b_forward, self.b_up):
			box.add(b)
		box.add(Gtk.Separator(orientation=Gtk.Orientation.VERTICAL))
		box.add(self.tool_button("Search", "edit-find", self.search_dialog, "Search (F3)"))
		self.b_folders = Gtk.ToggleButton(label="Folders")
		self.b_folders.set_image(Gtk.Image.new_from_icon_name("folder", Gtk.IconSize.LARGE_TOOLBAR))
		self.b_folders.set_always_show_image(True)
		self.b_folders.set_relief(Gtk.ReliefStyle.NONE)
		self.b_folders.set_focus_on_click(False)
		self.b_folders.set_active(self.opts.folders_pane)
		self.b_folders.connect("toggled", lambda b: self.set_folders_pane(b.get_active()))
		box.add(self.b_folders)
		return box

	def build_address(self):
		box = Gtk.Box(spacing=6)
		box.set_border_width(2)
		self.address = Gtk.ComboBoxText.new_with_entry()
		self.address_entry = self.address.get_child()
		self.address_entry.connect("activate", lambda *_: self.go_address())
		self.address.connect("changed", self.on_address_changed)
		label = Gtk.Label(label="A_ddress", use_underline=True, mnemonic_widget=self.address_entry)
		box.pack_start(label, False, False, 4)
		box.pack_start(self.address, True, True, 0)
		go = Gtk.Button(label="Go")
		go.set_focus_on_click(False)
		go.connect("clicked", lambda *_: self.go_address())
		box.pack_start(go, False, False, 0)
		return box

	def build_folders(self):
		self.tree_store = Gtk.TreeStore(str, Gio.Icon, str, bool)  # name, GIcon, uri, loaded
		self.tree = Gtk.TreeView(model=self.tree_store, headers_visible=False, enable_search=False)
		col = Gtk.TreeViewColumn("Folders")
		cell = Gtk.CellRendererPixbuf()
		col.pack_start(cell, False)
		col.add_attribute(cell, "gicon", 1)
		cell = Gtk.CellRendererText()
		col.pack_start(cell, True)
		col.add_attribute(cell, "text", 0)
		self.tree.append_column(col)
		ui.acc(self.tree, name="Folders")
		self.tree.connect("test-expand-row", self.on_tree_expand)
		self.tree.connect("cursor-changed", self.on_tree_cursor)
		self.tree.connect("key-press-event", self.on_tree_key)
		self.tree_nav_id = 0
		self.tree_programmatic = False
		home = GLib.get_home_dir()
		desk = special_dir(GLib.UserDirectory.DIRECTORY_DESKTOP) or home
		root = self.add_tree_node(None, "Desktop", "user-desktop", Gio.File.new_for_path(desk).get_uri())
		self.add_tree_node(root, "Home Folder", "user-home", Gio.File.new_for_path(home).get_uri())
		comp = self.tree_store.append(root, ["My Computer", Gio.ThemedIcon.new("computer"), COMPUTER, True])
		for label, icon, path, _kind in computer_items():
			if path == TRASH:
				continue
			self.add_tree_node(comp, label, icon, Gio.File.new_for_path(path).get_uri())
		self.tree_store.append(root, ["Recycle Bin", Gio.ThemedIcon.new("user-trash"), TRASH, True])
		self.tree.expand_row(Gtk.TreePath.new_first(), False)
		sw = Gtk.ScrolledWindow()
		sw.add(self.tree)
		sw.set_size_request(200, -1)
		return sw

	def add_tree_node(self, parent, name, icon, uri):
		it = self.tree_store.append(parent, [name, Gio.ThemedIcon.new(icon), uri, False])
		self.tree_store.append(it, ["", None, "", True])  # placeholder: the expander shows
		return it

	def on_tree_expand(self, tree, it, path):
		if self.tree_store[it][3]:
			return False
		self.tree_store[it][3] = True
		child = self.tree_store.iter_children(it)
		while child is not None:
			if not self.tree_store.remove(child):
				break
		f = Gio.File.new_for_uri(self.tree_store[it][2])
		names = []
		try:
			for info in f.enumerate_children("standard::name,standard::display-name,standard::type,standard::is-hidden",
											 Gio.FileQueryInfoFlags.NONE, None):
				if info.get_file_type() == Gio.FileType.DIRECTORY and (self.opts.show_hidden or not info.get_is_hidden()):
					names.append((info.get_display_name(), info.get_name()))
		except GLib.Error:
			pass
		for disp, name in sorted(names, key=lambda n: n[0].casefold()):
			self.add_tree_node(it, disp, "folder", f.get_child(name).get_uri())
		return False

	def on_tree_cursor(self, tree):
		if self.tree_programmatic:
			return
		if self.tree_nav_id:
			GLib.source_remove(self.tree_nav_id)
		# As in XP, the right pane follows the Folders tree after a moment.
		self.tree_nav_id = GLib.timeout_add(400, self.tree_navigate)

	def tree_navigate(self):
		self.tree_nav_id = 0
		path, _ = self.tree.get_cursor()
		if path is not None:
			uri = self.tree_store[path][2]
			if uri and uri != self.uri:
				self.navigate(uri, focus_list=False)
		return False

	def on_tree_key(self, tree, event):
		name = Gdk.keyval_name(event.keyval)
		path, _ = tree.get_cursor()
		if path is None:
			return False
		if name == "Right":
			if not tree.row_expanded(path):
				tree.expand_row(path, False)
			else:
				child = path.copy()
				child.down()
				if self.tree_store.get_iter(child) if self.tree_store.iter_n_children(self.tree_store.get_iter(path)) else None:
					tree.set_cursor(child, None, False)
			return True
		if name == "Left":
			if tree.row_expanded(path):
				tree.collapse_row(path)
			elif path.get_depth() > 1:
				parent = path.copy()
				parent.up()
				tree.set_cursor(parent, None, False)
			return True
		return False

	def build_list(self):
		self.store = Gtk.ListStore(str, Gio.Icon, str, str, str, object, bool, GObject.TYPE_INT64, GObject.TYPE_INT64, str,
								   GdkPixbuf.Pixbuf, str)
		self.store.set_sort_func(C_NAME, self.compare, C_NAME)
		self.store.set_sort_func(C_SIZE_N, self.compare, C_SIZE_N)
		self.store.set_sort_func(C_TYPE, self.compare, C_TYPE)
		self.store.set_sort_func(C_DATE_N, self.compare, C_DATE_N)
		self.store.set_sort_func(C_EXTRA, self.compare, C_EXTRA)
		self.store.set_sort_column_id(C_NAME, Gtk.SortType.ASCENDING)
		self.details = Gtk.TreeView(model=self.store, enable_search=False)
		self.details.get_selection().set_mode(Gtk.SelectionMode.MULTIPLE)
		ui.acc(self.details, name="Folder contents")
		col = Gtk.TreeViewColumn("Name")
		col.set_expand(True)
		col.set_resizable(True)
		cell = Gtk.CellRendererPixbuf()
		col.pack_start(cell, False)
		col.add_attribute(cell, "gicon", C_ICON)
		self.name_cell = Gtk.CellRendererText(ellipsize=Pango.EllipsizeMode.END)
		self.name_cell.connect("edited", self.on_renamed)
		self.name_cell.connect("editing-canceled", lambda *_: self.name_cell.set_property("editable", False))
		col.pack_start(self.name_cell, True)
		col.add_attribute(self.name_cell, "text", C_NAME)
		col.set_sort_column_id(C_NAME)
		self.name_col = col
		self.details.append_column(col)
		self.columns = {}
		for title, text_col, sort_col, xalign in (
			("Size", C_SIZE, C_SIZE_N, 1.0),
			("Type", C_TYPE, C_TYPE, 0.0),
			("Date Modified", C_DATE, C_DATE_N, 0.0),
			("In Folder", C_EXTRA, C_EXTRA, 0.0),
		):
			cell = Gtk.CellRendererText(xalign=xalign)
			c = Gtk.TreeViewColumn(title, cell, text=text_col)
			c.set_resizable(True)
			c.set_sort_column_id(sort_col)
			self.details.append_column(c)
			self.columns[title] = c
		self.details.connect("row-activated", lambda *_: self.open_selected())
		self.details.get_selection().connect("changed", lambda *_: self.update_status())
		# Thumbnails, Tiles, Icons and List: an icon view of the same items.
		self.icons = Gtk.IconView(model=self.store)
		self.icons.set_selection_mode(Gtk.SelectionMode.MULTIPLE)
		self.icons.set_activate_on_single_click(False)
		ui.acc(self.icons, name="Folder contents")
		self.icon_pix = Gtk.CellRendererPixbuf()
		self.icon_text = Gtk.CellRendererText(wrap_mode=Pango.WrapMode.WORD_CHAR, alignment=Pango.Alignment.CENTER)
		self.icon_text.connect("edited", self.on_renamed)
		self.icon_text.connect("editing-canceled", lambda *_: self.icon_text.set_property("editable", False))
		self.icons.pack_start(self.icon_pix, False)
		self.icons.pack_start(self.icon_text, True)
		self.icons.set_cell_data_func(self.icon_pix, self.icon_pixbuf)
		self.icons.add_attribute(self.icon_text, "text", C_NAME)
		self.icons.connect("item-activated", lambda *_: self.open_selected())
		self.icons.connect("selection-changed", lambda *_: self.update_status())
		for w in (self.details, self.icons):
			w.connect("key-press-event", self.on_list_key)
			w.connect("button-press-event", self.on_list_button)
			w.connect("popup-menu", lambda *_: self.context_menu() or True)
		self.setup_dnd(w)
		self.setup_dnd(self.details)
		self.view_stack = Gtk.Stack()
		for name, w in (("details", self.details), ("icons", self.icons)):
			sw = Gtk.ScrolledWindow()
			sw.add(w)
			self.view_stack.add_named(sw, name)
		self.mode = None
		self.thumb_id = 0
		return self.view_stack

	# --- Drag and drop -------------------------------------------------------------------------

	def setup_dnd(self, w):
		actions = Gdk.DragAction.COPY | Gdk.DragAction.MOVE
		w.enable_model_drag_source(Gdk.ModifierType.BUTTON1_MASK, [], actions)
		w.enable_model_drag_dest([], actions)
		w.drag_source_add_uri_targets()
		w.drag_dest_add_uri_targets()
		w.connect("drag-data-get", self.on_drag_get)
		w.connect("drag-data-received", self.on_drag_received)

	def on_drag_get(self, w, ctx, data, info, time_):
		files = self.selected_files()
		if is_archive_uri(self.uri) and files:
			# Dragged out of a Compressed Folder: extracted, then given as files.
			paths = compressed.extract_members(self.win, files[0].path, [f.member for f in files]) or []
			data.set_uris([Gio.File.new_for_path(p).get_uri() for p in paths])
		elif self.uri != CONTROL:
			data.set_uris([f.get_uri() for f in files])
		w.stop_emission_by_name("drag-data-get")

	def on_drag_received(self, w, ctx, x, y, data, info, time_):
		w.stop_emission_by_name("drag-data-received")
		uris = data.get_uris() or []
		path = None
		if isinstance(w, Gtk.TreeView):
			hit = w.get_dest_row_at_pos(x, y)
			path = hit[0] if hit else None
		else:
			hit = w.get_dest_item_at_pos(x, y)
			path = hit[1] if hit and hit[0] else None
		if is_archive_uri(self.uri):
			Gtk.drag_finish(ctx, bool(uris), False, time_)
			if uris:
				self.paste_into_archive(uris)
			return
		dest = None
		if path is not None and self.store[path][C_DIR]:
			dest = self.store[path][C_FILE]
		if dest is None:
			dest = self.real_folder() or (Gio.File.new_for_uri(TRASH) if self.uri == TRASH else None)
		Gtk.drag_finish(ctx, dest is not None, False, time_)
		if dest is not None and uris:
			fileops.drop(self.win, uris, dest, done=lambda _c: self.refresh())

	# --- Views --------------------------------------------------------------------------------

	@property
	def view(self):
		"""The widget that shows the folder: the Details list or the icon view."""
		return self.details if self.mode in (None, "details") else self.icons

	def set_view(self, mode):
		"""View > Thumbnails, Tiles, Icons, List or Details, kept for every folder as Explorer's
		"Apply to All Folders" does."""
		focused = self.view.has_focus()
		uri = None
		path = self.cursor_path()
		if path is not None and len(self.store):
			uri = self.store[path][C_FILE].get_uri()
		selected = [self.store[p][C_FILE].get_uri() for p in self.selected_rows()]
		self.mode = mode
		self.opts.view = mode
		self.opts.save()
		item = self.view_items.get(mode)
		if item is not None and not item.get_active():
			item.set_active(True)
		if mode != "details":
			iv = self.icons
			big = Gtk.IconSize.DIALOG
			iv.set_item_orientation(Gtk.Orientation.HORIZONTAL if mode in ("tiles", "list") else Gtk.Orientation.VERTICAL)
			iv.set_item_width({"thumbnails": THUMB_SIZE + 24, "tiles": 260, "icons": 96, "list": 220}[mode])
			iv.set_columns(-1)
			iv.set_spacing(4 if mode == "list" else 6)
			iv.set_row_spacing(2 if mode == "list" else 8)
			self.icon_pix.set_property("stock-size", Gtk.IconSize.SMALL_TOOLBAR if mode == "list" else big)
			self.icon_text.set_property("alignment", Pango.Alignment.LEFT if mode in ("tiles", "list") else Pango.Alignment.CENTER)
			self.icon_text.set_property("xalign", 0.0 if mode in ("tiles", "list") else 0.5)
			# An attribute, not a cell data function: GTK names the items for screen readers from it.
			iv.clear_attributes(self.icon_text)
			if mode == "tiles":
				iv.add_attribute(self.icon_text, "markup", C_TILE)
			else:
				iv.add_attribute(self.icon_text, "text", C_NAME)
			iv.queue_resize()
		self.view_stack.set_visible_child_name("details" if mode == "details" else "icons")
		if mode == "thumbnails":
			self.load_thumbnails()
		self.unselect_all()
		for row in self.store:
			u = row[C_FILE].get_uri()
			if u in selected:
				self.select_path(row.path)
		for row in self.store:
			if row[C_FILE].get_uri() == uri:
				self.set_cursor_path(row.path, select=uri in selected)
				break
		self.name_icon_items()
		if focused:
			self.view.grab_focus()

	def name_icon_items(self):
		"""GTK's icon view gives its items a text but no accessible name: each item is named after
		its file, as Windows' list view items are, with its type and size as the description."""
		if self.mode in (None, "details"):
			return False
		acc = self.icons.get_accessible()
		if acc is None:
			return False
		for i, row in enumerate(self.store):
			item = acc.ref_accessible_child(i)
			if item is not None:
				item.set_name(row[C_NAME])
				desc = ", ".join(t for t in (row[C_TYPE], row[C_SIZE]) if t)
				if desc:
					item.set_description(desc)
		return False

	def icon_pixbuf(self, layout, cell, model, it, *_data):
		thumb = model[it][C_THUMB] if self.mode == "thumbnails" else None
		if thumb is not None:
			cell.set_property("gicon", None)
			cell.set_property("pixbuf", thumb)
		else:
			cell.set_property("pixbuf", None)
			cell.set_property("gicon", model[it][C_ICON])

	def load_thumbnails(self):
		"""Thumbnails of pictures, made a few at a time on the main loop."""
		if self.thumb_id:
			GLib.source_remove(self.thumb_id)
		pending = [Gtk.TreeRowReference.new(self.store, r.path) for r in self.store
				   if r[C_THUMB] is None and not r[C_DIR] and r[C_FILE].get_path()
				   and (Gio.content_type_guess(r[C_FILE].get_path(), None)[0] or "").startswith("image/")]

		def step():
			for _ in range(4):
				if not pending:
					self.thumb_id = 0
					return False
				ref = pending.pop(0)
				if not ref.valid():
					continue
				row = self.store[ref.get_path()]
				try:
					row[C_THUMB] = GdkPixbuf.Pixbuf.new_from_file_at_scale(row[C_FILE].get_path(), THUMB_SIZE, THUMB_SIZE, True)
				except GLib.Error:
					pass
			return True

		self.thumb_id = GLib.idle_add(step)

	# --- Selection, for either view -----------------------------------------------------------

	def cursor_path(self):
		if self.view is self.details:
			return self.details.get_cursor()[0]
		ok, path, _cell = self.icons.get_cursor()
		return path if ok else None

	def set_cursor_path(self, path, select=True):
		if self.view is self.details:
			if not select:
				self.details.get_selection().unselect_all()
			self.details.set_cursor(path, None, False)
			if not select:
				self.details.get_selection().unselect_path(path)
		else:
			self.icons.set_cursor(path, None, False)
			if select:
				self.icons.select_path(path)
			self.icons.scroll_to_path(path, False, 0, 0)

	def selected_rows(self):
		if self.view is self.details:
			return self.details.get_selection().get_selected_rows()[1]
		return self.icons.get_selected_items()

	def select_all(self):
		if self.view is self.details:
			self.details.get_selection().select_all()
		else:
			self.icons.select_all()

	def unselect_all(self):
		self.details.get_selection().unselect_all()
		self.icons.unselect_all()

	def select_path(self, path):
		if self.view is self.details:
			self.details.get_selection().select_path(path)
		else:
			self.icons.select_path(path)

	def unselect_path(self, path):
		if self.view is self.details:
			self.details.get_selection().unselect_path(path)
		else:
			self.icons.unselect_path(path)

	def path_selected(self, path):
		if self.view is self.details:
			return self.details.get_selection().path_is_selected(path)
		return self.icons.path_is_selected(path)

	def set_models(self, model):
		self.details.set_model(model)
		self.icons.set_model(model)

	def compare(self, model, a, b, col):
		"""Folders before files, whatever the column; then the column, then the name."""
		da, db = model[a][C_DIR], model[b][C_DIR]
		_sid, order = model.get_sort_column_id()
		if da != db:
			r = -1 if da else 1
			return -r if order == Gtk.SortType.DESCENDING else r
		va, vb = model[a][col], model[b][col]
		if isinstance(va, str):
			va, vb = va.casefold(), (vb or "").casefold()
		if va == vb and col != C_NAME:
			va, vb = model[a][C_NAME].casefold(), model[b][C_NAME].casefold()
		return (va > vb) - (va < vb)

	# --- Navigation ---------------------------------------------------------------------------

	def navigate(self, uri, record=True, focus_list=True, select_uri=None):
		if uri is None:
			return
		path = Gio.File.new_for_uri(uri).get_path() if "://" in uri and not is_archive_uri(uri) else None
		if path and archive.is_archive(path):
			# A compressed file opens as a folder, as Windows XP's Compressed (zipped) Folders.
			uri = compressed.uri_for(path)
		if is_archive_uri(uri):
			apath, inner = compressed.parse(uri)
			try:
				folders = compressed.LISTING.folders(self.win, apath)
			except compressed.archive.NeedsPassword:
				return
			except (archive.ArchiveError, OSError) as e:
				fileops.error(self.win, f"The Compressed (zipped) Folder '{os.path.basename(apath)}' is invalid or "
							  f"corrupted.\n{e}", title="Compressed (zipped) Folders")
				return
			if inner not in folders:
				inner = ""
				uri = compressed.uri_for(apath)
		elif uri not in (COMPUTER, TRASH, SEARCH, CONTROL):
			f = Gio.File.new_for_uri(uri)
			kind = f.query_file_type(Gio.FileQueryInfoFlags.NONE, None)
			if kind != Gio.FileType.DIRECTORY:
				if kind == Gio.FileType.UNKNOWN:
					fileops.error(self.win, f"Cannot find '{location_text(uri)}'. Make sure the path is correct.",
								  title="Address Bar")
				else:
					apps.open_location(uri)
				return
		if self.search_cancel is not None:
			self.search_cancel.set()
			self.search_cancel = None
		if record and self.uri is not None and self.uri != uri:
			self.history.append(self.uri)
			self.future.clear()
		self.uri = uri
		self.win.set_title(location_name(uri))
		self.address_entry.set_text(location_text(uri))
		self.watch()
		self.load(select_uri)
		self.update_buttons()
		if focus_list:
			self.view.grab_focus()

	def watch(self):
		if self.monitor is not None:
			self.monitor.cancel()
			self.monitor = None
		if virtual(self.uri):
			return
		try:
			self.monitor = Gio.File.new_for_uri(self.uri).monitor_directory(Gio.FileMonitorFlags.WATCH_MOVES, None)
			self.monitor.connect("changed", lambda *_: self.queue_refresh())
		except GLib.Error:
			self.monitor = None

	def queue_refresh(self):
		if self.refresh_id:
			GLib.source_remove(self.refresh_id)
		self.refresh_id = GLib.timeout_add(300, self._refresh_timeout)

	def _refresh_timeout(self):
		self.refresh_id = 0
		self.refresh()
		return False

	def update_buttons(self):
		self.b_back.set_sensitive(bool(self.history))
		self.b_forward.set_sensitive(bool(self.future))
		self.b_up.set_sensitive(self.parent_uri() is not None)

	def parent_uri(self):
		if self.uri in (COMPUTER, SEARCH):
			return None
		if self.uri == CONTROL:
			return COMPUTER
		if is_archive_uri(self.uri):
			path, inner = compressed.parse(self.uri)
			if not inner:
				return Gio.File.new_for_path(os.path.dirname(path)).get_uri()
			return compressed.uri_for(path, inner.rsplit("/", 1)[0] if "/" in inner else "")
		if self.uri == TRASH:
			return COMPUTER
		f = Gio.File.new_for_uri(self.uri)
		if f.get_path() == "/" or f.get_path() == GLib.get_home_dir():
			return COMPUTER
		p = f.get_parent()
		return p.get_uri() if p else COMPUTER

	def back(self):
		if self.history:
			uri = self.history.pop()
			self.future.append(self.uri)
			self.navigate(uri, record=False, select_uri=self.future[-1])

	def forward(self):
		if self.future:
			uri = self.future.pop()
			self.history.append(self.uri)
			self.navigate(uri, record=False)

	def up(self):
		parent = self.parent_uri()
		if parent is not None:
			# As in XP, the folder just left is selected in its parent.
			select = self.uri
			if is_archive_uri(self.uri):
				path, inner = compressed.parse(self.uri)
				select = Gio.File.new_for_path(path).get_uri() if not inner else self.uri
			self.navigate(parent, select_uri=select)

	def go_address(self):
		uri = parse_location(self.address_entry.get_text())
		if uri is None:
			fileops.error(self.win, f"Cannot find '{self.address_entry.get_text()}'. Make sure the path is correct.",
						  title="Address Bar")
			return
		self.navigate(uri)

	def on_address_changed(self, combo):
		if combo.get_active() >= 0:
			self.go_address()

	def fill_address_history(self):
		self.address.remove_all()
		seen = set()
		for uri in [COMPUTER] + list(reversed(self.history)):
			if uri not in seen:
				seen.add(uri)
				self.address.append_text(location_text(uri))

	# --- Contents -----------------------------------------------------------------------------

	def load(self, select_uri=None):
		self.set_models(None)
		self.store.clear()
		trash = self.uri == TRASH
		search = self.uri == SEARCH
		self.columns["In Folder"].set_visible(search)
		self.columns["Date Modified"].set_title("Date Deleted" if trash else "Date Modified")
		self.columns["In Folder"].set_title("Original Location" if trash else "In Folder")
		self.columns["In Folder"].set_visible(trash or search)
		control = self.uri == CONTROL
		self.columns["Type"].set_title("Comments" if control else "Type")
		for title in ("Size", "Date Modified"):
			self.columns[title].set_visible(not control)
		if control:
			self.fill_control()
		elif is_archive_uri(self.uri):
			self.fill_archive()
		elif self.uri == COMPUTER:
			for label, icon, path, kind in computer_items():
				f = Gio.File.new_for_uri(path) if "://" in path else Gio.File.new_for_path(path)
				self.store.append([label, Gio.ThemedIcon.new(icon), "", kind, "", f, True, 0, 0, "", None,
								   self.tile_markup(label, kind, "")])
		elif not search:
			self.fill(Gio.File.new_for_uri(self.uri), trash)
		self.set_models(self.store)
		self.select_after_load(select_uri)
		self.update_status()
		if self.mode == "thumbnails":
			self.load_thumbnails()
		self.name_icon_items()

	def row_for(self, f, info, extra=""):
		is_dir = info.get_file_type() == Gio.FileType.DIRECTORY
		name = shown_name(info.get_display_name(), info, self.opts.hide_extensions)
		size = None if is_dir else info.get_size()
		if self.uri == TRASH:
			deleted = info.get_attribute_string("trash::deletion-date") or ""
			orig = info.get_attribute_byte_string("trash::orig-path")
			extra = os.path.dirname(orig) if orig else ""
			date, date_n = deleted.replace("T", " "), 0
		else:
			mod = info.get_modification_date_time()
			date, date_n = fileops.date_text(mod), mod.to_unix() if mod else 0
		kind = fileops.type_text(info)
		return [name, info.get_icon(), fileops.size_text(size), kind, date, f, is_dir, size or 0, date_n, extra,
				None, self.tile_markup(name, kind, fileops.size_text(size))]

	@staticmethod
	def tile_markup(name, kind, size):
		lines = [GLib.markup_escape_text(name)] + [f"<small>{GLib.markup_escape_text(t)}</small>" for t in (kind, size) if t]
		return "\n".join(lines)

	def fill_archive(self):
		path, inner = compressed.parse(self.uri)
		try:
			folders = compressed.LISTING.folders(self.win, path)
		except (archive.ArchiveError, archive.NeedsPassword, OSError) as e:
			self.status_text(str(e))
			return
		for name, e in folders.get(inner, {}).items():
			if e.is_dir:
				icon, kind = Gio.ThemedIcon.new("folder"), "File Folder"
			else:
				ct, _uncertain = Gio.content_type_guess(name, None)
				icon = Gio.content_type_get_icon(ct)
				desc = Gio.content_type_get_description(ct) or "File"
				kind = desc[:1].upper() + desc[1:]
			date = ""
			date_n = 0
			if e.mtime is not None:
				date = e.mtime.strftime("%x ") + e.mtime.strftime("%I:%M %p").lstrip("0")
				date_n = int(e.mtime.timestamp())
			size = None if e.is_dir else e.size
			self.store.append([name, icon, fileops.size_text(size), kind, date, ArchiveRef(path, e.name, e.is_dir),
							   e.is_dir, size or 0, date_n, "", None, self.tile_markup(name, kind, fileops.size_text(size))])

	def fill_control(self):
		from . import control

		for applet in control.applets():
			self.store.append([applet.name, Gio.ThemedIcon.new(applet.icon), "", applet.comment, "",
							   control.ControlRef(applet.id), False, 0, 0, "", None,
							   self.tile_markup(applet.name, applet.comment, "")])

	def fill(self, folder, trash=False):
		try:
			for info in folder.enumerate_children(fileops.ATTRS, Gio.FileQueryInfoFlags.NONE, None):
				if not self.opts.show_hidden and (info.get_is_hidden() or info.get_is_backup()):
					continue
				self.store.append(self.row_for(folder.get_child(info.get_name()), info))
		except GLib.Error as e:
			self.status_text(e.message)

	def select_after_load(self, select_uri):
		self.unselect_all()
		target = None
		if select_uri:
			for row in self.store:
				if row[C_FILE].get_uri() == select_uri:
					target = row.path
					break
		if target is None and len(self.store):
			target = Gtk.TreePath.new_first()
		if target is not None:
			# The item focused and selected, so that a screen reader finds it as the list takes the focus.
			self.set_cursor_path(target)

	def refresh(self):
		focus_uri = None
		path = self.cursor_path()
		if path is not None and len(self.store) and path.get_indices()[0] < len(self.store):
			focus_uri = self.store[path][C_FILE].get_uri()
		selected = {self.store[p][C_FILE].get_uri() for p in self.selected_rows()}
		if self.uri == SEARCH:
			return
		if virtual(self.uri):
			self.load(focus_uri)
			return
		self.set_models(None)
		self.store.clear()
		self.fill(Gio.File.new_for_uri(self.uri), self.uri == TRASH)
		self.set_models(self.store)
		self.unselect_all()
		found = False
		for row in self.store:
			uri = row[C_FILE].get_uri()
			if uri == focus_uri:
				self.set_cursor_path(row.path, select=uri in selected)
				found = True
		if not found and len(self.store):
			# The focused item is gone (deleted, renamed, undone): the item now at its place.
			index = min(path.get_indices()[0] if path is not None else 0, len(self.store) - 1)
			self.set_cursor_path(Gtk.TreePath.new_from_indices([index]))
		for row in self.store:
			if row[C_FILE].get_uri() in selected:
				self.select_path(row.path)
		self.update_status()
		if self.mode == "thumbnails":
			self.load_thumbnails()
		self.name_icon_items()

	def status_text(self, text):
		self.status.remove_all(0)
		self.status.push(0, text)

	def update_status(self):
		rows = self.selected_rows()
		if rows:
			size = sum(self.store[p][C_SIZE_N] for p in rows)
			text = f"{len(rows)} object{'s' if len(rows) != 1 else ''} selected"
			if size:
				text += f"    {fileops.size_long(size).split(' (')[0]}"
		else:
			n = len(self.store)
			text = f"{n} object{'s' if n != 1 else ''}"
			if not virtual(self.uri) and self.uri != TRASH:
				try:
					info = Gio.File.new_for_uri(self.uri).query_filesystem_info("filesystem::free", None)
					text += f" (Disk free space: {fileops.size_long(info.get_attribute_uint64('filesystem::free')).split(' (')[0]})"
				except GLib.Error:
					pass
		self.status_text(text)

	def selected_files(self):
		rows = self.selected_rows()
		if not rows:
			path = self.cursor_path()
			if path is not None and len(self.store):
				rows = [path]
		return [self.store[p][C_FILE] for p in rows]

	def real_folder(self):
		"""The folder that Paste and New write to; None in My Computer, the Recycle Bin, Search Results, the
		Control Panel and Compressed Folders."""
		if self.uri == TRASH or virtual(self.uri):
			return None
		return Gio.File.new_for_uri(self.uri)

	# --- Actions ------------------------------------------------------------------------------

	def open_selected(self):
		files = self.selected_files()
		if not files:
			return
		if self.uri == TRASH:
			self.properties()
			return
		if self.uri == CONTROL:
			from . import control

			for f in files:
				control.open_applet(self.win, f.applet_id)
			return
		if is_archive_uri(self.uri):
			dirs = [f for f in files if f.is_dir]
			members = [f.member for f in files if not f.is_dir]
			if members:
				for p in compressed.extract_members(self.win, files[0].path, members) or []:
					apps.open_location(p)
			if dirs:
				self.navigate(dirs[0].get_uri())
			return
		# Compressed files open as folders, in this window as other folders do.
		archives = [f for f in files if f.get_path() and archive.is_archive(f.get_path())]
		if len(files) == 1 and archives:
			self.navigate(compressed.uri_for(archives[0].get_path()))
			return
		folders = [f for f in files if self.is_dir(f)]
		others = [f for f in files if f not in folders]
		for f in others:
			apps.open_location(f.get_uri())
		if folders:
			if self.opts.own_window:
				for f in folders:
					self.app.new_window(f.get_uri())
			else:
				self.navigate(folders[0].get_uri())
				for f in folders[1:]:
					self.app.new_window(f.get_uri())

	def is_dir(self, f):
		if isinstance(f, ArchiveRef):
			return f.is_dir
		for row in self.store:
			if row[C_FILE] is f or row[C_FILE].equal(f):
				return row[C_DIR]
		return f.query_file_type(Gio.FileQueryInfoFlags.NONE, None) == Gio.FileType.DIRECTORY

	def copy(self, cut):
		files = self.selected_files()
		if is_archive_uri(self.uri) and files:
			# Copy out of a Compressed Folder: the files extracted, then copied.
			paths = compressed.extract_members(self.win, files[0].path, [f.member for f in files])
			if paths:
				xclip.get().set_files(False, [Gio.File.new_for_path(p).get_uri() for p in paths])
				self.status_text(f"{len(paths)} object{'s' if len(paths) != 1 else ''} copied")
			return
		if files and self.uri not in (COMPUTER, CONTROL):
			xclip.get().set_files(cut, [f.get_uri() for f in files])
			n = len(files)
			self.status_text(f"{n} object{'s' if n != 1 else ''} {'cut' if cut else 'copied'}")

	def paste(self, dest=None):
		if dest is None and is_archive_uri(self.uri):
			self.paste_into_archive()
			return
		dest = dest or self.real_folder()
		if dest is None:
			return

		def got(cut, uris):
			if not uris:
				return

			def done(created):
				if cut:
					xclip.get().clear()
				self.refresh()
				if created:
					self.select_uri(created[-1].get_uri())

			fileops.copy_files(self.win, uris, dest, move=cut, done=done)

		xclip.request_files(got)

	def paste_into_archive(self, uris=None):
		"""Files pasted or dropped into a ZIP file's folder are added to it, as in Windows XP."""
		path, inner = compressed.parse(self.uri)
		if archive.kind(path) != "zip":
			fileops.error(self.win, "Files can be added to ZIP files only. To make one, use Send To > Compressed "
						  "(zipped) Folder.", title="Compressed (zipped) Folders")
			return

		def add(_cut, got):
			sources = [Gio.File.new_for_uri(u).get_path() for u in got]
			sources = [s for s in sources if s]
			if not sources:
				return
			try:
				archive.add_to_zip(path, sources, inner)
			except (archive.ArchiveError, OSError) as e:
				fileops.error(self.win, str(e), title="Compressed (zipped) Folders")
			compressed.LISTING.forget(path)
			self.refresh()

		if uris is not None:
			add(False, uris)
		else:
			xclip.request_files(add)

	def extract_all(self):
		"""Extract All: the archive in view, or the one selected."""
		path = None
		if is_archive_uri(self.uri):
			path = compressed.parse(self.uri)[0]
		else:
			files = self.selected_files()
			if files and files[0].get_path() and archive.is_archive(files[0].get_path()):
				path = files[0].get_path()
		if path is None:
			return

		def done(dest):
			if dest:
				self.app.new_window(Gio.File.new_for_path(dest).get_uri())
			else:
				self.refresh()

		compressed.ExtractionWizard(self.win, path, done)

	def send_to_zip(self):
		paths = [f.get_path() for f in self.selected_files() if not isinstance(f, ArchiveRef) and f.get_path()]
		if paths:
			compressed.send_to_zip(self.win, paths, done=lambda target: (self.refresh(),
																		  self.select_uri(Gio.File.new_for_path(target).get_uri())))

	def send_to_documents(self):
		docs = special_dir(GLib.UserDirectory.DIRECTORY_DOCUMENTS) or GLib.get_home_dir()
		files = [f.get_uri() for f in self.selected_files() if not isinstance(f, ArchiveRef)]
		if files:
			fileops.copy_files(self.win, files, Gio.File.new_for_path(docs))

	def select_uri(self, uri):
		for row in self.store:
			if row[C_FILE].get_uri() == uri:
				self.unselect_all()
				self.set_cursor_path(row.path)
				return

	def copy_to(self, move):
		files = self.selected_files()
		if not files or self.uri == COMPUTER:
			return
		d = Gtk.FileChooserDialog(title="Move Items" if move else "Copy Items", transient_for=self.win,
								  action=Gtk.FileChooserAction.SELECT_FOLDER)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.add_button("_Move" if move else "_Copy", Gtk.ResponseType.ACCEPT)
		if d.run() == Gtk.ResponseType.ACCEPT:
			dest = d.get_file()
			d.destroy()
			fileops.copy_files(self.win, [f.get_uri() for f in files], dest, move=move, done=lambda c: self.refresh())
		else:
			d.destroy()

	def delete(self, permanent=False):
		if self.uri in (COMPUTER, CONTROL):
			return
		if is_archive_uri(self.uri):
			self.delete_in_archive()
			return
		files = self.selected_files()
		if fileops.delete_files(self.win, files, permanent):
			self.refresh()

	def delete_in_archive(self):
		files = self.selected_files()
		if not files:
			return
		path = files[0].path
		exe = archive.seven_zip()
		if archive.kind(path) not in ("zip", "7z") or exe is None or path.lower().endswith(".rar"):
			fileops.error(self.win, "Files can be deleted from ZIP and 7z files only.", title="Compressed (zipped) Folders")
			return
		what = f"'{files[0].get_basename()}'" if len(files) == 1 else f"these {len(files)} items"
		if fileops.run_dialog(self.win, Gtk.MessageType.QUESTION, f"Are you sure you want to delete {what}?",
							  title="Confirm File Delete") != Gtk.ResponseType.YES:
			return
		import subprocess

		r = subprocess.run([exe, "d", "-y", path, "--", *[f.member for f in files]], capture_output=True, text=True,
						   stdin=subprocess.DEVNULL)
		if r.returncode != 0:
			fileops.error(self.win, archive.last_line(r.stdout + r.stderr), title="Compressed (zipped) Folders")
		compressed.LISTING.forget(path)
		self.refresh()

	def restore_selected(self):
		if self.uri == TRASH:
			fileops.restore_from_trash(self.win, self.selected_files())
			self.refresh()

	def empty_trash(self):
		fileops.empty_trash(self.win)
		if self.uri == TRASH:
			self.refresh()

	def new_folder(self):
		folder = self.real_folder()
		if folder is None:
			return
		f = fileops.new_folder(self.win, folder)
		if f is not None:
			self.refresh()
			self.select_uri(f.get_uri())
			GLib.idle_add(self.start_rename)

	def new_document(self):
		folder = self.real_folder()
		if folder is None:
			return
		f = fileops.new_text_document(self.win, folder)
		if f is not None:
			self.refresh()
			self.select_uri(f.get_uri())
			GLib.idle_add(self.start_rename)

	def start_rename(self):
		if self.uri in (COMPUTER, TRASH, CONTROL) or is_archive_uri(self.uri):
			return False
		path = self.cursor_path()
		if path is None:
			return False
		if self.view is self.details:
			self.name_cell.set_property("editable", True)
			self.details.set_cursor_on_cell(path, self.name_col, self.name_cell, True)
		else:
			self.icon_text.set_property("editable", True)
			self.icons.set_cursor(path, self.icon_text, True)
		return False

	def on_renamed(self, cell, path, text):
		cell.set_property("editable", False)
		f = self.store[path][C_FILE]
		text = with_extension(text, f, self.store[path][C_NAME], self.store[path][C_DIR])
		new = fileops.rename(self.win, f, text)
		if new is not None:
			self.refresh()
			self.select_uri(new.get_uri())
		self.view.grab_focus()

	def properties(self):
		if self.uri == CONTROL or is_archive_uri(self.uri):
			return
		files = self.selected_files()
		if self.uri == COMPUTER or not files:
			files = [Gio.File.new_for_uri(self.uri)] if self.uri not in (COMPUTER, TRASH, SEARCH) else []
		if files:
			fileops.properties(self.win, files)
			self.refresh()

	def update_undo(self):
		self.m_undo.get_child().set_text_with_mnemonic(fileops.UNDO.label())
		key, mods = Gtk.accelerator_parse("<Control>z")
		self.m_undo.get_child().set_accel(key, mods)
		self.m_undo.set_sensitive(bool(fileops.UNDO.stack))

	def undo(self):
		if fileops.UNDO.undo(self.win):
			self.refresh()

	def invert_selection(self):
		for row in self.store:
			if self.path_selected(row.path):
				self.unselect_path(row.path)
			else:
				self.select_path(row.path)

	def sort_by(self, col):
		cur, order = self.store.get_sort_column_id()
		if cur == col:
			order = Gtk.SortType.DESCENDING if order == Gtk.SortType.ASCENDING else Gtk.SortType.ASCENDING
		else:
			order = Gtk.SortType.ASCENDING
		self.store.set_sort_column_id(col, order)

	def set_folders_pane(self, on):
		self.opts.folders_pane = on
		self.opts.save()
		self.folders_box.set_visible(on)
		if self.b_folders.get_active() != on:
			self.b_folders.set_active(on)
		if self.m_folders.get_active() != on:
			self.m_folders.set_active(on)
		if on:
			self.tree.grab_focus()

	def set_status_bar(self, on):
		self.opts.status_bar = on
		self.opts.save()
		self.status.set_visible(on)

	def update_menus(self):
		trash = self.uri == TRASH
		comp = self.uri == COMPUTER
		has = bool(self.selected_files())
		self.m_restore.set_visible(trash)
		files = self.selected_files()
		in_archive = is_archive_uri(self.uri)
		self.m_extract.set_visible(in_archive or bool(files and files[0].get_path() and archive.is_archive(files[0].get_path())))
		self.m_send.set_visible(not virtual(self.uri) and self.uri != TRASH)
		self.m_empty.set_visible(trash)
		self.m_delete.set_sensitive(has and not comp)
		self.m_rename.set_sensitive(has and not comp and not trash)
		self.m_open.set_sensitive(has)

	def folder_options(self):
		d = Gtk.Dialog(title="Folder Options", transient_for=self.win, modal=True)
		d.add_button("OK", Gtk.ResponseType.OK)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.OK)
		box = d.get_content_area()
		box.set_border_width(12)
		box.set_spacing(6)
		hidden = Gtk.CheckButton(label="Show _hidden files and folders", use_underline=True, active=self.opts.show_hidden)
		ext = Gtk.CheckButton(label="Hide _extensions for known file types", use_underline=True,
							  active=self.opts.hide_extensions)
		own = Gtk.CheckButton(label="Open each folder in its _own window", use_underline=True, active=self.opts.own_window)
		for w in (hidden, ext, own):
			box.add(w)
		d.show_all()
		if d.run() == Gtk.ResponseType.OK:
			self.opts.show_hidden = hidden.get_active()
			self.opts.hide_extensions = ext.get_active()
			self.opts.own_window = own.get_active()
			self.opts.save()
			self.refresh()
		d.destroy()

	def terminal_here(self):
		folder = self.real_folder()
		path = folder.get_path() if folder else GLib.get_home_dir()
		for argv in (["lindeck-cmd", f"--working-directory={path}"], ["xterm"]):
			if GLib.find_program_in_path(argv[0]):
				try:
					import subprocess

					subprocess.Popen(argv, cwd=path, start_new_session=True)
				except OSError:
					continue
				return

	def about(self):
		d = Gtk.AboutDialog(transient_for=self.win, modal=True, program_name="Explorer",
							comments="LinDeck's file manager.", logo_icon_name="system-file-manager")
		d.run()
		d.destroy()

	# --- Search -------------------------------------------------------------------------------

	def search_dialog(self):
		d = Gtk.Dialog(title="Search", transient_for=self.win, modal=True)
		d.add_button("_Search", Gtk.ResponseType.OK)
		d.add_button("Cancel", Gtk.ResponseType.CANCEL)
		d.set_default_response(Gtk.ResponseType.OK)
		grid = Gtk.Grid(column_spacing=8, row_spacing=8, border_width=12)
		d.get_content_area().add(grid)
		name = Gtk.Entry(activates_default=True)
		grid.attach(Gtk.Label(label="All or part of the file _name:", use_underline=True, mnemonic_widget=name, xalign=0),
					0, 0, 1, 1)
		grid.attach(name, 1, 0, 1, 1)
		text = Gtk.Entry(activates_default=True)
		grid.attach(Gtk.Label(label="A _word or phrase in the file:", use_underline=True, mnemonic_widget=text, xalign=0),
					0, 1, 1, 1)
		grid.attach(text, 1, 1, 1, 1)
		start = self.real_folder() or Gio.File.new_for_path(GLib.get_home_dir())
		look = Gtk.FileChooserButton(title="Look in", action=Gtk.FileChooserAction.SELECT_FOLDER)
		look.set_file(start)
		grid.attach(Gtk.Label(label="_Look in:", use_underline=True, mnemonic_widget=look, xalign=0), 0, 2, 1, 1)
		grid.attach(look, 1, 2, 1, 1)
		d.show_all()
		r = d.run()
		pattern, phrase, folder = name.get_text().strip(), text.get_text(), look.get_file() or start
		d.destroy()
		if r == Gtk.ResponseType.OK and (pattern or phrase):
			self.run_search(folder, pattern, phrase)

	def run_search(self, folder, pattern, phrase):
		self.navigate(SEARCH)
		self.win.set_title(f"Search Results in {location_name(folder.get_uri())}")
		self.status_text("Searching...")
		cancel = threading.Event()
		self.search_cancel = cancel
		root = folder.get_path()
		low = pattern.casefold()
		words = [w for w in low.replace("*", " ").split() if w]
		results = []

		def matches(name, path):
			if words and not all(w in name.casefold() for w in words):
				return False
			if phrase:
				try:
					with open(path, "rb") as f:
						return phrase.encode() in f.read(4 << 20)
				except OSError:
					return False
			return True

		def worker():
			batch = []
			last = time.monotonic()
			for dirpath, dirs, files in os.walk(root):
				if cancel.is_set():
					return
				if not self.opts.show_hidden:
					dirs[:] = [x for x in dirs if not x.startswith(".")]
				for n in dirs + files:
					if not self.opts.show_hidden and n.startswith("."):
						continue
					p = os.path.join(dirpath, n)
					if matches(n, p) and not (phrase and os.path.isdir(p)):
						batch.append(p)
				if batch and time.monotonic() - last > 0.5:
					GLib.idle_add(add_results, batch, False)
					batch, last = [], time.monotonic()
			GLib.idle_add(add_results, batch, True)

		def add_results(paths, finished):
			if cancel.is_set() or self.uri != SEARCH:
				return False
			for p in paths:
				f = Gio.File.new_for_path(p)
				try:
					info = f.query_info(fileops.ATTRS, Gio.FileQueryInfoFlags.NONE, None)
				except GLib.Error:
					continue
				first = not len(self.store)
				self.store.append(self.row_for(f, info, os.path.dirname(p)))
				results.append(p)
				if first:
					self.set_cursor_path(Gtk.TreePath.new_first())
			if finished:
				self.search_cancel = None
				self.status_text(f"Search is complete. There are {len(results)} items to display.")
			return False

		threading.Thread(target=worker, daemon=True).start()

	# --- Context menu -------------------------------------------------------------------------

	def on_list_button(self, view, event):
		if event.button == 3:
			hit = view.get_path_at_pos(int(event.x), int(event.y))
			path = hit[0] if isinstance(hit, tuple) else hit
			if path is None:
				self.unselect_all()
				self.context_menu(background=True)
			else:
				if not self.path_selected(path):
					self.unselect_all()
					self.set_cursor_path(path)
				self.context_menu()
			return True
		return False

	def context_menu(self, background=False):
		files = [] if background else self.selected_files()
		menu = Gtk.Menu()
		add = ui.menu_item
		if files and self.uri == CONTROL:
			add(menu, "_Open", self.open_selected)
		elif files and is_archive_uri(self.uri):
			add(menu, "_Open", self.open_selected)
			add(menu, "Extract _All...", self.extract_all)
			menu.append(Gtk.SeparatorMenuItem())
			add(menu, "_Copy", self.copy, False)
			add(menu, "_Delete", self.delete)
		elif files:
			if self.uri == TRASH:
				add(menu, "R_estore", self.restore_selected)
				menu.append(Gtk.SeparatorMenuItem())
				add(menu, "Cu_t", self.copy, True)
				menu.append(Gtk.SeparatorMenuItem())
				add(menu, "_Delete", self.delete)
				menu.append(Gtk.SeparatorMenuItem())
				add(menu, "P_roperties", self.properties)
			else:
				add(menu, "_Open", self.open_selected)
				if len(files) == 1 and not self.is_dir(files[0]):
					menu.append(self.open_with_item(files[0]))
				if len(files) == 1 and self.is_dir(files[0]):
					add(menu, "E_xplore", self.app.new_window, files[0].get_uri())
				if len(files) == 1 and files[0].get_path() and archive.is_archive(files[0].get_path()):
					add(menu, "Extract _All...", self.extract_all)
				if self.uri != COMPUTER:
					send = Gtk.MenuItem.new_with_mnemonic("Se_nd To")
					sub = Gtk.Menu()
					add(sub, "_Compressed (zipped) Folder", self.send_to_zip)
					add(sub, "My _Documents", self.send_to_documents)
					send.set_submenu(sub)
					menu.append(send)
				menu.append(Gtk.SeparatorMenuItem())
				comp = self.uri == COMPUTER
				add(menu, "Cu_t", self.copy, True, sensitive=not comp)
				add(menu, "_Copy", self.copy, False, sensitive=not comp)
				if len(files) == 1 and self.is_dir(files[0]):
					add(menu, "_Paste", self.paste, files[0])
				menu.append(Gtk.SeparatorMenuItem())
				add(menu, "_Delete", self.delete, sensitive=not comp)
				add(menu, "Rena_me", self.start_rename, sensitive=len(files) == 1 and not comp)
				menu.append(Gtk.SeparatorMenuItem())
				add(menu, "P_roperties", self.properties)
		else:
			arrange = Gtk.MenuItem.new_with_mnemonic("Arrange Icons _By")
			sub = Gtk.Menu()
			for label, col in (("_Name", C_NAME), ("_Size", C_SIZE_N), ("_Type", C_TYPE), ("_Modified", C_DATE_N)):
				add(sub, label, self.sort_by, col)
			arrange.set_submenu(sub)
			menu.append(arrange)
			add(menu, "R_efresh", self.refresh)
			menu.append(Gtk.SeparatorMenuItem())
			writable = self.real_folder() is not None
			add(menu, "_Paste", self.paste, sensitive=writable)
			if self.uri == TRASH:
				add(menu, "Empty Recycle _Bin", self.empty_trash)
			new = Gtk.MenuItem.new_with_mnemonic("Ne_w")
			new.set_sensitive(writable)
			sub = Gtk.Menu()
			add(sub, "_Folder", self.new_folder)
			add(sub, "_Text Document", self.new_document)
			new.set_submenu(sub)
			menu.append(new)
			menu.append(Gtk.SeparatorMenuItem())
			add(menu, "P_roperties", self.properties)
		menu.attach_to_widget(self.view, None)
		menu.show_all()
		path = self.cursor_path()
		if path is not None and not background and self.view is self.details:
			rect = self.details.get_cell_area(path, self.name_col)
			menu.popup_at_rect(self.details.get_bin_window(), rect, Gdk.Gravity.SOUTH_WEST, Gdk.Gravity.NORTH_WEST, None)
		elif path is not None and not background:
			ok, rect = self.icons.get_cell_rect(path, None)
			menu.popup_at_rect(self.icons.get_window(), rect, Gdk.Gravity.SOUTH_WEST, Gdk.Gravity.NORTH_WEST, None)
		else:
			menu.popup_at_widget(self.view, Gdk.Gravity.CENTER, Gdk.Gravity.NORTH_WEST, None)
		menu.select_first(False)

	def open_with_item(self, f):
		item = Gtk.MenuItem.new_with_mnemonic("Open _With")
		sub = Gtk.Menu()
		try:
			ct = f.query_info("standard::content-type", 0, None).get_content_type()
		except GLib.Error:
			ct = None
		for app in Gio.AppInfo.get_all_for_type(ct) if ct else []:
			mi = Gtk.MenuItem(label=app.get_display_name())
			mi.connect("activate", lambda _m, a=app: a.launch([f], None))
			sub.append(mi)
		sub.append(Gtk.SeparatorMenuItem())
		choose = Gtk.MenuItem.new_with_mnemonic("_Choose Program...")
		choose.connect("activate", lambda *_: self.choose_program(f, ct))
		sub.append(choose)
		item.set_submenu(sub)
		return item

	def choose_program(self, f, ct):
		d = Gtk.AppChooserDialog.new(self.win, Gtk.DialogFlags.MODAL, f)
		d.set_title("Open With")
		if d.run() == Gtk.ResponseType.OK:
			app = d.get_app_info()
			if app is not None:
				app.launch([f], None)
		d.destroy()

	# --- Keys ---------------------------------------------------------------------------------

	def on_window_key(self, win, event):
		name = Gdk.keyval_name(event.keyval)
		alt = bool(event.state & Gdk.ModifierType.MOD1_MASK)
		ctrl = bool(event.state & Gdk.ModifierType.CONTROL_MASK)
		focus = win.get_focus()
		in_entry = isinstance(focus, Gtk.Entry)
		if alt and name == "Left":
			self.back()
			return True
		if alt and name == "Right":
			self.forward()
			return True
		if alt and name == "Up":
			self.up()
			return True
		if alt and name in ("d", "D"):
			self.focus_address()
			return True
		if name == "F4" and not alt:
			self.focus_address()
			self.fill_address_history()
			self.address.popup()
			return True
		if name == "F6" or (name == "Tab" and ctrl):
			self.cycle_panes(bool(event.state & Gdk.ModifierType.SHIFT_MASK))
			return True
		if name == "F3" or (ctrl and name in ("f", "F", "e", "E")):
			self.search_dialog()
			return True
		if name == "F5":
			self.refresh()
			return True
		if name == "Escape" and in_entry and focus is self.address_entry:
			self.address_entry.set_text(location_text(self.uri))
			self.view.grab_focus()
			return True
		return False

	def focus_address(self):
		self.address_entry.grab_focus()
		self.address_entry.select_region(0, -1)

	def cycle_panes(self, back):
		panes = [self.address_entry]
		if self.folders_box.get_visible():
			panes.append(self.tree)
		panes.append(self.view)
		focus = self.win.get_focus()
		i = panes.index(focus) if focus in panes else -1
		nxt = panes[(i + (-1 if back else 1)) % len(panes)]
		nxt.grab_focus()
		if nxt is self.address_entry:
			nxt.select_region(0, -1)

	def on_list_key(self, view, event):
		name = Gdk.keyval_name(event.keyval)
		ctrl = bool(event.state & Gdk.ModifierType.CONTROL_MASK)
		shift = bool(event.state & Gdk.ModifierType.SHIFT_MASK)
		alt = bool(event.state & Gdk.ModifierType.MOD1_MASK)
		if name in ("Return", "KP_Enter"):
			if alt:
				self.properties()
			else:
				self.open_selected()
			return True
		if name == "BackSpace":
			self.up()
			return True
		if name == "F2":
			self.start_rename()
			return True
		if name in ("Delete", "KP_Delete"):
			self.delete(permanent=shift)
			return True
		if ctrl and name in ("c", "C", "Insert"):
			self.copy(False)
			return True
		if ctrl and name in ("x", "X"):
			self.copy(True)
			return True
		if (ctrl and name in ("v", "V")) or (shift and name == "Insert"):
			self.paste()
			return True
		if ctrl and shift and name in ("n", "N"):
			self.new_folder()
			return True
		if ctrl and name in ("z", "Z"):
			self.undo()
			return True
		if ctrl and name in ("n", "N"):
			self.app.new_window(self.uri)
			return True
		if ui.is_printable(event):
			self.type_ahead(chr(Gdk.keyval_to_unicode(event.keyval)))
			return True
		return False

	def type_ahead(self, ch):
		now = time.monotonic()
		self.typed = self.typed + ch if now - self.typed_at < 1.0 else ch
		self.typed_at = now
		n = len(self.store)
		if not n:
			return
		path = self.cursor_path()
		start = path.get_indices()[0] if path is not None else -1
		text = self.typed.casefold()
		same = len(set(text)) == 1
		if same:
			text = text[0]
			order = [(start + 1 + i) % n for i in range(n)]
		else:
			order = [(max(start, 0) + i) % n for i in range(n)]
		for i in order:
			if self.store[i][C_NAME].casefold().startswith(text):
				p = Gtk.TreePath.new_from_indices([i])
				self.unselect_all()
				self.set_cursor_path(p)
				return


class ExplorerApp(Gtk.Application):
	def __init__(self):
		super().__init__(application_id="io.github.aaron_gh.LinDeckExplorer",
						 flags=Gio.ApplicationFlags.HANDLES_COMMAND_LINE)
		self.opts = Options()

	def do_startup(self):
		Gtk.Application.do_startup(self)
		# Folder Options changed in the Control Panel: every window shows the change.
		folder = Gio.File.new_for_path(os.path.dirname(self.opts.path))
		self.opts_monitor = folder.monitor_directory(Gio.FileMonitorFlags.NONE, None)
		self.opts_monitor.connect("changed", self.on_options_file)

	def on_options_file(self, _m, f, _other, _event):
		if f.get_basename() != "explorer.ini":
			return
		fresh = Options()
		changed = vars(fresh) != vars(self.opts)
		self.opts.__dict__.update(vars(fresh))
		if changed:
			for w in self.get_windows():
				explorer = getattr(w, "explorer", None)
				if explorer is not None:
					explorer.refresh()

	def do_command_line(self, command_line):
		args = command_line.get_arguments()[1:]
		cwd = command_line.get_cwd() or GLib.get_home_dir()
		if "--search" in args:
			# Windows+F: Search, from the home folder.
			w = self.new_window(Gio.File.new_for_path(GLib.get_home_dir()).get_uri())
			GLib.idle_add(lambda: (w.search_dialog(), False)[1])
			return 0
		locations = [a for a in args if not a.startswith("-")] or [COMPUTER]
		for loc in locations:
			if loc.startswith(("computer:", "trash:", "control:", compressed.SCHEME)) or "://" in loc:
				uri = (COMPUTER if loc.startswith("computer:") else TRASH if loc.startswith("trash:")
					   else CONTROL if loc.startswith("control:") else loc)
			else:
				uri = Gio.File.new_for_path(os.path.join(cwd, os.path.expanduser(loc))).get_uri()
			self.new_window(uri)
		return 0

	def new_window(self, uri=None):
		w = ExplorerWindow(self, uri or COMPUTER)
		w.win.present()
		return w


def main():
	# WM_CLASS lindeck-explorer: the taskbar finds the program's icon by it.
	GLib.set_prgname("lindeck-explorer")
	GLib.set_application_name("Explorer")
	Gtk.Window.set_default_icon_name("system-file-manager")
	ui.setup_css()
	return ExplorerApp().run(sys.argv)
