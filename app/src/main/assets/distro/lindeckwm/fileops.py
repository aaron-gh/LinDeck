"""File operations of Explorer and the desktop, as Windows XP does them: copy and move with a
progress dialog and the Confirm File Replace question, the Recycle Bin, rename, new folders and
documents, Properties."""

import datetime
import os
import threading

from gi.repository import Gdk, Gio, GLib, Gtk, Pango

ATTRS = ",".join([
	"standard::name", "standard::display-name", "standard::type", "standard::size", "standard::is-hidden",
	"standard::is-backup", "standard::content-type", "standard::icon", "standard::target-uri",
	"standard::symlink-target", "standard::is-symlink", "time::modified", "time::created", "access::can-write",
	"trash::orig-path", "trash::deletion-date", "filesystem::free",
])


def size_text(size):
	"""Details view's Size: kilobytes, rounded up, as Windows XP shows them."""
	if size is None:
		return ""
	kb = (size + 1023) // 1024
	return f"{kb:,} KB"


def size_long(size):
	for unit, div in (("GB", 1 << 30), ("MB", 1 << 20), ("KB", 1 << 10)):
		if size >= div:
			return f"{size / div:,.1f} {unit} ({size:,} bytes)"
	return f"{size:,} bytes"


def date_text(dt):
	if dt is None:
		return ""
	d = datetime.datetime.fromtimestamp(dt.to_unix())
	return d.strftime("%x ") + d.strftime("%I:%M %p").lstrip("0")


def type_text(info):
	if info.get_file_type() == Gio.FileType.DIRECTORY:
		return "File Folder"
	ct = info.get_content_type()
	if not ct:
		return "File"
	desc = Gio.content_type_get_description(ct) or "File"
	return desc[:1].upper() + desc[1:]


def run_dialog(parent, kind, text, secondary=None, buttons=Gtk.ButtonsType.YES_NO, title=None):
	d = Gtk.MessageDialog(transient_for=parent, modal=True, message_type=kind, buttons=buttons, text=text)
	if secondary:
		d.format_secondary_text(secondary)
	if title:
		d.set_title(title)
	if buttons == Gtk.ButtonsType.YES_NO:
		# Yes is the default, as in Windows' confirmations.
		d.set_default_response(Gtk.ResponseType.YES)
		yes = d.get_widget_for_response(Gtk.ResponseType.YES)
		if yes is not None:
			yes.grab_focus()
	r = d.run()
	d.destroy()
	return r


def error(parent, text, secondary=None, title="Error"):
	run_dialog(parent, Gtk.MessageType.ERROR, text, secondary, Gtk.ButtonsType.OK, title)


def unique_child(folder, name, copy_of=False):
	"""A name not yet used in folder: Windows XP's "Copy of name", "Copy (2) of name"; for new items
	"New Folder (2)"."""
	if not folder.get_child(name).query_exists(None):
		return folder.get_child(name)
	stem, ext = os.path.splitext(name)
	if folder.get_child(name).query_file_type(Gio.FileQueryInfoFlags.NONE, None) == Gio.FileType.DIRECTORY:
		stem, ext = name, ""
	n = 1
	while True:
		if copy_of:
			candidate = f"Copy of {name}" if n == 1 else f"Copy ({n}) of {name}"
		else:
			candidate = f"{stem} ({n + 1}){ext}"
		child = folder.get_child(candidate)
		if not child.query_exists(None):
			return child
		n += 1


class Undo:
	"""Edit > Undo (Ctrl+Z), as in Windows XP: Undo Rename, Copy, Move, Delete and New, the last first.
	One for each process: Explorer's windows share theirs, the desktop has its own."""

	LABELS = {"rename": "Undo _Rename", "copy": "Undo _Copy", "move": "Undo _Move", "delete": "Undo _Delete",
			  "new": "Undo _New"}

	def __init__(self):
		self.stack = []

	def push(self, kind, data):
		self.stack.append((kind, data))
		del self.stack[:-30]

	def label(self):
		return self.LABELS[self.stack[-1][0]] if self.stack else "_Undo"

	def undo(self, parent):
		"""Undoes the last operation; True when something changed."""
		if not self.stack:
			return False
		kind, data = self.stack.pop()
		try:
			if kind == "rename":
				new_file, old_name = data
				new_file.set_display_name(old_name, None)
			elif kind == "move":
				for moved, original in reversed(data):
					moved.move(Gio.File.new_for_path(original), Gio.FileCopyFlags.NOFOLLOW_SYMLINKS, None, None, None)
			elif kind in ("copy", "new"):
				files = [f for f in (data if kind == "copy" else [data]) if f.query_exists(None)]
				if not files:
					return False
				what = f"'{display_name(files[0])}'" if len(files) == 1 else f"these {len(files)} items"
				if run_dialog(parent, Gtk.MessageType.QUESTION, f"Are you sure you want to send {what} to the Recycle Bin?",
							  title="Confirm File Delete") != Gtk.ResponseType.YES:
					self.stack.append((kind, data))
					return False
				for f in files:
					try:
						f.trash(None)
					except GLib.Error:
						remove_tree(f)
			elif kind == "delete":
				restore_paths(parent, data)
		except GLib.Error as e:
			error(parent, f"Cannot undo: {e.message}", title="Undo")
		return True


UNDO = Undo()


def restore_paths(parent, paths):
	"""The Recycle Bin's newest items deleted from these paths, put back."""
	wanted = set(paths)
	newest = {}
	trash = Gio.File.new_for_uri("trash:///")
	try:
		for info in trash.enumerate_children("standard::name,trash::orig-path,trash::deletion-date", 0, None):
			orig = info.get_attribute_byte_string("trash::orig-path")
			if orig in wanted:
				date = info.get_attribute_string("trash::deletion-date") or ""
				if orig not in newest or date > newest[orig][0]:
					newest[orig] = (date, trash.get_child(info.get_name()))
	except GLib.Error as e:
		error(parent, f"Cannot open the Recycle Bin: {e.message}")
		return
	for orig, (_date, item) in newest.items():
		try:
			item.move(Gio.File.new_for_path(orig), Gio.FileCopyFlags.NONE, None, None, None)
		except GLib.Error as e:
			error(parent, f"Cannot restore {os.path.basename(orig)}: {e.message}")


class Job:
	"""Copy or move files into a folder on a thread of its own, with XP's progress dialog."""

	def __init__(self, parent, sources, dest, move, done=None):
		self.parent = parent
		self.sources = [Gio.File.new_for_uri(u) if isinstance(u, str) else u for u in sources]
		self.dest = dest
		self.move = move
		self.done = done
		self.cancel = Gio.Cancellable()
		self.replace_all = False
		self.dialog = None
		self.created = []
		self.moved = []

	def start(self):
		verb = "Moving" if self.move else "Copying"
		self.dialog = Gtk.Dialog(title=verb + "...", transient_for=self.parent, modal=False)
		self.dialog.add_button("Cancel", Gtk.ResponseType.CANCEL)
		self.dialog.connect("response", lambda *_: self.cancel.cancel())
		box = self.dialog.get_content_area()
		box.set_spacing(8)
		box.set_border_width(12)
		self.label = Gtk.Label(xalign=0, ellipsize=Pango.EllipsizeMode.MIDDLE, width_chars=50)
		self.bar = Gtk.ProgressBar()
		box.add(self.label)
		box.add(self.bar)
		self.dialog.show_all()
		threading.Thread(target=self.run, daemon=True).start()

	def ui(self, fn, *args):
		GLib.idle_add(lambda: (fn(*args), False)[1])

	def ask_replace(self, target):
		"""Confirm File Replace, on the main thread; the copying thread waits for the answer."""
		answer = {}
		ev = threading.Event()

		def show():
			d = Gtk.MessageDialog(
				transient_for=self.dialog, modal=True, message_type=Gtk.MessageType.QUESTION,
				buttons=Gtk.ButtonsType.NONE,
				text=f"This folder already contains a file named '{target.get_basename()}'.",
			)
			d.set_title("Confirm File Replace")
			d.format_secondary_text("Would you like to replace the existing file with this one?")
			d.add_button("_Yes", 1)
			d.add_button("Yes to _All", 2)
			d.add_button("_No", 3)
			d.add_button("Cancel", 4)
			d.set_default_response(1)
			answer["r"] = d.run()
			d.destroy()
			ev.set()

		GLib.idle_add(lambda: (show(), False)[1])
		ev.wait()
		return answer.get("r", 4)

	def run(self):
		failed = None
		total = len(self.sources)
		for i, src in enumerate(self.sources):
			if self.cancel.is_cancelled():
				break
			name = src.get_basename()
			self.ui(self.label.set_text, f"{name}\nTo '{self.dest.get_basename() or self.dest.get_uri()}'")
			self.ui(self.bar.set_fraction, i / max(1, total))
			parent = src.get_parent()
			same_folder = parent is not None and parent.equal(self.dest)
			if same_folder and self.move:
				continue
			target = unique_child(self.dest, name, copy_of=True) if same_folder else self.dest.get_child(name)
			if not same_folder and target.query_exists(None):
				if src.equal(target):
					continue
				if not self.replace_all:
					r = self.ask_replace(target)
					if r == 4:
						break
					if r == 3:
						continue
					if r == 2:
						self.replace_all = True
				try:
					self.remove_tree(target)
				except GLib.Error as e:
					failed = e.message
					break
			try:
				if self.move:
					try:
						src.move(target, Gio.FileCopyFlags.NOFOLLOW_SYMLINKS, self.cancel, None, None)
					except GLib.Error as e:
						if e.matches(Gio.io_error_quark(), Gio.IOErrorEnum.WOULD_RECURSE) or e.matches(
							Gio.io_error_quark(), Gio.IOErrorEnum.NOT_SUPPORTED
						):
							self.copy_tree(src, target)
							self.remove_tree(src)
						else:
							raise
				else:
					self.copy_tree(src, target)
				self.created.append(target)
				if self.move and src.get_path():
					self.moved.append((target, src.get_path()))
			except GLib.Error as e:
				if not self.cancel.is_cancelled():
					failed = f"Cannot {'move' if self.move else 'copy'} {name}: {e.message}"
				break
		self.ui(self.finish, failed)

	def copy_tree(self, src, target):
		kind = src.query_file_type(Gio.FileQueryInfoFlags.NOFOLLOW_SYMLINKS, self.cancel)
		if kind == Gio.FileType.DIRECTORY:
			target.make_directory(self.cancel)
			children = src.enumerate_children("standard::name", Gio.FileQueryInfoFlags.NOFOLLOW_SYMLINKS, self.cancel)
			for info in children:
				if self.cancel.is_cancelled():
					raise GLib.Error("Cancelled")
				self.copy_tree(src.get_child(info.get_name()), target.get_child(info.get_name()))
		else:
			src.copy(target, Gio.FileCopyFlags.NOFOLLOW_SYMLINKS | Gio.FileCopyFlags.ALL_METADATA, self.cancel, None, None)

	def remove_tree(self, f):
		if f.query_file_type(Gio.FileQueryInfoFlags.NOFOLLOW_SYMLINKS, None) == Gio.FileType.DIRECTORY:
			for info in f.enumerate_children("standard::name", Gio.FileQueryInfoFlags.NOFOLLOW_SYMLINKS, None):
				self.remove_tree(f.get_child(info.get_name()))
		f.delete(None)

	def finish(self, failed):
		self.dialog.destroy()
		if self.move and self.moved:
			UNDO.push("move", self.moved)
		elif not self.move and self.created:
			UNDO.push("copy", self.created)
		if failed:
			error(self.parent, failed)
		if self.done:
			self.done(self.created)


def copy_files(parent, uris, dest, move=False, done=None):
	Job(parent, uris, dest, move, done).start()


def remove_tree(f):
	Job.remove_tree(None, f)


def delete_files(parent, files, permanent=False):
	"""Delete: to the Recycle Bin after Windows XP's question; Shift+Delete, and files the Recycle
	Bin can't take, deleted for good after their own question. Returns True when something changed."""
	if not files:
		return False
	in_trash = all(f.get_uri_scheme() == "trash" for f in files)
	permanent = permanent or in_trash
	if len(files) == 1:
		info_name = display_name(files[0])
		kind = "folder" if files[0].query_file_type(Gio.FileQueryInfoFlags.NONE, None) == Gio.FileType.DIRECTORY else "file"
		what = f"'{info_name}'"
		title = f"Confirm {'Folder' if kind == 'folder' else 'File'} Delete"
	else:
		what = f"these {len(files)} items"
		title = "Confirm Multiple File Delete"
	if permanent:
		q = f"Are you sure you want to delete {what}?"
	else:
		q = f"Are you sure you want to send {what} to the Recycle Bin?"
	if run_dialog(parent, Gtk.MessageType.QUESTION, q, title=title) != Gtk.ResponseType.YES:
		return False
	trashed = []
	try:
		_delete(parent, files, permanent, title, trashed)
	finally:
		if trashed:
			UNDO.push("delete", trashed)
	return True


def _delete(parent, files, permanent, title, trashed):
	for f in files:
		try:
			if permanent:
				remove_tree(f)
			else:
				try:
					f.trash(None)
					if f.get_path():
						trashed.append(f.get_path())
				except GLib.Error as e:
					if e.matches(Gio.io_error_quark(), Gio.IOErrorEnum.NOT_SUPPORTED):
						r = run_dialog(
							parent, Gtk.MessageType.QUESTION,
							f"'{display_name(f)}' is too big or on a drive without a Recycle Bin. Do you want to delete it permanently?",
							title=title,
						)
						if r == Gtk.ResponseType.YES:
							remove_tree(f)
					else:
						raise
		except GLib.Error as e:
			error(parent, f"Cannot delete {display_name(f)}: {e.message}", title="Error Deleting File or Folder")
			return


def display_name(f):
	try:
		return f.query_info("standard::display-name", Gio.FileQueryInfoFlags.NONE, None).get_display_name()
	except GLib.Error:
		return f.get_basename() or f.get_uri()


def rename(parent, f, new_name):
	"""Returns the renamed file, or None after an error message."""
	new_name = new_name.strip()
	if not new_name or new_name == display_name(f):
		return None
	bad = set('/\0')
	if bad & set(new_name):
		error(parent, "A file name cannot contain the character /.", title="Rename")
		return None
	if f.get_parent() and f.get_parent().get_child(new_name).query_exists(None):
		error(parent, f"Cannot rename {display_name(f)}: A file with the name you specified already exists. "
					  "Specify a different file name.", title="Error Renaming File or Folder")
		return None
	try:
		old = display_name(f)
		new = f.set_display_name(new_name, None)
		UNDO.push("rename", (new, old))
		return new
	except GLib.Error as e:
		error(parent, f"Cannot rename {display_name(f)}: {e.message}", title="Error Renaming File or Folder")
		return None


def new_folder(parent, folder):
	target = unique_child(folder, "New Folder")
	try:
		target.make_directory(None)
		UNDO.push("new", target)
		return target
	except GLib.Error as e:
		error(parent, f"Cannot create the folder: {e.message}")
		return None


def new_text_document(parent, folder):
	target = unique_child(folder, "New Text Document.txt")
	try:
		target.create(Gio.FileCreateFlags.NONE, None).close(None)
		UNDO.push("new", target)
		return target
	except GLib.Error as e:
		error(parent, f"Cannot create the file: {e.message}")
		return None


def restore_from_trash(parent, files):
	for f in files:
		try:
			info = f.query_info("trash::orig-path", Gio.FileQueryInfoFlags.NONE, None)
			orig = info.get_attribute_byte_string("trash::orig-path")
			if not orig:
				continue
			f.move(Gio.File.new_for_path(orig), Gio.FileCopyFlags.NONE, None, None, None)
		except GLib.Error as e:
			error(parent, f"Cannot restore {display_name(f)}: {e.message}")


def empty_trash(parent):
	trash = Gio.File.new_for_uri("trash:///")
	try:
		items = [trash.get_child(i.get_name()) for i in trash.enumerate_children("standard::name", 0, None)]
	except GLib.Error:
		items = []
	if not items:
		return
	q = f"Are you sure you want to delete these {len(items)} items?" if len(items) > 1 else (
		f"Are you sure you want to delete '{display_name(items[0])}'?")
	if run_dialog(parent, Gtk.MessageType.QUESTION, q, title="Confirm Multiple File Delete") != Gtk.ResponseType.YES:
		return
	for f in items:
		try:
			remove_tree(f)
		except GLib.Error:
			pass


def folder_size(f, limit=200000):
	"""Size, files and folders under f (counted up to limit entries)."""
	size = files = folders = 0
	stack = [f]
	seen = 0
	while stack and seen < limit:
		d = stack.pop()
		try:
			for info in d.enumerate_children("standard::name,standard::type,standard::size",
											 Gio.FileQueryInfoFlags.NOFOLLOW_SYMLINKS, None):
				seen += 1
				if info.get_file_type() == Gio.FileType.DIRECTORY:
					folders += 1
					stack.append(d.get_child(info.get_name()))
				else:
					files += 1
					size += info.get_size()
		except GLib.Error:
			pass
	return size, files, folders


def properties(parent, files):
	"""Alt+Enter: the Properties dialog, its General tab."""
	f = files[0]
	try:
		info = f.query_info(ATTRS, Gio.FileQueryInfoFlags.NONE, None)
	except GLib.Error as e:
		error(parent, e.message)
		return
	name = info.get_display_name() if len(files) == 1 else f"{len(files)} items"
	d = Gtk.Dialog(title=f"{name} Properties", transient_for=parent, modal=True)
	d.add_button("OK", Gtk.ResponseType.OK)
	d.add_button("Cancel", Gtk.ResponseType.CANCEL)
	d.set_default_response(Gtk.ResponseType.OK)
	nb = Gtk.Notebook()
	grid = Gtk.Grid(column_spacing=12, row_spacing=8, border_width=12)
	nb.append_page(grid, Gtk.Label(label="General"))
	d.get_content_area().add(nb)
	row = 0
	name_entry = None
	if len(files) == 1:
		name_entry = Gtk.Entry(text=info.get_display_name(), activates_default=True)
		lab = Gtk.Label(label="_Name:", use_underline=True, xalign=0, mnemonic_widget=name_entry)
		grid.attach(lab, 0, row, 1, 1)
		grid.attach(name_entry, 1, row, 1, 1)
		row += 1

	def add(label, value):
		nonlocal row
		value_label = Gtk.Label(label=value, xalign=0, selectable=True, wrap=True, max_width_chars=50)
		value_label.set_can_focus(True)
		key = Gtk.Label(label=label, xalign=0)
		value_label.get_accessible().set_name(f"{label} {value}")
		grid.attach(key, 0, row, 1, 1)
		grid.attach(value_label, 1, row, 1, 1)
		row += 1

	if len(files) == 1:
		add("Type of file:", type_text(info))
		parent_dir = f.get_parent()
		add("Location:", parent_dir.get_path() or parent_dir.get_uri() if parent_dir else "")
	if any(x.query_file_type(Gio.FileQueryInfoFlags.NONE, None) == Gio.FileType.DIRECTORY for x in files):
		size = nfiles = nfolders = 0
		for x in files:
			if x.query_file_type(Gio.FileQueryInfoFlags.NONE, None) == Gio.FileType.DIRECTORY:
				s, a, b = folder_size(x)
				size, nfiles, nfolders = size + s, nfiles + a, nfolders + b + (0 if len(files) == 1 else 1)
			else:
				size += x.query_info("standard::size", 0, None).get_size()
				nfiles += 1
		add("Size:", size_long(size))
		add("Contains:", f"{nfiles:,} Files, {nfolders:,} Folders")
	else:
		size = sum(x.query_info("standard::size", 0, None).get_size() for x in files)
		add("Size:", size_long(size))
	if len(files) == 1:
		created = info.get_creation_date_time() if hasattr(info, "get_creation_date_time") else None
		if created:
			add("Created:", date_text(created))
		add("Modified:", date_text(info.get_modification_date_time()))
		orig = info.get_attribute_byte_string("trash::orig-path")
		if orig:
			add("Original location:", os.path.dirname(orig))
	read_only = Gtk.CheckButton(label="_Read-only", use_underline=True)
	hidden = Gtk.CheckButton(label="_Hidden", use_underline=True)
	path = f.get_path() if len(files) == 1 else None
	if path:
		read_only.set_active(not os.access(path, os.W_OK))
		hidden.set_active(f.get_basename().startswith("."))
		attrs = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
		attrs.add(read_only)
		attrs.add(hidden)
		grid.attach(Gtk.Label(label="Attributes:", xalign=0), 0, row, 1, 1)
		grid.attach(attrs, 1, row, 1, 1)
	d.show_all()
	r = d.run()
	result = None
	if r == Gtk.ResponseType.OK and path:
		try:
			mode = os.stat(path).st_mode
			if read_only.get_active():
				os.chmod(path, mode & ~0o222)
			elif not os.access(path, os.W_OK):
				os.chmod(path, mode | 0o200)
		except OSError:
			pass
		new = name_entry.get_text() if name_entry else info.get_display_name()
		if hidden.get_active() != f.get_basename().startswith("."):
			new = ("." + new.lstrip(".")) if hidden.get_active() else new.lstrip(".")
		if new != info.get_display_name():
			result = rename(d, f, new)
	d.destroy()
	return result


def drop_action(sources, dest):
	"""Windows' rule for a drop without Shift or Ctrl: a move on the same drive, else a copy. Shift moves,
	Ctrl copies."""
	state = Gdk.Keymap.get_for_display(Gdk.Display.get_default()).get_modifier_state()
	if state & Gdk.ModifierType.SHIFT_MASK:
		return True
	if state & Gdk.ModifierType.CONTROL_MASK:
		return False
	try:
		dest_fs = dest.query_info("id::filesystem", 0, None).get_attribute_string("id::filesystem")
		src_fs = Gio.File.new_for_uri(sources[0]).query_info("id::filesystem", 0, None).get_attribute_string("id::filesystem")
		return bool(dest_fs) and dest_fs == src_fs
	except GLib.Error:
		return False


def drop(parent, uris, dest, done=None):
	"""Files dropped on a folder, or on the Recycle Bin."""
	uris = [u for u in uris if u]
	if not uris:
		return
	if dest.get_uri_scheme() == "trash":
		if delete_files(parent, [Gio.File.new_for_uri(u) for u in uris]) and done:
			done([])
		return
	sources = [Gio.File.new_for_uri(u) for u in uris]
	# A folder dropped on itself or in its own folder: nothing to do.
	if all(s.equal(dest) or (s.get_parent() is not None and s.get_parent().equal(dest)) for s in sources):
		return
	copy_files(parent, uris, dest, move=drop_action(uris, dest), done=done)
